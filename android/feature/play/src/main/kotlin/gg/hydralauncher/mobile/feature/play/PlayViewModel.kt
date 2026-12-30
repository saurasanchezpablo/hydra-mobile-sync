package gg.hydralauncher.mobile.feature.play

import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import gg.hydralauncher.mobile.core.data.repository.DownloadsRepository
import gg.hydralauncher.mobile.core.model.Game
import gg.hydralauncher.mobile.core.model.SaveSyncResult
import gg.hydralauncher.mobile.core.model.SaveSyncStep
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@HiltViewModel
internal class PlayViewModel @Inject constructor(
    private val store: PlaySetupStore,
    private val gameNative: GameNative,
    private val downloads: DownloadsRepository,
    val player: HydraPlayer,
    val saves: SaveSyncer,
) : ViewModel() {
    val setups: StateFlow<Map<String, PlaySetup>> = store.setups

    private val _support = MutableStateFlow<PlayerSupport?>(null)

    /** Whether the built-in player works here; null until [checkSupport] has answered. */
    val support: StateFlow<PlayerSupport?> = _support.asStateFlow()

    private val _programs = MutableStateFlow<List<File>?>(null)

    /** What can start the game in its folder; null until looked up. */
    val programs: StateFlow<List<File>?> = _programs.asStateFlow()

    private val _folderError = MutableStateFlow<Int?>(null)
    val folderError: StateFlow<Int?> = _folderError.asStateFlow()

    private val resultChannel = Channel<PlayResult>(Channel.BUFFERED)
    val results: Flow<PlayResult> = resultChannel.receiveAsFlow()

    val gameNativeInstalled: Boolean get() = gameNative.isInstalled

    private var playJob: Job? = null

    fun checkSupport() {
        viewModelScope.launch { _support.value = player.support() }
    }

    fun play(activity: ComponentActivity, game: Game) {
        if (playJob?.isActive == true) return
        playJob = viewModelScope.launch {
            val setup = store.setups.value[game.id]
            resultChannel.send(
                when (setup?.player) {
                    null -> PlayResult.NeedsSetup
                    GamePlayer.Hydra -> player.play(activity, game.id, game.title) { saves.beforeGame(game.id) }
                    GamePlayer.GameNative -> gameNative.play(activity, identify(game.id, setup))
                },
            )
        }
    }

    /** Tries again, or ends a conflict with the side chosen in [step]. With [thenPlay] the game starts if that worked. */
    fun syncSaves(activity: ComponentActivity, game: Game, step: SaveSyncStep, thenPlay: Boolean = false) {
        viewModelScope.launch {
            when (saves.sync(game.id, step)) {
                null -> resultChannel.send(PlayResult.Busy)
                SaveSyncResult.InSync, SaveSyncResult.Incomplete -> if (thenPlay) play(activity, game)
                else -> Unit
            }
        }
    }

    fun openGameNative(activity: ComponentActivity) {
        gameNative.open(activity)
    }

    fun loadPrograms(folder: String) {
        viewModelScope.launch {
            _programs.value = withContext(Dispatchers.IO) { findPrograms(File(folder)) }
        }
    }

    fun chooseFolder(gameId: String, tree: Uri) {
        viewModelScope.launch {
            val storage = Environment.getExternalStorageDirectory()
            val folder = pickedFolder(tree.authority, DocumentsContract.getTreeDocumentId(tree), storage)
                ?: return@launch refuseFolder(R.string.play_files_not_on_phone)
            val found = withContext(Dispatchers.IO) { findPrograms(folder) }
            val program = pickProgram(found, store.setups.value[gameId]?.exe) ?: return@launch refuseFolder(R.string.play_files_none)
            _folderError.value = null
            _programs.value = found
            val fallback = defaultPlayer()
            store.update(gameId) {
                if (it?.exe == program.path) {
                    it.copy(folder = folder.path, gameNativeId = null)
                } else {
                    setupWith(it, folder, program, fallback)
                }
            }
            val setup = store.setups.value.getValue(gameId)
            if (setup.player == GamePlayer.GameNative) identify(gameId, setup)
        }
    }

    /** Sets the game up with its finished download, now or as soon as there is one. */
    suspend fun setUpFromDownload(gameId: String) {
        downloads.downloads.map { finishedFolder(it, gameId) }.distinctUntilChanged().filterNotNull().collect { path ->
            val folder = File(Environment.getExternalStorageDirectory(), path)
            val before = store.setups.value[gameId]
            val found = withContext(Dispatchers.IO) { if (needsFiles(before, folder)) findPrograms(folder) else emptyList() }
            val program = found.firstOrNull() ?: return@collect
            val fallback = defaultPlayer()
            _programs.value = found
            // Not over a folder chosen in the meantime.
            store.update(gameId) { if (it == before) setupWith(it, folder, program, fallback) else it }
        }
    }

    private suspend fun defaultPlayer(): GamePlayer =
        if (player.support() == PlayerSupport.Unsupported) GamePlayer.GameNative else GamePlayer.Hydra

    private fun refuseFolder(@StringRes reason: Int) {
        _folderError.value = reason
    }

    /** Another program has its own play time in the built-in player, so it links anew. */
    fun chooseProgram(gameId: String, program: File) = store.update(gameId) {
        if (it?.exe == program.path) it else it?.copy(exe = program.path, engineGameId = null, reportedSeconds = 0, prefixId = it.prefix)
    }

    fun choosePlayer(gameId: String, player: GamePlayer) {
        store.update(gameId) { it?.copy(player = player) }
        val setup = store.setups.value[gameId]
        if (player == GamePlayer.GameNative && setup != null) viewModelScope.launch { identify(gameId, setup) }
    }

    fun setPerformance(gameId: String, performance: Performance) = store.update(gameId) { it?.copy(performance = performance) }

    private suspend fun identify(gameId: String, setup: PlaySetup): PlaySetup {
        val identified = withContext(Dispatchers.IO) { gameNative.identify(setup) }
        store.update(gameId) { it?.copy(gameNativeId = identified.gameNativeId) }
        return identified
    }
}
