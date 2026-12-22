package gg.hydralauncher.mobile.core.downloads

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.Process
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import gg.hydralauncher.mobile.core.data.di.ApplicationScope
import gg.hydralauncher.mobile.core.data.local.JsonFile
import gg.hydralauncher.mobile.core.data.repository.DownloadsRepository
import gg.hydralauncher.mobile.core.data.repository.NetworkMonitor
import gg.hydralauncher.mobile.core.downloads.DownloadRecord.Step
import gg.hydralauncher.mobile.core.model.DownloadFailure
import gg.hydralauncher.mobile.core.model.DownloadOption
import gg.hydralauncher.mobile.core.model.DownloadWay
import gg.hydralauncher.mobile.core.model.Downloader
import gg.hydralauncher.mobile.core.model.GameDownload
import gg.hydralauncher.mobile.core.model.GameDownload.Status
import gg.hydralauncher.mobile.core.model.StartDownloadResult
import java.io.File
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** What keeps [DownloadQueue.run] going while the app isn't on screen, and tells the user how it went. */
internal interface DownloadHost {
    /** Does nothing when it's going already, unless the networks it may use changed. */
    fun start(mobileData: Boolean, networksChanged: Boolean = false)

    fun finished(download: GameDownload)

    fun removed(id: String)
}

/**
 * The downloads and the one place that works on them: [run] takes them one by one through
 * [Step.Download] and [Step.Unpack]. Every change is saved, so a new process carries on where the
 * last one stopped.
 */
@Singleton
internal class DownloadQueue(
    /** The public folder the games go to. */
    private val root: File,
    /** Private: the queue, and the state of each download. */
    private val stateFolder: File,
    override val supported: Boolean,
    private val torrents: TorrentClient,
    private val links: LinkDownloader,
    private val unpacker: Unpacker,
    private val host: DownloadHost,
    network: NetworkMonitor,
    private val scope: CoroutineScope,
) : DownloadsRepository {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        torrents: TorrentClient,
        links: LinkDownloader,
        unpacker: Unpacker,
        host: DownloadHost,
        network: NetworkMonitor,
        @ApplicationScope scope: CoroutineScope,
    ) : this(
        root = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), FOLDER),
        stateFolder = File(context.filesDir, "downloads"),
        // the torrent engine is only packed for arm64, and doesn't load before Android 9
        supported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && Process.is64Bit() && "arm64-v8a" in Build.SUPPORTED_64_BIT_ABIS,
        torrents, links, unpacker, host, network, scope,
    )

    private data class Activity(val id: String, val status: Status, val progress: Float? = null, val bytes: Long = 0, val speed: Long = 0)

    private data class Work(val id: String, val step: Step, val allowed: Boolean)

    private val file = JsonFile(File(stateFolder, "queue.json"), SavedQueue.serializer())

    /** Null until read from disk. */
    private val saved = MutableStateFlow<SavedQueue?>(null)

    /** The download being worked on. */
    private val activity = MutableStateFlow<Activity?>(null)

    private val running = Mutex()
    private val starting = Mutex()

    private val networkAllowed: Flow<Boolean> = combine(saved, network.isOnline, network.unmetered) { queue, online, unmetered ->
        online && (unmetered || queue?.mobileData == true)
    }

    private val nextWork: Flow<Work?> = combine(saved.filterNotNull(), networkAllowed) { queue, allowed ->
        queue.next()?.let { Work(it.id, it.step, allowed || it.step == Step.Unpack) }
    }.distinctUntilChanged()

    override val mobileDataAllowed: StateFlow<Boolean> =
        saved.map { it?.mobileData == true }.stateIn(scope, SharingStarted.Eagerly, false)

    override val downloads: StateFlow<List<GameDownload>> = combine(saved, activity, networkAllowed) { queue, activity, allowed ->
        val next = queue?.next()?.id
        queue?.downloads.orEmpty().filterNot { it.deleting }
            .sortedWith(compareBy<DownloadRecord> { if (it.isPending) 0 else if (it.step != Step.Done) 1 else 2 }.thenBy { it.queuedAt })
            .map { it.toModel(activity, waiting = it.id == next && !allowed) }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** True while there's something to do, or it isn't known yet. */
    val hasWork: Boolean get() = saved.value?.next() != null || saved.value == null

    init {
        scope.launch(Dispatchers.IO) {
            val queue = file.read() ?: SavedQueue()
            saved.value = queue
            queue.downloads.filter { it.deleting }.forEach { launch { deleteFiles(it) } }
            saved.collect { latest ->
                if (latest == null) return@collect
                try {
                    file.write(latest)
                } catch (error: IOException) {
                    // a full disk, for example: the next change tries again
                    Log.w(TAG, "Couldn't save the queue", error)
                }
            }
        }
    }

    /** Works until nothing is left to do. While no allowed network is there, it waits. */
    suspend fun run() = running.withLock {
        withContext(Dispatchers.IO) {
            while (true) {
                val work = nextWork.first { it == null || it.allowed } ?: break
                coroutineScope {
                    val job = launch { work(work) }
                    // paused, deleted, or off the allowed network
                    val watcher = launch {
                        nextWork.first { it != work }
                        job.cancel()
                    }
                    job.join()
                    watcher.cancel()
                }
            }
        }
    }

    override suspend fun setMobileDataAllowed(allowed: Boolean) {
        change { it.copy(mobileData = allowed) }
        if (hasWork) host.start(allowed, networksChanged = true)
    }

    override suspend fun start(
        gameId: String,
        gameTitle: String,
        coverUrl: String?,
        option: DownloadOption,
        way: DownloadWay,
    ): StartDownloadResult = withContext(Dispatchers.IO) {
        // one at a time: two quick taps would both find the download missing and the folder free
        starting.withLock {
            val linkIds = way.links.map(::linkId)
            val same = saved.filterNotNull().first().downloads.filter {
                (it.optionId != null && it.optionId == option.id) || linkId(it.link) == linkIds.first()
            }
            val replaceable = same.filter {
                val isAnotherWay = it.downloader != way.downloader || it.links.map(::linkId) != linkIds
                // the rest of what can go wrong while unpacking leaves a good archive
                val isWorthless = it.failure == DownloadFailure.BadArchive || (it.failure != null && it.step == Step.Download)
                isWorthless && isAnotherWay
            }
            if (same.size > replaceable.size) return@withLock StartDownloadResult.AlreadyAdded
            root.mkdirs()
            // the exact size, with room to unpack, is checked once it's known what's in it
            val missing = missingSpace(option.sizeBytes ?: 0, root.usableSpace + replaceable.sumOf { it.doneBytes })
            if (root.isDirectory && missing > 0) return@withLock StartDownloadResult.NoSpace(missing)
            replaceable.forEach { delete(it.id) }
            val record = DownloadRecord(
                id = UUID.randomUUID().toString(),
                gameId = gameId,
                gameTitle = gameTitle,
                coverUrl = coverUrl,
                optionTitle = option.title,
                optionId = option.id.ifEmpty { null },
                link = way.links.first(),
                otherLinks = way.links.drop(1),
                downloader = way.downloader,
                folder = freeFolder(gameTitle, saved.filterNotNull().first()),
                queuedAt = System.currentTimeMillis(),
            )
            change { it.copy(downloads = it.downloads + record) }
            startHost()
            StartDownloadResult.Started
        }
    }

    override suspend fun pause(id: String) = change(id) { it.copy(paused = true) }

    override suspend fun resume(id: String) {
        change(id) { it.copy(paused = false, failure = null, missingBytes = 0, failedLink = null, preparingSince = 0, queuedAt = System.currentTimeMillis()) }
        host.removed(id)
        startHost()
    }

    override suspend fun delete(id: String) {
        change(id) { it.copy(deleting = true) }
        host.removed(id)
        val record = saved.value?.downloads?.firstOrNull { it.id == id } ?: return
        scope.launch(Dispatchers.IO) { deleteFiles(record) }.join()
    }

    override suspend fun resumeQueue() {
        saved.filterNotNull().first()
        if (hasWork) startHost()
    }

    private fun startHost() = host.start(saved.value?.mobileData == true)

    private suspend fun deleteFiles(record: DownloadRecord) {
        activity.first { it?.id != record.id }
        deleteTree(File(root, record.folder))
        deleteTree(unpackFolder(record.id))
        deleteStates(record.id)
        change { queue -> queue.copy(downloads = queue.downloads.filterNot { it.id == record.id }) }
    }

    private suspend fun work(work: Work) {
        val record = saved.value?.downloads?.firstOrNull { it.id == work.id } ?: return
        try {
            when {
                work.step != Step.Download -> unpack(record)
                record.downloader == Downloader.Torrent -> downloadTorrent(record)
                else -> downloadLinks(record)
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            Log.w(TAG, "${record.step} failed", error)
            val problem = error as? DownloadProblem ?: when {
                error is IOException -> DownloadProblem(DownloadFailure.Storage)
                record.step != Step.Download -> DownloadProblem(DownloadFailure.BadArchive)
                record.downloader == Downloader.Torrent -> DownloadProblem(DownloadFailure.Torrent)
                else -> DownloadProblem(DownloadFailure.LinkRefused, link = record.link)
            }
            // a magnet link says nothing to a person
            val link = problem.link?.takeIf { it.startsWith("http") }
            change(record.id) { it.copy(failure = problem.failure, missingBytes = problem.missingBytes, failedLink = link) }
        } finally {
            activity.value = null
        }
        saved.value?.downloads?.firstOrNull { it.id == record.id }
            ?.takeIf { it.step == Step.Done || it.failure != null }
            ?.let { host.finished(it.toModel(activity = null, waiting = false)) }
    }

    private suspend fun downloadTorrent(record: DownloadRecord) = try {
        val state = torrentState(record.id)
        if (!state.isFile) {
            activity.value = Activity(record.id, Status.FetchingDetails)
            if (!torrents.fetchDetails(record.link, state)) throw DownloadProblem(DownloadFailure.NoPeers)
        }
        activity.value = Activity(record.id, Status.Checking)
        val files = torrents.files(state)
        val paths = placeFiles(files)
        val sizes = paths.zip(files) { path, file -> path?.let { it to file.size } }.filterNotNull().toMap()
        if (sizes.isEmpty()) throw DownloadProblem(DownloadFailure.Torrent)
        val total = sizes.values.sum()
        val folder = gameFolder(record)
        // what comes out of an archive takes at least as much again, while the archive is still there
        val archives = archiveSets(sizes.keys.filter { '/' !in it }).flatten()
        folder.requireSpace(total - record.doneBytes + archives.sumOf(sizes::getValue))
        change(record.id) { it.copy(totalBytes = total) }

        torrents.download(state, folder, paths).collect { show(record.id, it) }
        change(record.id) { it.copy(step = Step.Unpack, doneBytes = total) }
    } finally {
        // right away: while the queue waits for a network, nothing may go over the one it can't use
        withContext(NonCancellable) { torrents.close() }
    }

    private suspend fun downloadLinks(record: DownloadRecord) {
        activity.value = Activity(record.id, Status.Preparing)
        val turn = TimeSource.Monotonic.markNow()
        var since = record.preparingSince
        links.download(record.downloader, record.links, linkState(record.id), gameFolder(record)).collect { progress ->
            show(record.id, progress)
            if (progress.status != Status.Preparing) {
                since = 0
                change(record.id) { it.copy(preparingSince = 0, totalBytes = progress.totalBytes) }
                return@collect
            }
            val now = System.currentTimeMillis()
            if (since == 0L) {
                since = now
                change(record.id) { it.copy(preparingSince = now) }
            }
            if (now - since > PREPARING_LIMIT.inWholeMilliseconds) throw DownloadProblem(DownloadFailure.StillPreparing)
            // the others don't have to wait for that
            val hasOthers = saved.value?.downloads.orEmpty().any { it.isPending && it.id != record.id }
            if (hasOthers && turn.elapsedNow() > PREPARING_TURN) change(record.id) { it.copy(queuedAt = now) }
        }
        change(record.id) { it.copy(step = Step.Unpack, doneBytes = it.totalBytes) }
    }

    private suspend fun show(id: String, progress: DownloadProgress) {
        activity.value = Activity(id, progress.status, progress.fraction, progress.doneBytes, progress.bytesPerSecond)
        if (progress.saved) change(id) { it.copy(doneBytes = progress.doneBytes) }
    }

    private fun gameFolder(record: DownloadRecord): File =
        File(root, record.folder).also { if (!it.isDirectory && !it.mkdirs()) throw DownloadProblem(DownloadFailure.Storage) }

    /** Unpacks the archives next to each other in the game's folder, and then the ones that came out of them. */
    private suspend fun unpack(record: DownloadRecord) {
        activity.value = Activity(record.id, Status.Unpacking)
        val folder = File(root, record.folder)
        val unfinished = File(unpackFolder(record.id), "unfinished")
        val unpacked = File(unpackFolder(record.id), "unpacked")
        // the last process stopped after unpacking an archive, before its files were in place
        if (unpacked.isDirectory) moveInto(unpacked, folder)
        repeat(UNPACK_ROUNDS) { round ->
            val names = record.archives.getOrNull(round)
                ?: findArchives(folder, unpackedBefore = round > 0)
                    .also { change(record.id) { saved -> saved.copy(archives = saved.archives + listOf(it)) } }
            val archives = archiveSets(names.filter { File(folder, it).isFile })
            archives.forEachIndexed { index, volumeNames ->
                val volumes = volumeNames.map { File(folder, it) }
                val size = volumes.sumOf { it.length() }.coerceAtLeast(1)
                deleteTree(unfinished)
                if (!unfinished.mkdirs()) throw DownloadProblem(DownloadFailure.Storage)
                try {
                    unpacker.unpack(volumes, unfinished) { read ->
                        val percent = (read * 100 / size).coerceIn(0, 100).toInt()
                        activity.value = Activity(record.id, Status.Unpacking, (index + percent / 100f) / archives.size)
                    }
                } catch (error: IOException) {
                    deleteTree(unpackFolder(record.id))
                    throw error
                }
                if (!unfinished.renameTo(unpacked)) throw DownloadProblem(DownloadFailure.Storage)
                volumes.forEach { it.delete() }
                moveInto(unpacked, folder)
            }
        }
        deleteTree(unpackFolder(record.id))
        deleteStates(record.id)
        change(record.id) { it.copy(step = Step.Done) }
    }

    /**
     * The archives at the top of [folder]. After unpacking, a program in any subfolder means that the
     * whole game came out, and the rest stays packed. Not before: a download can have extras like
     * `_Redist/setup.exe` next to the packed game.
     */
    private fun findArchives(folder: File, unpackedBefore: Boolean): List<String> {
        if (unpackedBefore && folder.walkTopDown().any { it.isFile && it.extension.equals("exe", ignoreCase = true) }) return emptyList()
        return archiveSets(folder.listFiles().orEmpty().filter { it.isFile }.map { it.name }).flatten()
    }

    private fun torrentState(id: String) = File(stateFolder, "$id.torrent")

    private fun linkState(id: String) = File(stateFolder, "$id.links")

    private fun deleteStates(id: String) {
        torrentState(id).delete()
        linkState(id).delete()
    }

    /** Next to the games, not in one: an archive can hold a file of any name. */
    private fun unpackFolder(id: String) = File(root, ".$id")

    private fun freeFolder(title: String, queue: SavedQueue): String {
        val name = safeName(title) ?: "Game"
        val taken = queue.downloads.mapTo(HashSet()) { it.folder.lowercase() }
        return generateSequence(1) { it + 1 }
            .map { if (it == 1) name else "$name ($it)" }
            .first { it.lowercase() !in taken && !File(root, it).exists() }
    }

    private suspend fun change(transform: (SavedQueue) -> SavedQueue) {
        saved.filterNotNull().first()
        saved.update { it?.let(transform) }
    }

    private suspend fun change(id: String, transform: (DownloadRecord) -> DownloadRecord) =
        change { queue -> queue.copy(downloads = queue.downloads.map { if (it.id == id) transform(it) else it }) }

    private fun SavedQueue.next(): DownloadRecord? = downloads.filter { it.isPending }.minByOrNull { it.queuedAt }

    private fun DownloadRecord.toModel(activity: Activity?, waiting: Boolean): GameDownload {
        val active = activity?.takeIf { it.id == id && isPending }
        return GameDownload(
            id = id,
            gameId = gameId,
            gameTitle = gameTitle,
            coverUrl = coverUrl,
            optionTitle = optionTitle,
            status = when {
                failure != null -> Status.Failed
                step == Step.Done -> Status.Completed
                paused -> Status.Paused
                active != null -> active.status
                waiting && step == Step.Download -> Status.WaitingForNetwork
                else -> Status.Queued
            },
            folder = "Download/$FOLDER/$folder",
            totalBytes = totalBytes,
            doneBytes = active?.takeIf { it.status == Status.Downloading }?.bytes ?: doneBytes,
            bytesPerSecond = active?.speed ?: 0,
            progress = if (active != null) active.progress else if (totalBytes > 0) doneBytes.toFloat() / totalBytes else null,
            failure = failure,
            missingBytes = missingBytes,
            downloader = downloader,
            failedLink = failedLink,
        )
    }

    private companion object {
        const val TAG = "Downloads"
        const val FOLDER = "Hydra"
        const val UNPACK_ROUNDS = 2

        /** How much of [PREPARING_LIMIT] before the next download's turn. */
        val PREPARING_TURN = 30.seconds
        val TorrentId = Regex("""xt=urn:bt[a-z]+:([^&]+)""", RegexOption.IGNORE_CASE)

        /** The same torrent can come with different trackers. */
        fun linkId(link: String): String = TorrentId.find(link)?.groupValues?.get(1)?.lowercase() ?: link
    }
}
