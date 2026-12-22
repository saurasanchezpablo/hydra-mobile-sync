package gg.hydralauncher.mobile.core.downloads.hosters

import gg.hydralauncher.mobile.core.data.network.archiveOrgFile
import gg.hydralauncher.mobile.core.downloads.DownloadProblem
import gg.hydralauncher.mobile.core.downloads.FileAddress
import gg.hydralauncher.mobile.core.downloads.Web
import gg.hydralauncher.mobile.core.model.DownloadFailure
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request

/** Its links lead right to the files. */
internal fun archiveOrg(web: Web, site: HttpUrl = "https://archive.org/".toHttpUrl()) = singleFile { link ->
    val file = link.toHttpUrlOrNull()?.let(::archiveOrgFile) ?: throw DownloadProblem(DownloadFailure.LinkDead)
    // for an item that's gone, the link itself gives the same error as a server with too much to do
    val item = site.newBuilder().addPathSegment("metadata").addPathSegment(file.pathSegments[1]).addPathSegment("server").build()
    if ("\"error\"" in web.open(Request.Builder().url(item)).text) throw DownloadProblem(DownloadFailure.LinkDead)
    FileAddress(file)
}
