package gg.hydralauncher.mobile.core.data.network

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import gg.hydralauncher.mobile.core.data.di.ApplicationScope
import gg.hydralauncher.mobile.core.data.local.JsonFile
import gg.hydralauncher.mobile.core.data.repository.DownloadSourcesRepository
import gg.hydralauncher.mobile.core.data.repository.SessionRepository
import gg.hydralauncher.mobile.core.model.AddSourceResult
import gg.hydralauncher.mobile.core.model.DownloadOption
import gg.hydralauncher.mobile.core.model.DownloadSource
import gg.hydralauncher.mobile.core.network.HydraApi
import gg.hydralauncher.mobile.core.network.model.DownloadOptionDto
import gg.hydralauncher.mobile.core.network.model.DownloadSourceDto
import gg.hydralauncher.mobile.core.network.model.DownloadSourceIdsDto
import gg.hydralauncher.mobile.core.network.model.DownloadSourceUrlDto
import gg.hydralauncher.mobile.core.network.model.DownloadSourceUrlsDto
import gg.hydralauncher.mobile.core.network.selfhosted.SelfHostedServer
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import retrofit2.HttpException

/**
 * Hydra gives each source an id and matches its downloads to games; that part is public. The list
 * itself is kept in [file], and with the account when there's a self-hosted server or Hydra Cloud.
 */
@Singleton
internal class NetworkDownloadSourcesRepository(
    private val api: HydraApi,
    private val account: AccountRepository,
    private val session: SessionRepository,
    private val selfHosted: SelfHostedServer,
    private val file: JsonFile<List<SavedSource>>,
    scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
) : DownloadSourcesRepository {

    @Inject
    constructor(
        api: HydraApi,
        account: AccountRepository,
        session: SessionRepository,
        selfHosted: SelfHostedServer,
        @ApplicationContext context: Context,
        @ApplicationScope scope: CoroutineScope,
    ) : this(api, account, session, selfHosted, JsonFile(File(context.filesDir, FILE), ListSerializer(SavedSource.serializer())), scope)

    /** A source as this device keeps it. */
    @Serializable
    internal data class SavedSource(
        val url: String,
        val name: String,
        /** Hydra's id; null until Hydra has registered the source. */
        val id: String? = null,
        /** What Hydra says of it; null until it has been asked. */
        val status: String? = null,
        val downloadCount: Int = 0,
        val addedAt: Long = 0,
        /** The user whose account lists it, and where; null while it's only on this device. */
        val owner: String? = null,
        val store: String? = null,
    )

    /** Null until read from disk. */
    private val saved = MutableStateFlow<List<SavedSource>?>(null)

    /** Held by everything that changes the list, so a sync and an edit can't overwrite each other. */
    private val lock = Mutex()

    override val sources: StateFlow<List<DownloadSource>> = combine(saved, account.me, session.signedIn) { list, me, signedIn ->
        list.orEmpty().visibleTo(me?.id.takeIf { signedIn }).sortedByDescending { it.addedAt }.map { it.toModel() }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    init {
        scope.launch {
            saved.value = file.read().orEmpty()
            // an account's sources leave the device with it; the server gives them back at the next sign-in
            combine(session.restored, session.signedIn) { restored, signedIn -> restored && !signedIn }
                .collect { signedOut -> if (signedOut) lock.withLock { save(current().visibleTo(null)) } }
        }
    }

    override suspend fun refresh(): Boolean = lock.withLock {
        val synced = attemptResult { sync() }.isSuccess
        val registered = register()
        val ids = current().mapNotNull { it.id }
        val details = if (ids.isEmpty()) emptyList() else attempt { api.downloadSources(DownloadSourceIdsDto(ids)) } ?: return false
        val byId = details.associateBy { it.id }
        save(
            current().map { source ->
                val known = byId[source.id]?.let(source::with) ?: source
                // asked, and still no answer: nothing is being matched
                if (known.id != null && known.status == null) known.copy(status = UNREADABLE) else known
            },
        )
        synced && registered
    }

    override suspend fun add(url: String): AddSourceResult {
        val trimmed = url.trim()
        if (!isSourceUrl(trimmed)) return AddSourceResult.InvalidUrl
        return lock.withLock {
            if (current().any { sameUrl(it.url, trimmed) }) return AddSourceResult.AlreadyAdded
            val registered = attempt { api.registerDownloadSource(DownloadSourceUrlDto(trimmed)) }?.takeIf { it.id.isNotEmpty() }
                ?: return AddSourceResult.Failed
            save(current() + SavedSource(url = trimmed, name = trimmed, addedAt = clock()).with(registered))
            if (attemptResult { sync() }.isSuccess) AddSourceResult.Added else AddSourceResult.AddedOnDeviceOnly
        }
    }

    override suspend fun remove(source: DownloadSource): Boolean = lock.withLock {
        val match = current().firstOrNull { sameUrl(it.url, source.url) } ?: return true
        val removed = attemptResult {
            store()?.let { store ->
                api.deleteProfileDownloadSource(id = match.id.orEmpty(), url = match.url.takeIf { store.place != HYDRA_CLOUD })
            }
        }
        val gone = (removed.exceptionOrNull() as? HttpException)?.code() == HTTP_NOT_FOUND
        if (removed.isFailure && !gone && match.owner != null) return false
        save(current() - match)
        true
    }

    override suspend fun options(gameId: String): List<DownloadOption> {
        val sources = current().visibleTo(account.me.value?.id)
        val ids = sources.mapNotNull { it.id }
        if (ids.isEmpty()) {
            // "nothing for this game" would be a guess
            if (sources.any { it.status == null }) throw IOException("Hydra doesn't know the sources yet")
            return emptyList()
        }
        // only the first 100, as on the desktop
        return api.downloadOptions(gameId.substringBefore(':'), gameId.substringAfter(':'), ids, take = OPTIONS)
            .filter { it.uris.isNotEmpty() }
            .map(DownloadOptionDto::toModel)
            .sortedWith(compareBy<DownloadOption> { it.magnet == null }.thenByDescending { it.uploadedAt ?: 0L })
    }

    private suspend fun current(): List<SavedSource> = saved.first { it != null }.orEmpty()

    private suspend fun save(list: List<SavedSource>) {
        if (list == saved.value) return
        saved.value = list
        // leaving the screen halfway mustn't leave the file behind: the same list isn't written twice
        withContext(NonCancellable + Dispatchers.IO) { attempt { file.write(list) } }
    }

    /** Where the account's list is kept, or null when there's only this device. */
    private suspend fun store(): Store? {
        val me = account.current() ?: return null
        val server = selfHosted.states.value.url
        return when {
            server != null -> Store(me.id, server.toString())
            me.cloudSubscription()?.active == true -> Store(me.id, HYDRA_CLOUD)
            else -> null
        }
    }

    private data class Store(val owner: String, val place: String)

    /**
     * Takes over what the account lists, sends it what's only on this device, and drops what was
     * removed elsewhere: a source this same store had, and no longer lists.
     */
    private suspend fun sync() {
        val store = store() ?: return
        val remote = api.profileDownloadSources()
        val mine = current().visibleTo(store.owner)
        val (listed, unlisted) = mine.partition { source -> remote.any { sameUrl(it.url, source.url) } }
        val unsent = unlisted.filterNot { it.owner == store.owner && it.store == store.place }
        val added = remote.filter { entry -> entry.url.isNotBlank() && mine.none { sameUrl(it.url, entry.url) } }.map { entry ->
            SavedSource(
                url = entry.url,
                name = entry.name?.takeIf { it.isNotBlank() } ?: entry.url,
                id = entry.id.takeUnless { it.isEmpty() || Uuid.matches(it) },
                addedAt = entry.createdAt?.let(::parseInstant) ?: clock(),
            )
        }
        val kept = (listed + added).map { it.copy(owner = store.owner, store = store.place) }
        save(kept + unsent)
        if (unsent.isEmpty()) return
        api.addProfileDownloadSources(DownloadSourceUrlsDto(unsent.map { it.url }))
        save(kept + unsent.map { it.copy(owner = store.owner, store = store.place) })
    }

    /**
     * Gets Hydra's id for sources that came from a self-hosted server, whose ids are its own. A source
     * is only unreadable when Hydra says so; false when Hydra couldn't be asked.
     */
    private suspend fun register(): Boolean {
        var answered = true
        for (source in current().filter { it.id == null }) {
            val result = attemptResult { api.registerDownloadSource(DownloadSourceUrlDto(source.url)) }
            val code = (result.exceptionOrNull() as? HttpException)?.code()
            val refused = code in 400..499 && code !in NotAboutTheSource
            if (result.isFailure && !refused) {
                answered = false
                continue
            }
            val registered = result.getOrNull()?.takeIf { it.id.isNotEmpty() }
            save(current().map { if (it.url != source.url) it else if (registered != null) it.with(registered) else it.copy(status = UNREADABLE) })
        }
        return answered
    }

    private companion object {
        const val FILE = "download-sources.json"
        const val HYDRA_CLOUD = "cloud"
        const val OPTIONS = 100
        const val HTTP_NOT_FOUND = 404

        /** Signed out, timed out, too many requests. */
        val NotAboutTheSource = setOf(401, 408, 429)
        val Uuid = Regex("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")
    }
}

private const val UNREADABLE = "FAILED"

private typealias Saved = NetworkDownloadSourcesRepository.SavedSource

/** What [userId] may see (null: signed out): their own sources, and the ones only on this device. */
private fun List<Saved>.visibleTo(userId: String?): List<Saved> = filter { it.owner == null || it.owner == userId }

/** Keeps its own spelling of the URL: Hydra may write it differently. */
private fun Saved.with(details: DownloadSourceDto): Saved = copy(
    id = details.id,
    name = details.name?.takeIf { it.isNotBlank() } ?: name,
    status = details.status,
    downloadCount = details.downloadCount,
)

private fun Saved.toModel() = DownloadSource(
    url = url,
    name = name,
    status = when (status) {
        "MATCHED" -> DownloadSource.Status.Ready
        null, "PENDING_MATCHING", "MATCHING" -> DownloadSource.Status.Matching
        else -> DownloadSource.Status.Failed
    },
    downloadCount = downloadCount,
)

private fun DownloadOptionDto.toModel() = DownloadOption(
    id = id,
    title = title,
    sourceName = downloadSourceName?.takeIf { it.isNotBlank() },
    sizeLabel = fileSize?.takeIf { it.isNotBlank() },
    sizeBytes = fileSize?.let(::parseSize),
    uploadedAt = uploadDate?.let(::parseInstant)?.takeIf { it > 0 },
    magnet = uris.firstOrNull { it.startsWith("magnet:", ignoreCase = true) },
)

private fun sameUrl(a: String, b: String) = a.trim().trimEnd('/') == b.trim().trimEnd('/')

/** The desktop's rule: http, https or ftp, a host with a dot, no spaces. */
internal fun isSourceUrl(url: String): Boolean {
    val scheme = url.substringBefore("://", missingDelimiterValue = "").lowercase()
    val host = url.substringAfter("://").split('/', '?', '#').first()
    return scheme in setOf("http", "https", "ftp") && '.' in host && url.none { it.isWhitespace() }
}

/** Bytes in a source's "6.98 GB" or "6,98 GB"; null when it isn't a size. */
internal fun parseSize(text: String): Long? {
    val (number, unit) = Size.find(text)?.destructured ?: return null
    val exponent = "KMGT".indexOf(unit.uppercase().first()) + 1
    return (number.replace(',', '.').toDouble() * (1L shl (10 * exponent))).toLong()
}

private val Size = Regex("""(\d+(?:[.,]\d+)?)\s*([KMGT]i?B|B)""", RegexOption.IGNORE_CASE)
