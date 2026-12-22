package gg.hydralauncher.mobile.feature.downloads

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import gg.hydralauncher.mobile.core.data.repository.CloudRepository
import gg.hydralauncher.mobile.core.data.repository.DebridRepository
import gg.hydralauncher.mobile.core.data.repository.DownloadSourcesRepository
import gg.hydralauncher.mobile.core.data.repository.DownloadsRepository
import gg.hydralauncher.mobile.core.data.repository.SessionRepository
import gg.hydralauncher.mobile.core.model.AddSourceResult
import gg.hydralauncher.mobile.core.model.DebridAccount
import gg.hydralauncher.mobile.core.model.DebridService
import gg.hydralauncher.mobile.core.model.DownloadOption
import gg.hydralauncher.mobile.core.model.DownloadSource
import gg.hydralauncher.mobile.core.model.DownloadWay
import gg.hydralauncher.mobile.core.model.OfferedWay
import gg.hydralauncher.mobile.core.model.SetTokenResult
import gg.hydralauncher.mobile.core.model.StartDownloadResult
import gg.hydralauncher.mobile.core.model.offeredWays
import gg.hydralauncher.mobile.feature.downloads.navigation.DownloadOptionsRoute
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class DownloadsViewModel @Inject constructor(private val repository: DownloadsRepository) : ViewModel() {

    val downloads = repository.downloads
    val mobileDataAllowed = repository.mobileDataAllowed
    val supported = repository.supported

    fun setMobileDataAllowed(allowed: Boolean) {
        viewModelScope.launch { repository.setMobileDataAllowed(allowed) }
    }

    fun pause(id: String) {
        viewModelScope.launch { repository.pause(id) }
    }

    fun resume(id: String) {
        viewModelScope.launch { repository.resume(id) }
    }

    fun delete(id: String) {
        viewModelScope.launch { repository.delete(id) }
    }
}

@HiltViewModel
class DownloadSourcesViewModel @Inject constructor(private val repository: DownloadSourcesRepository) : ViewModel() {

    val sources: StateFlow<List<DownloadSource>> = repository.sources

    private val refreshingState = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = refreshingState.asStateFlow()

    private val addingState = MutableStateFlow(false)
    val adding: StateFlow<Boolean> = addingState.asStateFlow()

    private val addedChannel = Channel<AddSourceResult>(Channel.BUFFERED)
    val added: Flow<AddSourceResult> = addedChannel.receiveAsFlow()

    private val failureChannel = Channel<Failure>(Channel.BUFFERED)
    val failures: Flow<Failure> = failureChannel.receiveAsFlow()

    enum class Failure { Refresh, Remove }

    init {
        refresh()
    }

    /** Hydra takes a while to match a new source's downloads to games. For as long as the screen shows. */
    fun followMatching(): Job = viewModelScope.launch {
        sources.map { list -> list.any { it.status == DownloadSource.Status.Matching } }.distinctUntilChanged().collectLatest { matching ->
            while (matching) {
                delay(MATCHING_POLL)
                repository.refresh()
            }
        }
    }

    fun refresh() {
        if (refreshingState.value) return
        refreshingState.value = true
        viewModelScope.launch {
            try {
                if (!repository.refresh()) failureChannel.send(Failure.Refresh)
            } finally {
                refreshingState.value = false
            }
        }
    }

    fun add(url: String) {
        if (addingState.value) return
        addingState.value = true
        viewModelScope.launch {
            try {
                addedChannel.send(repository.add(url))
            } finally {
                addingState.value = false
            }
        }
    }

    fun remove(source: DownloadSource) {
        viewModelScope.launch { if (!repository.remove(source)) failureChannel.send(Failure.Remove) }
    }

    private companion object {
        val MATCHING_POLL = 5.seconds
    }
}

sealed interface DownloadOptionsUiState {
    data object Loading : DownloadOptionsUiState
    data object Failed : DownloadOptionsUiState
    data object NoSources : DownloadOptionsUiState
    data class Ready(val options: List<DownloadOption>) : DownloadOptionsUiState
}

@HiltViewModel
class DownloadOptionsViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val sources: DownloadSourcesRepository,
    private val downloads: DownloadsRepository,
    debrid: DebridRepository,
    session: SessionRepository,
    cloud: CloudRepository,
) : ViewModel() {

    private val route = savedStateHandle.toRoute<DownloadOptionsRoute>()
    val title: String = route.title
    val supported: Boolean = downloads.supported

    private val state = MutableStateFlow<DownloadOptionsUiState>(DownloadOptionsUiState.Loading)
    val uiState: StateFlow<DownloadOptionsUiState> = state.asStateFlow()

    /** What the user has to download with. */
    data class Access(val debrid: List<DebridAccount>, val signedIn: Boolean, val hydraCloud: Boolean) {
        fun waysOf(option: DownloadOption): List<OfferedWay> = offeredWays(option.ways, debrid, signedIn, hydraCloud)
    }

    val access: StateFlow<Access> = combine(debrid.accounts, session.signedIn, cloud.cloudActive, ::Access)
        .stateIn(viewModelScope, SharingStarted.Eagerly, Access(debrid.accounts.value, session.signedIn.value, cloud.cloudActive.value))

    private val startedChannel = Channel<StartDownloadResult>(Channel.BUFFERED)
    val started: Flow<StartDownloadResult> = startedChannel.receiveAsFlow()

    /** How many refreshes have ended, failed ones too. */
    private val refreshes = MutableStateFlow(0)

    init {
        refresh()
        viewModelScope.launch {
            // what's known already comes first: with the server down, a refresh takes a while
            combine(sources.sources.map { list -> list.map { it.url } }, refreshes, ::Pair).distinctUntilChanged()
                .collectLatest { (urls, refreshes) -> if (urls.isNotEmpty() || refreshes > 0) load() }
        }
    }

    fun retry() {
        viewModelScope.launch { load() }
        refresh()
    }

    /** A source added or removed on another device counts here too. */
    private fun refresh() {
        viewModelScope.launch {
            sources.refresh()
            refreshes.value++
        }
    }

    private suspend fun load() {
        if (state.value !is DownloadOptionsUiState.Ready) state.value = DownloadOptionsUiState.Loading
        state.value = if (sources.sources.value.isEmpty()) {
            DownloadOptionsUiState.NoSources
        } else {
            try {
                DownloadOptionsUiState.Ready(sources.options(route.gameId))
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                when {
                    state.value is DownloadOptionsUiState.Ready -> state.value
                    // the refresh still going may put it right
                    refreshes.value == 0 -> DownloadOptionsUiState.Loading
                    else -> DownloadOptionsUiState.Failed
                }
            }
        }
    }

    fun start(option: DownloadOption, way: DownloadWay) {
        viewModelScope.launch {
            startedChannel.send(downloads.start(route.gameId, route.title, route.coverUrl, option.title, option.sizeBytes, way))
        }
    }
}

@HiltViewModel
class DebridViewModel @Inject constructor(private val repository: DebridRepository) : ViewModel() {

    val accounts: StateFlow<List<DebridAccount>> = repository.accounts

    private val checkingState = MutableStateFlow(true)
    val checking: StateFlow<Boolean> = checkingState.asStateFlow()

    private val savingState = MutableStateFlow(false)
    val saving: StateFlow<Boolean> = savingState.asStateFlow()

    private val savedChannel = Channel<SetTokenResult>(Channel.BUFFERED)
    val saved: Flow<SetTokenResult> = savedChannel.receiveAsFlow()

    init {
        viewModelScope.launch {
            try {
                repository.refresh()
            } finally {
                checkingState.value = false
            }
        }
    }

    fun save(service: DebridService, token: String) {
        if (savingState.value) return
        savingState.value = true
        viewModelScope.launch {
            try {
                savedChannel.send(repository.setToken(service, token))
            } finally {
                savingState.value = false
            }
        }
    }

    fun remove(service: DebridService) {
        viewModelScope.launch { repository.removeToken(service) }
    }
}
