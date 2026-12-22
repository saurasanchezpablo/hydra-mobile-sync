package gg.hydralauncher.mobile.core.data.network

import gg.hydralauncher.mobile.core.model.DownloadWay
import gg.hydralauncher.mobile.core.model.Downloader
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadLinksTest {

    @Test
    fun knowsTheHosters() {
        val expected = mapOf(
            "https://gofile.io/d/abc123" to Downloader.Gofile,
            "https://pixeldrain.com/u/abc123" to Downloader.PixelDrain,
            "https://datanodes.to/abc123/game.rar" to Downloader.Datanodes,
            "https://www.mediafire.com/file/abc123/game.rar/file" to Downloader.Mediafire,
            "https://fuckingfast.co/abc123#game.part1.rar" to Downloader.FuckingFast,
            "https://fuckingfast.net/abc123" to Downloader.FuckingFast,
            "https://vikingfile.com/f/abc123" to Downloader.VikingFile,
            "https://vik1ngfile.site/f/abc123" to Downloader.VikingFile,
            "https://www.rootz.so/d/abc123" to Downloader.Rootz,
            "https://filekeeper.net/abc123" to Downloader.FileKeeper,
            "https://1fichier.com/?abc123" to Downloader.RealDebrid,
            "https://mediafire.com/?abc123" to Downloader.RealDebrid,
            "http://archive.org/download/some-item/game.zip" to Downloader.ArchiveOrg,
        )
        for ((link, downloader) in expected) assertEquals(link, listOf(downloader), downloadersFor(link))
        assertEquals(5, downloadersFor("MAGNET:?xt=urn:btih:aa").size)
    }

    @Test
    fun aSiteThatOnlyLooksLikeOneIsRefused() {
        for (link in listOf(
            "https://gofile.io.example.com/d/abc123",
            "https://gofile.io@example.com/d/abc123",
            "https://notgofile.io/d/abc123",
            "http://gofile.io/d/abc123",
            "https://example.com/?https://gofile.io",
            "https://archive.org.example.com/download/some-item/game.zip",
            "https://archive.org/details/some-item",
            "https://archive.org/download/some-item/",
            "javascript:alert(1)",
            "file:///data/game.zip",
            "",
        )) {
            assertEquals(link, emptyList<Downloader>(), downloadersFor(link))
        }
    }

    @Test
    fun findsWhereAnArchiveOrgFileStays() {
        val lasting = "https://archive.org/download/some-item/CD%201/game.zip"
        assertEquals(lasting, archiveOrgFile("http://www.archive.org/download/some-item/CD%201/game.zip".toHttpUrl()).toString())
        assertEquals(lasting, archiveOrgFile("https://ia800000.us.archive.org/12/items/some-item/CD%201/game.zip".toHttpUrl()).toString())
        assertNull(archiveOrgFile("https://ia800000.us.archive.org/12/some-item/game.zip".toHttpUrl()))
    }

    @Test
    fun oneWayPerDownloader() {
        val ways = downloadWays(
            links = listOf("https://example.com/x", "https://gofile.io/d/one", "https://gofile.io/d/two", "https://pixeldrain.com/u/one"),
            groups = emptyList(),
        )
        assertEquals(
            listOf(DownloadWay(Downloader.Gofile, listOf("https://gofile.io/d/one")), DownloadWay(Downloader.PixelDrain, listOf("https://pixeldrain.com/u/one"))),
            ways,
        )
    }

    @Test
    fun partsHaveToComeFromOneHoster() {
        val parts = listOf("https://fuckingfast.co/a#game.part1.rar", "https://fuckingfast.co/b#game.part2.rar")
        val ways = downloadWays(
            links = emptyList(),
            groups = listOf(
                listOf("https://gofile.io/d/one", "https://pixeldrain.com/u/two"),
                listOf("https://gofile.io/d/one", "https://gofile.io/d/one"),
                listOf("https://gofile.io/d/one"),
                emptyList(),
                listOf("https://1fichier.com/?a", "https://1fichier.com/?b"),
                parts,
            ),
        )
        assertEquals(listOf(DownloadWay(Downloader.FuckingFast, parts)), ways)
    }
}
