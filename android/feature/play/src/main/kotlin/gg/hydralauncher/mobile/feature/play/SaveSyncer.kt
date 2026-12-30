package gg.hydralauncher.mobile.feature.play

import gg.hydralauncher.mobile.core.data.repository.NetworkMonitor
import gg.hydralauncher.mobile.core.data.repository.SaveSyncRepository
import gg.hydralauncher.mobile.core.data.repository.SelfHostedRepository
import gg.hydralauncher.mobile.core.model.SaveSyncGame
import gg.hydralauncher.mobile.core.model.SaveSyncResult
import gg.hydralauncher.mobile.core.model.SaveSyncStep
import gg.hydralauncher.mobile.core.model.SelfHostedServerStatus
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Syncs the saves of games played in the built-in player with the self-hosted server: right before
 * and after each game, and later when that wasn't possible. Never while a game runs.
 */
@Singleton
class SaveSyncer internal constructor(
    private val store: PlaySetupStore,
    private val repository: SaveSyncRepository,
    private val selfHosted: SelfHostedRepository,
    private val network: NetworkMonitor,
    private val isPlaying: suspend () -> Boolean,
    private val describe: suspend (gameId: String, setup: PlaySetup) -> SaveSyncGame?,
    private val now: () -> Long = System::currentTimeMillis,
) {
    @Inject
    internal constructor(
        store: PlaySetupStore,
        repository: SaveSyncRepository,
        selfHosted: SelfHostedRepository,
        network: NetworkMonitor,
        player: HydraPlayer,
    ) : this(store, repository, selfHosted, network, player::isBusy, player::saveSyncGame)

    /** Whether there is a server to sync with, on a phone that can. */
    internal val available: Flow<Boolean> = selfHosted.status.map { it.url != null && repository.supported }

    private val _syncing = MutableStateFlow<String?>(null)

    /** The game being synced, if any. */
    internal val syncing: StateFlow<String?> = _syncing.asStateFlow()

    /** Held during a sync, so that a game about to start waits for it. */
    private val lock = Mutex()

    fun start(scope: CoroutineScope) {
        scope.launch {
            var before: Pair<Boolean, SelfHostedServerStatus>? = null
            combine(store.setups, network.isOnline, selfHosted.status) { _, online, server -> online to server }.collect { conditions ->
                val (online, server) = conditions
                val retry = online && conditions != before
                before = conditions
                if (server.url == null) return@collect
                store.setups.value.filterValues { syncs(it) && (it.saves.result == null || retry) }.keys.forEach { syncAfterGame(it) }
            }
        }
    }

    /** Waits for a running game to end. */
    private suspend fun syncAfterGame(gameId: String) {
        while (true) {
            lock.withLock {
                if (store.setups.value[gameId]?.saves?.result == SaveSyncResult.InSync) return
                if (!isPlaying()) {
                    syncNow(gameId, SaveSyncStep.BothWays)
                    return
                }
            }
            delay(PLAYING_CHECK_MS)
        }
    }

    /** For the moment before the game starts. False in a conflict: playing on would only make it bigger. */
    internal suspend fun beforeGame(gameId: String): Boolean = lock.withLock {
        if (syncNow(gameId, SaveSyncStep.BeforeGame) == SaveSyncResult.Conflict) return false
        store.update(gameId) { it?.copy(saves = it.saves.copy(result = null)) }
        return true
    }

    /** When asked to; null while a game runs. */
    internal suspend fun sync(gameId: String, step: SaveSyncStep): SaveSyncResult? =
        lock.withLock { if (isPlaying()) null else syncNow(gameId, step) }

    /** Leaving the screen doesn't stop it halfway. */
    private suspend fun syncNow(gameId: String, step: SaveSyncStep): SaveSyncResult? = withContext(NonCancellable) {
        val setup = store.setups.value[gameId]?.takeIf(::syncs) ?: return@withContext null
        val game = describe(gameId, setup) ?: return@withContext null
        _syncing.value = gameId
        val report = try {
            repository.sync(game, step)
        } finally {
            _syncing.value = null
        }
        store.update(gameId) {
            val syncedAt = if (report.result == SaveSyncResult.InSync) now() else it?.saves?.syncedAt
            it?.copy(saves = SaveState(report.result, syncedAt, report.phoneChangedAt, report.serverChangedAt))
        }
        report.result
    }

    private companion object {
        const val PLAYING_CHECK_MS = 2_000L
    }
}

/** GameNative may be running the game without Hydra knowing, and an installer has no saves. */
private fun syncs(setup: PlaySetup) = setup.player == GamePlayer.Hydra && setup.prefix != null && !isInstaller(File(setup.exe))
