package gg.hydralauncher.mobile.core.downloads

import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import gg.hydralauncher.mobile.core.data.repository.DownloadsRepository

@Module
@InstallIn(SingletonComponent::class)
internal abstract class DownloadsModule {
    @Binds abstract fun downloads(impl: DownloadQueue): DownloadsRepository
    @Binds abstract fun torrents(impl: LibtorrentClient): TorrentClient
    @Binds abstract fun host(impl: AndroidDownloadHost): DownloadHost

    companion object {
        @Provides
        fun archives(): ArchiveReader.Opener = ArchiveReader.Opener(::LibarchiveReader)
    }
}
