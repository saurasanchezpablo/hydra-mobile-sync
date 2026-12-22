package gg.hydralauncher.mobile.core.model

/** A list of downloads the user added by its address. */
data class DownloadSource(
    val url: String,
    val name: String,
    val status: Status,
    val downloadCount: Int,
) {
    /** How far Hydra is with matching the source's downloads to games. */
    enum class Status { Matching, Ready, Failed }
}

enum class AddSourceResult {
    Added,

    /** Added here, but the account's server didn't take it yet; it's sent again on the next sync. */
    AddedOnDeviceOnly,
    AlreadyAdded,
    InvalidUrl,
    Failed,
}

/** One download a source offers for a game. */
data class DownloadOption(
    val id: String,
    val title: String,
    val sourceName: String?,
    /** As the source wrote it, e.g. "6.98 GB". */
    val sizeLabel: String?,
    val sizeBytes: Long?,
    val uploadedAt: Long?,
    /** Empty when the app can't open any of its links. */
    val ways: List<DownloadWay>,
)

/** One way to get a [DownloadOption]. */
data class DownloadWay(
    val downloader: Downloader,
    /** More than one when the download comes in parts. */
    val links: List<String>,
)

/** A service that turns torrents and hosters' links into fast downloads, for people with an account there. */
enum class DebridService(val title: String) {
    RealDebrid("Real-Debrid"),
    Premiumize("Premiumize"),
    AllDebrid("AllDebrid"),
    TorBox("TorBox"),
}

/** What can fetch a download, named as on the desktop. The names are saved with each download. */
enum class Downloader(val title: String, val debrid: DebridService? = null) {
    Torrent("Torrent"),
    RealDebrid(DebridService.RealDebrid.title, DebridService.RealDebrid),
    Premiumize(DebridService.Premiumize.title, DebridService.Premiumize),
    AllDebrid(DebridService.AllDebrid.title, DebridService.AllDebrid),
    TorBox(DebridService.TorBox.title, DebridService.TorBox),
    Gofile("Gofile"),
    PixelDrain("PixelDrain"),
    Datanodes("Datanodes"),
    Mediafire("Mediafire"),
    FuckingFast("FuckingFast"),
    VikingFile("VikingFile"),
    Rootz("Rootz"),
    FileKeeper("FileKeeper"),
    ArchiveOrg("Archive.org"),
}

/** The user's account with a debrid service, as far as the app knows. */
data class DebridAccount(
    val service: DebridService,
    val state: State = State.NotSet,
    /** When the paid plan ends; null if the service doesn't say. */
    val paidUntil: Long? = null,
) {
    enum class State {
        NotSet,

        /** There's a token; the service hasn't said yet what it thinks of it, or can't be reached. */
        Unknown,
        Works,

        /** The token works, but the account has no paid plan. */
        Free,
        Rejected,
    }
}

enum class SetTokenResult {
    Saved,
    Rejected,
    Unreachable,

    /** The service takes it, but the phone couldn't store it. */
    NotSaved,
}

/** What has to be there before a [DownloadWay] can be used. */
enum class DownloadNeed { DebridToken, SignIn, HydraCloud }

data class OfferedWay(val way: DownloadWay, val need: DownloadNeed?)

/**
 * The ways to get an option, best one first: a debrid service the user pays for, then the torrent
 * and the hosters. Those that need something else first come last.
 */
fun offeredWays(ways: List<DownloadWay>, debrid: List<DebridAccount>, signedIn: Boolean, hydraCloud: Boolean): List<OfferedWay> {
    val usable = debrid.filter { it.state == DebridAccount.State.Works || it.state == DebridAccount.State.Unknown }.map { it.service }
    return ways.map { way ->
        val service = way.downloader.debrid
        OfferedWay(
            way,
            when {
                service != null -> DownloadNeed.DebridToken.takeIf { service !in usable }
                way.downloader == Downloader.VikingFile -> DownloadNeed.HydraCloud.takeIf { !hydraCloud }
                way.downloader == Downloader.Datanodes -> DownloadNeed.SignIn.takeIf { !signedIn }
                else -> null
            },
        )
    }.sortedWith(compareBy({ it.need != null }, { it.way.downloader.debrid == null }, { it.way.downloader }))
}

/** A game's download on this device. */
data class GameDownload(
    val id: String,
    val gameId: String,
    val gameTitle: String,
    val coverUrl: String?,
    val optionTitle: String,
    val status: Status,
    /** Where the files are, under the phone's Download folder. */
    val folder: String,
    val totalBytes: Long = 0,
    val doneBytes: Long = 0,
    val bytesPerSecond: Long = 0,
    /** From 0 to 1, for the step in [status]; null while it can't be told. */
    val progress: Float? = null,
    val failure: DownloadFailure? = null,
    /** With [DownloadFailure.NoSpace]: how much has to be freed. */
    val missingBytes: Long = 0,
    val downloader: Downloader = Downloader.Torrent,
    /** The link that failed, when the failure is about one. */
    val failedLink: String? = null,
) {
    enum class Status {
        Queued,
        WaitingForNetwork,
        FetchingDetails,

        /** Asking the hoster or debrid service for the files. A debrid service may have to get them first. */
        Preparing,
        Checking,
        Downloading,
        Unpacking,
        Paused,
        Completed,
        Failed,
    }
}

enum class DownloadFailure {
    NoSpace,

    /** Nobody answered with the torrent's details. */
    NoPeers,
    PasswordProtected,
    BadArchive,

    /** The files couldn't be written. */
    Storage,
    Torrent,

    /** The file is no longer there. */
    LinkDead,

    /** The hoster or service has the file but doesn't hand it over: a limit, a password, a fault of theirs. */
    LinkRefused,

    /** The debrid service doesn't take the token, or there's none. */
    TokenRejected,

    /** The debrid service wants a paid plan for this. */
    NotPremium,

    /** The debrid service is still getting the files itself. */
    StillPreparing,
    NeedsSignIn,
    NeedsHydraCloud,

    /** The hoster or service couldn't be reached, or kept breaking off. */
    Connection,
}

sealed interface StartDownloadResult {
    data object Started : StartDownloadResult
    data object AlreadyAdded : StartDownloadResult
    data class NoSpace(val missingBytes: Long) : StartDownloadResult
}
