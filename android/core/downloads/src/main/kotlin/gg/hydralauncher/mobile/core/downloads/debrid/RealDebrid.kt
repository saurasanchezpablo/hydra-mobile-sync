package gg.hydralauncher.mobile.core.downloads.debrid

import gg.hydralauncher.mobile.core.downloads.DownloadProblem
import gg.hydralauncher.mobile.core.downloads.FileAddress
import gg.hydralauncher.mobile.core.downloads.LinkSource
import gg.hydralauncher.mobile.core.downloads.NotReady
import gg.hydralauncher.mobile.core.downloads.RemoteFile
import gg.hydralauncher.mobile.core.downloads.toFileUrl
import gg.hydralauncher.mobile.core.model.DownloadFailure
import gg.hydralauncher.mobile.core.network.debrid.DebridException
import gg.hydralauncher.mobile.core.network.debrid.RealDebridApi
import gg.hydralauncher.mobile.core.network.debrid.realDebrid
import gg.hydralauncher.mobile.core.network.model.RealDebridTorrentDto
import java.util.concurrent.ConcurrentHashMap
import retrofit2.HttpException

/** Opens hosters' links, and torrents once Real-Debrid has them. */
internal class RealDebrid(private val api: RealDebridApi, private val token: suspend () -> String) : LinkSource {

    /** Torrents by hash, so that not every look at one goes through the whole list. */
    private val torrents = ConcurrentHashMap<String, String>()

    override suspend fun files(link: String): List<RemoteFile> {
        if (!link.startsWith("magnet:", ignoreCase = true)) return listOf(RemoteFile(null, null) { unlock(link) })
        val torrent = torrent(link)
        when (torrent.status) {
            "downloaded" -> Unit
            in Failed -> {
                torrents.values.remove(torrent.id)
                throw DownloadProblem(DownloadFailure.LinkDead)
            }
            "waiting_files_selection" -> {
                realDebrid { api.selectFiles(bearer(), torrent.id) }
                throw NotReady()
            }
            else -> throw NotReady(torrent.progress / 100)
        }
        val files = torrent.files.filter { it.selected == 1 }
        return when (torrent.links.size) {
            files.size -> files.zip(torrent.links) { file, address -> RemoteFile(file.path.removePrefix("/"), file.bytes) { unlock(address) } }
            // all of them in one archive
            1 -> listOf(RemoteFile(null, null) { unlock(torrent.links.single()) })
            // the links come a moment after the torrent
            else -> throw NotReady()
        }
    }

    /** The user's torrent for [magnet] that has every file, or a new one. */
    private suspend fun torrent(magnet: String): RealDebridTorrentDto {
        val hash = infoHash(magnet) ?: throw DownloadProblem(DownloadFailure.LinkDead)
        torrents[hash]?.let { id -> info(id)?.let { return it } }
        val known = realDebrid { api.torrents(bearer()).let { if (it.isSuccessful) it.body() else throw HttpException(it) } }.orEmpty()
            .filter { it.hash.equals(hash, ignoreCase = true) && it.status !in Failed }
            .sortedByDescending { it.status == "downloaded" }
            .firstNotNullOfOrNull { listed -> info(listed.id)?.takeIf { it.status == "waiting_files_selection" || it.files.all { file -> file.selected == 1 } } }
        val torrent = known ?: realDebrid { api.torrent(bearer(), api.addMagnet(bearer(), magnet).id) }
        torrents[hash] = torrent.id
        return torrent
    }

    /** Null when it's been deleted. */
    private suspend fun info(id: String): RealDebridTorrentDto? = try {
        realDebrid { api.torrent(bearer(), id) }
    } catch (refusal: DebridException) {
        if (refusal.reason == DebridException.Reason.Gone) null else throw refusal
    }

    private suspend fun unlock(link: String): FileAddress {
        val file = realDebrid { api.unrestrict(bearer(), link) }
        return FileAddress(file.download.toFileUrl() ?: throw DownloadProblem(DownloadFailure.LinkRefused), name = file.filename)
    }

    private suspend fun bearer() = "Bearer ${token()}"

    private companion object {
        val Failed = setOf("error", "magnet_error", "virus", "dead")
    }
}
