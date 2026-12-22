package gg.hydralauncher.mobile.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

class OfferedWaysTest {

    private fun offers(
        vararg downloaders: Downloader,
        works: Set<DebridService> = emptySet(),
        signedIn: Boolean = true,
        hydraCloud: Boolean = true,
    ): List<Pair<Downloader, DownloadNeed?>> {
        val accounts = DebridService.entries.map { DebridAccount(it, if (it in works) DebridAccount.State.Works else DebridAccount.State.NotSet) }
        return offeredWays(downloaders.map { DownloadWay(it, listOf("link")) }, accounts, signedIn, hydraCloud).map { it.way.downloader to it.need }
    }

    @Test
    fun aDebridServiceTheUserPaysForComesFirst() {
        assertEquals(
            listOf(
                Downloader.AllDebrid to null,
                Downloader.Torrent to null,
                Downloader.PixelDrain to null,
                Downloader.RealDebrid to DownloadNeed.DebridToken,
            ),
            offers(Downloader.PixelDrain, Downloader.Torrent, Downloader.RealDebrid, Downloader.AllDebrid, works = setOf(DebridService.AllDebrid)),
        )
    }

    @Test
    fun withoutOneTheTorrentDoes() {
        assertEquals(Downloader.Torrent to null, offers(Downloader.TorBox, Downloader.Gofile, Downloader.Torrent).first())
    }

    @Test
    fun hydrasOwnUnlocksNeedAnAccount() {
        val both = arrayOf(Downloader.VikingFile, Downloader.Datanodes)
        assertEquals(listOf(null, null), offers(*both).map { it.second })
        assertEquals(
            listOf(Downloader.Datanodes to DownloadNeed.SignIn, Downloader.VikingFile to DownloadNeed.HydraCloud),
            offers(*both, signedIn = false, hydraCloud = false),
        )
    }

    @Test
    fun aTokenThatCantBeCheckedRightNowStillCounts() {
        val way = listOf(DownloadWay(Downloader.TorBox, listOf("link")))
        val needs = DebridAccount.State.entries.associateWith { offeredWays(way, listOf(DebridAccount(DebridService.TorBox, it)), true, true).single().need }
        assertEquals(setOf(DebridAccount.State.Works, DebridAccount.State.Unknown), needs.filterValues { it == null }.keys)
    }
}
