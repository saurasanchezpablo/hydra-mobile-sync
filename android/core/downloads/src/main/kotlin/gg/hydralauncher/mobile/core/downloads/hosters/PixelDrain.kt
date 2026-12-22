package gg.hydralauncher.mobile.core.downloads.hosters

import gg.hydralauncher.mobile.core.downloads.DownloadProblem
import gg.hydralauncher.mobile.core.downloads.FileAddress
import gg.hydralauncher.mobile.core.downloads.LinkSource
import gg.hydralauncher.mobile.core.downloads.RemoteFile
import gg.hydralauncher.mobile.core.downloads.Web
import gg.hydralauncher.mobile.core.model.DownloadFailure
import gg.hydralauncher.mobile.core.network.HydraJson
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request

/** Has an open API: `https://pixeldrain.com/api`. */
internal class PixelDrain(private val web: Web, private val site: HttpUrl = "https://pixeldrain.com/".toHttpUrl()) : LinkSource {

    @Serializable
    private class Info(
        val name: String? = null,
        val size: Long? = null,
        /** Says why the file can't be had right now; empty when it can. */
        val availability: String? = null,
        @SerialName("can_download") val canDownload: Boolean = true,
    )

    override suspend fun files(link: String): List<RemoteFile> {
        val file = site.newBuilder().addPathSegments("api/file").addPathSegment(link.idAfter("u")).build()
        val page = web.open(Request.Builder().url(file.newBuilder().addPathSegment("info").build())).orDead()
        val info = HydraJson.decodeFromString<Info>(page.text)
        if (!info.availability.isNullOrEmpty() || !info.canDownload) throw DownloadProblem(DownloadFailure.LinkRefused)
        return listOf(RemoteFile(info.name, info.size) { FileAddress(file.newBuilder().addQueryParameter("download", null).build()) })
    }
}
