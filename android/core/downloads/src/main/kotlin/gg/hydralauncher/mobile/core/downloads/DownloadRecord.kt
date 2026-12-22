package gg.hydralauncher.mobile.core.downloads

import gg.hydralauncher.mobile.core.model.DownloadFailure
import gg.hydralauncher.mobile.core.model.Downloader
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** The queue as it's kept on disk. */
@Serializable
internal data class SavedQueue(
    val mobileData: Boolean = false,
    val downloads: List<DownloadRecord> = emptyList(),
)

@Serializable
internal data class DownloadRecord(
    val id: String,
    val gameId: String,
    val gameTitle: String,
    val coverUrl: String? = null,
    val optionTitle: String,
    /** Null in what earlier versions saved. */
    val optionId: String? = null,
    // torrents came first
    @SerialName("magnet") val link: String,
    /** The links after [link], when the download comes in parts. */
    val otherLinks: List<String> = emptyList(),
    val downloader: Downloader = Downloader.Torrent,
    /** The name of its folder in the downloads folder. */
    val folder: String,
    val step: Step = Step.Download,
    val paused: Boolean = false,
    val failure: DownloadFailure? = null,
    val missingBytes: Long = 0,
    val failedLink: String? = null,
    /** Since when the debrid service has been getting the files; 0 when it isn't. */
    val preparingSince: Long = 0,
    /** The user removed it; its files are being deleted. */
    val deleting: Boolean = false,
    /** Its place in the queue. */
    val queuedAt: Long = 0,
    val totalBytes: Long = 0,
    val doneBytes: Long = 0,
    /** What each round of unpacking started with: a program that came out of one archive mustn't keep the others packed. */
    val archives: List<List<String>> = emptyList(),
) {
    enum class Step { Download, Unpack, Done }

    val links: List<String> get() = listOf(link) + otherLinks

    val isPending: Boolean get() = step != Step.Done && !paused && failure == null && !deleting
}
