package gg.hydralauncher.mobile.feature.play

import gg.hydralauncher.mobile.core.data.repository.LibraryRepository
import gg.hydralauncher.mobile.core.data.repository.NetworkMonitor
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Adds time played in the built-in player to the library. The player keeps each game's total on
 * disk, so what is sent is that total minus what the API already took: a session ended offline,
 * or while the app was closed, is sent later and only once.
 */
@Singleton
class PlaytimeReporter @Inject internal constructor(
    private val store: PlaySetupStore,
    private val player: HydraPlayer,
    private val library: LibraryRepository,
    private val network: NetworkMonitor,
) {
    fun start(scope: CoroutineScope) {
        scope.launch {
            // The player stays unloaded for people who never play here.
            store.setups.first { setups -> setups.values.any { it.engineGameId != null } }
            val played = player.sdk?.library?.games ?: return@launch
            // Only the ids: a refused report edits the library and takes it back, which must not send it again.
            val owned = library.games.map { games -> games.flatMap { it.memberIds }.toSet() }.distinctUntilChanged()
            combine(played.filterNotNull(), owned, network.isOnline, ::Triple).collect { (games, ownedIds, online) ->
                if (!online) return@collect
                unreportedPlay(store.setups.value, games).filter { it.gameId in ownedIds }.forEach { report(it) }
            }
        }
    }

    private suspend fun report(play: UnreportedPlay) {
        if (!library.trackPlaytime(play.gameId, play.seconds, play.playedAt)) return
        store.update(play.gameId) { setup ->
            if (setup?.engineGameId == play.engineGameId) setup.copy(reportedSeconds = play.totalSeconds) else setup
        }
    }
}
