package gg.hydralauncher.mobile.core.downloads.debrid

import gg.hydralauncher.mobile.core.downloads.DownloadProblem
import gg.hydralauncher.mobile.core.downloads.FileAddress
import gg.hydralauncher.mobile.core.downloads.LinkSource
import gg.hydralauncher.mobile.core.downloads.NotReady
import gg.hydralauncher.mobile.core.downloads.RemoteFile
import gg.hydralauncher.mobile.core.downloads.toFileUrl
import gg.hydralauncher.mobile.core.model.DownloadFailure
import gg.hydralauncher.mobile.core.network.HydraJson
import gg.hydralauncher.mobile.core.network.debrid.TorBoxApi
import gg.hydralauncher.mobile.core.network.debrid.torBox
import gg.hydralauncher.mobile.core.network.model.TorBoxTorrentDto
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MultipartBody

/** Opens torrents once TorBox has them. */
internal class TorBox(private val api: TorBoxApi, private val token: suspend () -> String) : LinkSource {

    /** Hashes of what was added. When the account is at its limit they're queued, and not listed yet. */
    private val added = ConcurrentHashMap.newKeySet<String>()

    override suspend fun files(link: String): List<RemoteFile> {
        val hash = infoHash(link) ?: throw DownloadProblem(DownloadFailure.LinkDead)
        val torrent = torBox { api.torrents(bearer()) }?.let { HydraJson.decodeFromJsonElement<List<TorBoxTorrentDto>>(it) }.orEmpty()
            .filter { it.hash.equals(hash, ignoreCase = true) }
            .maxByOrNull { it.isReady }
        if (torrent == null) {
            if (hash !in added) torBox { api.addMagnet(bearer(), MultipartBody.Part.createFormData("magnet", link)) }
            added += hash
            throw NotReady()
        }
        if (!torrent.isReady) {
            val state = torrent.state.orEmpty()
            if ("failed" in state || "error" in state) throw DownloadProblem(DownloadFailure.LinkDead)
            throw NotReady(torrent.progress)
        }
        return torrent.files.map { file -> RemoteFile(file.name, file.size) { address(torrent.id, file.id) } }
    }

    private suspend fun address(torrent: Long, file: Long): FileAddress {
        // it takes no more than that; a torrent can have many small files
        delay(REQUEST_PAUSE)
        val link = torBox { api.link(bearer(), token(), torrent, file) }?.jsonPrimitive?.contentOrNull
        return FileAddress(link?.toFileUrl() ?: throw DownloadProblem(DownloadFailure.LinkRefused))
    }

    private val TorBoxTorrentDto.isReady: Boolean get() = finished && present

    private suspend fun bearer() = "Bearer ${token()}"

    private companion object {
        val REQUEST_PAUSE = 250.milliseconds
    }
}
