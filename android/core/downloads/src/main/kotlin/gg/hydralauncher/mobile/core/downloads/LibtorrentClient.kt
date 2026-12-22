package gg.hydralauncher.mobile.core.downloads

import gg.hydralauncher.mobile.core.data.local.replaceWith
import gg.hydralauncher.mobile.core.model.DownloadFailure
import gg.hydralauncher.mobile.core.model.GameDownload.Status
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import org.libtorrent4j.AddTorrentParams
import org.libtorrent4j.AlertListener
import org.libtorrent4j.FileStorage
import org.libtorrent4j.Priority
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.TorrentStatus
import org.libtorrent4j.Vectors
import org.libtorrent4j.alerts.Alert
import org.libtorrent4j.alerts.AlertType
import org.libtorrent4j.alerts.SaveResumeDataAlert
import org.libtorrent4j.alerts.TorrentAlert
import org.libtorrent4j.swig.byte_vector
import org.libtorrent4j.swig.error_code
import org.libtorrent4j.swig.int_string_map
import org.libtorrent4j.swig.libtorrent
import org.libtorrent4j.swig.torrent_flags_t

/** The state files are libtorrent's resume data, with the torrent's description inside. */
@Singleton
internal class LibtorrentClient(private val httpsTrackers: HttpsTrackers, private val settings: SettingsPack.() -> Unit) : TorrentClient {

    @Inject
    constructor(client: OkHttpClient) : this(HttpsTrackers(client), settings = {})

    private var running: SessionManager? = null

    override suspend fun fetchDetails(magnet: String, state: File): Boolean = withContext(Dispatchers.IO) {
        val params = try {
            AddTorrentParams.parseMagnetUri(magnet)
        } catch (error: IllegalArgumentException) {
            throw DownloadProblem(DownloadFailure.Torrent, cause = error)
        }
        // no file is chosen yet, so nothing is written there
        params.savePath = state.parent
        params.flags = TorrentFlags.UPLOAD_MODE.or_(TorrentFlags.DEFAULT_DONT_DOWNLOAD)
        withTorrent(params) { handle ->
            withTimeoutOrNull(DETAILS_TIMEOUT_MS) {
                // without true it can be null while another thread is asking
                while (!handle.status(true).hasMetadata()) delay(POLL_MS)
            } != null && save(handle, state)
        }
    }

    override fun files(state: File): List<TorrentFile> {
        // read on its own: the description inside resume data is freed as soon as that is
        val files = try {
            TorrentInfo(state.readBytes()).files()
        } catch (error: IllegalArgumentException) {
            throw DownloadProblem(DownloadFailure.Torrent, cause = error)
        }
        return List(files.numFiles()) { index ->
            val isLink = files.fileFlags(index).and_(FileStorage.FLAG_SYMLINK).non_zero()
            TorrentFile(files.filePath(index).replace('\\', '/'), files.fileSize(index), isData = !isLink && !files.padFileAt(index))
        }
    }

    override fun download(state: File, folder: File, paths: List<String?>): Flow<DownloadProgress> = flow {
        val params = read(state)
        params.savePath = folder.path
        params.flags = torrent_flags_t()
        params.filePriorities(paths.map { if (it == null) Priority.IGNORE else Priority.DEFAULT }.toTypedArray())
        params.swig().set_piece_priorities(byte_vector())
        params.swig().set_renamed_files(int_string_map().apply { paths.forEachIndexed { index, path -> if (path != null) put(index, path) } })
        withTorrent(params) { handle ->
            try {
                var savedAt = System.nanoTime()
                while (true) {
                    val status = handle.status(true)
                    status.requireNoError(folder)
                    val checking = status.state() in CheckingStates
                    val finished = status.isFinished && !checking
                    val due = System.nanoTime() - savedAt > SAVE_EVERY_NS
                    val saved = (finished || due) && save(handle, state)
                    if (saved) savedAt = System.nanoTime()
                    emit(
                        DownloadProgress(
                            status = if (checking) Status.Checking else Status.Downloading,
                            doneBytes = status.totalWantedDone(),
                            totalBytes = status.totalWanted(),
                            bytesPerSecond = status.downloadPayloadRate().toLong(),
                            saved = saved,
                        ),
                    )
                    if (finished) break
                    delay(PROGRESS_MS)
                }
            } finally {
                withContext(NonCancellable) { save(handle, state) }
            }
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun close() = withContext(Dispatchers.IO) {
        running?.stop()
        running = null
    }

    private fun session(): SessionManager = running ?: SessionManager().also {
        val pack = SettingsPack().apply { maxMetadataSize = MAX_DETAILS_BYTES }.apply(settings)
        // plain file access: memory-mapped files turn a full disk into a crash, and take over the
        // signals Java needs for itself
        it.start(SessionParams(pack).apply { setPosixDiskIO() })
        running = it
    }

    /** Adds the torrent for as long as [block] runs. */
    private suspend fun <T> withTorrent(params: AddTorrentParams, block: suspend (TorrentHandle) -> T): T = coroutineScope {
        val session = session()
        val trackers = params.trackers
        val error = error_code()
        val handle = TorrentHandle(session.swig().add_torrent(params.swig(), error))
        if (error.failed()) throw DownloadProblem(DownloadFailure.Torrent, cause = IOException(error.message()))
        val search = launch {
            launch { httpsTrackers.follow(trackers, session, handle) }
            // the engine asks the DHT when a torrent is added, and then not for 15 minutes; this soon
            // after the start there was nobody to ask yet
            while (session.dhtNodes() == 0L) delay(POLL_MS)
            handle.forceDHTAnnounce()
        }
        try {
            block(handle)
        } finally {
            withContext(NonCancellable) { search.cancelAndJoin() }
            session.remove(handle)
        }
    }

    private fun read(state: File): AddTorrentParams {
        val error = error_code()
        val params = libtorrent.read_resume_data_ex(Vectors.bytes2byte_vector(state.readBytes()), error)
        if (error.failed()) throw DownloadProblem(DownloadFailure.Torrent, cause = IOException(error.message()))
        return AddTorrentParams(params)
    }

    /** Writes the torrent's state once the data it speaks of is on disk; false when that failed. */
    private suspend fun save(handle: TorrentHandle, state: File): Boolean {
        val session = running ?: return false
        val answer = CompletableDeferred<ByteArray?>()
        val listener = object : AlertListener {
            override fun types() = intArrayOf(AlertType.SAVE_RESUME_DATA.swig(), AlertType.SAVE_RESUME_DATA_FAILED.swig())
            override fun alert(alert: Alert<*>) {
                if ((alert as TorrentAlert<*>).handle() == handle) {
                    answer.complete((alert as? SaveResumeDataAlert)?.let { AddTorrentParams.writeResumeDataBuf(it.params()) })
                }
            }
        }
        session.addListener(listener)
        try {
            handle.saveResumeData(TorrentHandle.SAVE_INFO_DICT.or_(TorrentHandle.FLUSH_DISK_CACHE))
            val data = withTimeoutOrNull(SAVE_TIMEOUT_MS) { answer.await() } ?: return false
            state.replaceWith(data)
            return true
        } finally {
            session.removeListener(listener)
        }
    }

    private fun TorrentStatus.requireNoError(folder: File) {
        val error = errorCode()
        if (!error.isError) return
        val cause = IOException(error.message)
        if (error.value == ENOSPC) throw DownloadProblem(DownloadFailure.NoSpace, missingSpace(totalWanted() - totalWantedDone(), folder.usableSpace), cause)
        throw DownloadProblem(DownloadFailure.Storage, cause = cause)
    }

    private companion object {
        val CheckingStates = setOf(TorrentStatus.State.CHECKING_FILES, TorrentStatus.State.CHECKING_RESUME_DATA)

        const val DETAILS_TIMEOUT_MS = 180_000L
        const val POLL_MS = 250L
        const val PROGRESS_MS = 1_000L
        const val SAVE_EVERY_NS = 30_000_000_000L
        const val SAVE_TIMEOUT_MS = 15_000L
        const val MAX_DETAILS_BYTES = 16 * 1024 * 1024

        /** "No space left on device". */
        const val ENOSPC = 28
    }
}
