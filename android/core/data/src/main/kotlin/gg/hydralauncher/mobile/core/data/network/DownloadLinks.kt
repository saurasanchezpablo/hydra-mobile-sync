package gg.hydralauncher.mobile.core.data.network

import gg.hydralauncher.mobile.core.model.DownloadWay
import gg.hydralauncher.mobile.core.model.Downloader
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** What can fetch [link], by the desktop's rules; nothing for sites the app doesn't know. */
internal fun downloadersFor(link: String): List<Downloader> {
    if (link.startsWith("magnet:", ignoreCase = true)) return MagnetDownloaders
    val url = link.toHttpUrlOrNull() ?: return emptyList()
    if (archiveOrgFile(url) != null) return listOf(Downloader.ArchiveOrg)
    if (!url.isHttps) return emptyList()
    return when (url.host) {
        "gofile.io" -> listOf(Downloader.Gofile)
        "pixeldrain.com" -> listOf(Downloader.PixelDrain)
        "datanodes.to" -> listOf(Downloader.Datanodes)
        "www.mediafire.com" -> listOf(Downloader.Mediafire)
        "fuckingfast.co", "fuckingfast.net" -> listOf(Downloader.FuckingFast)
        "vikingfile.com", "vik1ngfile.site" -> listOf(Downloader.VikingFile)
        "www.rootz.so" -> listOf(Downloader.Rootz)
        "filekeeper.net" -> listOf(Downloader.FileKeeper)
        "1fichier.com", "mediafire.com" -> listOf(Downloader.RealDebrid)
        else -> emptyList()
    }
}

/**
 * The ways to get a download, one per downloader: the first of [links] it can open, or else the first
 * of [groups], where every link is one part of the download.
 */
internal fun downloadWays(links: List<String>, groups: List<List<String>>): List<DownloadWay> {
    val single = links.flatMap { link -> downloadersFor(link).map { DownloadWay(it, listOf(link)) } }
    val inParts = groups.filter { it.size > 1 && it.distinct().size == it.size }.flatMap { parts ->
        parts.map { link -> downloadersFor(link).filter { it in PartDownloaders } }
            .reduce { all, next -> all.intersect(next.toSet()).toList() }
            .map { DownloadWay(it, parts) }
    }
    return (single + inParts).distinctBy { it.downloader }
}

/**
 * The lasting address of a file on archive.org. A link can also name the server that has the file
 * at the moment, and items move between those. Null when [url] isn't one file there.
 */
fun archiveOrgFile(url: HttpUrl): HttpUrl? {
    val segments = url.pathSegments
    val item = when {
        url.host == "archive.org" || url.host == "www.archive.org" -> if (segments.first() == "download") 1 else return null
        url.host.endsWith(".archive.org") -> segments.indexOf("items").takeIf { it >= 0 }?.plus(1) ?: return null
        else -> return null
    }
    // a folder ends in a slash, and an item's own page has no file name
    if (segments.size < item + 2 || !FileName.matches(segments.last())) return null
    return "https://archive.org/download".toHttpUrl().newBuilder().apply { segments.drop(item).forEach(::addPathSegment) }.build()
}

private val FileName = Regex(""".*\.[A-Za-z0-9]{1,10}""")

private val MagnetDownloaders =
    listOf(Downloader.Torrent, Downloader.RealDebrid, Downloader.Premiumize, Downloader.AllDebrid, Downloader.TorBox)

/** Those the desktop takes downloads in parts from. */
private val PartDownloaders = setOf(
    Downloader.Gofile,
    Downloader.PixelDrain,
    Downloader.Datanodes,
    Downloader.Mediafire,
    Downloader.FuckingFast,
    Downloader.VikingFile,
    Downloader.Rootz,
    Downloader.FileKeeper,
)
