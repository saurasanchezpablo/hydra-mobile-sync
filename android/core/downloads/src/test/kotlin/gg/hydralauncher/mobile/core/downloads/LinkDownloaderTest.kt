package gg.hydralauncher.mobile.core.downloads

import gg.hydralauncher.mobile.core.model.DownloadFailure
import gg.hydralauncher.mobile.core.model.Downloader
import gg.hydralauncher.mobile.core.model.GameDownload.Status
import gg.hydralauncher.mobile.core.network.debrid.DebridException
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlin.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.Headers.Companion.headersOf
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LinkDownloaderTest {

    private val base = Files.createTempDirectory("links").toFile()
    private val folder = File(base, "Game").apply { mkdirs() }
    private val state = File(base, "state/a.links")
    private val server = MockWebServer()

    /** By path. */
    private val contents = ConcurrentHashMap<String, ByteArray>()

    /** Path and Range of each request. */
    private val requests: MutableList<Pair<String, String?>> = Collections.synchronizedList(mutableListOf())

    /** Changes what the server would answer. */
    @Volatile
    private var twist: (path: String, answer: MockResponse.Builder) -> MockResponse.Builder = { _, answer -> answer }

    private val content = Random(1).nextBytes(1_000_000)

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.url.encodedPath
                val range = request.headers["Range"]
                requests += path to range
                val content = contents[path] ?: return MockResponse.Builder().code(404).build()
                val answer = MockResponse.Builder().setHeader("Content-Type", "application/octet-stream")
                if (range == null) return twist(path, answer.body(Buffer().write(content))).build()
                val from = range.removePrefix("bytes=").removeSuffix("-").toInt()
                if (from >= content.size) return MockResponse.Builder().code(416).build()
                answer.code(206).setHeader("Content-Range", "bytes $from-${content.size - 1}/${content.size}")
                return twist(path, answer.body(Buffer().write(content, from, content.size - from))).build()
            }
        }
        server.start()
        contents["/game.zip"] = content
    }

    @After
    fun tearDown() = server.close()

    private fun address(path: String, name: String? = null) = FileAddress(server.url(path), headersOf("Cookie", "secret=1"), name)

    private fun file(path: String = "/game.zip") = LinkSource { listOf(RemoteFile(null, null) { address(path) }) }

    private fun downloader(source: LinkSource) =
        LinkDownloader(Web(OkHttpClient()) { "test browser" }, mapOf(Downloader.Gofile to source), pause = { Duration.ZERO })

    private fun download(source: LinkSource, vararg links: String = arrayOf(LINK)) =
        downloader(source).download(Downloader.Gofile, links.toList(), state, folder)

    private fun test(block: suspend () -> Unit) = runBlocking(Dispatchers.IO) { withTimeout(20_000) { block() } }

    private suspend fun problem(source: LinkSource): DownloadProblem = try {
        download(source).toList()
        throw AssertionError("It worked")
    } catch (problem: DownloadProblem) {
        problem
    }

    private fun assertDownloaded(name: String = "game.zip", expected: ByteArray = content) = assertArrayEquals(expected, File(folder, name).readBytes())

    private fun starts(path: String = "/game.zip") =
        requests.filter { it.first == path }.map { it.second?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0 }

    @Test
    fun aConnectionThatKeepsBreakingOnlyCostsWhatWasLost() = test {
        var breaks = 5
        twist = { _, answer -> if (breaks-- > 0) answer.onResponseBody(SocketEffect.CloseSocket()) else answer }
        val last = download(file()).toList().last()
        assertDownloaded()
        assertEquals(1_000_000L to 1_000_000L, last.doneBytes to last.totalBytes)
        val starts = starts()
        assertEquals(6, starts.size)
        assertEquals("never back to the start: $starts", starts.sorted().distinct(), starts)
        assertTrue("$starts", starts.last() > 800_000)
    }

    @Test
    fun aPausedDownloadGoesOnInANewProcess() = test {
        twist = { _, answer -> answer.throttleBody(50_000, 100, TimeUnit.MILLISECONDS) }
        val moving = CompletableDeferred<Unit>()
        coroutineScope {
            val job = launch { download(file()).collect { if (it.doneBytes > 100_000) moving.complete(Unit) } }
            moving.await()
            job.cancelAndJoin()
        }
        val onDisk = File(folder, "game.zip").length()
        assertTrue("$onDisk", onDisk in 100_000..999_999)
        // the state says where the file was, but nothing that would open it again
        val saved = state.readText()
        assertTrue(saved, "\"done\":$onDisk" in saved && LINK in saved)
        assertFalse(saved, "secret" in saved || server.hostName in saved)

        twist = { _, answer -> answer }
        download(file()).toList()
        assertDownloaded()
        assertEquals(listOf(0, onDisk.toInt() - 65_536), starts())
    }

    @Test
    fun whatWasWrittenButNeverConfirmedIsFetchedAgain() = test {
        state.parentFile!!.mkdirs()
        state.writeText("""{"files":{"$LINK":{"path":"game.zip","size":1000000,"done":300000}}}""")
        // the phone went off while writing
        File(folder, "game.zip").writeBytes(content.copyOf(300_000) + ByteArray(50_000))
        download(file()).toList()
        assertDownloaded()
        assertEquals(listOf(300_000 - 65_536), starts())
    }

    @Test
    fun startsOverWhenItsAnotherFileNow() = test {
        state.parentFile!!.mkdirs()
        val other = Random(2).nextBytes(400_000)
        for (size in listOf(1_000_000, 2_000_000)) {
            state.writeText("""{"files":{"$LINK":{"path":"game.zip","size":$size,"done":400000}}}""")
            File(folder, "game.zip").writeBytes(if (size == 1_000_000) other else content.copyOf(400_000))
            requests.clear()
            download(file()).toList()
            assertDownloaded()
            assertEquals(listOf(400_000 - 65_536, 0), starts())
        }
        // or it's gotten smaller than what's here, and the old size says nothing of the new file
        twist = { _, answer -> answer.withoutLength() }
        state.writeText("""{"files":{"$LINK":{"path":"game.zip","size":2000000,"done":1500000}}}""")
        File(folder, "game.zip").writeBytes(ByteArray(1_500_000))
        download(file()).toList()
        assertDownloaded()
    }

    @Test
    fun aServerThatCantContinueSendsItAllAgain() = test {
        var isFirst = true
        twist = { _, answer ->
            val whole = MockResponse.Builder().body(Buffer().write(content))
            if (isFirst) answer.onResponseBody(SocketEffect.CloseSocket()).also { isFirst = false } else whole
        }
        download(file()).toList()
        assertDownloaded()
    }

    @Test
    fun everyAddressThatRunsOutIsReplaced() = test {
        var asked = 0
        val source = LinkSource { listOf(RemoteFile(null, null) { address("/${++asked}", "game.zip") }) }
        for (path in listOf("/1", "/2", "/3")) contents[path] = content
        // the first two break off halfway, and have run out by the time it asks again
        val used = mutableSetOf<String>()
        twist = { path, answer ->
            when {
                path == "/3" -> answer
                used.add(path) -> answer.onResponseBody(SocketEffect.CloseSocket())
                else -> MockResponse.Builder().code(403)
            }
        }
        download(source).toList()
        assertDownloaded()
        assertEquals(3, asked)
        val starts = listOf("/1", "/2", "/3").map { starts(it).first() }
        assertTrue("each goes on from the last: $starts", starts[1] > 400_000 && starts[2] > starts[1] + 100_000)
    }

    @Test
    fun saysWhatsWrongWithALink() = test {
        contents.clear()
        problem(file()).let { assertEquals(DownloadFailure.LinkDead to LINK, it.failure to it.link) }
        // a page that explains it instead of the file
        contents["/game.zip"] = "<html>Limit reached</html>".toByteArray()
        twist = { _, answer -> answer.setHeader("Content-Type", "text/html; charset=utf-8") }
        problem(file()).let { assertEquals(DownloadFailure.LinkRefused to LINK, it.failure to it.link) }
        twist = { _, answer -> answer }
        // another file than the service promised
        assertEquals(DownloadFailure.LinkRefused, problem { listOf(RemoteFile("game.zip", 5) { address("/game.zip") }) }.failure)
        assertTrue(folder.list()!!.isEmpty())
        for ((reason, failure) in mapOf(
            DebridException.Reason.Token to DownloadFailure.TokenRejected,
            DebridException.Reason.Premium to DownloadFailure.NotPremium,
            DebridException.Reason.Gone to DownloadFailure.LinkDead,
            DebridException.Reason.Refused to DownloadFailure.LinkRefused,
        )) {
            assertEquals(failure, problem { throw DebridException(reason, "test") }.failure)
        }
        assertEquals(DownloadFailure.LinkDead, problem { emptyList() }.failure)
    }

    @Test
    fun givesUpOnAServerThatStaysAway() = test {
        twist = { _, _ -> MockResponse.Builder().code(503) }
        assertEquals(DownloadFailure.Connection, problem(file()).failure)
        assertEquals(11, requests.size)
        var asked = 0
        assertEquals(DownloadFailure.Connection, problem { asked++; throw IOException("no network") }.failure)
        assertEquals(11, asked)
    }

    /** Only the closed connection says where such an answer ends. */
    private fun MockResponse.Builder.withoutLength() = removeHeader("Content-Length").onResponseEnd(SocketEffect.CloseSocket())

    @Test
    fun aFileCutOffWithoutALengthIsntFinished() = test {
        var asked = 0
        twist = { _, answer ->
            if (++asked == 1) answer.body(Buffer().write(content, 0, 400_000)) else answer.setHeader("Content-Range", "bytes 334464-999999/*")
            answer.withoutLength()
        }
        download(LinkSource { listOf(RemoteFile("game.zip", 1_000_000) { address("/game.zip") }) }).toList()
        assertDownloaded()
        assertEquals(listOf(0, 334_464), starts())
    }

    @Test
    fun aLengthTheServerGaveOnceStillCounts() = test {
        var asked = 0
        // the hoster doesn't know the size, and the server can't continue
        twist = { _, answer ->
            answer.code(200).removeHeader("Content-Range")
            when (++asked) {
                1 -> answer.body(Buffer().write(content)).onResponseBody(SocketEffect.CloseSocket())
                2 -> answer.body(Buffer().write(content, 0, 400_000)).withoutLength()
                else -> answer.body(Buffer().write(content))
            }
        }
        download(file()).toList()
        assertDownloaded()
        assertEquals(3, asked)
    }

    @Test
    fun filesWithTheSameNameAreAllKept() = test {
        contents["/1"] = byteArrayOf(1)
        contents["/2"] = byteArrayOf(2)
        val source = LinkSource { listOf(RemoteFile("a.zip", 1) { address("/1") }, RemoteFile("a.zip", 1) { address("/2") }) }
        download(source).toList()
        assertEquals(setOf<Byte>(1, 2), folder.listFiles()!!.map { it.readBytes().single() }.toSet())
        // and neither is fetched again
        download(source).toList()
        assertEquals(1 to 1, starts("/1").size to starts("/2").size)
    }

    @Test
    fun partsKeepTheirNamesAndFinishedOnesStay() = test {
        val links = arrayOf("https://hoster.example/a#game.part1.rar", "https://hoster.example/b#game.part2.rar")
        contents["/a"] = content.copyOf(500)
        val source = LinkSource { link -> listOf(RemoteFile(null, null) { address(if ("/a" in link) "/a" else "/b") }) }
        try {
            download(source, *links).toList()
            throw AssertionError("It worked")
        } catch (problem: DownloadProblem) {
            assertEquals(links[1], problem.link)
        }
        contents["/b"] = content.copyOf(300)
        val last = download(source, *links).toList().last()
        assertEquals(setOf("game.part1.rar", "game.part2.rar"), folder.list()!!.toSet())
        assertEquals(800L, last.doneBytes)
        assertEquals("the finished one isn't fetched again", 1, starts("/a").size)
        assertDownloaded("game.part2.rar", content.copyOf(300))
    }

    @Test
    fun namesCantLeadOutOfTheFolder() = test {
        contents["/x"] = byteArrayOf(1)
        twist = { _, answer -> answer.setHeader("Content-Disposition", """attachment; filename="../../../evil.sh"""") }
        download({ listOf(RemoteFile(null, null) { address("/x") }) }).toList()
        val outside = LinkSource { listOf(RemoteFile("Game/../../a.bin", 1) { address("/x") }, RemoteFile("Game/sub/b.bin", 1) { address("/x") }) }
        download(outside, "https://hoster.example/2").toList()
        assertEquals(setOf("evil.sh", "a.bin", "sub/b.bin"), folder.walkTopDown().filter { it.isFile }.map { it.relativeTo(folder).path }.toSet())
        assertEquals(setOf("Game", "state"), base.list()!!.toSet())
    }

    @Test
    fun waitsForAServiceThatIsStillGettingTheFiles() = test {
        val answers = ArrayDeque(listOf(null, 0.5f))
        val source = LinkSource { if (answers.isEmpty()) file().files(it) else throw NotReady(answers.removeFirst()) }
        assertEquals(DownloadProgress(Status.Preparing), download(source).first())
        assertEquals(0.5f, download(source).first().fraction)
        assertEquals(Status.Downloading, download(source).first().status)
    }

    @Test
    fun readsNamesFromHeaders() {
        assertEquals("a b.zip", dispositionName("""attachment; filename="a b.zip""""))
        assertEquals("ä+b.zip", dispositionName("attachment; filename=\"x.zip\"; filename*=UTF-8''%C3%A4+b.zip"))
        assertEquals("plain.zip", dispositionName("attachment;filename=plain.zip"))
        assertEquals(null, dispositionName("inline"))
        assertEquals(null, dispositionName(null))
    }

    private companion object {
        const val LINK = "https://hoster.example/file"
    }
}
