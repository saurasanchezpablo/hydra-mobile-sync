package gg.hydralauncher.mobile.core.data.network

import gg.hydralauncher.mobile.core.data.auth.DebridTokenStore
import gg.hydralauncher.mobile.core.data.di.ApplicationScope
import gg.hydralauncher.mobile.core.data.repository.DebridRepository
import gg.hydralauncher.mobile.core.model.DebridAccount
import gg.hydralauncher.mobile.core.model.DebridAccount.State
import gg.hydralauncher.mobile.core.model.DebridService
import gg.hydralauncher.mobile.core.model.SetTokenResult
import gg.hydralauncher.mobile.core.network.HydraJson
import gg.hydralauncher.mobile.core.network.debrid.DebridApis
import gg.hydralauncher.mobile.core.network.debrid.DebridException
import gg.hydralauncher.mobile.core.network.debrid.allDebrid
import gg.hydralauncher.mobile.core.network.debrid.premiumize
import gg.hydralauncher.mobile.core.network.debrid.realDebrid
import gg.hydralauncher.mobile.core.network.debrid.torBox
import gg.hydralauncher.mobile.core.network.model.AllDebridAccountDto
import gg.hydralauncher.mobile.core.network.model.TorBoxUserDto
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.decodeFromJsonElement

@Singleton
internal class NetworkDebridRepository @Inject constructor(
    private val apis: DebridApis,
    private val tokens: DebridTokenStore,
    @ApplicationScope scope: CoroutineScope,
) : DebridRepository {

    private val state = MutableStateFlow(DebridService.entries.map { DebridAccount(it) })
    override val accounts: StateFlow<List<DebridAccount>> = state.asStateFlow()

    init {
        // who has a token is all it needs to know until one is used
        scope.launch(Dispatchers.IO) {
            for (service in DebridService.entries) {
                // one that can't be read right now is still there
                val hasToken = attemptResult { tokens.read(service) != null }.getOrDefault(true)
                if (hasToken) show(DebridAccount(service, State.Unknown))
            }
        }
    }

    override suspend fun refresh() = coroutineScope {
        for (service in DebridService.entries) launch {
            val token = attempt { token(service) } ?: return@launch
            val account = ask(service, token) ?: DebridAccount(service, State.Unknown)
            // it may have been removed or replaced meanwhile
            if (attempt { token(service) } == token) show(account)
        }
    }

    override suspend fun setToken(service: DebridService, token: String): SetTokenResult {
        val clean = token.trim()
        // anything else can't go in a header
        if (clean.isEmpty() || clean.any { it !in '!'..'~' }) return SetTokenResult.Rejected
        val account = ask(service, clean) ?: return SetTokenResult.Unreachable
        if (account.state == State.Rejected) return SetTokenResult.Rejected
        // the Keystore can refuse, or the disk be full
        attemptResult { withContext(Dispatchers.IO) { tokens.write(service, clean) } }.onFailure { return SetTokenResult.NotSaved }
        show(account)
        return SetTokenResult.Saved
    }

    override suspend fun removeToken(service: DebridService) {
        withContext(Dispatchers.IO) { tokens.clear(service) }
        show(DebridAccount(service))
    }

    override suspend fun token(service: DebridService): String? = withContext(Dispatchers.IO) { tokens.read(service) }

    private fun show(account: DebridAccount) = state.update { all -> all.map { if (it.service == account.service) account else it } }

    /** What [service] says of [token]; null when it can't be reached. */
    private suspend fun ask(service: DebridService, token: String): DebridAccount? = try {
        when (service) {
            DebridService.RealDebrid -> {
                val user = realDebrid { apis.realDebrid.user("Bearer $token") }
                paid(service, user.type != "free", user.expiration?.let(::parseInstant))
            }
            DebridService.Premiumize -> {
                val until = ((premiumize { apis.premiumize.account(token) }.premiumUntil ?: 0.0) * 1000).toLong()
                paid(service, until > System.currentTimeMillis(), until)
            }
            DebridService.AllDebrid -> {
                val user = HydraJson.decodeFromJsonElement<AllDebridAccountDto>(allDebrid { apis.allDebrid.user("Bearer $token") }).user
                paid(service, user.isPremium || user.isTrial, user.premiumUntil * 1000)
            }
            DebridService.TorBox -> {
                val user = torBox { apis.torBox.user("Bearer $token") }?.let { HydraJson.decodeFromJsonElement<TorBoxUserDto>(it) }
                // its free plan downloads too, within limits
                paid(service, true, user?.premiumExpiresAt?.let(::parseInstant))
            }
        }
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (refusal: DebridException) {
        when (refusal.reason) {
            DebridException.Reason.Token -> DebridAccount(service, State.Rejected)
            DebridException.Reason.Premium -> DebridAccount(service, State.Free)
            else -> null
        }
    } catch (_: Exception) {
        null
    }

    private fun paid(service: DebridService, isPaid: Boolean, until: Long?) =
        if (isPaid) DebridAccount(service, State.Works, until?.takeIf { it > 0 }) else DebridAccount(service, State.Free)
}
