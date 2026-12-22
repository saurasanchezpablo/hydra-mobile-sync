package gg.hydralauncher.mobile.core.downloads.hosters

import gg.hydralauncher.mobile.core.downloads.DownloadProblem
import gg.hydralauncher.mobile.core.downloads.FileAddress
import gg.hydralauncher.mobile.core.downloads.linkRefused
import gg.hydralauncher.mobile.core.downloads.toFileUrl
import gg.hydralauncher.mobile.core.model.DownloadFailure
import gg.hydralauncher.mobile.core.network.HydraApi
import gg.hydralauncher.mobile.core.network.model.LockedLinkDto
import gg.hydralauncher.mobile.core.network.model.UnlockedLinkDto
import java.io.IOException
import retrofit2.HttpException

/** Hydra has accounts of its own with these two, and hands out addresses to its users. */
internal fun datanodes(api: HydraApi) = singleFile { link ->
    unlocked(refused = DownloadFailure.LinkRefused) { api.unlockDatanodes(LockedLinkDto(link)) }
}

internal fun vikingFile(api: HydraApi) = singleFile { link ->
    unlocked(refused = DownloadFailure.NeedsHydraCloud) { api.unlockVikingFile(LockedLinkDto(link)) }
}

private suspend fun unlocked(refused: DownloadFailure, unlock: suspend () -> UnlockedLinkDto): FileAddress = try {
    FileAddress(unlock().link?.toFileUrl() ?: linkRefused())
} catch (error: HttpException) {
    throw when (error.code()) {
        401 -> DownloadProblem(DownloadFailure.NeedsSignIn, cause = error)
        402, 403 -> DownloadProblem(refused, cause = error)
        404 -> DownloadProblem(DownloadFailure.LinkDead, cause = error)
        // Hydra's own limit with the hoster is used up
        in 400..499 -> DownloadProblem(DownloadFailure.LinkRefused, cause = error)
        else -> IOException("Hydra answered ${error.code()}", error)
    }
}
