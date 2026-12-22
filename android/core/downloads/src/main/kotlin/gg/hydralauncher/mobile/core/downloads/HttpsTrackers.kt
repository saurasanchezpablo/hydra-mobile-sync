package gg.hydralauncher.mobile.core.downloads

import android.util.Log
import java.io.IOException
import java.net.InetAddress
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resumeWithException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Buffer
import okio.ByteString
import org.libtorrent4j.SessionManager
import org.libtorrent4j.TcpEndpoint
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.swig.protocol_version
import org.libtorrent4j.swig.settings_pack

/**
 * Asks https trackers who shares a torrent, for the engine. It can't do so itself: it looks for the
 * certificates to trust in a folder of the machine it was built on, and its OpenSSL ignores
 * `SSL_CERT_FILE` in an app, because Android starts every app with `AT_SECURE` set.
 */
internal class HttpsTrackers(client: OkHttpClient) {

    // without the app's interceptors: trackers get to see the engine's name, as they do over http
    private val client = client.newBuilder().apply { interceptors().clear() }.build()

    /** Asks those of [trackers] that are https now, and again as often as each one says. */
    suspend fun follow(trackers: List<String>, session: SessionManager, torrent: TorrentHandle) = coroutineScope {
        val fingerprint = session.setting(settings_pack.string_types.peer_fingerprint)
        val peerId = fingerprint + List(PEER_ID_LENGTH - fingerprint.length) { ('0'..'9').random() }.joinToString("")
        trackers.mapNotNull { it.toHttpUrlOrNull() }.filter { it.isHttps }.distinct().take(MAX_TRACKERS).forEach { tracker ->
            launch {
                var isFirst = true
                var failures = 0
                while (true) {
                    val wait = try {
                        ask(tracker, session, torrent, peerId, isFirst).also {
                            isFirst = false
                            failures = 0
                        }
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (error: Exception) {
                        // only the host: a private tracker's address has the user's key in it
                        Log.w(TAG, "Tracker ${tracker.host} failed: $error")
                        trackerRetry(++failures)
                    }
                    delay(wait)
                }
            }
        }
    }

    /** Returns when to ask again. */
    private suspend fun ask(tracker: HttpUrl, session: SessionManager, torrent: TorrentHandle, peerId: String, isFirst: Boolean): Duration {
        // without true it can be null while another thread is asking
        val status = torrent.status(true)
        // nobody knows how much is left before the details are there, but 0 would mean it has everything
        val left = if (status.hasMetadata()) status.totalWanted() - status.totalWantedDone() else 1
        val hashes = torrent.swig().info_hashes()
        val hash = if (hashes.has_v1()) hashes.get(protocol_version.V1) else hashes.get_best()
        val url = tracker.newBuilder()
            .addEncodedQueryParameter("info_hash", hash.to_hex().chunked(2).joinToString("") { "%$it" })
            .addQueryParameter("peer_id", peerId)
            .addQueryParameter("port", session.swig().listen_port().toString())
            .addQueryParameter("uploaded", status.totalPayloadUpload().toString())
            .addQueryParameter("downloaded", status.totalPayloadDownload().toString())
            .addQueryParameter("left", left.toString())
            .addQueryParameter("compact", "1")
            .addQueryParameter("numwant", MAX_PEERS.toString())
            .apply { if (isFirst) addQueryParameter("event", "started") }
            .build()
        val request = Request.Builder().url(url).header("User-Agent", session.setting(settings_pack.string_types.user_agent)).build()
        val answer = client.newCall(request).body().trackerAnswer()
        Log.i(TAG, "Tracker ${tracker.host} gave ${answer.peers.size} addresses")
        answer.peers.forEach { (address, port) -> torrent.swig().connect_peer(TcpEndpoint(address, port).swig()) }
        return answer.interval
    }

    private fun SessionManager.setting(name: settings_pack.string_types): String = settings().getString(name.swigValue())

    private suspend fun Call.body(): Buffer = suspendCancellableCoroutine { waiting ->
        waiting.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = waiting.resumeWithException(e)
            override fun onResponse(call: Call, response: Response) = waiting.resumeWith(
                runCatching {
                    response.use {
                        if (!it.isSuccessful) throw IOException("The tracker answered ${it.code}")
                        val body = it.body.source()
                        body.request(MAX_ANSWER_BYTES)
                        Buffer().apply { write(body.buffer, minOf(body.buffer.size, MAX_ANSWER_BYTES)) }
                    }
                },
            )
        })
    }

    private companion object {
        const val TAG = "Downloads"
        const val PEER_ID_LENGTH = 20
        const val MAX_TRACKERS = 20
        const val MAX_ANSWER_BYTES = 256L * 1024
    }
}

private const val MAX_PEERS = 200
private const val MAX_DEPTH = 8

/** How long to leave a tracker alone after it failed [failures] times in a row: a minute, then twice as long each time. */
internal fun trackerRetry(failures: Int): Duration = (1.minutes * (1 shl (failures - 1).coerceIn(0, 5))).coerceAtMost(30.minutes)

internal class TrackerAnswer(
    /** Addresses and ports. */
    val peers: List<Pair<String, Int>>,
    val interval: Duration,
)

/** Reads what a tracker says. Anyone can run one, so it may be anything. */
@Throws(IOException::class)
internal fun Buffer.trackerAnswer(): TrackerAnswer {
    val answer = try {
        bencoded(MAX_DEPTH) as? Map<*, *>
    } catch (error: RuntimeException) {
        throw IOException("Not a tracker's answer", error)
    } ?: throw IOException("Not a tracker's answer")
    // not its reason, which ends up in the log: it can repeat the user's key
    if ("failure reason" in answer) throw IOException("The tracker refused")
    val peers = (answer["peers"] as? ByteString).peers(addressBytes = 4) + (answer["peers6"] as? ByteString).peers(addressBytes = 16)
    val seconds = answer["interval"] as? Long ?: 1800
    return TrackerAnswer(peers.take(MAX_PEERS), seconds.coerceIn(60, 7200).seconds)
}

/** Addresses of [addressBytes] each, followed by two bytes for the port. */
private fun ByteString?.peers(addressBytes: Int): List<Pair<String, Int>> = this?.toByteArray()?.toList().orEmpty()
    .chunked(addressBytes + 2)
    .filter { it.size == addressBytes + 2 }
    .map { InetAddress.getByAddress(it.take(addressBytes).toByteArray()).hostAddress!! to (it[addressBytes].toUByte().toInt() shl 8 or it[addressBytes + 1].toUByte().toInt()) }
    .filter { (_, port) -> port != 0 }

/** The next value: a number, a list, a dictionary, or a string of bytes. */
private fun Buffer.bencoded(depth: Int): Any {
    require(depth > 0)
    fun number(end: Char) = readUtf8(indexOf(end.code.toByte())).toLong().also { skip(1) }
    fun <T> untilEnd(read: () -> T) = buildList { while (this@bencoded[0] != 'e'.code.toByte()) add(read()) }.also { skip(1) }
    return when (this[0].toInt().toChar()) {
        'i' -> skip(1).let { number(end = 'e') }
        'l' -> skip(1).let { untilEnd { bencoded(depth - 1) } }
        'd' -> skip(1).let { untilEnd { (bencoded(depth - 1) as ByteString).utf8() to bencoded(depth - 1) }.toMap() }
        else -> readByteString(number(end = ':'))
    }
}
