package gg.hydralauncher.mobile.core.downloads

import gg.hydralauncher.mobile.core.data.repository.NetworkMonitor
import gg.hydralauncher.mobile.core.model.DownloadFailure
import gg.hydralauncher.mobile.core.model.DownloadOption
import gg.hydralauncher.mobile.core.model.DownloadWay
import gg.hydralauncher.mobile.core.model.Downloader
import gg.hydralauncher.mobile.core.model.GameDownload
import gg.hydralauncher.mobile.core.model.GameDownload.Status
import gg.hydralauncher.mobile.core.model.StartDownloadResult
import java.io.File
import java.nio.file.Files
import java.util.Collections
import kotlin.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadQueueTest {

    private class Network : NetworkMonitor {
        override val isOnline = MutableStateFlow(true)
        override val unmetered = MutableStateFlow(true)
        override fun isUnmetered() = unmetered.value
    }

    /** Each torrent holds [contents]; a download ends when [finish] has its magnet. */
    private class Torrents : TorrentClient {
        val events: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val finish = MutableStateFlow(emptySet<String>())
        var contents = mapOf("Game/data.bin" to "data")
        var answers = true
        var reportedSize = 0L

        override suspend fun fetchDetails(magnet: String, state: File): Boolean {
            events += "details $magnet"
            if (answers) state.apply { parentFile!!.mkdirs() }.writeText(magnet)
            return answers
        }

        override fun files(state: File) = contents.map { (path, text) -> TorrentFile(path, maxOf(text.length.toLong(), reportedSize), isData = true) }

        override fun download(state: File, folder: File, paths: List<String?>): Flow<DownloadProgress> = flow {
            val magnet = state.readText()
            events += "start $magnet"
            try {
                emit(DownloadProgress(Status.Downloading, doneBytes = 1, totalBytes = 4, bytesPerSecond = 10, saved = true))
                finish.first { magnet in it }
                contents.values.forEachIndexed { i, text -> File(folder, paths[i]!!).apply { parentFile!!.mkdirs() }.writeText(text) }
            } finally {
                events += "stop $magnet"
            }
        }

        override suspend fun close() {
            events += "close"
        }
    }

    private class Host : DownloadHost {
        val finished: MutableList<GameDownload> = Collections.synchronizedList(mutableListOf())
        var starts = 0
        override fun start(mobileData: Boolean, networksChanged: Boolean) {
            starts++
        }

        override fun finished(download: GameDownload) {
            finished += download
        }

        override fun removed(id: String) = Unit
    }

    private val base = Files.createTempDirectory("queue").toFile()
    private val root = File(base, "Download/Hydra")
    private val network = Network()
    private val torrents = Torrents()
    private val host = Host()
    private val sources = mutableMapOf<Downloader, LinkSource>()
    private val scopes = mutableListOf<CoroutineScope>()
    private var archives: Map<String, List<Pair<ArchiveReader.Entry, String>>> = emptyMap()

    @After
    fun tearDown() = scopes.forEach { it.cancel() }

    private fun scope() = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }

    private fun queue() = DownloadQueue(
        root = root,
        stateFolder = File(base, "state"),
        supported = true,
        torrents = torrents,
        links = LinkDownloader(Web(OkHttpClient()) { "test" }, sources, pause = { Duration.ZERO }),
        unpacker = Unpacker { volumes -> FakeArchive(archives[volumes.first().name] ?: throw DownloadProblem(DownloadFailure.BadArchive)) },
        host = host,
        network = network,
        scope = scope(),
    )

    private fun DownloadQueue.launchRun(): Job = scopes.last().launch { run() }

    private fun test(block: suspend () -> Unit) = runBlocking { withTimeout(10_000) { block() } }

    private suspend fun DownloadQueue.add(name: String, size: Long? = null) = start(
        gameId = "steam:$name",
        gameTitle = name,
        coverUrl = null,
        option = option("$name option", size),
        way = torrent(name),
    )

    private fun option(title: String, size: Long? = null, id: String = "id of $title") =
        DownloadOption(id, title, sourceName = null, sizeLabel = null, sizeBytes = size, uploadedAt = null, ways = emptyList())

    private fun torrent(name: String) = DownloadWay(Downloader.Torrent, listOf(magnet(name)))

    private fun magnet(name: String) = "magnet:?xt=urn:btih:$name&tr=x"

    private suspend fun DownloadQueue.await(name: String, status: Status) =
        downloads.first { list -> list.any { it.gameTitle == name && it.status == status } }.first { it.gameTitle == name }

    @Test
    fun oneAtATimeInOrder() = test {
        val queue = queue()
        assertEquals(StartDownloadResult.Started, queue.add("a"))
        queue.add("b")
        val run = queue.launchRun()
        assertEquals("Download/Hydra/a", queue.await("a", Status.Downloading).folder)
        queue.await("b", Status.Queued)
        assertFalse("start ${magnet("b")}" in torrents.events)
        torrents.finish.value = setOf(magnet("a"))
        queue.await("a", Status.Completed)
        queue.await("b", Status.Downloading)
        torrents.finish.value += magnet("b")
        run.join()
        assertEquals("data", File(root, "b/data.bin").readText())
        assertEquals(listOf("a", "b"), host.finished.map { it.gameTitle })
        assertEquals("close", torrents.events.last())
        assertFalse(queue.hasWork)
    }

    @Test
    fun pausingLetsTheNextOneGoAndResumingWaitsItsTurn() = test {
        val queue = queue()
        queue.add("a")
        queue.add("b")
        val run = queue.launchRun()
        val a = queue.await("a", Status.Downloading)
        queue.pause(a.id)
        queue.await("b", Status.Downloading)
        assertTrue("stop ${magnet("a")}" in torrents.events)
        queue.resume(a.id)
        queue.await("a", Status.Queued)
        queue.await("b", Status.Downloading)
        torrents.finish.value = setOf(magnet("a"), magnet("b"))
        run.join()
        assertEquals(listOf("b", "a"), host.finished.map { it.gameTitle })
    }

    @Test
    fun mobileDataIsOffUntilAllowed() = test {
        network.unmetered.value = false
        val queue = queue()
        queue.add("a")
        queue.launchRun()
        queue.await("a", Status.WaitingForNetwork)
        assertTrue(torrents.events.isEmpty())
        queue.setMobileDataAllowed(true)
        queue.await("a", Status.Downloading)
        queue.setMobileDataAllowed(false)
        queue.await("a", Status.WaitingForNetwork)
        network.unmetered.value = true
        queue.await("a", Status.Downloading)
        network.isOnline.value = false
        queue.await("a", Status.WaitingForNetwork)
        // nothing stays connected over the network that isn't allowed
        assertEquals(listOf("stop ${magnet("a")}", "close"), torrents.events.takeLast(2))
    }

    @Test
    fun aNewProcessGoesOnWithoutAskingForTheDetailsAgain() = test {
        val first = queue()
        first.add("a")
        first.launchRun()
        first.await("a", Status.Downloading)
        // the state on disk is written right after the change shows
        while (!File(base, "state/queue.json").readText().contains("\"doneBytes\":1")) delay(10)
        scopes.last().coroutineContext[Job]!!.cancelAndJoin()

        val second = queue()
        second.resumeQueue()
        assertEquals(1L, second.await("a", Status.Queued).doneBytes)
        assertEquals(2, host.starts)
        torrents.finish.value = setOf(magnet("a"))
        second.launchRun().join()
        second.await("a", Status.Completed)
        assertEquals(1, torrents.events.count { it.startsWith("details") })
    }

    @Test
    fun deletingTakesTheFilesAlong() = test {
        val queue = queue()
        queue.add("a")
        queue.launchRun()
        val a = queue.await("a", Status.Downloading)
        File(root, "a/part").writeText("x")
        queue.delete(a.id)
        assertTrue(queue.downloads.first { it.isEmpty() }.isEmpty())
        assertFalse(File(root, "a").exists())
        assertTrue(File(base, "state").list()!!.none { it.endsWith(".torrent") })
        assertTrue(root.exists())
    }

    @Test
    fun saysHowMuchSpaceIsMissing() = test {
        val queue = queue()
        val tooBig = queue.add("a", size = Long.MAX_VALUE / 2) as StartDownloadResult.NoSpace
        assertTrue(tooBig.missingBytes > 0)
        assertTrue(queue.downloads.value.isEmpty())

        // the list didn't say, the torrent does: twice the archive, for unpacking, before anything is written
        val free = base.usableSpace
        torrents.contents = mapOf("Game/game.zip" to "zip")
        torrents.reportedSize = free * 2 / 3
        queue.add("b")
        queue.launchRun().join()
        val failed = queue.await("b", Status.Failed)
        assertEquals(DownloadFailure.NoSpace, failed.failure)
        assertEquals((free / 3).toDouble(), (failed.missingBytes - SPARE_BYTES).toDouble(), free / 20.0)
        assertTrue(torrents.events.none { it.startsWith("start") })
    }

    @Test
    fun unpacksAndThenDeletesTheArchives() = test {
        torrents.contents = mapOf("Game/game.part1.rar" to "1", "Game/game.part2.rar" to "2", "Game/readme.txt" to "hi", "Game/extras/art.zip" to "z")
        torrents.finish.value = setOf(magnet("a"))
        archives = mapOf(
            "game.part1.rar" to listOf(entry("bin/disc.iso"), entry("inner.zip"), entry("../../../evil")),
            "inner.zip" to listOf(entry("inner.txt")),
        )
        val queue = queue()
        queue.add("a")
        queue.launchRun().join()
        queue.await("a", Status.Completed)
        // an archive in a subfolder is the game's own
        assertEquals(setOf("bin/disc.iso", "inner.txt", "evil", "readme.txt", "extras/art.zip"), files("a"))
        assertEquals(setOf("a"), root.list()!!.toSet())
    }

    @Test
    fun archivesThatBelongToTheGameStay() = test {
        torrents.finish.value = setOf(magnet("whole"), magnet("zipped"), magnet("nested"))
        // neither can be unpacked, and neither has to be
        torrents.contents = mapOf("Game/Game.exe" to "1", "Game/data.zip" to "2", "Game/data.rar" to "3")
        val queue = queue()
        queue.add("whole")
        queue.launchRun().join()
        queue.await("whole", Status.Completed)
        assertEquals(setOf("Game.exe", "data.zip", "data.rar"), files("whole"))

        torrents.contents = mapOf("Game/game.zip" to "1")
        for ((name, program) in mapOf("zipped" to "Game.exe", "nested" to "bin/Game.exe")) {
            archives = mapOf("game.zip" to listOf(entry(program), entry("data.zip")), "data.zip" to listOf(entry("level1.map")))
            queue.add(name)
            queue.launchRun().join()
            queue.await(name, Status.Completed)
            assertEquals(setOf(program, "data.zip"), files(name))
        }
    }

    @Test
    fun aProgramInASubfolderOfTheDownloadDoesntKeepTheGamePacked() = test {
        torrents.contents = mapOf("Game/game.zip" to "1", "Game/_Redist/setup.exe" to "2")
        torrents.finish.value = setOf(magnet("a"))
        archives = mapOf("game.zip" to listOf(entry("Game.exe")))
        val queue = queue()
        queue.add("a")
        queue.launchRun().join()
        queue.await("a", Status.Completed)
        assertEquals(setOf("Game.exe", "_Redist/setup.exe"), files("a"))
    }

    @Test
    fun aProgramFromOneArchiveDoesntStopTheOthers() = test {
        torrents.contents = mapOf("Game/a.zip" to "1", "Game/dlc.zip" to "2")
        torrents.finish.value = setOf(magnet("a"))
        archives = mapOf("a.zip" to listOf(entry("Game.exe")))
        val first = queue()
        first.add("a")
        first.launchRun().join()
        val failed = first.await("a", Status.Failed)
        assertEquals(setOf("Game.exe", "dlc.zip"), files("a"))
        while ("dlc.zip" !in File(base, "state/queue.json").readText()) delay(10)
        scopes.last().coroutineContext[Job]!!.cancelAndJoin()

        archives = mapOf("dlc.zip" to listOf(entry("dlc.txt")))
        val second = queue()
        second.resume(failed.id)
        second.launchRun().join()
        second.await("a", Status.Completed)
        assertEquals(setOf("Game.exe", "dlc.txt"), files("a"))
    }

    @Test
    fun anArchiveCanHoldAnyName() = test {
        torrents.contents = mapOf("Game/game.zip" to "1")
        torrents.finish.value = setOf(magnet("a"))
        val names = setOf(".unpacked", ".unpacking", "unpacked", "zlast")
        archives = mapOf("game.zip" to names.map { entry(it) })
        val queue = queue()
        queue.add("a")
        queue.launchRun().join()
        queue.await("a", Status.Completed)
        assertEquals(names, files("a"))
        assertEquals(setOf("a"), root.list()!!.toSet())
    }

    @Test
    fun aFailedUnpackKeepsTheArchive() = test {
        torrents.contents = mapOf("Game/good.zip" to "1", "Game/zbad.zip" to "2")
        torrents.finish.value = setOf(magnet("a"))
        archives = mapOf("good.zip" to listOf(entry("good.txt")))
        val queue = queue()
        queue.add("a")
        queue.launchRun().join()
        val failed = queue.await("a", Status.Failed)
        assertEquals(DownloadFailure.BadArchive, failed.failure)
        assertEquals(setOf("good.txt", "zbad.zip"), files("a"))
        // trying again only unpacks
        archives = mapOf("zbad.zip" to listOf(entry("bad.txt")))
        queue.resume(failed.id)
        queue.launchRun().join()
        assertEquals(setOf("good.txt", "bad.txt"), files("a"))
        assertEquals(1, torrents.events.count { it.startsWith("start") })
    }

    @Test
    fun nobodyAnswering() = test {
        torrents.answers = false
        val queue = queue()
        queue.add("a")
        queue.launchRun().join()
        assertEquals(DownloadFailure.NoPeers, queue.await("a", Status.Failed).failure)
        assertEquals(DownloadFailure.NoPeers, host.finished.single().failure)
    }

    @Test
    fun theSameTorrentIsOnlyAddedOnceAndFoldersDontMix() = test {
        val queue = queue()
        queue.add("a")
        assertEquals(StartDownloadResult.AlreadyAdded, queue.add("A"))
        File(root, "b").mkdirs()
        queue.start("steam:b", "B", null, option("b"), torrent("b"))
        queue.start("steam:c", "..", null, option("c"), torrent("c"))
        val folders = queue.downloads.first { it.size == 3 }.associate { it.gameId to it.folder }
        assertEquals("Download/Hydra/Game", folders["steam:c"])
        assertTrue(folders.getValue("steam:b").startsWith("Download/Hydra/B"))
    }

    @Test
    fun tappingTwiceAddsItOnce() = test {
        val queue = queue()
        val results = coroutineScope { List(20) { async(Dispatchers.IO) { queue.add("a") } }.awaitAll() }
        assertEquals(1, results.count { it == StartDownloadResult.Started })
        assertEquals(1, queue.downloads.first { it.isNotEmpty() }.size)
    }

    private suspend fun DownloadQueue.addLink(
        name: String,
        downloader: Downloader = Downloader.TorBox,
        link: String = "https://hoster.example/$name",
        size: Long? = null,
        id: String = "id of $name option",
    ) = start("steam:$name", name, null, option("$name option", size, id), DownloadWay(downloader, listOf(link)))

    @Test
    fun linksAreDownloadedAndUnpackedLikeTorrents() = test {
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) = MockResponse.Builder().body("archive").build()
            }
            server.start()
            sources[Downloader.PixelDrain] = LinkSource { listOf(RemoteFile("game.zip", 7) { FileAddress(server.url("/f")) }) }
            archives = mapOf("game.zip" to listOf(entry("Game.exe")))
            val queue = queue()
            queue.addLink("a", Downloader.PixelDrain)
            queue.launchRun().join()
            val done = queue.await("a", Status.Completed)
            assertEquals(setOf("Game.exe"), files("a"))
            assertEquals(Downloader.PixelDrain to 7L, done.downloader to done.totalBytes)
            assertTrue(File(base, "state").list()!!.none { it.endsWith(".links") })
            assertTrue(torrents.events.isEmpty())
        }
    }

    @Test
    fun aLinkThatFailedIsNamedAndCanBeReplacedByAnotherWay() = test {
        sources[Downloader.Gofile] = LinkSource { throw DownloadProblem(DownloadFailure.LinkDead) }
        sources[Downloader.RealDebrid] = LinkSource { throw DownloadProblem(DownloadFailure.TokenRejected) }
        val queue = queue()
        queue.addLink("a", Downloader.Gofile)
        queue.addLink("b", Downloader.RealDebrid, magnet("b"))
        queue.launchRun().join()
        val dead = queue.await("a", Status.Failed)
        assertEquals(DownloadFailure.LinkDead to "https://hoster.example/a", dead.failure to dead.failedLink)
        val rejected = queue.await("b", Status.Failed)
        assertEquals(DownloadFailure.TokenRejected to null, rejected.failure to rejected.failedLink)

        assertEquals(StartDownloadResult.AlreadyAdded, queue.addLink("b", Downloader.RealDebrid, magnet("b")))
        assertEquals(StartDownloadResult.Started, queue.add("b"))
        val replaced = queue.downloads.first { all -> all.none { it.gameTitle == "b" && it.status == Status.Failed } && all.any { it.gameTitle == "b" } }
        assertEquals(Downloader.Torrent, replaced.single { it.gameTitle == "b" }.downloader)
        // while it's going, it's the same download either way
        assertEquals(StartDownloadResult.AlreadyAdded, queue.addLink("b", Downloader.RealDebrid, magnet("b")))
    }

    @Test
    fun aFailedOptionStartedFromAnotherHosterTakesItsPlace() = test {
        sources[Downloader.Gofile] = LinkSource { throw DownloadProblem(DownloadFailure.LinkDead) }
        val queue = queue()
        queue.addLink("a", Downloader.Gofile, "https://gofile.example/1")
        queue.launchRun().join()
        queue.await("a", Status.Failed)
        val part = File(root, "a/game.part1.rar").apply { writeText("half") }

        // without the room for it, what's there stays
        val noSpace = queue.addLink("a", Downloader.PixelDrain, "https://pixeldrain.example/2", size = Long.MAX_VALUE / 2)
        assertTrue("$noSpace", noSpace is StartDownloadResult.NoSpace)
        assertEquals(Status.Failed, queue.downloads.value.single().status)
        assertTrue(part.exists())

        assertEquals(StartDownloadResult.Started, queue.addLink("a", Downloader.PixelDrain, "https://pixeldrain.example/2"))
        val replaced = queue.downloads.first { all -> all.any { it.downloader == Downloader.PixelDrain } }.single()
        assertEquals(Downloader.PixelDrain to "Download/Hydra/a", replaced.downloader to replaced.folder)
        assertFalse(part.exists())
        // it's waiting its turn now, so it isn't replaced again
        assertEquals(StartDownloadResult.AlreadyAdded, queue.addLink("a", Downloader.Gofile, "https://gofile.example/1"))
    }

    @Test
    fun onlyTheSameOptionIsReplacedAndItsRoomCounts() = test {
        File(base, "state").mkdirs()
        val failed = """"gameId":"steam:a","gameTitle":"a","optionTitle":"a option","downloader":"Gofile","failure":"LinkDead","queuedAt":1"""
        File(base, "state/queue.json").writeText(
            """{"downloads":[
                {"id":"1","optionId":"one","magnet":"https://gofile.example/1","folder":"a","doneBytes":100000000000,$failed},
                {"id":"2","optionId":"two","magnet":"https://gofile.example/2","folder":"a (2)",$failed}]}""",
        )
        val queue = queue()
        // it only fits where the failed one was
        val size = root.apply { mkdirs() }.usableSpace
        assertEquals(StartDownloadResult.Started, queue.addLink("a", Downloader.PixelDrain, "https://pixeldrain.example/1", size, id = "one"))
        val left = queue.downloads.first { all -> all.none { it.id == "1" } && all.any { it.downloader == Downloader.PixelDrain } }
        assertEquals(setOf("Download/Hydra/a", "Download/Hydra/a (2)"), left.map { it.folder }.toSet())
        assertEquals("2", left.single { it.status == Status.Failed }.id)
    }

    @Test
    fun aBrokenArchiveCanComeFromAnotherHoster() = test {
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) = MockResponse.Builder().body("archive").build()
            }
            server.start()
            sources[Downloader.Gofile] = LinkSource { listOf(RemoteFile("bad.zip", 7) { FileAddress(server.url("/f")) }) }
            val queue = queue()
            queue.addLink("a", Downloader.Gofile)
            queue.launchRun().join()
            assertEquals(DownloadFailure.BadArchive, queue.await("a", Status.Failed).failure)
            assertEquals(StartDownloadResult.AlreadyAdded, queue.addLink("a", Downloader.Gofile))
            assertEquals(setOf("bad.zip"), files("a"))
            assertEquals(StartDownloadResult.Started, queue.addLink("a", Downloader.PixelDrain))
            assertEquals(Downloader.PixelDrain, queue.downloads.first { all -> all.any { it.downloader == Downloader.PixelDrain } }.single().downloader)
        }
    }

    @Test
    fun aHosterThatFailsInAnUnknownWayIsntCalledATorrent() = test {
        sources[Downloader.Gofile] = LinkSource { error("Something new") }
        val queue = queue()
        queue.addLink("a", Downloader.Gofile)
        queue.launchRun().join()
        val failed = queue.await("a", Status.Failed)
        assertEquals(DownloadFailure.LinkRefused to "https://hoster.example/a", failed.failure to failed.failedLink)
    }

    @Test
    fun aServiceThatNeverGetsReadyIsGivenUpOn() = test {
        sources[Downloader.TorBox] = LinkSource { throw NotReady(0.5f) }
        val queue = queue()
        queue.addLink("a")
        val run = queue.launchRun()
        assertEquals(0.5f, queue.downloads.first { all -> all.any { it.status == Status.Preparing && it.progress != null } }.single().progress)
        val state = File(base, "state/queue.json")
        while ("preparingSince" !in state.readText()) delay(10)
        run.cancelAndJoin()
        scopes.last().coroutineContext[Job]!!.cancelAndJoin()

        // more than half an hour later
        state.writeText(state.readText().replace(Regex("\"preparingSince\":\\d+"), "\"preparingSince\":1"))
        val second = queue()
        second.launchRun().join()
        assertEquals(DownloadFailure.StillPreparing, second.await("a", Status.Failed).failure)
    }

    @Test
    fun readsTheListOfEarlierVersions() = test {
        File(base, "state").mkdirs()
        File(base, "state/queue.json").writeText(
            """{"mobileData":true,"downloads":[{"id":"1","gameId":"steam:a","gameTitle":"a","optionTitle":"a option","magnet":"${magnet("a")}","folder":"a","queuedAt":1}]}""",
        )
        torrents.finish.value = setOf(magnet("a"))
        val queue = queue()
        queue.launchRun().join()
        assertEquals(Downloader.Torrent, queue.await("a", Status.Completed).downloader)
        assertTrue(queue.mobileDataAllowed.value)
    }

    private fun files(game: String) = File(root, game).walkTopDown().filter { it.isFile }.map { it.relativeTo(File(root, game)).path }.toSet()
}
