package gg.hydralauncher.mobile.core.downloads.hosters

import gg.hydralauncher.mobile.core.downloads.DownloadProblem
import gg.hydralauncher.mobile.core.downloads.FileAddress
import gg.hydralauncher.mobile.core.downloads.LinkSource
import gg.hydralauncher.mobile.core.downloads.Web
import gg.hydralauncher.mobile.core.model.DownloadFailure
import gg.hydralauncher.mobile.core.network.createHydraApi
import java.io.IOException
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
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

/**
 * The Mediafire pages and the answers to links that don't exist are the sites' own, cut down and
 * without anyone's names. The others are written from what the desktop launcher reads in them.
 */
class HostersTest {

    private val server = MockWebServer()
    private val web = Web(OkHttpClient()) { "test browser" }

    /** By path, with the query if it has one. */
    private val answers = ConcurrentHashMap<String, MockResponse>()
    private val requests: MutableList<RecordedRequest> = Collections.synchronizedList(mutableListOf())

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                return answers[request.url.encodedPath + request.url.encodedQuery?.let { "?$it" }.orEmpty()] ?: answers[request.url.encodedPath]
                    ?: MockResponse.Builder().code(404).build()
            }
        }
        server.start()
    }

    @After
    fun tearDown() = server.close()

    private fun site() = server.url("/")

    private fun saved(name: String) = javaClass.getResource("/hosters/$name")!!.readText()

    private fun answer(path: String, body: String = "", code: Int = 200, vararg headers: Pair<String, String>) {
        answers[path] = MockResponse.Builder().code(code).body(body).apply { headers.forEach { (name, value) -> addHeader(name, value) } }.build()
    }

    private fun <T> test(block: suspend () -> T): T = runBlocking(Dispatchers.IO) { withTimeout(10_000) { block() } }

    private fun LinkSource.address(link: String): FileAddress = test { files(link).single().address() }

    private fun LinkSource.failure(link: String): DownloadFailure = assertThrows(DownloadProblem::class.java) { address(link) }.failure

    @Test
    fun pixelDrain() {
        val source = PixelDrain(web, site())
        answer("/api/file/aaaaaaaa/info", """{"success":true,"id":"aaaaaaaa","name":"game.rar","size":1234,"can_download":true,"availability":"","availability_message":""}""")
        val file = test { source.files("https://pixeldrain.com/u/aaaaaaaa") }.single()
        assertEquals("game.rar" to 1234L, file.path to file.size)
        assertEquals("/api/file/aaaaaaaa?download", test { file.address() }.url.toString().removePrefix(site().toString().dropLast(1)))
        answer("/api/file/bbbbbbbb/info", """{"success":true,"name":"game.rar","size":1234,"availability":"file_rate_limited_captcha_required"}""")
        assertEquals(DownloadFailure.LinkRefused, source.failure("https://pixeldrain.com/u/bbbbbbbb"))
        answer("/api/file/cccccccc/info", """{"success":false,"value":"not_found","message":"The entity you requested could not be found"}""", 404)
        assertEquals(DownloadFailure.LinkDead, source.failure("https://pixeldrain.com/u/cccccccc"))
        assertEquals(DownloadFailure.LinkDead, source.failure("https://pixeldrain.com/about"))
    }

    @Test
    fun mediafireGivesPhonesOnePageMore() {
        val source = mediafire(web, site())
        answer("/file/aaaaaaaaaaaaaaa/Example_Tool.zip/file", saved("mediafire-phone.html"))
        answer("/file/aaaaaaaaaaaaaaa/Example_Tool.zip/file?dkey=bbbbbbbbbbb&r=1713", saved("mediafire.html"))
        assertEquals(
            "https://download1348.mediafire.com/cccccccccccccccc-dddd_eeee/aaaaaaaaaaaaaaa/Example_Tool.zip",
            source.address("https://www.mediafire.com/file/aaaaaaaaaaaaaaa/Example_Tool.zip/file").url.toString(),
        )
        assertEquals("test browser", requests.first().headers["User-Agent"])
    }

    @Test
    fun mediafireWithoutAFile() {
        val source = mediafire(web, site())
        // what it does with a file that was removed
        answer("/file/gone/a.zip/file", code = 302, headers = arrayOf("Location" to "/error.php?errno=320&origin=download"))
        answer("/error.php?errno=320&origin=download", "<html>Invalid or Deleted File.</html>", 404)
        assertEquals(DownloadFailure.LinkDead, source.failure("https://www.mediafire.com/file/gone/a.zip/file"))
        answer("/file/locked/a.zip/file", "<html>Enter the password</html>")
        assertEquals(DownloadFailure.LinkRefused, source.failure("https://www.mediafire.com/file/locked/a.zip/file"))
        // a page that only ever leads to itself
        answer("/file/aaaaaaaaaaaaaaa/Example_Tool.zip/file", saved("mediafire-phone.html"))
        assertEquals(DownloadFailure.LinkRefused, source.failure("https://www.mediafire.com/file/aaaaaaaaaaaaaaa/Example_Tool.zip/file"))
    }

    @Test
    fun rootz() {
        val source = rootz(web, site())
        answer("/d/aaaaaa", saved("rootz.html"))
        val ask = "/api/files/download-by-short?shortId=aaaaaa"
        answer(ask, """{"success":true,"data":{"fileId":"ffff","fileName":"game.rar","status":"active","downloadAllowed":true,"passwordProtected":false}}""")
        assertEquals("${site()}api/files/proxy-download/ffff", source.address("https://www.rootz.so/d/aaaaaa").url.toString())
        assertEquals("tttt.uuuu-vvvv", requests.last().headers["X-Page-Token"])
        assertEquals("${site()}d/aaaaaa", requests.last().headers["Referer"])
        answer(ask, """{"success":true,"data":{"fileId":"ffff","status":"deleted"}}""")
        assertEquals(DownloadFailure.LinkDead, source.failure("https://www.rootz.so/d/aaaaaa"))
        answer(ask, """{"success":true,"data":{"fileId":"ffff","passwordProtected":true}}""")
        assertEquals(DownloadFailure.LinkRefused, source.failure("https://www.rootz.so/d/aaaaaa"))
        assertEquals(DownloadFailure.LinkDead, source.failure("https://www.rootz.so/d/bbbbbb"))
        assertEquals("plain", rootzToken("""{"pageToken": "plain"}"""))
        assertNull(rootzToken("""{"pageToken":null}"""))
    }

    @Test
    fun fileKeeper() {
        val source = fileKeeper(web, site())
        answer("/aaaaaaaaaaaa", code = 302, headers = arrayOf("Location" to "/download", "Set-Cookie" to "file_code=aaaaaaaaaaaa; path=/"))
        answer("/download", saved("filekeeper.html"))
        val page = requests
        assertEquals(DownloadFailure.LinkRefused, source.failure("${site()}aaaaaaaaaaaa"))
        val form = page.last { it.method == "POST" }
        assertEquals("op=download2&id=aaaaaaaaaaaa&rand=rrrr&referer=&method_free=Free+download&down_direct=1", form.body!!.utf8())
        assertEquals("file_code=aaaaaaaaaaaa", form.headers["Cookie"])
        assertEquals("${site()}download", form.headers["Referer"])
    }

    @Test
    fun fileKeeperLeadsAwayFromItsSite() {
        val source = fileKeeper(web, site())
        val elsewhere = "http://files.example:1/d/game.part1.rar"
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = when {
                request.method == "POST" -> MockResponse.Builder().code(302).addHeader("Location", elsewhere).build()
                else -> MockResponse.Builder().body(saved("filekeeper.html")).build()
            }
        }
        assertEquals(elsewhere, source.address("${site()}aaaaaaaaaaaa").url.toString())
    }

    @Test
    fun hydraUnlocksTwoOfThem() {
        val api = createHydraApi(OkHttpClient(), site().toString())
        answer("/hosters/datanodes/unlock", """{"link":"https://files.example/a.rar"}""")
        assertEquals("https://files.example/a.rar", datanodes(api).address("https://datanodes.to/aaaa").url.toString())
        assertEquals("""{"url":"https://datanodes.to/aaaa"}""", requests.last().body!!.utf8())
        for ((code, failures) in mapOf(
            401 to (DownloadFailure.NeedsSignIn to DownloadFailure.NeedsSignIn),
            403 to (DownloadFailure.LinkRefused to DownloadFailure.NeedsHydraCloud),
            404 to (DownloadFailure.LinkDead to DownloadFailure.LinkDead),
            429 to (DownloadFailure.LinkRefused to DownloadFailure.LinkRefused),
        )) {
            answer("/hosters/datanodes/unlock", code = code)
            answer("/hosters/vikingfile/unlock", code = code)
            assertEquals("$code", failures, datanodes(api).failure("https://datanodes.to/aaaa") to vikingFile(api).failure("https://vikingfile.com/f/aaaa"))
        }
        answer("/hosters/vikingfile/unlock", code = 502)
        // that one is worth another try
        assertTrue(assertThrows(IOException::class.java) { vikingFile(api).address("https://vikingfile.com/f/aaaa") } !is DownloadProblem)
    }

    @Test
    fun archiveOrg() {
        val source = archiveOrg(web, site())
        answer("/metadata/some-item/server", """{"result":"dn600000.us.archive.org"}""")
        answer("/metadata/gone/server", """{"error":"Couldn't locate item 'gone'"}""")
        assertEquals("https://archive.org/download/some-item/game.zip", source.address("http://archive.org/download/some-item/game.zip").url.toString())
        assertEquals(DownloadFailure.LinkDead, source.failure("https://archive.org/download/gone/game.zip"))
    }

    /** Stands in for the browser. [answers] get the script and say what it comes to. */
    private class Pages(val opened: MutableList<String> = mutableListOf(), val page: (String) -> String) : WebPages {
        override suspend fun <T> open(url: String, use: suspend (WebPage) -> T): T {
            opened += url
            return use(page)
        }
    }

    @Test
    fun gofile() {
        var loaded = false
        val pages = Pages { script ->
            // the page's script isn't there right away
            if (!loaded) "null".also { loaded = true } else """{"token":"signed ${Regex("""generateWT\("(.*?)"\)""").find(script)!!.groupValues[1]}","userAgent":"page browser","language":"xx-YY"}"""
        }
        val source = Gofile(web, pages, site())
        answer("/accounts", """{"status":"ok","data":{"id":"0","tier":"guest","token":"guest1"}}""")
        answer("/contents/aaaaaa", saved("gofile-folder.json"))
        answer("/contents/00000000-0000-0000-0000-000000000004", saved("gofile-extras.json"))
        val files = test { source.files("https://gofile.io/d/aaaaaa") }
        assertEquals(listOf("game.part1.rar" to 500L, "game.part2.rar" to 300L, "extras/art.zip" to 100L), files.map { it.path to it.size })
        assertEquals(listOf("signed", "signed guest1", "signed guest1"), requests.map { it.headers["X-Website-Token"] })
        assertEquals(listOf(null, "Bearer guest1", "Bearer guest1"), requests.map { it.headers["Authorization"] })
        assertEquals(setOf("page browser" to "xx-YY"), requests.map { it.headers["User-Agent"] to it.headers["X-BL"] }.toSet())

        val first = test { files[2].address() }
        assertEquals("https://store2.gofile.io/download/web/00000000-0000-0000-0000-000000000005/art.zip", first.url.toString())
        assertEquals("accountToken=guest1", first.headers["Cookie"])
        // the server didn't take that one, so the account has run out
        answer("/accounts", """{"status":"ok","data":{"token":"guest2"}}""")
        assertEquals("accountToken=guest2", test { files[2].address() }.headers["Cookie"])
        assertEquals(listOf("https://gofile.io/", "https://gofile.io/"), pages.opened)
        answer("/accounts", """{"status":"error-wrongToken","data":{}}""")
        assertEquals(DownloadFailure.LinkRefused, assertThrows(DownloadProblem::class.java) { test { files[2].address() } }.failure)
    }

    @Test
    fun gofileRefusals() {
        val source = Gofile(web, Pages { """{"token":"t","userAgent":"b","language":"en"}""" }, site())
        answer("/accounts", """{"status":"ok","data":{"token":"guest"}}""")
        // both as it really answers
        answer("/contents/aaaaaa", """{"status":"error-notFound","data":{}}""")
        assertEquals(DownloadFailure.LinkDead, source.failure("https://gofile.io/d/aaaaaa"))
        answer("/contents/aaaaaa", """{"status":"error-notPremium","data":{}}""", 401)
        assertEquals(DownloadFailure.LinkRefused, source.failure("https://gofile.io/d/aaaaaa"))
        assertEquals("it tried a new guest account", 2, requests.count { it.url.encodedPath == "/accounts" })
        answer("/contents/aaaaaa", """{"status":"ok","data":{"canAccess":false,"type":"folder","password":true,"passwordStatus":"passwordRequired"}}""")
        assertEquals(DownloadFailure.LinkRefused, source.failure("https://gofile.io/d/aaaaaa"))
        // a link that would take the guest account somewhere else
        answer("/contents/aaaaaa", """{"status":"ok","data":{"type":"file","name":"a.zip","link":"https://gofile.io.example.com/a.zip"}}""")
        assertEquals(DownloadFailure.LinkRefused, source.failure("https://gofile.io/d/aaaaaa"))
    }

    @Test
    fun fuckingFast() {
        fun source(state: String, answer: String) = fuckingFast(
            Pages { script ->
                when {
                    "querySelector" in script -> state.also { assertTrue(script, """'[hx-post="' + "/f/aaaa/go" + '"]'""" in script) }
                    "fetch(\"/f/aaaa/go\"" in script -> "null"
                    else -> answer
                }
            },
        )
        val link = "https://fuckingfast.co/aaaa#game.part1.rar"
        assertEquals(
            "https://dl.fuckingfast.co/dl/bbbb",
            source("\"ready\"", """{"status":200,"redirect":"https://dl.fuckingfast.co/dl/bbbb"}""").address(link).url.toString(),
        )
        assertEquals(DownloadFailure.LinkDead, source("\"gone\"", "null").failure(link))
        assertEquals(DownloadFailure.LinkRefused, source("\"limit\"", "null").failure(link))
        assertEquals(DownloadFailure.LinkRefused, source("\"ready\"", """{"status":429,"redirect":null}""").failure(link))
        assertEquals(DownloadFailure.LinkRefused, source("\"ready\"", """{"status":200,"redirect":"https://notfuckingfast.co/x"}""").failure(link))
        assertEquals(DownloadFailure.LinkDead, source("\"ready\"", "null").failure("https://fuckingfast.co/"))
    }
}
