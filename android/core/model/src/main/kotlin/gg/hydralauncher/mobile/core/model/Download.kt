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
    /** Null when the option has no torrent, only links to file hosters. */
    val magnet: String?,
)

/** A service that turns torrents and hosters' links into fast downloads, for people with an account there. */
enum class DebridService(val title: String) {
    RealDebrid("Real-Debrid"),
    Premiumize("Premiumize"),
    AllDebrid("AllDebrid"),
    TorBox("TorBox"),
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

enum class SetTokenResult { Saved, Rejected, Unreachable }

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
) {
    enum class Status { Queued, WaitingForNetwork, FetchingDetails, Checking, Downloading, Unpacking, Paused, Completed, Failed }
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
}

sealed interface StartDownloadResult {
    data object Started : StartDownloadResult
    data object AlreadyAdded : StartDownloadResult
    data class NoSpace(val missingBytes: Long) : StartDownloadResult
}
