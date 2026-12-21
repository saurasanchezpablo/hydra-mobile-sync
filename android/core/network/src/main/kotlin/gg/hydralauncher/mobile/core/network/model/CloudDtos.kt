package gg.hydralauncher.mobile.core.network.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive

@Serializable
data class CloudSavesUsageDto(
    val cloudSaves: List<CloudSaveUsageDto> = emptyList(),
)

@Serializable
data class CloudSaveUsageDto(
    val objectId: String,
    val shop: String,
    val recompilationSlug: String? = null,
    val title: String? = null,
    val iconUrl: String? = null,
    val fileCount: Int = 0,
    val totalSizeBytes: Long = 0,
    val version: Int = 0,
    val platform: String? = null,
    val hostname: String? = null,
    val updatedAt: String? = null,
)

@Serializable
data class SubscriptionUsageDto(
    val gameArtifacts: Map<String, GameArtifactsUsageDto> = emptyMap(),
)

@Serializable
data class GameArtifactsUsageDto(
    val objectId: String,
    val shop: String,
    val iconUrl: String? = null,
    val artifactsLengthInBytes: Long = 0,
    val backupCount: Int = 0,
)

@Serializable
data class CloudSnapshotDto(
    val id: String,
    val version: Int = 0,
    val createdAt: String? = null,
    val updatedAt: String? = null,
    val fileCount: Int = 0,
    val totalSizeBytes: Long = 0,
)

@Serializable
data class GameArtifactDto(
    val id: String,
    val artifactLengthInBytes: Long = 0,
    val hostname: String? = null,
    val createdAt: String? = null,
    val updatedAt: String? = null,
    val label: String? = null,
    val isFrozen: Boolean = false,
    // the self-hosted server's list of every game's backups names the game
    val shop: String? = null,
    val objectId: String? = null,
    val gameName: String? = null,
    val gameCoverUrl: String? = null,
)

/** A self-hosted server's snapshot from `all-snapshots`; a recompilation's [objectId] is `id:slug`. */
@Serializable
data class LibrarySnapshotDto(
    val id: String,
    val version: Int = 0,
    val updatedAt: String? = null,
    val fileCount: Int = 0,
    val totalSizeBytes: Long = 0,
    val shop: String,
    val objectId: String,
    val hostname: String? = null,
    val gameName: String? = null,
    val gameCoverUrl: String? = null,
    /** `current` for the save being synced, `retained` for a kept older one. */
    val status: String? = null,
)

@Serializable
data class GameArtifactLabelDto(val label: String)

@Serializable
data class CloudGiftDto(
    val id: String,
    val durationMonths: Int = 0,
    val message: String? = null,
    val status: String = "",
    val buyer: CloudGiftUserDto? = null,
)

@Serializable
data class CloudGiftUserDto(
    val id: String,
    val displayName: String = "",
    val profileImageUrl: String? = null,
)

@Serializable
data class EmulationSaveDto(
    val id: String,
    val platform: String? = null,
    val fileName: String? = null,
    val label: String? = null,
    val hostname: String? = null,
    val artifactLengthInBytes: Long? = null,
    val localLastModifiedAt: String? = null,
    val updatedAt: String? = null,
    val objectId: String? = null,
)

@Serializable
data class EmulationSaveLabelDto(val label: String)

@Serializable
data class SnapshotManifestDto(
    val variants: List<SnapshotVariantDto> = emptyList(),
    val files: List<SnapshotFileDto> = emptyList(),
)

@Serializable
data class SnapshotVariantDto(
    val variantId: JsonPrimitive,
    val kind: String = "default",
    val steamId64: String? = null,
    val concreteFolderId: String? = null,
)

@Serializable
data class SnapshotFileDto(
    val variantId: JsonPrimitive,
    val rawPath: String = "",
    val relativePath: String = "",
    val sizeBytes: Long = 0,
    val lastModifiedAt: String? = null,
)
