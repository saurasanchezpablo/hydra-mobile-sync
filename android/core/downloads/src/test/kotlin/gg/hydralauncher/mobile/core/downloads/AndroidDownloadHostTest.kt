package gg.hydralauncher.mobile.core.downloads

import android.content.ContextWrapper
import gg.hydralauncher.mobile.core.data.repository.NetworkMonitor
import gg.hydralauncher.mobile.core.model.DownloadOption
import gg.hydralauncher.mobile.core.model.DownloadWay
import gg.hydralauncher.mobile.core.model.Downloader
import gg.hydralauncher.mobile.core.model.GameDownload
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidDownloadHostTest {

    /** Never finishes a download; [started] and [closing] say when it gets there, and [close] waits for [closed]. */
    private class Torrents : TorrentClient {
        val started = Channel<Unit>(Channel.UNLIMITED)
        val closing = Channel<Unit>(Channel.UNLIMITED)
        val closed = Channel<Unit>(Channel.UNLIMITED)
        override suspend fun fetchDetails(magnet: String, state: File): Boolean = true.also { state.apply { parentFile!!.mkdirs() }.writeText(magnet) }
        override fun files(state: File) = listOf(TorrentFile("data.bin", 1, isData = true))
        override fun download(state: File, folder: File, paths: List<String?>): Flow<DownloadProgress> = flow {
            started.send(Unit)
            awaitCancellation()
        }

        override suspend fun close() {
            closing.send(Unit)
            closed.receive()
        }
    }

    private object Network : NetworkMonitor {
        override val isOnline = MutableStateFlow(true)
        override val unmetered = MutableStateFlow(true)
        override fun isUnmetered() = true
    }

    private object NoHost : DownloadHost {
        override fun start(mobileData: Boolean, networksChanged: Boolean) = Unit
        override fun finished(download: GameDownload) = Unit
        override fun removed(id: String) = Unit
    }

    @Test
    fun aJobThatEndsLateDoesntHideTheNextOne() = runBlocking {
        val main = CoroutineScope(Executors.newSingleThreadExecutor().asCoroutineDispatcher())
        val scope = CoroutineScope(Dispatchers.IO)
        val context = ContextWrapper(null)
        val host = AndroidDownloadHost(context, DownloadNotifications(context))
        val torrents = Torrents()
        val links = LinkDownloader(Web(OkHttpClient()) { "test" }, emptyMap())
        val base = Files.createTempDirectory("host").toFile()
        val queue = DownloadQueue(File(base, "games"), File(base, "state"), true, torrents, links, Unpacker { error("Nothing to unpack") }, NoHost, Network, scope)
        suspend fun serving() = withContext(main.coroutineContext) { host.serving }
        withTimeout(10_000) {
            val option = DownloadOption("1", "option", null, null, null, null, ways = emptyList())
            queue.start("steam:1", "Game", null, option, DownloadWay(Downloader.Torrent, listOf("magnet:?xt=urn:btih:aa")))
            val first = main.launch { host.serve(queue, {}, {}) }
            torrents.started.receive()
            // the network rule changed: Android stops the job and starts another before the first has closed its connections
            first.cancel()
            torrents.closing.receive()
            val second = main.launch { host.serve(queue, {}, {}) }
            torrents.closed.send(Unit)
            torrents.started.receive()
            first.join()
            assertTrue(serving())
            second.cancel()
            torrents.closed.send(Unit)
            second.join()
            assertFalse(serving())
        }
        main.cancel()
        scope.cancel()
    }
}
