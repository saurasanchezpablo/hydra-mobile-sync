package gg.hydralauncher.mobile.core.downloads

import gg.hydralauncher.mobile.core.model.GameDownload.Status
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.libtorrent4j.AddTorrentParams
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.Sha1Hash
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.swig.error_code
import org.libtorrent4j.swig.settings_pack
import org.libtorrent4j.swig.status_flags_t
import org.libtorrent4j.swig.torrent_handle
import org.libtorrent4j.swig.torrent_status

/** The real engine, downloading from another copy of itself on this machine. */
class LibtorrentClientTest {

    private val base = Files.createTempDirectory("torrent").toFile()
    private val seed = File(base, "seed")
    private val folder = File(base, "phone/Game").apply { mkdirs() }
    private val state = File(base, "state/a.torrent").apply { parentFile!!.mkdirs() }
    private lateinit var seeder: SessionManager

    /** Tells everyone who asks about the seeder. */
    private val tracker = MockWebServer()
    private lateinit var client: LibtorrentClient

    @Before
    fun setUp() {
        val library = javaClass.getResourceAsStream("/lib/x86_64/libtorrent4j.so")
        assumeTrue(System.getProperty("os.name") == "Linux" && System.getProperty("os.arch") == "amd64" && library != null)
        if (System.getProperty(LIBRARY) == null) {
            val file = File.createTempFile("libtorrent4j", ".so").apply { deleteOnExit() }
            library!!.use { input -> file.outputStream().use(input::copyTo) }
            System.setProperty(LIBRARY, file.path)
        }
        // not its memory-mapped files: those take over the crash signals Java needs for itself
        seeder = SessionManager().apply { start(SessionParams(SettingsPack().apply { local() }).apply { setPosixDiskIO() }) }
        client = newClient()
        tracker.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val port = seeder.swig().listen_port()
                val peer = byteArrayOf(127, 0, 0, 1, (port shr 8).toByte(), port.toByte())
                return MockResponse.Builder().code(200).body(Buffer().write(bencode(mapOf("interval" to 60, "peers" to peer)))).build()
            }
        }
        tracker.start()
    }

    @After
    fun tearDown() {
        if (!::client.isInitialized) return
        runBlocking { client.close() }
        seeder.stop()
        tracker.close()
        base.deleteRecursively()
    }

    private fun newClient(http: OkHttpClient = OkHttpClient()) = LibtorrentClient(HttpsTrackers(http)) { local() }

    /** Moves the tracker to https, with a certificate that only the app trusts; the engine doesn't. */
    private fun useHttps(settings: OkHttpClient.Builder.() -> Unit = {}): OkHttpClient {
        val certificate = HeldCertificate.Builder().addSubjectAlternativeName(tracker.hostName).build()
        val server = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val phone = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        tracker.useHttps(server.sslSocketFactory())
        val http = OkHttpClient.Builder().sslSocketFactory(phone.sslSocketFactory(), phone.trustManager).apply(settings).build()
        client = newClient(http)
        return http
    }

    private fun SettingsPack.local() {
        listenInterfaces("127.0.0.1:0")
        isEnableDht = false
        isEnableLsd = false
        setBoolean(settings_pack.bool_types.enable_upnp.swigValue(), false)
        setBoolean(settings_pack.bool_types.enable_natpmp.swigValue(), false)
    }

    /** Shares [files] (path in the torrent to content) and returns the magnet for them. */
    private fun share(files: Map<String, ByteArray>, links: Map<String, String> = emptyMap(), uploadLimit: Int = 0): String {
        val entries = files.map { (path, content) -> mapOf("length" to content.size, "path" to path.split('/')) } +
            links.map { (path, target) -> mapOf("attr" to "l", "length" to 0, "path" to path.split('/'), "symlink path" to target.split('/')) }
        val hashes = files.values.reduce(ByteArray::plus).toList().chunked(PIECE)
            .map { MessageDigest.getInstance("SHA-1").digest(it.toByteArray()) }.reduce(ByteArray::plus)
        val torrent = mapOf("info" to mapOf("files" to entries, "name" to "Game", "piece length" to PIECE, "pieces" to hashes))
        val info = TorrentInfo(bencode(torrent))
        files.values.forEachIndexed { index, content ->
            File(seed, info.files().filePath(index)).apply { parentFile!!.mkdirs() }.writeBytes(content)
        }
        seeder.download(info, seed)
        val handle = run {
            while (seeder.find(info.infoHash()) == null) Thread.sleep(50)
            seeder.find(info.infoHash())
        }
        if (uploadLimit > 0) handle.uploadLimit = uploadLimit
        while (!handle.status(true).isSeeding) Thread.sleep(50)
        return "magnet:?xt=urn:btih:${info.infoHash().toHex()}&tr=${tracker.url("/announce")}"
    }

    private fun bencode(value: Any): ByteArray = when (value) {
        is Int -> "i${value}e".toByteArray()
        is String -> bencode(value.toByteArray())
        is ByteArray -> "${value.size}:".toByteArray() + value
        is List<*> -> value.fold("l".toByteArray()) { all, item -> all + bencode(item!!) } + "e".toByteArray()
        is Map<*, *> -> value.entries.fold("d".toByteArray()) { all, (key, item) -> all + bencode(key!!) + bencode(item!!) } + "e".toByteArray()
        else -> error("Can't encode $value")
    }

    /** The seeder's side of the torrent in [magnet]. */
    private fun shared(magnet: String): TorrentHandle = seeder.find(Sha1Hash.parseHex(magnet.substringAfter("btih:").substringBefore('&')))

    private fun test(block: suspend () -> Unit) = runBlocking { withTimeout(30_000) { block() } }

    @Test
    fun downloadsAndStopsSharing() = test {
        val disc = Random(1).nextBytes(3 * PIECE + 123)
        val magnet = share(mapOf("disc.bin" to disc, "sub/What?.txt" to "hello".toByteArray(), "empty" to ByteArray(0)))
        assertTrue(client.fetchDetails(magnet, state))
        assertEquals(listOf("a.torrent"), state.parentFile!!.list()!!.toList())
        val paths = placeFiles(client.files(state))
        val progress = client.download(state, folder, paths).toList()
        assertEquals(progress.last().totalBytes, progress.last().doneBytes)
        assertArrayEquals(disc, File(folder, "disc.bin").readBytes())
        assertEquals("hello", File(folder, "sub/What_.txt").readText())
        assertTrue(File(folder, "empty").exists())
        // no longer in the session: nothing is shared once it's done
        assertEquals(0, shared(magnet).peerInfo().size)
    }

    @Test
    fun asksHttpsTrackers() = test {
        useHttps()
        val disc = Random(3).nextBytes(PIECE + 1)
        val magnet = share(mapOf("disc.bin" to disc))
        assertTrue(client.fetchDetails("$magnet?key=a%2Fb", state))
        client.download(state, folder, placeFiles(client.files(state))).toList()
        assertArrayEquals(disc, File(folder, "disc.bin").readBytes())
        val asked = tracker.takeRequest().url
        assertEquals("a/b", asked.queryParameter("key"))
        assertTrue(asked.encodedQuery!!, "info_hash=%" in asked.encodedQuery!!)
        assertEquals(20, asked.queryParameter("peer_id")!!.length)
    }

    /** Like the engine when it's busy: another thread gets to ask before it has answered the first one. */
    private class SlowTorrent(private val torrent: torrent_handle) : torrent_handle(getCPtr(torrent), false) {
        val asked = CountDownLatch(1)

        override fun status(flags: status_flags_t): torrent_status {
            asked.countDown()
            Thread.sleep(300)
            return torrent.status(flags)
        }
    }

    @Test
    fun asksATrackerWhileTheEngineIsBusy() = test {
        val http = useHttps()
        val params = AddTorrentParams.parseMagnetUri("magnet:?xt=urn:btih:${"1".repeat(40)}").apply { savePath = base.path }
        val slow = SlowTorrent(seeder.swig().add_torrent(params.swig(), error_code()))
        val handle = TorrentHandle(slow)
        withContext(Dispatchers.IO) {
            launch { handle.status(true) }
            slow.asked.await()
            val asking = launch { HttpsTrackers(http).follow(listOf(tracker.url("/announce").toString()), seeder, handle) }
            assertNotNull(tracker.takeRequest(5, TimeUnit.SECONDS))
            asking.cancelAndJoin()
        }
    }

    @Test
    fun aTrackersErrorDoesntStopTheDownload() = test {
        useHttps {
            eventListenerFactory { call ->
                check(call.request().url.encodedPath != "/broken")
                EventListener.NONE
            }
        }
        val disc = Random(4).nextBytes(PIECE + 1)
        val magnet = share(mapOf("disc.bin" to disc))
        assertTrue(client.fetchDetails("$magnet&tr=${tracker.url("/broken")}", state))
        client.download(state, folder, placeFiles(client.files(state))).toList()
        assertArrayEquals(disc, File(folder, "disc.bin").readBytes())
    }

    @Test
    fun aHostileTorrentStaysInTheFolder() = test {
        val magnet = share(
            files = mapOf("../../evil1" to "1".toByteArray(), "ok/evil2" to "2".toByteArray()),
            links = mapOf("out" to "../../../outside"),
        )
        assertTrue(client.fetchDetails(magnet, state))
        val files = client.files(state)
        client.download(state, folder, placeFiles(files)).toList()
        val written = File(base, "phone").walkTopDown().filter { it.isFile }.map { it.relativeTo(folder).path }.toList()
        assertEquals(2, written.size)
        assertTrue(written.toString(), written.none { it.startsWith("..") })
        assertFalse(Files.exists(File(folder, "out").toPath(), LinkOption.NOFOLLOW_LINKS))
    }

    @Test
    fun goesOnAfterARestart() = test {
        val disc = Random(2).nextBytes(64 * PIECE)
        val magnet = share(mapOf("disc.bin" to disc), uploadLimit = 512 * 1024)
        assertTrue(client.fetchDetails(magnet, state))
        val paths = placeFiles(client.files(state))
        val before = client.download(state, folder, paths).first { it.doneBytes >= 8 * PIECE }.doneBytes
        client.close()

        shared(magnet).uploadLimit = 0
        client = newClient()
        val downloading = client.download(state, folder, paths).onEach { delay(1) }.toList().filter { it.status == Status.Downloading }
        assertTrue("${downloading.first().doneBytes} < $before", downloading.first().doneBytes >= before)
        assertArrayEquals(disc, File(folder, "disc.bin").readBytes())
    }

    private companion object {
        const val LIBRARY = "libtorrent4j.jni.path"
        const val PIECE = 64 * 1024
    }
}
