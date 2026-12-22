package gg.hydralauncher.mobile.core.downloads.debrid

import gg.hydralauncher.mobile.core.downloads.DownloadProblem
import gg.hydralauncher.mobile.core.downloads.FileAddress
import gg.hydralauncher.mobile.core.downloads.LinkSource
import gg.hydralauncher.mobile.core.downloads.NotReady
import gg.hydralauncher.mobile.core.downloads.RemoteFile
import gg.hydralauncher.mobile.core.downloads.linkRefused
import gg.hydralauncher.mobile.core.downloads.toFileUrl
import gg.hydralauncher.mobile.core.model.DownloadFailure
import gg.hydralauncher.mobile.core.network.debrid.DebridException
import gg.hydralauncher.mobile.core.network.debrid.PremiumizeApi
import gg.hydralauncher.mobile.core.network.debrid.premiumize
import gg.hydralauncher.mobile.core.network.model.PremiumizeFileDto
import java.util.concurrent.ConcurrentHashMap

/** Opens torrents once Premiumize has them. */
internal class Premiumize(private val api: PremiumizeApi, private val token: suspend () -> String) : LinkSource {

    /** The transfers it was asked for, by hash. */
    private val added = ConcurrentHashMap<String, String>()

    override suspend fun files(link: String): List<RemoteFile> {
        val files = try {
            contents(link)
        } catch (refusal: DebridException) {
            // it says the same of a torrent it doesn't have and of one it won't take
            if (refusal.reason != DebridException.Reason.Refused) throw refusal
            throw fetch(link)
        }
        return files.map { file ->
            // the links are already here, so only a second try has to ask
            var known = file.link
            RemoteFile(file.path, file.size) {
                val address = known ?: contents(link).firstOrNull { it.path == file.path }?.link
                known = null
                FileAddress(address?.toFileUrl() ?: linkRefused())
            }
        }
    }

    private suspend fun contents(magnet: String): List<PremiumizeFileDto> = premiumize { api.files(token(), magnet) }.content

    /** Has Premiumize get the torrent, if it isn't at it already, and says how that's going. */
    private suspend fun fetch(magnet: String): Exception {
        val hash = infoHash(magnet) ?: return DownloadProblem(DownloadFailure.LinkDead)
        val (failed, going) = premiumize { api.transfers(token()) }.transfers
            .filter { hash in it.src?.lowercase().orEmpty() }
            .partition { it.status in Failed }
        going.firstOrNull()?.let { return NotReady(it.progress) }
        // one that failed before gets another go, but not the one that was just asked for
        val last = added.remove(hash)
        if (failed.any { it.id == last }) return DownloadProblem(DownloadFailure.LinkDead)
        added[hash] = premiumize { api.addMagnet(token(), magnet) }.id
        return NotReady()
    }

    private companion object {
        val Failed = setOf("error", "banned", "timeout", "deleted")
    }
}
