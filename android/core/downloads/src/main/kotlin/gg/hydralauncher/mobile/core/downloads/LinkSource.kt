package gg.hydralauncher.mobile.core.downloads

import kotlin.time.Duration.Companion.minutes
import okhttp3.Headers
import okhttp3.Headers.Companion.headersOf
import okhttp3.HttpUrl

/** A file hoster or a debrid service: it knows which files a link leads to, and where they can be fetched. */
internal fun interface LinkSource {
    /** Throws a [DownloadProblem] or [NotReady]. After an IOException, asking again may help. */
    suspend fun files(link: String): List<RemoteFile>
}

internal class RemoteFile(
    /** Its place among the files of the same link; null when only the server that has it knows its name. */
    val path: String?,
    val size: Long?,
    /** Gets an address to fetch it from. They stop working after a while; calling this again gets a new one. */
    val address: suspend () -> FileAddress,
)

/** Holds secrets, so it's never saved and never logged. */
internal class FileAddress(
    val url: HttpUrl,
    val headers: Headers = headersOf(),
    val name: String? = null,
)

/** How long a debrid service gets to have a torrent ready. */
internal val PREPARING_LIMIT = 30.minutes

/** The debrid service is still getting the files itself. */
internal class NotReady(
    /** From 0 to 1, if it says. */
    val progress: Float? = null,
) : Exception("Not ready yet")
