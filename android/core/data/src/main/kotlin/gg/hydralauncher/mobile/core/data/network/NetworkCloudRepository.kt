package gg.hydralauncher.mobile.core.data.network

import gg.hydralauncher.mobile.core.data.di.ApplicationScope
import gg.hydralauncher.mobile.core.data.repository.CloudRepository
import gg.hydralauncher.mobile.core.model.CloudBackup
import gg.hydralauncher.mobile.core.model.CloudBackupResult
import gg.hydralauncher.mobile.core.model.CloudBackupsSummary
import gg.hydralauncher.mobile.core.model.CloudGame
import gg.hydralauncher.mobile.core.model.CloudGift
import gg.hydralauncher.mobile.core.model.CloudSnapshot
import gg.hydralauncher.mobile.core.model.CloudSnapshotFile
import gg.hydralauncher.mobile.core.model.CloudSnapshotSummary
import gg.hydralauncher.mobile.core.model.EmulatorSave
import gg.hydralauncher.mobile.core.model.Game
import gg.hydralauncher.mobile.core.model.LibraryGame
import gg.hydralauncher.mobile.core.model.SnapshotVariant
import gg.hydralauncher.mobile.core.model.UserSummary
import gg.hydralauncher.mobile.core.network.HydraApi
import gg.hydralauncher.mobile.core.network.model.EmulationSaveLabelDto
import gg.hydralauncher.mobile.core.network.model.GameArtifactDto
import gg.hydralauncher.mobile.core.network.model.GameArtifactLabelDto
import gg.hydralauncher.mobile.core.network.model.LibrarySnapshotDto
import gg.hydralauncher.mobile.core.network.selfhosted.SelfHostedServer
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import retrofit2.HttpException

@Singleton
internal class NetworkCloudRepository @Inject constructor(
    private val api: HydraApi,
    private val account: AccountRepository,
    private val selfHosted: SelfHostedServer,
    @ApplicationScope scope: CoroutineScope,
) : CloudRepository {

    override val cloudActive: StateFlow<Boolean> = account.me
        .map { it?.cloudSubscription()?.active == true }
        .stateIn(scope, SharingStarted.Eagerly, account.me.value?.cloudSubscription()?.active == true)

    // like the desktop's stand-in subscription, but only for saves: the server keeps nothing else here
    override val savesAvailable: StateFlow<Boolean> = combine(cloudActive, selfHosted.states) { active, server -> active || server.url != null }
        .stateIn(scope, SharingStarted.Eagerly, cloudActive.value || selfHostedSet)

    private val selfHostedSet: Boolean get() = selfHosted.states.value.url != null

    override val confirmedMembership: StateFlow<Boolean?> = account.confirmedMembership

    private val changeEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    override val changes: SharedFlow<Unit> = changeEvents.asSharedFlow()

    override suspend fun cloudGames(): List<CloudGame> =
        if (selfHostedSet) selfHostedGames() else hydraCloudGames()

    private suspend fun hydraCloudGames(): List<CloudGame> = coroutineScope {
        val snapshots = async { api.cloudSavesUsage().cloudSaves }
        val backups = async { attempt { api.subscriptionUsage().gameArtifacts }.orEmpty() }
        val fromSnapshots = snapshots.await().map { save ->
            CloudGame(
                gameId = Game.id(save.shop, save.objectId),
                title = save.title?.takeIf { it.isNotBlank() } ?: save.objectId,
                iconUrl = save.iconUrl,
                recompilationSlug = save.recompilationSlug,
                snapshot = CloudSnapshotSummary(save.fileCount, save.totalSizeBytes, save.updatedAt?.let(::parseInstant) ?: 0L, save.hostname),
                backups = null,
            )
        }
        val legacy = backups.await()
            .filter { (_, usage) -> usage.backupCount > 0 }
            .map { (title, usage) ->
                CloudGame(
                    gameId = Game.id(usage.shop, usage.objectId),
                    title = title,
                    iconUrl = usage.iconUrl,
                    recompilationSlug = null,
                    snapshot = null,
                    backups = CloudBackupsSummary(usage.backupCount, usage.artifactsLengthInBytes),
                )
            }
            .associateBy { it.gameId }
        mergeCloudGames(fromSnapshots, legacy)
    }

    /**
     * The self-hosted server has no `/profile/usage`: the list comes from every game's snapshots and
     * backups instead. Backups are optional, as on Hydra Cloud (an older server may not keep them).
     */
    private suspend fun selfHostedGames(): List<CloudGame> = coroutineScope {
        val snapshots = async { api.allCloudSnapshots() }
        val backups = async { attempt { api.allGameArtifacts() }.orEmpty() }
        selfHostedCloudGames(snapshots.await(), backups.await())
    }

    override suspend fun snapshot(gameId: String, recompilationSlug: String?): CloudSnapshot? =
        api.cloudSnapshots(shopOf(gameId), objectIdOf(gameId), recompilationSlug).maxByOrNull { it.version }?.let { snapshot ->
            CloudSnapshot(
                id = snapshot.id,
                version = snapshot.version,
                fileCount = snapshot.fileCount,
                sizeBytes = snapshot.totalSizeBytes,
                updatedAt = snapshot.updatedAt?.let(::parseInstant) ?: 0L,
            )
        }

    override suspend fun deleteSnapshot(gameId: String, recompilationSlug: String?): Boolean =
        (attempt { api.deleteCloudSnapshots(shopOf(gameId), objectIdOf(gameId), recompilationSlug) } != null).alsoChanged()

    override suspend fun backups(gameId: String): List<CloudBackup> {
        if (shopOf(gameId) !in CloudRepository.BACKUP_SHOPS) return emptyList()
        return api.gameArtifacts(shopOf(gameId), objectIdOf(gameId))
            .map { artifact ->
                CloudBackup(
                    id = artifact.id,
                    label = artifact.label?.takeIf { it.isNotBlank() },
                    sizeBytes = artifact.artifactLengthInBytes,
                    hostname = artifact.hostname?.takeIf { it.isNotBlank() },
                    createdAt = artifact.createdAt?.let(::parseInstant) ?: 0L,
                    isPinned = artifact.isFrozen,
                )
            }
            .sortedWith(compareByDescending<CloudBackup> { it.isPinned }.thenByDescending { it.createdAt })
    }

    override suspend fun snapshotFiles(snapshotId: String): List<CloudSnapshotFile> {
        val manifest = api.snapshotManifest(snapshotId)
        val variants = manifest.variants.associate { variant ->
            variant.variantId.content to when (variant.kind) {
                "steam-account" -> SnapshotVariant.SteamAccount(variant.steamId64.orEmpty().takeLast(LAST_DIGITS))
                "opaque-folder" -> SnapshotVariant.Profile(variant.concreteFolderId.orEmpty().takeLast(LAST_DIGITS))
                else -> SnapshotVariant.Default
            }
        }
        return manifest.files.map { file ->
            CloudSnapshotFile(
                variant = variants[file.variantId.content] ?: SnapshotVariant.Default,
                rawPath = file.rawPath,
                relativePath = file.relativePath.replace('\\', '/'),
                sizeBytes = file.sizeBytes,
                modifiedAt = file.lastModifiedAt?.let(::parseInstant),
            )
        }
    }

    override suspend fun emulatorSaves(gameId: String): List<EmulatorSave> {
        if (shopOf(gameId) != LibraryGame.CLASSICS_SHOP) return emptyList()
        val objectId = objectIdOf(gameId)
        return api.emulationSaves(LibraryGame.CLASSICS_SHOP, objectId)
            .filter { it.objectId == objectId }
            .map { save ->
                EmulatorSave(
                    id = save.id,
                    name = save.label?.takeIf { it.isNotBlank() } ?: save.fileName.orEmpty(),
                    fileName = save.fileName?.takeIf { it.isNotBlank() },
                    sizeBytes = save.artifactLengthInBytes,
                    hostname = save.hostname?.takeIf { it.isNotBlank() },
                    modifiedAt = save.localLastModifiedAt?.let(::parseInstant),
                    label = save.label?.takeIf { it.isNotBlank() },
                )
            }
    }

    override suspend fun renameEmulatorSave(saveId: String, label: String): Boolean {
        val trimmed = label.trim().take(CloudRepository.BACKUP_LABEL_MAX).ifBlank { return false }
        return (attempt { api.renameEmulationSave(saveId, EmulationSaveLabelDto(trimmed)) } != null).alsoChanged()
    }

    override suspend fun deleteEmulatorSave(saveId: String): Boolean = (attempt { api.deleteEmulationSave(saveId) } != null).alsoChanged()

    override suspend fun renameBackup(backupId: String, label: String): Boolean {
        val trimmed = label.trim().take(CloudRepository.BACKUP_LABEL_MAX).ifBlank { return false }
        return (attempt { api.renameGameArtifact(backupId, GameArtifactLabelDto(trimmed)) } != null).alsoChanged()
    }

    override suspend fun setBackupPinned(backupId: String, pinned: Boolean): CloudBackupResult = backupCall {
        if (pinned) api.freezeGameArtifact(backupId) else api.unfreezeGameArtifact(backupId)
    }

    override suspend fun deleteBackup(backupId: String): CloudBackupResult = backupCall { api.deleteGameArtifact(backupId) }

    override suspend fun gift(giftId: String): CloudGift {
        val gift = api.cloudGift(giftId)
        return CloudGift(
            id = gift.id,
            months = gift.durationMonths,
            messageHtml = gift.message?.takeIf { it.isNotBlank() },
            buyer = gift.buyer?.let { UserSummary(it.id, it.displayName, it.profileImageUrl, isCloudSubscriber = false) },
            pendingAcceptance = gift.status == PENDING_ACCEPTANCE,
        )
    }

    override suspend fun acceptGift(giftId: String): Boolean {
        attempt { api.acceptCloudGift(giftId) } ?: return false
        attempt { account.refresh() }
        return true
    }

    private fun Boolean.alsoChanged(): Boolean = also { if (it) changeEvents.tryEmit(Unit) }

    private suspend inline fun backupCall(block: () -> Unit): CloudBackupResult = try {
        block()
        changeEvents.tryEmit(Unit)
        CloudBackupResult.Done
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: HttpException) {
        val body = runCatching { error.response()?.errorBody()?.string() }.getOrNull().orEmpty()
        when {
            FROZEN_LIMIT in body -> CloudBackupResult.PinLimitReached
            FROZEN_UNDELETABLE in body -> CloudBackupResult.PinnedCannotBeDeleted
            else -> CloudBackupResult.Failed
        }
    } catch (_: Exception) {
        CloudBackupResult.Failed
    }

    private fun shopOf(gameId: String) = gameId.substringBefore(':')

    private fun objectIdOf(gameId: String) = gameId.substringAfter(':')

    private companion object {
        const val PENDING_ACCEPTANCE = "PENDING_ACCEPTANCE"
        const val LAST_DIGITS = 4
        const val FROZEN_LIMIT = "game/frozen-artifact-limit-reached"
        const val FROZEN_UNDELETABLE = "game/frozen-artifact-cannot-be-deleted"
    }
}

/** Snapshots first, newest first, then the games that only have backups, by title. */
internal fun mergeCloudGames(fromSnapshots: List<CloudGame>, legacy: Map<String, CloudGame>): List<CloudGame> {
    val games = fromSnapshots.map { game ->
        if (game.recompilationSlug == null) game.copy(backups = legacy[game.gameId]?.backups) else game
    }
    val covered = games.filter { it.recompilationSlug == null }.mapTo(mutableSetOf()) { it.gameId }
    return games.sortedByDescending { it.snapshot?.updatedAt ?: 0L } +
        legacy.values.filter { it.gameId !in covered }.sortedBy { it.title.lowercase() }
}

internal fun selfHostedCloudGames(snapshots: List<LibrarySnapshotDto>, backups: List<GameArtifactDto>): List<CloudGame> {
    val fromSnapshots = snapshots.filter { it.status == null || it.status == CURRENT_SNAPSHOT }.map { save ->
        // the server keeps a recompilation as `launchboxId:slug`
        val (objectId, slug) = if (save.shop == LibraryGame.CLASSICS_SHOP && ':' in save.objectId) {
            save.objectId.substringBefore(':') to save.objectId.substringAfter(':')
        } else {
            save.objectId to null
        }
        CloudGame(
            gameId = Game.id(save.shop, objectId),
            title = save.gameName?.takeIf { it.isNotBlank() } ?: objectId,
            iconUrl = save.gameCoverUrl,
            recompilationSlug = slug,
            snapshot = CloudSnapshotSummary(save.fileCount, save.totalSizeBytes, save.updatedAt?.let(::parseInstant) ?: 0L, save.hostname),
            backups = null,
        )
    }
    val legacy = backups
        .filter { it.shop != null && it.objectId != null }
        .groupBy { Game.id(it.shop!!, it.objectId!!) }
        .mapValues { (gameId, artifacts) ->
            val named = artifacts.firstOrNull { !it.gameName.isNullOrBlank() }
            CloudGame(
                gameId = gameId,
                title = named?.gameName ?: gameId.substringAfter(':'),
                iconUrl = artifacts.firstNotNullOfOrNull { it.gameCoverUrl },
                recompilationSlug = null,
                snapshot = null,
                backups = CloudBackupsSummary(artifacts.size, artifacts.sumOf { it.artifactLengthInBytes }),
            )
        }
    return mergeCloudGames(fromSnapshots, legacy)
}

private const val CURRENT_SNAPSHOT = "current"
