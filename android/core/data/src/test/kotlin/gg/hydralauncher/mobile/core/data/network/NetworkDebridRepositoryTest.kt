package gg.hydralauncher.mobile.core.data.network

import gg.hydralauncher.mobile.core.data.auth.DebridTokenStore
import gg.hydralauncher.mobile.core.model.DebridAccount
import gg.hydralauncher.mobile.core.model.DebridAccount.State
import gg.hydralauncher.mobile.core.model.DebridService
import gg.hydralauncher.mobile.core.model.SetTokenResult
import gg.hydralauncher.mobile.core.network.debrid.createDebridApis
import java.io.IOException
import java.security.ProviderException
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class NetworkDebridRepositoryTest {

    private class Tokens : DebridTokenStore {
        val saved = ConcurrentHashMap<DebridService, String>()
        var broken = false
        override fun read(service: DebridService) = if (broken) throw IOException("busy") else saved[service]
        override fun write(service: DebridService, token: String) {
            if (broken) throw ProviderException("The Keystore is busy")
            saved[service] = token
        }

        override fun clear(service: DebridService) {
            saved -= service
        }
    }

    private val server = MockWebServer()
    private val tokens = Tokens()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Path to status and body. */
    private val answers = ConcurrentHashMap<String, Pair<Int, String>>()

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val token = request.headers["Authorization"]?.removePrefix("Bearer ") ?: request.url.queryParameter("apikey")
                val (code, body) = if (token == GOOD) answers[request.url.encodedPath] ?: (500 to "") else REFUSALS.getValue(request.url.encodedPath)
                return MockResponse.Builder().code(code).body(body).build()
            }
        }
        server.start()
    }

    @After
    fun tearDown() {
        scope.cancel()
        server.close()
    }

    /** Stands in for the app's, one of which logs whole addresses in a debug build. */
    private val intercepted: MutableList<String> = Collections.synchronizedList(mutableListOf())

    private fun repository(): NetworkDebridRepository {
        val url = server.url("/")
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            intercepted += chain.request().url.toString()
            chain.proceed(chain.request())
        }.build()
        return NetworkDebridRepository(createDebridApis(client, "${url}rd/", "${url}ad/", "${url}pm/", "${url}tb/"), tokens, scope)
    }

    private fun NetworkDebridRepository.account(service: DebridService) = accounts.value.first { it.service == service }

    private fun test(block: suspend () -> Unit) = runBlocking { withTimeout(10_000) { block() } }

    @Test
    fun keepsATokenOnceTheServiceTakesIt() = test {
        answers["/rd/user"] = 200 to """{"type":"premium","premium":100,"expiration":"2099-01-01T00:00:00.000Z"}"""
        answers["/pm/account/info"] = 200 to """{"status":"success","premium_until":4070908800,"limit_used":0.1}"""
        answers["/ad/v4/user"] = 200 to """{"status":"success","data":{"user":{"isPremium":true,"isTrial":false,"premiumUntil":4070908800}}}"""
        answers["/tb/user/me"] = 200 to """{"success":true,"error":null,"data":{"plan":2,"premium_expires_at":"2099-01-01T00:00:00Z"}}"""
        val repository = repository()
        for (service in DebridService.entries) {
            assertEquals(SetTokenResult.Saved, repository.setToken(service, " $GOOD\n"))
            assertEquals(DebridAccount(service, State.Works, 4_070_908_800_000), repository.account(service))
            assertEquals(GOOD, repository.token(service))
        }
        assertEquals(emptyList<String>(), intercepted)
        repository.removeToken(DebridService.TorBox)
        assertNull(repository.token(DebridService.TorBox))
        assertEquals(State.NotSet, repository.account(DebridService.TorBox).state)
    }

    @Test
    fun aRefusedTokenIsntKept() = test {
        val repository = repository()
        for (service in DebridService.entries) {
            for (token in listOf("wrong", "", "two words", "ключ")) {
                assertEquals("$service $token", SetTokenResult.Rejected, repository.setToken(service, token))
            }
            assertEquals(State.NotSet, repository.account(service).state)
        }
        assertTrue(tokens.saved.isEmpty())
    }

    @Test
    fun aServiceThatIsDownSaysNothingAboutTheToken() = test {
        val repository = repository()
        assertEquals(SetTokenResult.Unreachable, repository.setToken(DebridService.RealDebrid, GOOD))
        assertTrue(tokens.saved.isEmpty())
        answers["/ad/v4/user"] = 200 to "<html>maintenance</html>"
        assertEquals(SetTokenResult.Unreachable, repository.setToken(DebridService.AllDebrid, GOOD))
    }

    @Test
    fun aTokenThePhoneCantStoreIsntSaved() = test {
        answers["/rd/user"] = 200 to """{"type":"premium","premium":100}"""
        val repository = repository()
        tokens.broken = true
        assertEquals(SetTokenResult.NotSaved, repository.setToken(DebridService.RealDebrid, GOOD))
        tokens.broken = false
        assertNull(repository.token(DebridService.RealDebrid))
    }

    @Test
    fun looksAtSavedTokensAgain() = test {
        tokens.saved[DebridService.RealDebrid] = GOOD
        tokens.saved[DebridService.AllDebrid] = GOOD
        tokens.saved[DebridService.Premiumize] = "wrong"
        tokens.saved[DebridService.TorBox] = GOOD
        answers["/rd/user"] = 200 to """{"type":"free","premium":0,"expiration":"2020-01-01T00:00:00.000Z"}"""
        answers["/ad/v4/user"] = 200 to """{"status":"success","data":{"user":{"isPremium":true,"premiumUntil":0}}}"""
        val repository = repository()
        repository.accounts.first { all -> all.all { it.state == State.Unknown } }
        repository.refresh()
        assertEquals(
            listOf(State.Free, State.Rejected, State.Works, State.Unknown),
            listOf(DebridService.RealDebrid, DebridService.Premiumize, DebridService.AllDebrid, DebridService.TorBox).map { repository.account(it).state },
        )
        // whatever the service says, only the user removes a token
        assertEquals(4, tokens.saved.size)
    }

    @Test
    fun aTokenThatCantBeReadRightNowIsntLost() = test {
        tokens.saved[DebridService.TorBox] = GOOD
        tokens.broken = true
        val repository = repository()
        repository.accounts.first { all -> all.all { it.state == State.Unknown } }
        repository.refresh()
        tokens.broken = false
        assertEquals(GOOD, repository.token(DebridService.TorBox))
    }

    private companion object {
        const val GOOD = "good-token"

        /** What each service really answered to a made-up token. */
        val REFUSALS = mapOf(
            "/rd/user" to (401 to """{"error":"bad_token","error_code":8}"""),
            "/pm/account/info" to (200 to """{"status":"error","message":"Not logged in.","code":"authentication_failed"}"""),
            "/ad/v4/user" to (200 to """{"status":"error","error":{"code":"AUTH_BAD_APIKEY","message":"The auth apikey is invalid"}}"""),
            "/tb/user/me" to (401 to """{"success":false,"error":"BAD_TOKEN","detail":"The provided token is invalid.","data":null}"""),
        )
    }
}
