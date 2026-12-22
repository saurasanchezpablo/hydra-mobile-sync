package gg.hydralauncher.mobile.core.downloads

import android.content.Context
import android.webkit.WebSettings
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import gg.hydralauncher.mobile.core.data.repository.DebridRepository
import gg.hydralauncher.mobile.core.data.repository.DownloadsRepository
import gg.hydralauncher.mobile.core.downloads.debrid.AllDebrid
import gg.hydralauncher.mobile.core.downloads.debrid.Premiumize
import gg.hydralauncher.mobile.core.downloads.debrid.RealDebrid
import gg.hydralauncher.mobile.core.downloads.debrid.TorBox
import gg.hydralauncher.mobile.core.downloads.hosters.AndroidWebPages
import gg.hydralauncher.mobile.core.downloads.hosters.Gofile
import gg.hydralauncher.mobile.core.downloads.hosters.PixelDrain
import gg.hydralauncher.mobile.core.downloads.hosters.WebPages
import gg.hydralauncher.mobile.core.downloads.hosters.archiveOrg
import gg.hydralauncher.mobile.core.downloads.hosters.datanodes
import gg.hydralauncher.mobile.core.downloads.hosters.fileKeeper
import gg.hydralauncher.mobile.core.downloads.hosters.fuckingFast
import gg.hydralauncher.mobile.core.downloads.hosters.mediafire
import gg.hydralauncher.mobile.core.downloads.hosters.rootz
import gg.hydralauncher.mobile.core.downloads.hosters.vikingFile
import gg.hydralauncher.mobile.core.model.DebridService
import gg.hydralauncher.mobile.core.model.Downloader
import gg.hydralauncher.mobile.core.network.HydraApi
import gg.hydralauncher.mobile.core.network.debrid.DebridApis
import gg.hydralauncher.mobile.core.network.debrid.DebridException
import javax.inject.Singleton
import okhttp3.OkHttpClient

@Module
@InstallIn(SingletonComponent::class)
internal abstract class DownloadsModule {
    @Binds abstract fun downloads(impl: DownloadQueue): DownloadsRepository
    @Binds abstract fun torrents(impl: LibtorrentClient): TorrentClient
    @Binds abstract fun pages(impl: AndroidWebPages): WebPages
    @Binds abstract fun host(impl: AndroidDownloadHost): DownloadHost

    companion object {
        @Provides
        fun archives(): ArchiveReader.Opener = ArchiveReader.Opener(::LibarchiveReader)

        @Provides
        @Singleton
        fun links(
            @ApplicationContext context: Context,
            client: OkHttpClient,
            hydra: HydraApi,
            services: DebridApis,
            debrid: DebridRepository,
            pages: WebPages,
        ): LinkDownloader {
            val browser by lazy {
                try {
                    WebSettings.getDefaultUserAgent(context)
                } catch (_: RuntimeException) {
                    // no WebView; most hosters take this one too
                    System.getProperty("http.agent").orEmpty()
                }
            }
            val web = Web(client) { browser }
            fun token(service: DebridService): suspend () -> String =
                { debrid.token(service) ?: throw DebridException(DebridException.Reason.Token, "No token") }
            return LinkDownloader(
                web,
                mapOf(
                    Downloader.RealDebrid to RealDebrid(services.realDebrid, token(DebridService.RealDebrid)),
                    Downloader.Premiumize to Premiumize(services.premiumize, token(DebridService.Premiumize)),
                    Downloader.AllDebrid to AllDebrid(services.allDebrid, token(DebridService.AllDebrid)),
                    Downloader.TorBox to TorBox(services.torBox, token(DebridService.TorBox)),
                    Downloader.Gofile to Gofile(web, pages),
                    Downloader.PixelDrain to PixelDrain(web),
                    Downloader.Datanodes to datanodes(hydra),
                    Downloader.Mediafire to mediafire(web),
                    Downloader.FuckingFast to fuckingFast(pages),
                    Downloader.VikingFile to vikingFile(hydra),
                    Downloader.Rootz to rootz(web),
                    Downloader.FileKeeper to fileKeeper(web),
                    Downloader.ArchiveOrg to archiveOrg(web),
                ),
            )
        }
    }
}
