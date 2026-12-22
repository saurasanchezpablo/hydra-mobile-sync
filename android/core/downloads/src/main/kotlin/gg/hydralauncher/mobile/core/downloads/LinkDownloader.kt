package gg.hydralauncher.mobile.core.downloads

import gg.hydralauncher.mobile.core.data.local.JsonFile
import gg.hydralauncher.mobile.core.model.DownloadFailure
import gg.hydralauncher.mobile.core.model.Downloader
import gg.hydralauncher.mobile.core.model.GameDownload.Status
import gg.hydralauncher.mobile.core.network.debrid.DebridException
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.BufferedSource

/** The files of a download from links, by the link and their place in it. */
@Serializable
internal data class SavedFiles(val files: Map<String, SavedFile> = emptyMap())

@Serializable
internal data class SavedFile(
    /** In the game's folder. */
    val path: String,
    val size: Long? = null,
    /** How much of it is sure to be on disk. */
    val done: Long = 0,
    val complete: Boolean = false,
)

/**
 * Downloads files from hosters and debrid services, one after the other. How far each one got is
 * kept in a state file, so a pause, a lost connection or a new process only costs the last moments.
 *
 * shortcut: one connection per file, where the desktop uses four; add ranges side by side if a
 * hoster turns out to be slow per connection.
 */
internal class LinkDownloader(
    private val web: Web,
    private val sources: Map<Downloader, LinkSource>,
    /** How long to wait after so many failures in a row. */
    private val pause: (failures: Int) -> Duration = { minOf(1.seconds * (1 shl minOf(it - 1, 4)), 15.seconds) },
) {
    private val client: OkHttpClient = web.client.newBuilder().readTimeout(30, TimeUnit.SECONDS).build()

    /** Downloads what [links] lead to into [folder], until every file is there. */
    fun download(downloader: Downloader, links: List<String>, state: File, folder: File): Flow<DownloadProgress> = flow {
        Session(sources.getValue(downloader), JsonFile(state, SavedFiles.serializer()), folder, this).run(links)
    }

    /** Something this download has to fetch. */
    private class Wanted(val link: String, val path: String?, val file: RemoteFile, val key: String)

    /** The address no longer gives the file. A new one may, or else [failure] is what's wrong. */
    private class AddressRefused(val failure: DownloadFailure) : IOException(failure.name)

    private inner class Session(
        private val source: LinkSource,
        private val state: JsonFile<SavedFiles>,
        private val folder: File,
        private val out: FlowCollector<DownloadProgress>,
    ) {
        private val files = LinkedHashMap(state.read()?.files.orEmpty())
        private val paths = SafePaths().apply { files.values.forEach { file(it.path) } }
        private var wanted = emptyList<Wanted>()

        suspend fun run(links: List<String>) {
            val keys = HashSet<String>()
            wanted = links.distinct().flatMap { link ->
                val found = ask(link) { source.files(link) }
                if (found.isEmpty()) throw DownloadProblem(DownloadFailure.LinkDead, link = link)
                val places = withoutWrapper(found.map { it.path.orEmpty() })
                found.zip(places) { file, place ->
                    var key = if (place.isEmpty()) link else "$link $place"
                    // a folder on the web can have two files with the same name
                    while (!keys.add(key)) key += " (2)"
                    Wanted(link, place.ifEmpty { null }, file, key)
                }
            }
            for (item in wanted) {
                val saved = files[item.key]
                if (saved?.complete != true || folder.inside(saved.path).length() != saved.done) fetch(item)
            }
        }

        /** Asks a hoster or service for as long as it takes. */
        private suspend fun <T> ask(link: String, question: suspend () -> T): T {
            var failures = 0
            var wait = FIRST_POLL
            while (true) {
                try {
                    return question()
                } catch (notReady: NotReady) {
                    failures = 0
                    out.emit(DownloadProgress(Status.Preparing, fraction = notReady.progress))
                    delay(wait)
                    wait = minOf(wait * 1.5, LAST_POLL)
                } catch (refusal: DebridException) {
                    throw DownloadProblem(refusal.failure, cause = refusal, link = link)
                } catch (problem: DownloadProblem) {
                    throw DownloadProblem(problem.failure, problem.missingBytes, problem, link)
                } catch (_: SerializationException) {
                    // not as the cause: its message quotes the answer, which can hold a direct link
                    throw DownloadProblem(DownloadFailure.LinkRefused, link = link)
                } catch (error: IOException) {
                    if (++failures > MAX_FAILURES) throw DownloadProblem(DownloadFailure.Connection, cause = error, link = link)
                    delay(pause(failures))
                }
            }
        }

        private suspend fun fetch(item: Wanted) {
            var address: FileAddress? = null
            var isNew = false
            var failures = 0
            while (true) {
                val before = files[item.key]?.done ?: 0
                val current = address ?: ask(item.link, item.file.address).also { address = it }
                try {
                    transfer(item, current)
                    return
                } catch (problem: DownloadProblem) {
                    throw problem
                } catch (error: IOException) {
                    if (error is AddressRefused) {
                        if (isNew) throw DownloadProblem(error.failure, cause = error, link = item.link)
                        isNew = true
                        address = null
                    } else {
                        val gotFurther = (files[item.key]?.done ?: 0) > before
                        // the new one worked, so it may run out in its turn
                        if (gotFurther) isNew = false
                        failures = if (gotFurther) 1 else failures + 1
                        if (failures > MAX_FAILURES) throw DownloadProblem(DownloadFailure.Connection, cause = error, link = item.link)
                        progress(speed = 0)
                        delay(pause(failures))
                    }
                }
            }
        }

        private suspend fun transfer(item: Wanted, address: FileAddress) {
            val onDisk = files[item.key]?.let { folder.inside(it.path).length() } ?: 0
            val done = files[item.key]?.done?.takeIf { it <= onDisk } ?: 0
            // the last part is asked for again, to see that it's still the same file
            val from = (done - OVERLAP).coerceAtLeast(0)
            val request = Request.Builder().url(address.url).headers(address.headers)
                .header("User-Agent", web.userAgent())
                .header("Accept-Encoding", "identity")
                .apply { if (done > 0) header("Range", "bytes=$from-") }
                .build()
            client.newCall(request).answer { response ->
                when (response.code) {
                    200, 206 -> Unit
                    404, 410 -> throw AddressRefused(DownloadFailure.LinkDead)
                    416 -> startOver(item)
                    in 400..428 -> throw AddressRefused(DownloadFailure.LinkRefused)
                    else -> throw IOException("${response.request.url.host} answered ${response.code}")
                }
                val size = response.fullSize(from)
                val saved = describe(item, address, response, size)
                val body = response.body.source()
                val file = folder.inside(saved.path)
                // a server that can't continue sends the whole file again
                val continues = response.code == 206
                if (continues) {
                    val isSame = response.startsAt(from) && (size == null || saved.size == null || size == saved.size) && body.repeats(file, from, done)
                    if (!isSame) startOver(item)
                }
                // without a length, a file that's cut off looks like a whole one: go by what was said before
                files[item.key] = saved.copy(size = size ?: saved.size ?: item.file.size, done = if (continues) done else 0)
                requireSpace()
                write(item, body, file)
            }
        }

        /** What's there isn't what the server has. */
        private fun startOver(item: Wanted): Nothing {
            files[item.key]?.let { files[item.key] = it.copy(size = null, done = 0, complete = false) }
            throw IOException("The file has changed")
        }

        /** Where the file goes. Decided once: the next address can come with another name. */
        private fun describe(item: Wanted, address: FileAddress, response: Response, size: Long?): SavedFile {
            val known = files[item.key]
            val name = known?.path ?: item.path ?: address.name
                ?: dispositionName(response.header("Content-Disposition"))
                // some hosters' links carry it, for people to read
                ?: item.link.toHttpUrlOrNull()?.fragment?.takeIf { '.' in it }
                ?: response.request.url.pathSegments.lastOrNull { '.' in it }
                ?: "download"
            val isPage = response.body.contentType()?.subtype == "html" && !name.substringAfterLast('.').startsWith("htm", ignoreCase = true)
            // a page that explains why not, or a different file than promised
            if (isPage || (size != null && item.file.size != null && size != item.file.size)) throw AddressRefused(DownloadFailure.LinkRefused)
            return known ?: SavedFile(paths.file(name) ?: paths.file("download")!!)
        }

        private suspend fun write(item: Wanted, body: BufferedSource, file: File) {
            var saved = files.getValue(item.key)
            onDisk { file.parentFile?.mkdirs() }
            onDisk { RandomAccessFile(file, "rw") }.use { output ->
                onDisk {
                    output.setLength(saved.done)
                    output.seek(saved.done)
                }
                fun checkpoint(complete: Boolean = false) = onDisk {
                    output.fd.sync()
                    saved = saved.copy(done = output.filePointer, complete = complete)
                    files[item.key] = saved
                    state.write(SavedFiles(files))
                }
                var isComplete = false
                try {
                    val buffer = ByteArray(BUFFER)
                    var lastSaved = TimeSource.Monotonic.markNow()
                    var lastShown = lastSaved
                    var sinceShown = 0L
                    progress(speed = 0)
                    while (true) {
                        val count = body.read(buffer)
                        if (count < 0) break
                        onDisk { output.write(buffer, 0, count) }
                        sinceShown += count
                        val isDue = lastSaved.elapsedNow() >= SAVE_EVERY
                        if (isDue) {
                            checkpoint()
                            lastSaved = TimeSource.Monotonic.markNow()
                        }
                        val elapsed = lastShown.elapsedNow()
                        if (elapsed >= 1.seconds || isDue) {
                            files[item.key] = saved.copy(done = output.filePointer)
                            progress(speed = sinceShown * 1000 / elapsed.inWholeMilliseconds.coerceAtLeast(1), saved = isDue)
                            lastShown = TimeSource.Monotonic.markNow()
                            sinceShown = 0
                        }
                    }
                    val size = saved.size
                    if (size != null && output.filePointer != size) throw IOException("Got ${output.filePointer} of $size bytes")
                    isComplete = true
                } finally {
                    checkpoint(isComplete)
                }
                progress(speed = 0, saved = true)
            }
        }

        /** What the server or service said, or else as big as the biggest: parts mostly are. */
        private fun size(item: Wanted): Long = knownSize(item) ?: wanted.maxOf { knownSize(it) ?: 0 }

        private fun knownSize(item: Wanted): Long? = files[item.key]?.size ?: item.file.size

        private fun done(): Long = wanted.sumOf { files[it.key]?.done ?: 0 }

        private suspend fun progress(speed: Long, saved: Boolean = false) =
            out.emit(DownloadProgress(Status.Downloading, done(), wanted.sumOf(::size), speed, saved = saved))

        /** Room for what's left, and again for what comes out of the archives, which are still there then. */
        private fun requireSpace() {
            val names = wanted.associateWith { files[it.key]?.path ?: it.path }
            val archives = archiveSets(names.values.filterNotNull().filter { '/' !in it }).flatten().toSet()
            val packed = names.filterValues { if (it == null) archives.isNotEmpty() else it in archives }.keys
            folder.requireSpace(wanted.sumOf(::size) - done() + packed.sumOf(::size))
        }

        /** Tells trouble with the phone's storage from trouble with the network. */
        private inline fun <T> onDisk(block: () -> T): T = try {
            block()
        } catch (error: IOException) {
            folder.requireSpace(0)
            throw DownloadProblem(DownloadFailure.Storage, cause = error)
        }
    }

    private companion object {
        const val OVERLAP = 64L * 1024
        const val BUFFER = 128 * 1024
        const val MAX_FAILURES = 10
        val SAVE_EVERY = 5.seconds
        val FIRST_POLL = 2.seconds
        val LAST_POLL = 1.minutes
    }
}

/** The size of the whole file, if the server says. [from] is where this answer was asked to start. */
private fun Response.fullSize(from: Long): Long? {
    val length = body.contentLength().takeIf { it >= 0 }
    return if (code == 206) header("Content-Range")?.substringAfterLast('/')?.toLongOrNull() ?: length?.plus(from) else length
}

private fun Response.startsAt(from: Long): Boolean =
    header("Content-Range")?.substringAfter("bytes ")?.substringBefore('-')?.trim()?.toLongOrNull() == from

/** Reads what's already in [file] from [from] to [to] once more, and says whether it's the same. */
private fun BufferedSource.repeats(file: File, from: Long, to: Long): Boolean {
    val old = ByteArray((to - from).toInt())
    if (old.isEmpty()) return true
    RandomAccessFile(file, "r").use {
        it.seek(from)
        it.readFully(old)
    }
    return readByteArray(old.size.toLong()).contentEquals(old)
}
