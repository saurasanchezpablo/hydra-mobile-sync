package gg.hydralauncher.mobile.core.saves

import android.content.Context
import android.os.Build
import android.os.Process
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import gg.hydralauncher.mobile.core.data.repository.SaveSyncRepository
import gg.hydralauncher.mobile.core.data.repository.SelfHostedRepository
import gg.hydralauncher.mobile.core.model.SaveSyncGame
import gg.hydralauncher.mobile.core.model.SaveSyncReport
import gg.hydralauncher.mobile.core.model.SaveSyncResult
import gg.hydralauncher.mobile.core.model.SaveSyncStep
import gg.hydralauncher.mobile.core.network.auth.AuthTokenSource
import java.io.File
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The desktop launcher's own save code, built into the app from `rust/`. */
@Singleton
internal class EngineSaveSyncRepository(
    private val selfHosted: SelfHostedRepository,
    private val tokens: AuthTokenSource,
    override val supported: Boolean,
    private val usedBefore: () -> Boolean,
    private val engine: (String) -> String,
) : SaveSyncRepository {

    @Inject
    constructor(@ApplicationContext context: Context, selfHosted: SelfHostedRepository, tokens: AuthTokenSource) : this(
        selfHosted = selfHosted,
        tokens = tokens,
        supported = Process.is64Bit() && "arm64-v8a" in Build.SUPPORTED_64_BIT_ABIS,
        usedBefore = { dataFolder(context).exists() },
        engine = nativeEngine(context),
    )

    override suspend fun sync(game: SaveSyncGame, step: SaveSyncStep): SaveSyncReport = withContext(Dispatchers.IO) {
        val server = selfHosted.status.value.url.orEmpty()
        val token = if (server.isEmpty()) "" else tokens.accessToken().orEmpty()
        // Without them the engine only undoes a restore that was cut short.
        if (!supported || (token.isEmpty() && !usedBefore())) return@withContext SaveSyncReport(SaveSyncResult.Unavailable)
        val request = SyncRequest(
            step = when (step) {
                SaveSyncStep.BeforeGame -> "beforeGame"
                SaveSyncStep.BothWays -> "sync"
                SaveSyncStep.KeepPhone -> "keepPhone"
                SaveSyncStep.KeepServer -> "keepServer"
            },
            server = server,
            accessToken = token,
            shop = game.id.substringBefore(':'),
            objectId = game.id.substringAfter(':'),
            title = game.title,
            executable = game.exe,
            folder = game.folder,
            prefix = game.prefix,
        )
        try {
            json.decodeFromString<SyncReply>(engine(json.encodeToString(request))).report()
        } catch (error: RuntimeException) {
            engineFailed(error)
        } catch (error: LinkageError) {
            // the library didn't load
            engineFailed(error)
        }
    }

    private fun engineFailed(error: Throwable): SaveSyncReport {
        Log.w(TAG, "The save engine failed", error)
        return SaveSyncReport(SaveSyncResult.Failed)
    }
}

/** As in `rust/src/lib.rs`. */
@Serializable
internal class SyncRequest(
    val step: String,
    val server: String,
    val accessToken: String,
    val shop: String,
    val objectId: String,
    val title: String,
    val executable: String,
    val folder: String,
    val prefix: String,
)

/** As in `rust/src/lib.rs`. */
@Serializable
internal class SyncReply(
    val action: String?,
    val state: String?,
    val error: String?,
    val phoneChangedAt: String?,
    val serverChangedAt: String?,
)

private fun SyncReply.report() = SaveSyncReport(result(), phoneChangedAt?.let(::millis), serverChangedAt?.let(::millis))

/** Not with `Instant`, which reads no offset like `+00:00` before Android 14. */
private fun millis(date: String): Long? = try {
    OffsetDateTime.parse(date).toInstant().toEpochMilli()
} catch (_: DateTimeParseException) {
    null
}

private fun SyncReply.result(): SaveSyncResult = when (error) {
    null -> when (state) {
        "synced", "untracked" -> SaveSyncResult.InSync
        "local-ahead" -> SaveSyncResult.PhoneAhead
        "conflict" -> SaveSyncResult.Conflict
        "partial", "remote-ahead" -> SaveSyncResult.Incomplete
        else -> {
            Log.w(TAG, "Unknown state $state after $action")
            SaveSyncResult.Failed
        }
    }
    "offline" -> SaveSyncResult.Offline
    "unsupported" -> SaveSyncResult.Unavailable
    "no_prefix" -> SaveSyncResult.NeverStarted
    else -> {
        Log.w(TAG, "The sync stopped: $error")
        SaveSyncResult.Failed
    }
}

/** Made by the first sync. */
private fun dataFolder(context: Context) = File(context.filesDir, "saves")

/** Opened with the first sync. If that fails the next one tries again, unless the library itself didn't load. */
private fun nativeEngine(context: Context): (String) -> String {
    val opened by lazy {
        val data = dataFolder(context).apply { mkdirs() }
        val cache = File(context.cacheDir, "saves").apply { mkdirs() }
        SaveEngine.also { it.open(context, data.path, cache.path) }
    }
    return { request -> opened.sync(request) }
}

private val json = Json { ignoreUnknownKeys = true }
private const val TAG = "SaveSync"
