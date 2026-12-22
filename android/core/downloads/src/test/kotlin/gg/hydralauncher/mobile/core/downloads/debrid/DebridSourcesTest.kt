package gg.hydralauncher.mobile.core.downloads.debrid

import gg.hydralauncher.mobile.core.downloads.DownloadProblem
import gg.hydralauncher.mobile.core.downloads.LinkSource
import gg.hydralauncher.mobile.core.downloads.NotReady
import gg.hydralauncher.mobile.core.downloads.RemoteFile
import gg.hydralauncher.mobile.core.model.DownloadFailure
import gg.hydralauncher.mobile.core.network.debrid.DebridException
import gg.hydralauncher.mobile.core.network.debrid.createDebridApis
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration
import kotlinx.coroutines.Dispatchers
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
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** With answers in the form the services document. */
class DebridSourcesTest {

    private val server = MockWebServer()

    /** By "METHOD /path". */
    private val answers = ConcurrentHashMap<String, Pair<Int, String>>()
    private val calls: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val bodies: MutableList<String> = Collections.synchronizedList(mutableListOf())

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val call = "${request.method} ${request.url.encodedPath}"
                calls += call
                bodies += request.body?.utf8().orEmpty()
                val (code, body) = answers[call] ?: (500 to "")
                return MockResponse.Builder().code(code).body(body).build()
            }
        }
        server.start()
    }

    @After
    fun tearDown() = server.close()

    private fun apis() = server.url("/").toString().let { createDebridApis(OkHttpClient(), it, it, it, it) }

    private fun <T> test(block: suspend () -> T): T = runBlocking(Dispatchers.IO) { withTimeout(10_000) { block() } }

    private fun LinkSource.found(link: String = MAGNET): List<RemoteFile> = test { files(link) }

    private fun LinkSource.progress(): Float? = assertThrows(NotReady::class.java) { found() }.progress

    private fun LinkSource.failure(): DownloadFailure = assertThrows(DownloadProblem::class.java) { found() }.failure

    private fun List<RemoteFile>.described() = map { it.path to it.size }

    private fun RemoteFile.url() = test { address() }.url.toString()

    private fun realDebridTorrent(status: String, links: String, id: String = "T1", selected: Int = 1) =
        """{"id":"$id","filename":"Game","hash":"$HASH","bytes":30,"progress":42.5,"status":"$status",
            "files":[{"id":1,"path":"/Game/a.rar","bytes":10,"selected":$selected},{"id":2,"path":"/Game/b.rar","bytes":20,"selected":1}],"links":$links}"""

    @Test
    fun realDebridGetsATorrentFirst() {
        val source = RealDebrid(apis().realDebrid) { "token" }
        answers["GET /torrents"] = 204 to ""
        answers["POST /torrents/addMagnet"] = 201 to """{"id":"T1","uri":"https://api.real-debrid.com/rest/1.0/torrents/info/T1"}"""
        answers["GET /torrents/info/T1"] = 200 to realDebridTorrent("waiting_files_selection", "[]", selected = 0)
        answers["POST /torrents/selectFiles/T1"] = 204 to ""
        assertNull(source.progress())
        assertEquals("files=all", bodies.last())
        answers["GET /torrents/info/T1"] = 200 to realDebridTorrent("downloading", "[]")
        assertEquals(0.425f, source.progress())
        answers["GET /torrents/info/T1"] = 200 to realDebridTorrent("downloaded", """["https://real-debrid.com/d/1","https://real-debrid.com/d/2"]""")
        val files = source.found()
        assertEquals(listOf("Game/a.rar" to 10L, "Game/b.rar" to 20L), files.described())
        answers["POST /unrestrict/link"] = 200 to """{"id":"X","filename":"b.rar","filesize":20,"chunks":16,"download":"https://1.download.real-debrid.com/d/X/b.rar"}"""
        assertEquals("https://1.download.real-debrid.com/d/X/b.rar", files[1].url())
        assertEquals("link=https%3A%2F%2Freal-debrid.com%2Fd%2F2", bodies.last())
        val counts = listOf("POST /torrents/addMagnet", "GET /torrents").map { call -> calls.count { it == call } }
        assertEquals("added once, and looked up once", listOf(1, 1), counts)
    }

    @Test
    fun realDebridUsesTheUsersTorrentIfItHasEverything() {
        val links = """["https://real-debrid.com/d/1","https://real-debrid.com/d/2"]"""
        answers["GET /torrents"] = 200 to """[{"id":"PART","hash":"$HASH","status":"downloaded"},{"id":"OTHER","hash":"00","status":"downloaded"},{"id":"DEAD","hash":"$HASH","status":"dead"},{"id":"ALL","hash":"${HASH.uppercase()}","status":"downloaded"}]"""
        answers["GET /torrents/info/PART"] = 200 to realDebridTorrent("downloaded", "[\"https://real-debrid.com/d/2\"]", "PART", selected = 0)
        answers["GET /torrents/info/ALL"] = 200 to realDebridTorrent("downloaded", links, "ALL")
        val source = RealDebrid(apis().realDebrid) { "token" }
        assertEquals(2, source.found().size)
        assertTrue(calls.none { it.startsWith("POST") || "DEAD" in it || "OTHER" in it })
        // deleted at Real-Debrid since
        answers["GET /torrents/info/ALL"] = 404 to """{"error":"unknown_ressource","error_code":7}"""
        answers["GET /torrents"] = 200 to "[]"
        answers["POST /torrents/addMagnet"] = 201 to """{"id":"T1"}"""
        answers["GET /torrents/info/T1"] = 200 to realDebridTorrent("magnet_error", "[]")
        assertEquals(DownloadFailure.LinkDead, source.failure())
    }

    @Test
    fun realDebridPacksManyFilesIntoOneLink() {
        answers["GET /torrents"] = 200 to """[{"id":"T1","hash":"$HASH","status":"downloaded"}]"""
        answers["GET /torrents/info/T1"] = 200 to realDebridTorrent("downloaded", """["https://real-debrid.com/d/1"]""")
        val source = RealDebrid(apis().realDebrid) { "token" }
        assertEquals(listOf(null to null), source.found().described())
        // and hosters' links go straight through
        assertEquals(1, source.found("https://1fichier.com/?aaaa").size)
        answers["POST /unrestrict/link"] = 503 to """{"error":"unavailable_file","error_code":24}"""
        val gone = assertThrows(DebridException::class.java) { source.found("https://1fichier.com/?aaaa").single().url() }
        assertEquals(DebridException.Reason.Gone, gone.reason)
    }

    @Test
    fun allDebrid() {
        val source = AllDebrid(apis().allDebrid) { "token" }
        fun added(ready: Boolean) = 200 to """{"status":"success","data":{"magnets":[{"magnet":"$MAGNET","hash":"$HASH","name":"Game","id":7,"ready":$ready}]}}"""
        fun status(code: Int) = 200 to """{"status":"success","data":{"magnets":{"id":7,"filename":"Game","size":200,"status":"","statusCode":$code,"downloaded":50}}}"""
        answers["POST /v4/magnet/upload"] = added(false)
        answers["POST /v4.1/magnet/status"] = status(1)
        assertEquals(0.25f, source.progress())
        answers["POST /v4.1/magnet/status"] = status(7)
        assertEquals(DownloadFailure.LinkDead, source.failure())
        answers["POST /v4/magnet/upload"] = added(true)
        answers["POST /v4/magnet/files"] = 200 to """{"status":"success","data":{"magnets":[{"id":"7","files":[
            {"n":"Game","e":[{"n":"a.rar","s":10,"l":"https://alldebrid.com/f/1"},{"n":"sub","e":[{"n":"b.rar","s":20,"l":"https://alldebrid.com/f/2"}]}]}]}]}}"""
        val files = source.found()
        assertEquals(listOf("Game/a.rar" to 10L, "Game/sub/b.rar" to 20L), files.described())
        answers["POST /v4/link/unlock"] = 200 to """{"status":"success","data":{"link":"https://x.debrid.it/dl/b.rar","filename":"b.rar","filesize":20}}"""
        assertEquals("https://x.debrid.it/dl/b.rar", files[1].url())
        // a link it takes a moment to make
        answers["POST /v4/link/unlock"] = 200 to """{"status":"success","data":{"filename":"b.rar","filesize":20,"delayed":99}}"""
        answers["POST /v4/link/delayed"] = 200 to """{"status":"success","data":{"status":1,"time_left":30}}"""
        assertThrows(NotReady::class.java) { files[1].url() }
        answers["POST /v4/link/delayed"] = 200 to """{"status":"success","data":{"status":2,"time_left":0,"link":"https://x.debrid.it/dl/late.rar"}}"""
        assertEquals("https://x.debrid.it/dl/late.rar", files[1].url())
        answers["POST /v4/magnet/upload"] = 200 to """{"status":"success","data":{"magnets":[{"magnet":"$MAGNET","error":{"code":"MAGNET_MUST_BE_PREMIUM","message":"x"}}]}}"""
        assertEquals(DebridException.Reason.Premium, assertThrows(DebridException::class.java) { source.found() }.reason)
    }

    @Test
    fun premiumize() {
        val source = Premiumize(apis().premiumize) { "token" }
        answers["POST /transfer/directdl"] = 200 to """{"status":"error","message":"content not in cache"}"""
        answers["GET /transfer/list"] = 200 to """{"status":"success","transfers":[{"id":"x","name":"other","status":"running","progress":0.9,"src":"magnet:?xt=urn:btih:00"}]}"""
        answers["POST /transfer/create"] = 200 to """{"status":"success","id":"y","name":"Game","type":"torrent"}"""
        assertNull(source.progress())
        fun transfer(status: String) = 200 to """{"status":"success","transfers":[{"id":"y","name":"Game","status":"$status","progress":0.5,"src":"${MAGNET.uppercase()}"}]}"""
        answers["GET /transfer/list"] = transfer("running")
        assertEquals(0.5f, source.progress())
        assertEquals("added once", 1, calls.count { it == "POST /transfer/create" })
        answers["GET /transfer/list"] = transfer("error")
        assertEquals(DownloadFailure.LinkDead, source.failure())
        // trying again gives it another go, once
        answers["POST /transfer/create"] = 200 to """{"status":"success","id":"y","name":"Game","type":"torrent"}"""
        assertNull(source.progress())
        assertEquals(2, calls.count { it == "POST /transfer/create" })
        assertEquals(DownloadFailure.LinkDead, source.failure())
        assertEquals(2, calls.count { it == "POST /transfer/create" })

        fun content(server: Int) = 200 to """{"status":"success","content":[{"path":"Game/a.rar","size":10,"link":"https://$server.example/a"},{"path":"Game/b.rar","size":20,"link":"https://$server.example/b"}]}"""
        answers["POST /transfer/directdl"] = content(1)
        val files = source.found()
        assertEquals(listOf("Game/a.rar" to 10L, "Game/b.rar" to 20L), files.described())
        answers["POST /transfer/directdl"] = content(2)
        assertEquals("https://1.example/b", files[1].url())
        assertEquals("the first one ran out", "https://2.example/b", files[1].url())
    }

    @Test
    fun torBox() {
        val source = TorBox(apis().torBox, { "token" })
        fun list(torrent: String) = 200 to """{"success":true,"error":null,"detail":"Found.","data":[{"id":1,"hash":"00","name":"other"}$torrent]}"""
        fun torrent(state: String, ready: Boolean) =
            """,{"id":2,"hash":"$HASH","name":"Game","download_state":"$state","download_finished":$ready,"download_present":$ready,"progress":0.75,
                "files":[{"id":0,"name":"Game/a.rar","short_name":"a.rar","size":10},{"id":1,"name":"Game/sub/b.rar","short_name":"b.rar","size":20}]}"""
        answers["GET /torrents/mylist"] = list("")
        answers["POST /torrents/createtorrent"] = 200 to """{"success":true,"data":{"torrent_id":2,"hash":"$HASH"}}"""
        assertNull(source.progress())
        assertTrue(bodies.last(), "name=\"magnet\"" in bodies.last() && MAGNET in bodies.last())
        assertNull(source.progress())
        assertEquals("added once", 1, calls.count { it.startsWith("POST") })
        answers["GET /torrents/mylist"] = list(torrent("downloading", false))
        assertEquals(0.75f, source.progress())
        answers["GET /torrents/mylist"] = list(torrent("failed (processing)", false))
        assertEquals(DownloadFailure.LinkDead, source.failure())
        answers["GET /torrents/mylist"] = list(torrent("cached", true))
        val files = source.found()
        assertEquals(listOf("Game/a.rar" to 10L, "Game/sub/b.rar" to 20L), files.described())
        answers["GET /torrents/requestdl"] = 200 to """{"success":true,"data":"https://store-1.example/b"}"""
        assertEquals("https://store-1.example/b", files[1].url())
    }

    @Test
    fun torBoxGetsATorrentAgainWhenItHasToBe() {
        var token = "mine"
        val source = TorBox(apis().torBox, { token })
        fun added() = calls.count { it == "POST /torrents/createtorrent" }
        val none = 200 to """{"success":true,"data":[]}"""
        answers["GET /torrents/mylist"] = none
        answers["POST /torrents/createtorrent"] = 200 to """{"success":true,"data":{"torrent_id":2,"hash":"$HASH"}}"""
        assertNull(source.progress())
        // it failed there, and the user deleted it
        answers["GET /torrents/mylist"] = 200 to """{"success":true,"data":[{"id":2,"hash":"$HASH","download_state":"failed"}]}"""
        assertEquals(DownloadFailure.LinkDead, source.failure())
        answers["GET /torrents/mylist"] = none
        assertNull(source.progress())
        assertEquals(2, added())
        // another account doesn't have it
        token = "another"
        assertNull(source.progress())
        assertEquals(3, added())
        assertNull(source.progress())
        assertEquals(3, added())
        // it was never listed, and that's too long ago
        val impatient = TorBox(apis().torBox, { token }, forgetAfter = Duration.ZERO)
        repeat(2) { assertNull(impatient.progress()) }
        assertEquals(5, added())
    }

    @Test
    fun aTokenTheyDontTakeIsTheUsersToFix() {
        val apis = apis()
        val sources = listOf(
            RealDebrid(apis.realDebrid) { "x" },
            AllDebrid(apis.allDebrid) { "x" },
            Premiumize(apis.premiumize) { "x" },
            TorBox(apis.torBox, { "x" }),
        )
        answers["GET /torrents"] = 401 to """{"error":"bad_token","error_code":8}"""
        answers["POST /v4/magnet/upload"] = 200 to """{"status":"error","error":{"code":"AUTH_BAD_APIKEY","message":"The auth apikey is invalid"}}"""
        answers["POST /transfer/directdl"] = 200 to """{"status":"error","message":"Not logged in.","code":"authentication_failed"}"""
        answers["GET /torrents/mylist"] = 401 to """{"success":false,"error":"BAD_TOKEN","detail":"The provided token is invalid.","data":null}"""
        for (source in sources) assertEquals(DebridException.Reason.Token, assertThrows(DebridException::class.java) { source.found() }.reason)
    }

    @Test
    fun readsHashes() {
        assertEquals(HASH, infoHash(MAGNET))
        assertEquals(HASH, infoHash("magnet:?dn=x&xt=urn:btih:${HASH.uppercase()}"))
        assertEquals("0000000000000000000000000000000000000001", infoHash("magnet:?xt=urn:btih:${"A".repeat(31)}B"))
        assertNull(infoHash("magnet:?xt=urn:btih:abc"))
        assertNull(infoHash("magnet:?dn=x"))
    }

    private companion object {
        const val HASH = "0123456789abcdef0123456789abcdef01234567"
        const val MAGNET = "magnet:?xt=urn:btih:$HASH&dn=Game"
    }
}
