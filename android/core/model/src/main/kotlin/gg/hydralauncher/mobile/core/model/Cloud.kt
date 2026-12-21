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
