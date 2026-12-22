pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // the Android half of the Rust library that checks TLS certificates (see core/saves), at a
        // commit of its maven-archive branch: a new version needs a new one
        exclusiveContent {
            forRepository { maven("https://raw.githubusercontent.com/rustls/rustls-platform-verifier/1aa691352a5e0c215210dfc9a3c2f2078639dc91/android-release-support/maven/") }
            filter { includeGroup("org.rustls") }
        }
    }
}

enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

rootProject.name = "hydra-mobile"

include(":app")
include(":core:model")
include(":core:network")
include(":core:data")
include(":core:downloads")
include(":core:saves")
include(":core:designsystem")
include(":core:ui")
include(":amphora:ui")
include(":amphora:sdk")
include(":feature:onboarding")
include(":feature:home")
include(":feature:search")
include(":feature:library")
include(":feature:friends")
include(":feature:settings")
include(":feature:profile")
include(":feature:game")
include(":feature:play")
include(":feature:notifications")
include(":feature:screenshots")
include(":feature:leaderboards")
include(":feature:cloud")
include(":feature:downloads")
include(":feature:recompilations")
