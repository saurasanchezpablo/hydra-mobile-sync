package gg.hydralauncher.mobile.core.downloads

import gg.hydralauncher.mobile.core.model.DownloadFailure
import gg.hydralauncher.mobile.core.network.debrid.DebridException
import java.io.File
import java.io.IOException

/** Why a download stopped, for the person to read. */
internal open class DownloadProblem(
    val failure: DownloadFailure,
    val missingBytes: Long = 0,
    cause: Throwable? = null,
    /** The link that failed, when it's about one. */
    val link: String? = null,
) : IOException(failure.name, cause)

internal fun linkDead(): Nothing = throw DownloadProblem(DownloadFailure.LinkDead)

internal fun linkRefused(): Nothing = throw DownloadProblem(DownloadFailure.LinkRefused)

internal val DebridException.failure: DownloadFailure
    get() = when (reason) {
        DebridException.Reason.Token -> DownloadFailure.TokenRejected
        DebridException.Reason.Premium -> DownloadFailure.NotPremium
        DebridException.Reason.Gone -> DownloadFailure.LinkDead
        DebridException.Reason.Refused -> DownloadFailure.LinkRefused
    }

/** Always left free, as on the desktop. */
internal const val SPARE_BYTES = 512L * 1024 * 1024

/** How much has to be freed before [needed] more bytes fit in [free]; 0 when they do. */
internal fun missingSpace(needed: Long, free: Long): Long = (needed + SPARE_BYTES - free).coerceAtLeast(0)

@Throws(DownloadProblem::class)
internal fun File.requireSpace(needed: Long) {
    val missing = missingSpace(needed, usableSpace)
    if (missing > 0) throw DownloadProblem(DownloadFailure.NoSpace, missing)
}
