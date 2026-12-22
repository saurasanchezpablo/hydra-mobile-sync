package gg.hydralauncher.mobile.core.saves

import android.content.Context
import android.os.Build
import android.os.Process
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import gg.hydralauncher.mobile.core.data.repository.SaveSyncRepository
import gg.hydralauncher.mobile.core.data.repository.SelfHostedRepository
import gg.hydralauncher.mobile.core.model.SaveSyncGame
import gg.hydralauncher.mobile.core.model.SaveSyncResult
import gg.hydralauncher.mobile.core.model.SaveSyncStep
import gg.hydralauncher.mobile.core.network.auth.AuthTokenSource
import java.io.File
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
    private val engine: (String) -> String,
) : SaveSyncRepository {

    @Inject
    constructor(@ApplicationContext context: Context, selfHosted: SelfHostedRepository, tokens: AuthTokenSource) : this(
        selfHosted = selfHosted,
        tokens = tokens,
        supported = Process.is64Bit() && "arm64-v8a" in Build.SUPPORTED_64_BIT_ABIS,
        engine = nativeEngine(context),
    )

    override suspend fun sync(game: SaveSyncGame, step: SaveSyncStep): SaveSyncResult = withContext(Dispatchers.IO) {
        val server = selfHosted.status.value.url
        if (!supported || server == null) return@withContext SaveSyncResult.Unavailable
        val token = tokens.accessToken() ?: return@withContext SaveSyncResult.Unavailable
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
            json.decodeFromString<SyncReply>(engine(json.encodeToString(request))).result()
        } catch (error: RuntimeException) {
            engineFailed(error)
        } catch (error: LinkageError) {
            // the library didn't load
            engineFailed(error)
        }
    }

    private fun engineFailed(error: Throwable): SaveSyncResult {
        Log.w(TAG, "The save engine failed", error)
        return SaveSyncResult.Failed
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
internal class SyncReply(val action: String?, val state: String?, val error: String?)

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

/** Opened with the first sync. If that fails the next one tries again, unless the library itself didn't load. */
private fun nativeEngine(context: Context): (String) -> String {
    val opened by lazy {
        val data = File(context.filesDir, "saves").apply { mkdirs() }
        val cache = File(context.cacheDir, "saves").apply { mkdirs() }
        SaveEngine.also { it.open(context, data.path, cache.path) }
    }
    return { request -> opened.sync(request) }
}

private val json = Json { ignoreUnknownKeys = true }
private const val TAG = "SaveSync"
