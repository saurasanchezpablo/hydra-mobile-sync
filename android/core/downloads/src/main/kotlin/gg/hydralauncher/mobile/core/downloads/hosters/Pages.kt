package gg.hydralauncher.mobile.core.downloads.hosters

import gg.hydralauncher.mobile.core.downloads.DownloadProblem
import gg.hydralauncher.mobile.core.downloads.FileAddress
import gg.hydralauncher.mobile.core.downloads.LinkSource
import gg.hydralauncher.mobile.core.downloads.RemoteFile
import gg.hydralauncher.mobile.core.downloads.Web
import gg.hydralauncher.mobile.core.model.DownloadFailure
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** A hoster whose links lead to one file each, which only the address itself tells more about. */
internal fun singleFile(address: suspend (link: String) -> FileAddress) = LinkSource { link -> listOf(RemoteFile(null, null) { address(link) }) }

/** The `abc` in `https://hoster/[folder]/abc/…`. */
internal fun String.idAfter(folder: String): String =
    toHttpUrlOrNull()?.pathSegments?.filter { it.isNotEmpty() }?.takeIf { it.size >= 2 && it[0] == folder }?.get(1)
        ?: throw DownloadProblem(DownloadFailure.LinkDead)

/** This page, unless it says there's nothing here or it's not for us. */
internal fun Web.Page.orDead(): Web.Page = when (code) {
    in 200..299 -> this
    404, 410 -> throw DownloadProblem(DownloadFailure.LinkDead)
    else -> throw DownloadProblem(DownloadFailure.LinkRefused)
}
