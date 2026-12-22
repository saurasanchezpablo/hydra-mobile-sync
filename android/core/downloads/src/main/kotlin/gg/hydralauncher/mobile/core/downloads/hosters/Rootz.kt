package gg.hydralauncher.mobile.core.downloads.hosters

import gg.hydralauncher.mobile.core.downloads.DownloadProblem
import gg.hydralauncher.mobile.core.downloads.FileAddress
import gg.hydralauncher.mobile.core.downloads.Web
import gg.hydralauncher.mobile.core.model.DownloadFailure
import gg.hydralauncher.mobile.core.network.HydraJson
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request

@Serializable
private class RootzReply(val success: Boolean = false, val data: RootzFile? = null)

@Serializable
private class RootzFile(
    val fileId: String? = null,
    val status: String? = null,
    val downloadAllowed: Boolean = true,
    val passwordProtected: Boolean = false,
)

/** A file's page carries a token that its API wants back. */
internal fun rootz(web: Web, site: HttpUrl = "https://www.rootz.so/".toHttpUrl()) = singleFile { link ->
    val id = link.idAfter("d")
    val address = site.newBuilder().addPathSegment("d").addPathSegment(id).build()
    val token = rootzToken(web.open(Request.Builder().url(address)).orDead().text) ?: throw DownloadProblem(DownloadFailure.LinkRefused)
    val ask = site.newBuilder().addPathSegments("api/files/download-by-short").addQueryParameter("shortId", id).build()
    val answer = web.open(Request.Builder().url(ask).header("Referer", address.toString()).header("X-Page-Token", token)).orDead()
    val file = HydraJson.decodeFromString<RootzReply>(answer.text).takeIf { it.success }?.data
    val fileId = file?.fileId?.takeIf { it.isNotEmpty() } ?: throw DownloadProblem(DownloadFailure.LinkDead)
    if (file.status !in setOf(null, "", "active")) throw DownloadProblem(DownloadFailure.LinkDead)
    if (!file.downloadAllowed || file.passwordProtected) throw DownloadProblem(DownloadFailure.LinkRefused)
    FileAddress(site.newBuilder().addPathSegments("api/files/proxy-download").addPathSegment(fileId).build())
}

/** `"pageToken":"…"`, also inside a string of its own. */
internal fun rootzToken(html: String): String? = Token.find(html)?.groupValues?.get(1)

private val Token = Regex("""pageToken\\?"\s*:\s*\\?"([^"\\]+)""")
