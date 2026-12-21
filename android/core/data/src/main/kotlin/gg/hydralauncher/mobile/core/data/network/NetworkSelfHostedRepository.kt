package gg.hydralauncher.mobile.core.data.network

import gg.hydralauncher.mobile.core.data.di.ApplicationScope
import gg.hydralauncher.mobile.core.data.repository.SelfHostedRepository
import gg.hydralauncher.mobile.core.model.SelfHostedServerStatus
import gg.hydralauncher.mobile.core.network.selfhosted.SelfHostedServer
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext

@Singleton
internal class NetworkSelfHostedRepository @Inject constructor(
    private val server: SelfHostedServer,
    @ApplicationScope scope: CoroutineScope,
) : SelfHostedRepository {

    override val status: StateFlow<SelfHostedServerStatus> = server.states
        .map(::selfHostedStatus)
        .stateIn(scope, SharingStarted.Eagerly, selfHostedStatus(server.states.value))

    override suspend fun setUrl(url: String): Boolean = withContext(Dispatchers.IO) {
        server.setUrl(url).also { if (it) server.refresh() }
    }

    override suspend fun check() = withContext(Dispatchers.IO) { server.refresh() }
}

internal fun selfHostedStatus(state: SelfHostedServer.State): SelfHostedServerStatus {
    val url = state.url ?: return SelfHostedServerStatus()
    val probe = state.probe
    val status = when {
        probe == null -> SelfHostedServerStatus.State.Checking
        probe.error != null -> SelfHostedServerStatus.State.Unreachable
        state.supports(SelfHostedServer.CLOUD_SAVES) -> SelfHostedServerStatus.State.Online
        else -> SelfHostedServerStatus.State.Outdated
    }
    return SelfHostedServerStatus(url.toString().trimEnd('/'), status, probe?.version)
}
