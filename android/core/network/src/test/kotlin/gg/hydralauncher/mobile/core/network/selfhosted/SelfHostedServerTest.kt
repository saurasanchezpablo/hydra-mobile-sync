package gg.hydralauncher.mobile.core.network.selfhosted

import gg.hydralauncher.mobile.core.network.auth.AuthTokenSource
import gg.hydralauncher.mobile.core.network.auth.HydraAuthInterceptor
import java.io.IOException
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SelfHostedServerTest {

    private val hydra = MockWebServer()
    private val selfHosted = MockWebServer()
    private var features = """["cloud-saves-v2","cloud-saves-legacy","emulation-saves","launcher-5"]"""
    private var health = """{"name":"hydra-server","status":"ok","version":"5.0.3"}"""
    private val saved = mutableListOf<String?>()
    private var refreshes = 0

    @Before
    fun setUp() {
        hydra.dispatcher = answer { MockResponse.Builder().code(200).body("[]").build() }
        selfHosted.dispatcher = answer { request ->
            when (request.url.encodedPath) {
                "/base/health" -> MockResponse.Builder().code(200).body(health).build()
                "/base/capabilities" -> MockResponse.Builder().code(200).body("""{"features":$features}""").build()
                else -> MockResponse.Builder().code(if (request.headers["Authorization"] == "Bearer a1") 200 else 401).body("[]").build()
            }
        }
        hydra.start()
        selfHosted.start()
    }

    @After
    fun tearDown() {
        hydra.close()
        selfHosted.close()
    }

    private fun answer(block: (RecordedRequest) -> MockResponse) = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest) = block(request)
    }

    // plain http here: the mock servers have no TLS, and https is enforced in setUrl, not on a stored URL.
    // Both mock servers listen on this machine: Hydra is reached as localhost, the server as 127.0.0.1
    private fun server(url: String? = selfHosted.url("/base/").newBuilder().host("127.0.0.1").build().toString()) =
        SelfHostedServer(url, { saved += it }, OkHttpClient())

    private fun client(server: SelfHostedServer): OkHttpClient {
        val tokens = object : AuthTokenSource {
            override fun accessToken() = "a1"
            override fun refreshAfterRejection(rejected: String): String? {
                refreshes++
                return null
            }
        }
        val auth = HydraAuthInterceptor(tokens, "localhost")
        return OkHttpClient.Builder()
            .addInterceptor(auth)
            .addInterceptor(SelfHostedInterceptor(server, "localhost"))
            .authenticator(auth)
            .build()
    }

    private fun OkHttpClient.get(path: String): Int {
        val url = hydra.url(path).newBuilder().host("localhost").build()
        return newCall(Request.Builder().url(url).build()).execute().use { it.code }
    }

    private fun MockWebServer.paths(): List<String> = buildList {
        while (requestCount > size) add(takeRequest().target)
    }

    @Test
    fun onlySavesAndDownloadSourcesMove() {
        fun features(path: String) = SelfHostedServer.featuresFor("https://api.example.com$path".toHttpUrl())
        assertEquals(listOf("cloud-saves-v2"), features("/profile/cloud-saves/snapshots?shop=steam&objectId=1"))
        assertEquals(listOf("cloud-saves-v2"), features("/profile/cloud-saves/all-snapshots"))
        assertEquals(listOf("cloud-saves-v2", "cloud-saves-v2-epic"), features("/profile/cloud-saves/snapshots?shop=epic&objectId=1"))
        assertEquals(
            listOf("cloud-saves-v2", "cloud-saves-v2-recompilation"),
            features("/profile/cloud-saves/snapshots?shop=launchbox&objectId=1&recompilationSlug=sm64"),
        )
        assertEquals(listOf("cloud-saves-legacy"), features("/profile/games/artifacts/abc/freeze"))
        assertEquals(listOf("emulation-saves"), features("/profile/emulation-saves/abc"))
        assertEquals(listOf("download-sources"), features("/profile/download-sources"))
        assertEquals(listOf("download-sources"), features("/profile/download-sources?all=false&url=https%3A%2F%2Fexample.com"))
        val publicSources = listOf("/download-sources", "/download-sources/sync", "/games/steam/1/download-sources?take=100")
        for (official in publicSources + listOf("/profile/usage/cloud-saves", "/profile/usage", "/profile/games", "/profile/me", "/cloud-gifts/1", "/profiles/cloud-saves")) {
            assertNull(official, features(official))
        }
    }

    @Test
    fun keepsTheServersOwnPath() {
        val moved = SelfHostedServer.onServer(
            "https://saves.example.com/hydra".toHttpUrl(),
            "https://api.example.com/profile/games/artifacts?shop=steam&objectId=1%202".toHttpUrl(),
        )
        assertEquals("https://saves.example.com/hydra/profile/games/artifacts?shop=steam&objectId=1%202", moved.toString())
        val bare = SelfHostedServer.onServer("https://192.168.1.2:8443".toHttpUrl(), "https://api.example.com/profile/emulation-saves/x".toHttpUrl())
        assertEquals("https://192.168.1.2:8443/profile/emulation-saves/x", bare.toString())
    }

    @Test
    fun acceptsOnlyHttpsAddresses() {
        assertEquals("https://saves.example.com/", SelfHostedServer.normalize("  https://saves.example.com//  ").toString())
        assertNull(SelfHostedServer.normalize("   "))
        assertNull(SelfHostedServer.normalize("saves.example.com"))
        assertNull(SelfHostedServer.normalize("ftp://saves.example.com"))
        assertNull(SelfHostedServer.normalize("javascript:alert(1)"))
        val server = server(null)
        assertFalse(server.setUrl("ftp://x"))
        assertFalse(server.setUrl("http://192.168.1.2:8080"))
        assertTrue(saved.isEmpty())
        assertTrue(server.setUrl("https://saves.example.com/"))
        assertTrue(server.setUrl(""))
        assertEquals(listOf("https://saves.example.com/", null), saved)
        assertNull(server.states.value.url)
    }

    @Test
    fun savesGoToTheServerWithTheOfficialToken() {
        val client = client(server())
        assertEquals(200, client.get("/profile/cloud-saves/snapshots?shop=steam&objectId=1"))
        assertEquals(200, client.get("/profile/usage/cloud-saves"))
        assertEquals(
            listOf("/base/health", "/base/capabilities", "/base/profile/cloud-saves/snapshots?shop=steam&objectId=1"),
            selfHosted.paths(),
        )
        assertEquals(listOf("/profile/usage/cloud-saves"), hydra.paths())
    }

    @Test
    fun withoutAServerEverythingStaysOnHydra() {
        val client = client(server(null))
        assertEquals(200, client.get("/profile/games/artifacts?shop=steam&objectId=1"))
        assertEquals(1, hydra.requestCount)
        assertEquals(0, selfHosted.requestCount)
    }

    @Test(expected = IOException::class)
    fun aFeatureTheServerLacksFailsInsteadOfReachingHydra() {
        features = """["cloud-saves-v2","launcher-5"]"""
        try {
            client(server()).get("/profile/games/artifacts?shop=steam&objectId=1")
        } finally {
            assertEquals(0, hydra.requestCount)
        }
    }

    @Test
    fun downloadSourcesGoToTheServer() {
        features = """["download-sources","launcher-5"]"""
        assertEquals(200, client(server()).get("/profile/download-sources"))
        assertEquals("/base/profile/download-sources", selfHosted.paths().last())
        assertEquals(0, hydra.requestCount)
    }

    @Test
    fun downloadSourcesNeverFallBackToHydra() {
        for (offered in listOf("""["cloud-saves-v2","launcher-5"]""", """["download-sources"]""")) {
            features = offered
            assertThrows(IOException::class.java) { client(server()).get("/profile/download-sources") }
        }
        val unreachable = server("http://127.0.0.1:1/")
        assertThrows(IOException::class.java) { client(unreachable).get("/profile/download-sources") }
        assertEquals(0, hydra.requestCount)
    }

    @Test
    fun aServerTooOldForLauncher5HoldsCloudSavesBack() {
        features = """["cloud-saves-v2","cloud-saves-legacy","emulation-saves"]"""
        val server = server()
        server.refresh()
        val state = server.states.value
        assertFalse(state.supports("cloud-saves-v2"))
        assertFalse(state.supports("emulation-saves"))
        assertTrue(state.supports("cloud-saves-legacy"))
    }

    @Test
    fun anUnhealthyServerOffersNothing() {
        health = """{"status":"Update Hydra"}"""
        val server = server()
        server.refresh()
        assertEquals("/health: Update Hydra", server.states.value.probe?.error)
        assertFalse(server.states.value.supports("cloud-saves-legacy"))
    }

    @Test
    fun theServers401NeverTouchesTheOfficialSession() {
        selfHosted.dispatcher = answer { request ->
            when (request.url.encodedPath) {
                "/base/health" -> MockResponse.Builder().code(200).body(health).build()
                "/base/capabilities" -> MockResponse.Builder().code(200).body("""{"features":$features}""").build()
                else -> MockResponse.Builder().code(401).body("{}").build()
            }
        }
        assertEquals(401, client(server()).get("/profile/emulation-saves?shop=launchbox&objectId=1"))
        assertEquals(0, refreshes)
    }
}
