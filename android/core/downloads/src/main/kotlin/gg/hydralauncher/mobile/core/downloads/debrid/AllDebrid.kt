package gg.hydralauncher.mobile.core.downloads.debrid

import gg.hydralauncher.mobile.core.downloads.DownloadProblem
import gg.hydralauncher.mobile.core.downloads.FileAddress
import gg.hydralauncher.mobile.core.downloads.LinkSource
import gg.hydralauncher.mobile.core.downloads.NotReady
import gg.hydralauncher.mobile.core.downloads.RemoteFile
import gg.hydralauncher.mobile.core.downloads.toFileUrl
import gg.hydralauncher.mobile.core.model.DownloadFailure
import gg.hydralauncher.mobile.core.network.HydraJson
import gg.hydralauncher.mobile.core.network.debrid.AllDebridApi
import gg.hydralauncher.mobile.core.network.debrid.allDebrid
import gg.hydralauncher.mobile.core.network.debrid.toException
import gg.hydralauncher.mobile.core.network.model.AllDebridLinkDto
import gg.hydralauncher.mobile.core.network.model.AllDebridMagnetDto
import gg.hydralauncher.mobile.core.network.model.AllDebridNodeDto
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject

/** Opens torrents once AllDebrid has them. */
internal class AllDebrid(private val api: AllDebridApi, private val token: suspend () -> String) : LinkSource {

    override suspend fun files(link: String): List<RemoteFile> {
        // it says at once if it has the torrent; adding one again changes nothing
        val added = allDebrid { api.addMagnet(bearer(), link) }.magnet()
        if (!added.ready) {
            val magnet = allDebrid { api.magnet(bearer(), added.id) }.magnet()
            if (magnet.statusCode < READY) throw NotReady(if (magnet.size > 0) magnet.downloaded.toFloat() / magnet.size else null)
            if (magnet.statusCode > READY) throw DownloadProblem(DownloadFailure.LinkDead)
        }
        val files = mutableListOf<RemoteFile>()
        fun add(node: AllDebridNodeDto, parent: String) {
            val address = node.link
            if (address != null) files += RemoteFile(parent + node.name, node.size) { unlock(address) }
            node.children.forEach { add(it, "$parent${node.name}/") }
        }
        allDebrid { api.files(bearer(), added.id) }.magnet().files.forEach { add(it, "") }
        return files
    }

    private suspend fun unlock(link: String): FileAddress {
        var file = HydraJson.decodeFromJsonElement<AllDebridLinkDto>(allDebrid { api.unlock(bearer(), link) })
        file.delayed?.takeIf { it != 0L }?.let { id ->
            file = HydraJson.decodeFromJsonElement<AllDebridLinkDto>(allDebrid { api.delayed(bearer(), id) })
            // asking for the link again gives the same wait, not a new one
            if (file.status == 1) throw NotReady()
        }
        return FileAddress(file.link?.toFileUrl() ?: throw DownloadProblem(DownloadFailure.LinkRefused))
    }

    /** The one magnet in an answer: in a list, in an object by number, or by itself. */
    private fun JsonElement.magnet(): AllDebridMagnetDto {
        val magnet = when (val magnets = jsonObject["magnets"]) {
            is JsonArray -> magnets.firstOrNull()
            is JsonObject -> if ("id" in magnets) magnets else magnets.values.firstOrNull()
            else -> null
        } ?: throw DownloadProblem(DownloadFailure.LinkRefused)
        return HydraJson.decodeFromJsonElement<AllDebridMagnetDto>(magnet).also { found -> found.error?.let { throw it.toException() } }
    }

    private suspend fun bearer() = "Bearer ${token()}"

    private companion object {
        const val READY = 4
    }
}
