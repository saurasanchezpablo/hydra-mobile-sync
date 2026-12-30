package gg.hydralauncher.mobile.feature.play

import gg.hydralauncher.mobile.core.data.repository.DownloadsRepository
import gg.hydralauncher.mobile.core.model.GameDownload.Status
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Makes downloads wait while a game runs in the built-in player. It asks again and again instead of
 * being told, so it also works when Android closed the app during the game.
 */
@Singleton
class DownloadPauser internal constructor(
    private val store: PlaySetupStore,
    private val downloads: DownloadsRepository,
    private val isPlaying: suspend () -> Boolean,
) {
    @Inject
    internal constructor(store: PlaySetupStore, downloads: DownloadsRepository, player: HydraPlayer) : this(store, downloads, player::isBusy)

    fun start(scope: CoroutineScope) {
        scope.launch {
            downloads.downloads.map { all -> all.any { it.status !in Idle } }.distinctUntilChanged().collectLatest { pending ->
                while (pending) {
                    // The player stays unloaded for people who never play here.
                    downloads.setGameRunning(store.setups.value.values.any { it.engineGameId != null } && isPlaying())
                    delay(CHECK_MS)
                }
            }
        }
    }

    private companion object {
        val Idle = setOf(Status.Paused, Status.Completed, Status.Failed)
        const val CHECK_MS = 3_000L
    }
}
