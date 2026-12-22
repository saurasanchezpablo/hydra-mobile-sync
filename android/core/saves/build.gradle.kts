import javax.inject.Inject

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "gg.hydralauncher.mobile.core.saves"
    compileSdk = libs.versions.compileSdk.get().toInt()
    // the one rust/ is built with
    ndkVersion = "28.2.13676358"

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        // android.util.Log
        unitTests.isReturnDefaultValues = true
    }
}

/** Builds rust/ into a library for arm64, the only processors the built-in player runs on. */
@CacheableTask
abstract class BuildSaveEngine : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    /** The desktop code reads it while it's compiled. */
    @get:Input
    abstract val apiUrl: Property<String>

    @get:Input
    abstract val minSdk: Property<String>

    @get:Input
    abstract val ndkVersion: Property<String>

    @get:Internal
    abstract val ndk: DirectoryProperty

    @get:Internal
    abstract val rust: DirectoryProperty

    /** Cargo's own files, so that a changed line doesn't build everything again. */
    @get:LocalState
    abstract val target: DirectoryProperty

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @get:Inject
    abstract val exec: ExecOperations

    @get:Inject
    abstract val files: FileSystemOperations

    @TaskAction
    fun build() {
        val rust = rust.get().asFile
        val host = if (System.getProperty("os.name").startsWith("Mac")) "darwin-x86_64" else "linux-x86_64"
        val llvm = ndk.get().asFile.resolve("toolchains/llvm/prebuilt/$host/bin")
        val clang = llvm.resolve("aarch64-linux-android${minSdk.get()}-clang").path
        // Android Studio doesn't start with the PATH rustup sets up
        val path = System.getenv("PATH") + File.pathSeparator + System.getProperty("user.home") + "/.cargo/bin"
        exec.exec {
            workingDir = rust
            commandLine("./fetch-desktop.sh")
        }
        exec.exec {
            workingDir = rust
            environment("PATH", path)
            environment("CARGO_TARGET_DIR", target.get().asFile.path)
            environment("MAIN_VITE_API_URL", apiUrl.get())
            environment("CC_aarch64_linux_android", clang)
            environment("CXX_aarch64_linux_android", "$clang++")
            environment("AR_aarch64_linux_android", llvm.resolve("llvm-ar").path)
            environment("CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER", clang)
            // through sh, which looks for cargo in the PATH above
            commandLine("sh", "-c", "exec cargo build --release --locked --lib --target aarch64-linux-android")
        }
        files.sync {
            from(target.file("aarch64-linux-android/release/libhydra_saves.so"))
            into(output.dir("arm64-v8a"))
        }
    }
}

val buildSaveEngine = tasks.register<BuildSaveEngine>("buildSaveEngine") {
    description = "Builds the save engine in rust/ for arm64."
    sources.from(
        fileTree("rust") {
            include("src/**", "Cargo.toml", "Cargo.lock", "rust-toolchain.toml", "fetch-desktop.sh", "desktop.patch")
        },
    )
    val staging = providers.gradleProperty("hydra.env").orNull == "staging"
    // The same as in core/network, without the slash at the end, as the desktop has it.
    apiUrl = if (staging) "https://api-staging.hydralauncher.gg" else "https://hydra-api-us-east-1.losbroxas.org"
    minSdk = libs.versions.minSdk
    ndkVersion = android.ndkVersion
    ndk = androidComponents.sdkComponents.ndkDirectory
    rust = layout.projectDirectory.dir("rust")
    target = layout.buildDirectory.dir("rust")
}

androidComponents {
    onVariants { variant ->
        variant.sources.jniLibs?.addGeneratedSourceDirectory(buildSaveEngine, BuildSaveEngine::output)
    }
}

dependencies {
    implementation(projects.core.data)
    implementation(projects.core.network)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    // Called by rust/: Android checks the certificate of every connection it makes. Its manifest lets
    // the app get lists of revoked certificates over plain HTTP, the only way many are published.
    implementation(libs.rustls.platform.verifier)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
