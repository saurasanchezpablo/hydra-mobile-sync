package gg.hydralauncher.mobile.core.downloads

import java.io.File
import kotlinx.coroutines.flow.Flow

/** One file a torrent describes. */
internal class TorrentFile(
    val path: String,
    val size: Long,
    /** False for padding, and for links: they're never written. */
    val isData: Boolean,
)

internal data class TorrentProgress(
    val checking: Boolean,
    val doneBytes: Long,
    val totalBytes: Long,
    val bytesPerSecond: Long,
    /** What's done so far is saved, and survives the app being killed. */
    val saved: Boolean,
)

/** Downloads torrents. What it knows about one is kept in a state file, so it can go on after a restart. */
internal interface TorrentClient {
    /** Gets the torrent [magnet] points to from other people's copies and starts [state]; false when nobody answers. */
    suspend fun fetchDetails(magnet: String, state: File): Boolean

    fun files(state: File): List<TorrentFile>

    /**
     * Downloads into [folder] until every file is there; it isn't shared with others after that.
     * [paths] says where in the folder each of the torrent's files goes, null to leave one out.
     */
    fun download(state: File, folder: File, paths: List<String?>): Flow<TorrentProgress>

    /** Frees the network and memory until the next call. */
    suspend fun close()
}

/** Where each of a torrent's files goes: without the folder the torrent wraps them in. */
internal fun placeFiles(files: List<TorrentFile>): List<String?> {
    val wrapper = files.map { it.path.substringBefore('/', missingDelimiterValue = "") }.distinct().singleOrNull().orEmpty()
    val paths = SafePaths()
    return files.map { file ->
        if (file.isData) paths.file(if (wrapper.isEmpty()) file.path else file.path.removePrefix("$wrapper/")) else null
    }
}
