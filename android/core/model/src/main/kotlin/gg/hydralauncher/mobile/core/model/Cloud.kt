package gg.hydralauncher.mobile.core.model

data class CloudGame(
    val gameId: String,
    val title: String,
    val iconUrl: String?,
    val recompilationSlug: String?,
    val snapshot: CloudSnapshotSummary?,
    val backups: CloudBackupsSummary?,
)

data class CloudSnapshotSummary(
    val fileCount: Int,
    val sizeBytes: Long,
    val updatedAt: Long,
    val hostname: String?,
)

data class CloudBackupsSummary(
    val count: Int,
    val sizeBytes: Long,
)

data class CloudSnapshot(
    val id: String,
    val version: Int,
    val fileCount: Int,
    val sizeBytes: Long,
    val updatedAt: Long,
)

data class CloudBackup(
    val id: String,
    val label: String?,
    val sizeBytes: Long,
    val hostname: String?,
    val createdAt: Long,
    val isPinned: Boolean,
)

enum class CloudBackupResult { Done, PinLimitReached, PinnedCannotBeDeleted, Failed }

data class CloudGift(
    val id: String,
    val months: Int,
    val messageHtml: String?,
    val buyer: UserSummary?,
    val pendingAcceptance: Boolean,
)

data class EmulatorSave(
    val id: String,
    val name: String,
    val fileName: String?,
    val sizeBytes: Long?,
    val hostname: String?,
    val modifiedAt: Long?,
    val label: String?,
)

sealed interface SnapshotVariant {
    data object Default : SnapshotVariant
    data class SteamAccount(val lastDigits: String) : SnapshotVariant
    data class Profile(val lastDigits: String) : SnapshotVariant
}

data class CloudSnapshotFile(
    val variant: SnapshotVariant,
    val rawPath: String,
    val relativePath: String,
    val sizeBytes: Long,
    val modifiedAt: Long?,
)

/** The self-hosted server that keeps cloud saves in place of Hydra Cloud, as set up in Settings. */
data class SelfHostedServerStatus(val url: String? = null, val state: State = State.Off, val version: String? = null) {
    enum class State {
        /** No server: saves are Hydra Cloud's. */
        Off,
        Checking,
        Online,
        /** It answers, but without the cloud saves this app reads (or it's older than hydra-server 5.0.2). */
        Outdated,
        Unreachable,
    }
}

/** A game set up in the built-in player, as far as its saves need it. */
data class SaveSyncGame(
    val id: String,
    val title: String,
    val exe: String,
    val folder: String,
    /** The Wine prefix it runs in. */
    val prefix: String,
)

enum class SaveSyncStep {
    /** Brings the server's save over; never uploads. */
    BeforeGame,
    /**
     * A save missing on the phone only counts as deleted in the game right after a [BeforeGame]
     * that went well; otherwise it comes back.
     */
    BothWays,
    /** Ends a conflict with the phone's save. */
    KeepPhone,
    /** Ends a conflict with the server's save. */
    KeepServer,
}

/** What a sync ended with. In a [SaveSyncResult.Conflict] it says when each side's save last changed. */
data class SaveSyncReport(val result: SaveSyncResult, val phoneChangedAt: Long? = null, val serverChangedAt: Long? = null)

/** How the two sides stand after a sync. Whatever went wrong, the phone still has a whole save. */
enum class SaveSyncResult {
    /** Both have the same save, or neither has one. */
    InSync,
    /** The phone's save is newer and not uploaded yet. */
    PhoneAhead,
    /** Both changed since the last sync. Nothing was touched: someone has to choose. */
    Conflict,
    /** Some of the server's files have no place on this phone, or didn't arrive. */
    Incomplete,
    Offline,
    /** No server, nobody signed in, or the server doesn't keep this game's saves. */
    Unavailable,
    /** The game was never started, so it has no Windows folders to put saves in yet. */
    NeverStarted,
    Failed,
}
