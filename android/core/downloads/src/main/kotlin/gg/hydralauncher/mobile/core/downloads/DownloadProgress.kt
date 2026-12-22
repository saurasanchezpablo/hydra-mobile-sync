package gg.hydralauncher.mobile.core.downloads

import gg.hydralauncher.mobile.core.model.GameDownload.Status

internal data class DownloadProgress(
    val status: Status,
    val doneBytes: Long = 0,
    val totalBytes: Long = 0,
    val bytesPerSecond: Long = 0,
    /** From 0 to 1; null while it can't be told. */
    val fraction: Float? = if (totalBytes > 0) doneBytes.toFloat() / totalBytes else null,
    /** What's done so far is saved, and survives the app being killed. */
    val saved: Boolean = false,
)
