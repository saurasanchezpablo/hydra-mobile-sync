package gg.hydralauncher.mobile.feature.play

import android.content.Context
import android.os.Build
import android.os.Environment
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.lifecycle.Lifecycle
import app.amphora.sdk.AmphoraSdk
import app.amphora.sdk.engine.RuntimeError
import app.amphora.sdk.engine.RuntimeState
import app.amphora.sdk.engine.Support
import app.amphora.sdk.library.AddResult
import app.amphora.sdk.library.Game as EngineGame
import app.amphora.sdk.session.LaunchResult
import app.amphora.sdk.session.LaunchTarget
import app.amphora.sdk.session.SessionState
import dagger.hilt.android.qualifiers.ApplicationContext
import gg.hydralauncher.mobile.core.model.SaveSyncGame
import gg.hydralauncher.mobile.core.ui.clearWebData
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal enum class PlayerSupport { Supported, Untested, Unsupported }

internal sealed interface PlayResult {
    data object Started : PlayResult

    /** Something the play sheet explains and offers to fix. */
    data object NeedsSetup : PlayResult
    data object Busy : PlayResult

    /** Someone has to choose between the phone's save and the server's first. */
    data object SaveConflict : PlayResult
    data object Failed : PlayResult

    /** The player can't run this file at all. */
    data object Refused : PlayResult
}

/** Android 11 and later: game folders can only be read by path with access to all files. */
internal fun hasFileAccess(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager()

/** The player built into the app: Amphora runs the game in the `:wine` process. */
@Singleton
internal class HydraPlayer @Inject constructor(
    @ApplicationContext context: Context,
    private val store: PlaySetupStore,
) {
    /** Null before Android 12, which the player needs. Starts its upkeep, so only touch it when a game needs it. */
    val sdk: AmphoraSdk? by lazy { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) AmphoraSdk.get(context) else null }

    private val probe = Mutex()
    private var knownSupport: PlayerSupport? = null

    suspend fun support(): PlayerSupport = probe.withLock {
        knownSupport ?: when (sdk?.device()?.support) {
            Support.Supported -> PlayerSupport.Supported
            is Support.Untested -> PlayerSupport.Untested
            is Support.Unsupported, null -> PlayerSupport.Unsupported
        }.also { knownSupport = it }
    }

    private val _starting = MutableStateFlow<String?>(null)

    /** The Hydra game being started, if any: Amphora only says that some game is. */
    val starting: StateFlow<String?> = _starting.asStateFlow()

    /** A game is starting, running or ending. */
    suspend fun isBusy(): Boolean = sdk?.sessions?.isBusy() == true

    /** The game as the save engine needs it; null until it has run here. */
    suspend fun saveSyncGame(gameId: String, setup: PlaySetup): SaveSyncGame? {
        val sdk = sdk ?: return null
        val prefix = setup.prefix ?: return null
        val game = sdk.library.games.filterNotNull().first().firstOrNull { it.id == setup.engineGameId || it.id == prefix } ?: return null
        return SaveSyncGame(gameId, game.title, setup.exe, setup.folder, sdk.prefixes.info(prefix).dir.path)
    }

    /** [bringSaves] runs right before the game does, and false keeps it from starting. */
    suspend fun play(activity: ComponentActivity, gameId: String, title: String, bringSaves: suspend () -> Boolean): PlayResult {
        if (!_starting.compareAndSet(null, gameId)) return PlayResult.Busy
        return try {
            start(activity, gameId, title, bringSaves)
        } finally {
            _starting.value = null
        }
    }

    private suspend fun start(activity: ComponentActivity, gameId: String, title: String, bringSaves: suspend () -> Boolean): PlayResult {
        val setup = store.setups.value[gameId] ?: return PlayResult.NeedsSetup
        val sdk = sdk ?: return PlayResult.NeedsSetup
        val startedAt = System.currentTimeMillis()
        if (isRunning(sdk.sessions.state.value, setup)) {
            sdk.sessions.resume()
            return PlayResult.Started
        }
        val runtime = sdk.runtime.state.first { it !is RuntimeState.Checking }
        if (!hasFileAccess() || !File(setup.exe).isFile || runtime !is RuntimeState.Ready || support() == PlayerSupport.Unsupported) {
            return PlayResult.NeedsSetup
        }
        val game = engineGame(sdk, gameId, setup, title) ?: return PlayResult.Refused
        playerSettings(File(setup.exe), setup.performance).forEach { (id, value) ->
            sdk.settings.setGame(game, id, value)?.let { Log.w("HydraPlayer", "Amphora refused $id: $it") }
        }
        // The game can read Hydra's own files, and older versions kept the sign-in cookies there.
        clearWebData()
        var savesReady = true
        val result = sdk.sessions.launch(
            target = LaunchTarget.Play(game.copy(prefixId = store.setups.value[gameId]?.prefix ?: game.prefixId)),
            hostActivity = activity,
            awaitReadyToPresent = {
                // By now a new game has its Windows folders too, and nothing runs in them yet.
                savesReady = bringSaves()
                check(savesReady) { "The saves are in conflict" }
                // The first start takes a while, and Android refuses to open a game over another app.
                activity.lifecycle.awaitResumed()
            },
            launchStartedAt = startedAt,
        )
        if (!savesReady) return PlayResult.SaveConflict
        return when (result) {
            is LaunchResult.Started -> PlayResult.Started
            is LaunchResult.Busy -> PlayResult.Busy
            LaunchResult.RuntimeNotReady -> PlayResult.NeedsSetup
            // Amphora logs why.
            is LaunchResult.Failed -> PlayResult.Failed
        }
    }

    /** The setup's program in the player's own list, added the first time; null if the player refuses it. */
    private suspend fun engineGame(sdk: AmphoraSdk, gameId: String, setup: PlaySetup, title: String): EngineGame? {
        val known = sdk.library.games.filterNotNull().first().firstOrNull { it.id == setup.engineGameId }
        if (known != null) return known
        val game = when (val added = sdk.library.add(File(setup.exe), rootDir = File(setup.folder))) {
            is AddResult.Added -> added.game
            is AddResult.AlreadyAdded -> added.game
            is AddResult.Rejected -> {
                Log.w("HydraPlayer", "Amphora refused the program: ${added.reason}")
                return null
            }
        }
        sdk.library.rename(game.id, title)
        // Counts from here. Going back to a program used before drops its time that wasn't sent yet.
        store.update(gameId) { it?.copy(engineGameId = game.id, reportedSeconds = game.playSeconds, prefixId = it.prefix) }
        return sdk.library.find(game.id) ?: game
    }
}

@StringRes
internal fun runtimeErrorText(error: RuntimeError): Int = when (error) {
    is RuntimeError.Network -> R.string.play_runtime_failed
    is RuntimeError.Storage -> R.string.play_runtime_no_space
    is RuntimeError.Integrity, is RuntimeError.Corrupt, is RuntimeError.Io -> R.string.play_runtime_not_installed
}

/** Fails if the screen is destroyed first, as when dark mode changes and Android makes a new one. */
internal suspend fun Lifecycle.awaitResumed() {
    val state = currentStateFlow.first { it == Lifecycle.State.RESUMED || it == Lifecycle.State.DESTROYED }
    check(state == Lifecycle.State.RESUMED) { "The screen that started the game is gone" }
}

internal fun isRunning(session: SessionState, setup: PlaySetup): Boolean =
    session is SessionState.Live && session.session.gameId != null && session.session.gameId == setup.engineGameId

/** Play time the API doesn't have yet. */
internal data class UnreportedPlay(val gameId: String, val engineGameId: String, val seconds: Long, val totalSeconds: Long, val playedAt: Long)

internal fun unreportedPlay(setups: Map<String, PlaySetup>, played: List<EngineGame>): List<UnreportedPlay> =
    setups.mapNotNull { (gameId, setup) ->
        val game = played.firstOrNull { it.id == setup.engineGameId } ?: return@mapNotNull null
        val seconds = game.playSeconds - setup.reportedSeconds
        // Installing a game isn't playing it.
        if (seconds <= 0 || isInstaller(File(setup.exe))) return@mapNotNull null
        UnreportedPlay(gameId, game.id, seconds, game.playSeconds, game.lastPlayedAt ?: 0L)
    }
