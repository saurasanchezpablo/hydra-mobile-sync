package gg.hydralauncher.mobile.core.downloads.debrid

import gg.hydralauncher.mobile.core.downloads.FileAddress
import gg.hydralauncher.mobile.core.downloads.LinkSource
import gg.hydralauncher.mobile.core.downloads.NotReady
import gg.hydralauncher.mobile.core.downloads.PREPARING_LIMIT
import gg.hydralauncher.mobile.core.downloads.RemoteFile
import gg.hydralauncher.mobile.core.downloads.linkDead
import gg.hydralauncher.mobile.core.downloads.linkRefused
import gg.hydralauncher.mobile.core.downloads.toFileUrl
import gg.hydralauncher.mobile.core.network.HydraJson
import gg.hydralauncher.mobile.core.network.debrid.TorBoxApi
import gg.hydralauncher.mobile.core.network.debrid.torBox
import gg.hydralauncher.mobile.core.network.model.TorBoxTorrentDto
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MultipartBody

/** Opens torrents once TorBox has them. */
internal class TorBox(
    private val api: TorBoxApi,
    private val token: suspend () -> String,
    private val forgetAfter: Duration = PREPARING_LIMIT,
) : LinkSource {

    private class Added(val token: String, val at: Long)

    /** What was added, by hash. When the account is at its limit it's queued, and not listed yet. */
    private val added = ConcurrentHashMap<String, Added>()

    override suspend fun files(link: String): List<RemoteFile> {
        val hash = infoHash(link) ?: linkDead()
        val torrent = torBox { api.torrents(bearer()) }?.let { HydraJson.decodeFromJsonElement<List<TorBoxTorrentDto>>(it) }.orEmpty()
            .filter { it.hash.equals(hash, ignoreCase = true) }
            .maxByOrNull { it.isReady }
        if (torrent == null) {
            val now = System.currentTimeMillis()
            val current = token()
            val before = added[hash]
            if (before == null || before.token != current || now - before.at >= forgetAfter.inWholeMilliseconds) {
                torBox { api.addMagnet(bearer(), MultipartBody.Part.createFormData("magnet", link)) }
                added[hash] = Added(current, now)
            }
            throw NotReady()
        }
        // once it's listed, it's only missing when it was deleted there
        added -= hash
        if (!torrent.isReady) {
            val state = torrent.state.orEmpty()
            if ("failed" in state || "error" in state) linkDead()
            throw NotReady(torrent.progress)
        }
        return torrent.files.map { file -> RemoteFile(file.name, file.size) { address(torrent.id, file.id) } }
    }

    private suspend fun address(torrent: Long, file: Long): FileAddress {
        // it takes no more than that; a torrent can have many small files
        delay(REQUEST_PAUSE)
        val link = torBox { api.link(bearer(), token(), torrent, file) }?.jsonPrimitive?.contentOrNull
        return FileAddress(link?.toFileUrl() ?: linkRefused())
    }

    private val TorBoxTorrentDto.isReady: Boolean get() = finished && present

    private suspend fun bearer() = "Bearer ${token()}"

    private companion object {
        val REQUEST_PAUSE = 250.milliseconds
    }
}
