package gg.hydralauncher.mobile.core.data.network

import gg.hydralauncher.mobile.core.data.local.JsonFile
import gg.hydralauncher.mobile.core.data.network.NetworkDownloadSourcesRepository.SavedSource
import gg.hydralauncher.mobile.core.model.AddSourceResult
import gg.hydralauncher.mobile.core.model.DownloadSource
import gg.hydralauncher.mobile.core.model.DownloadWay
import gg.hydralauncher.mobile.core.model.Downloader
import gg.hydralauncher.mobile.core.network.createHydraApi
import gg.hydralauncher.mobile.core.network.selfhosted.SelfHostedServer
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.Collections
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.builtins.ListSerializer
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class DownloadSourcesRepositoryTest {

    private val server = MockWebServer()
    private val requests = Collections.synchronizedList(mutableListOf<String>())

    /** The URLs the account's server lists. */
    private val listed = Collections.synchronizedList(mutableListOf<String>())
    private var listFails = false

    /** Hydra itself is down: the account's list, if a self-hosted server has it, isn't. */
    private var hydraFails: Int? = null
    private var deletedUrl: String? = null
    private var userId = "Me000001"
    private var subscribed = false
    private var options = "[]"

    private val file = File(Files.createTempDirectory("sources").toFile(), "sources.json")
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val session = TestSession(signedIn = true)
    private val api by lazy { createHydraApi(OkHttpClient(), server.url("/").toString()) }

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.url.encodedPath
                val body = request.body?.utf8().orEmpty()
                requests += "${request.method} $path"
                hydraFails?.let { code -> if ("/profile/" !in path) return error(code) }
                if (request.method == "DELETE") deletedUrl = request.url.queryParameter("url")
                return when ("${request.method} $path") {
                    "GET /profile/me" -> {
                        val plan = if (subscribed) ""","subscription":{"expiresAt":"2999-01-01T00:00:00.000Z","plan":{"type":"Cloud"}}""" else ""
                        json("""{"id":"$userId","displayName":"Night Owl"$plan}""")
                    }
                    "GET /profile/download-sources" -> if (listFails) error(503) else json(
                        listed.mapIndexed { i, url -> """{"id":"00000000-0000-4000-8000-00000000000$i","url":"$url","name":"Listed $i"}""" }.toString(),
                    )
                    "POST /profile/download-sources" -> if (listFails) error(503) else {
                        listed += Url.findAll(body).map { it.value }
                        json("[]")
                    }
                    "DELETE /profile/download-sources" ->
                        if (listFails) error(503) else if (listed.remove(request.url.queryParameter("url"))) error(204) else error(404)
                    "POST /download-sources" -> {
                        val url = Url.find(body)!!.value
                        if ("broken" in url) error(400) else json("""{"id":"${officialId(url)}","url":"$url","name":"Name of $url","status":${if (url == UNKNOWN) null else "\"PENDING_MATCHING\""}}""")
                    }
                    "POST /download-sources/sync" -> json(
                        OfficialId.findAll(body).filter { it.value != officialId(UNKNOWN) }.map { """{"id":"${it.value}","url":"x","name":"Synced","status":"MATCHED","downloadCount":7}""" }.toList().toString(),
                    )
                    "GET /games/steam/10/download-sources" -> json(options)
                    else -> error(404)
                }
            }
        }
        server.start()
    }

    @After
    fun tearDown() = server.close()

    private fun json(body: String) = MockResponse.Builder().code(200).body(body).build()
    private fun error(code: Int) = MockResponse.Builder().code(code).build()
    private fun officialId(url: String) = "of" + "%06d".format(url.hashCode().mod(1_000_000))

    private fun repository(selfHosted: String? = "https://saves.example.com") = NetworkDownloadSourcesRepository(
        api = api,
        account = AccountRepository(api, session, testOfflineStore(), TestNetwork(), scope),
        session = session,
        selfHosted = SelfHostedServer(selfHosted, {}, OkHttpClient()),
        file = JsonFile(file, ListSerializer(SavedSource.serializer())),
        scope = scope,
    )

    private fun test(block: suspend () -> Unit) = runBlocking { withTimeout(10_000) { block() } }

    private suspend fun NetworkDownloadSourcesRepository.awaitUrls(vararg urls: String) =
        sources.first { list -> list.map { it.url }.toSet() == urls.toSet() }

    @Test
    fun aSourceAddedHereShowsUpOnTheServer() = test {
        val repository = repository()
        assertEquals(AddSourceResult.Added, repository.add("  $A "))
        assertEquals(listOf(A), listed.toList())
        val source = repository.awaitUrls(A).single()
        assertEquals("Name of $A", source.name)
        assertEquals(DownloadSource.Status.Matching, source.status)
        assertEquals(AddSourceResult.AlreadyAdded, repository.add("$A/"))
    }

    @Test
    fun aSourceAddedOnTheServerShowsUpHere() = test {
        listed += A
        val repository = repository()
        assertTrue(repository.refresh())
        val source = repository.awaitUrls(A).single()
        assertEquals(DownloadSource.Status.Ready, source.status)
        assertEquals(7, source.downloadCount)
        // the server's id is its own: games are looked up by the one Hydra gives
        repository.options("steam:10")
        assertEquals("GET /games/steam/10/download-sources", requests.last())
        assertTrue("POST /download-sources" in requests)
    }

    @Test
    fun removalsGoBothWays() = test {
        val repository = repository()
        repository.add(A)
        repository.add(B)
        assertTrue(repository.remove(repository.sources.value.first { it.url == A }))
        assertEquals(A, deletedUrl)
        assertEquals(listOf(B), listed.toList())
        listed.clear()
        assertTrue(repository.refresh())
        repository.awaitUrls()
        assertTrue(listed.isEmpty())
    }

    @Test
    fun aRemovalTheServerRefusesKeepsTheSource() = test {
        val repository = repository()
        repository.add(A)
        listFails = true
        assertFalse(repository.remove(repository.awaitUrls(A).single()))
        repository.awaitUrls(A)
        listFails = false
        // already gone from the server is as good as removed
        listed.clear()
        assertTrue(repository.remove(repository.awaitUrls(A).single()))
        repository.awaitUrls()
    }

    @Test
    fun aSourceTheAccountNeverGotCanGoWithoutTheServer() = test {
        listFails = true
        val repository = repository()
        assertEquals(AddSourceResult.AddedOnDeviceOnly, repository.add(A))
        assertTrue(repository.remove(repository.awaitUrls(A).single()))
        repository.awaitUrls()
    }

    @Test
    fun aSourceHydraCantReadIsNotMatching() = test {
        // one it refuses, and one it takes but says nothing about
        listed += listOf(BROKEN, UNKNOWN)
        val repository = repository()
        assertTrue(repository.refresh())
        assertEquals(setOf(DownloadSource.Status.Failed), repository.awaitUrls(BROKEN, UNKNOWN).map { it.status }.toSet())
        // it's asked again, though: the address may work by then
        requests.clear()
        repository.refresh()
        assertTrue("POST /download-sources" in requests)
    }

    @Test
    fun anOutageDoesntMakeASourceUnreadable() = test {
        listed += A
        val repository = repository()
        for (code in listOf(503, 429, 401, 408)) {
            hydraFails = code
            assertFalse(repository.refresh())
            assertEquals(DownloadSource.Status.Matching, repository.awaitUrls(A).single().status)
        }
        // nobody knows yet whether there's anything for this game
        assertTrue(runCatching { repository.options("steam:10") }.exceptionOrNull() is IOException)
        hydraFails = null
        assertTrue(repository.refresh())
        assertEquals(DownloadSource.Status.Ready, repository.awaitUrls(A).single().status)
        hydraFails = 503
        assertFalse(repository.refresh())
        assertEquals(DownloadSource.Status.Ready, repository.awaitUrls(A).single().status)
    }

    @Test
    fun aSourceTheServerMissedIsSentAgain() = test {
        listFails = true
        val repository = repository()
        assertEquals(AddSourceResult.AddedOnDeviceOnly, repository.add(A))
        assertFalse(repository.refresh())
        repository.awaitUrls(A)
        listFails = false
        assertTrue(repository.refresh())
        assertEquals(listOf(A), listed.toList())
    }

    @Test
    fun withoutAServerOrHydraCloudSourcesStayOnTheDevice() = test {
        val repository = repository(selfHosted = null)
        assertEquals(AddSourceResult.Added, repository.add(A))
        assertTrue(repository.refresh())
        assertTrue(requests.none { "/profile/download-sources" in it })
        // and are still there after a restart
        repository(selfHosted = null).awaitUrls(A)
    }

    @Test
    fun hydraCloudKeepsThemForSubscribers() = test {
        subscribed = true
        val repository = repository(selfHosted = null)
        assertEquals(AddSourceResult.Added, repository.add(A))
        assertEquals(listOf(A), listed.toList())
        // it goes by the id; only a self-hosted server needs the address
        assertTrue(repository.remove(repository.awaitUrls(A).single()))
        assertNull(deletedUrl)
    }

    @Test
    fun aNewServerGetsTheSourcesOfTheOldOne() = test {
        repository().add(A)
        listed.clear()
        val moved = repository(selfHosted = "https://other.example.com")
        assertTrue(moved.refresh())
        moved.awaitUrls(A)
        assertEquals(listOf(A), listed.toList())
    }

    @Test
    fun signingOutTakesTheAccountsSourcesAway() = test {
        val repository = repository()
        repository.add(A)
        listFails = true
        repository.add(B)
        (session.signedIn as MutableStateFlow).value = false
        // B never reached the account, so it belongs to this device
        repository.awaitUrls(B)
        while (A in file.readText()) delay(10)
    }

    @Test
    fun anotherAccountNeverGetsTheFirstOnesSources() = test {
        repository().add(A)
        listed.clear()
        userId = "Me000002"
        val other = repository()
        assertTrue(other.refresh())
        other.awaitUrls()
        assertTrue(listed.isEmpty())
    }

    @Test
    fun refusesWhatIsNotASource() = test {
        val repository = repository()
        for (url in listOf("", "sources.example.com/a.json", "javascript:alert(1)", "https://nodots/a.json", "https://a b.com/x")) {
            assertEquals(url, AddSourceResult.InvalidUrl, repository.add(url))
        }
        assertEquals(AddSourceResult.Failed, repository.add(BROKEN))
        assertTrue(repository.sources.value.isEmpty())
    }

    @Test
    fun optionsAreNewestFirstWithUnknownLinksLast() = test {
        options = """[
            {"id":"1","title":"Unknown","uris":["https://hoster.example.com/f"],"uploadDate":"2026-09-01T00:00:00.000Z","fileSize":"1 GB"},
            {"id":"2","title":"Old","uris":["magnet:?xt=urn:btih:aa"],"uploadDate":"2025-01-01T00:00:00.000Z","fileSize":"6.98 GB","downloadSourceName":"S"},
            {"id":"3","title":"New","uris":["https://hoster.example.com/f","magnet:?xt=urn:btih:bb"],"uploadDate":"2026-01-01T00:00:00.000Z"},
            {"id":"5","title":"Parts","uris":[],"uriGroups":[["https://pixeldrain.com/u/1","https://pixeldrain.com/u/2"]],"uploadDate":"2025-06-01T00:00:00.000Z"},
            {"id":"4","title":"Nothing","uris":[]}]"""
        val repository = repository()
        assertTrue(repository.options("steam:10").isEmpty())
        assertTrue(requests.none { it.startsWith("GET /games") })
        repository.add(A)
        val found = repository.options("steam:10")
        assertEquals(listOf("New", "Parts", "Old", "Unknown"), found.map { it.title })
        assertEquals(DownloadWay(Downloader.Torrent, listOf("magnet:?xt=urn:btih:bb")), found[0].ways.first())
        assertEquals(DownloadWay(Downloader.PixelDrain, listOf("https://pixeldrain.com/u/1", "https://pixeldrain.com/u/2")), found[1].ways.single())
        assertTrue(found[3].ways.isEmpty())
        assertEquals("S", found[2].sourceName)
    }

    @Test
    fun readsSizes() {
        assertEquals(7_494_717_931L, parseSize("6.98 GB"))
        assertEquals(1_610_612_736L, parseSize("1,5 GB"))
        assertEquals(734_003_200L, parseSize("700MB"))
        assertEquals(512L, parseSize("512 B"))
        assertNull(parseSize("N/A"))
    }

    private companion object {
        const val A = "https://sources.example.com/a.json"
        const val B = "https://sources.example.com/b.json"
        const val BROKEN = "https://broken.example.com/a.json"
        const val UNKNOWN = "https://unknown.example.com/a.json"
        val Url = Regex("""https?://[^"\\]+""")
        val OfficialId = Regex("""of\d{6}""")
    }
}
