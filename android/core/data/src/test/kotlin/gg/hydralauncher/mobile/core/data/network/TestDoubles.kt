package gg.hydralauncher.mobile.core.data.network

import gg.hydralauncher.mobile.core.data.local.OfflineStore
import gg.hydralauncher.mobile.core.data.repository.FriendsRepository
import gg.hydralauncher.mobile.core.data.repository.LibraryRepository
import gg.hydralauncher.mobile.core.data.repository.NetworkMonitor
import gg.hydralauncher.mobile.core.data.repository.PendingRemoval
import gg.hydralauncher.mobile.core.data.repository.SessionRepository
import gg.hydralauncher.mobile.core.model.AccountPage
import gg.hydralauncher.mobile.core.model.AddResult
import gg.hydralauncher.mobile.core.model.ArtworkKind
import gg.hydralauncher.mobile.core.model.ArtworkOption
import gg.hydralauncher.mobile.core.model.CollectionResult
import gg.hydralauncher.mobile.core.model.Friend
import gg.hydralauncher.mobile.core.model.FriendRequest
import gg.hydralauncher.mobile.core.model.Game
import gg.hydralauncher.mobile.core.model.GameCollection
import gg.hydralauncher.mobile.core.model.LibraryGame
import gg.hydralauncher.mobile.core.model.UserSummary
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf

/** A session that is always signed in or always signed out. */
internal class TestSession(signedIn: Boolean) : SessionRepository {
    override val restored: StateFlow<Boolean> = MutableStateFlow(true)
    override val signedIn: StateFlow<Boolean> = MutableStateFlow(signedIn)
    override fun signInUrl(language: String) = ""
    override suspend fun accountUpdateUrl(page: AccountPage, language: String) = ""
    override fun isAccountUpdatedCallback(url: String) = false
    override fun isSignInHost(host: String) = false
    override fun isAuthCallback(url: String) = false
    override suspend fun completeSignIn(callbackUrl: String) = false
    override suspend fun signOut() = Unit
}

internal class EmptyLibrary : LibraryRepository {
    override val games: StateFlow<List<LibraryGame>> = MutableStateFlow(emptyList())
    override val collections: Flow<List<GameCollection>> = flowOf(emptyList())
    override fun isInLibrary(gameId: String): Flow<Boolean> = flowOf(false)
    override suspend fun addToLibrary(game: Game) = AddResult.Added
    override suspend fun removeFromLibrary(gameId: String) = false
    override fun beginRemove(gameId: String): PendingRemoval? = null
    override suspend fun toggleFavorite(gameId: String) = false
    override suspend fun createCollection(name: String): CollectionResult = CollectionResult.Failed
    override suspend fun renameCollection(collectionId: String, name: String): CollectionResult = CollectionResult.Failed
    override suspend fun deleteCollection(collectionId: String) = false
    override suspend fun setCollections(gameId: String, collectionIds: Set<String>) = false
    override suspend fun setCollectionOrder(collectionId: String, gameIds: List<String>) = false
    override suspend fun setPinned(gameId: String, pinned: Boolean) = false
    override suspend fun setHiddenFromOthers(gameId: String, hidden: Boolean) = false
    override suspend fun moveToHiddenGames(gameId: String) = false
    override suspend fun hiddenGames(): List<LibraryGame> = emptyList()
    override suspend fun restoreFromHiddenGames(game: LibraryGame) = false
    override suspend fun trackPlaytime(gameId: String, seconds: Long, playedAt: Long) = false
    override suspend fun updatePlaytime(gameId: String, hydraMinutes: Int) = false
    override suspend fun resetPlaytime(gameId: String) = false
    override suspend fun resetAchievements(gameId: String) = false
    override suspend fun artworkOptions(gameId: String, kind: ArtworkKind): List<ArtworkOption>? = null
    override suspend fun setArtwork(gameId: String, kind: ArtworkKind, option: ArtworkOption) = false
    override suspend fun uploadArtwork(gameId: String, kind: ArtworkKind, bytes: ByteArray, mimeType: String) = false
    override suspend fun resetArtwork(gameId: String, kind: ArtworkKind) = false
    override suspend fun sync() = false
}

internal class FixedFriends(
    friends: List<Friend> = emptyList(),
    requests: List<FriendRequest> = emptyList(),
) : FriendsRepository {
    override val friends: StateFlow<List<Friend>> = MutableStateFlow(friends)
    override val requests: StateFlow<List<FriendRequest>> = MutableStateFlow(requests)
    override suspend fun refreshRequests() = Unit
    override suspend fun refresh() = Unit
    override suspend fun acceptRequest(requestId: String) = false
    override suspend fun refuseRequest(requestId: String) = false
    override suspend fun cancelRequest(requestId: String) = true
    override suspend fun findByFriendCode(code: String): UserSummary? = null
    override suspend fun sendRequest(userId: String) = true
    override suspend fun undoFriendship(userId: String) = true
    override suspend fun blockUser(userId: String) = true
}

/** A device that is online, or not, until the test says otherwise. */
internal class TestNetwork(online: Boolean = true) : NetworkMonitor {
    override val isOnline = MutableStateFlow(online)
    override fun isUnmetered() = true
    override val unmetered = MutableStateFlow(true)
}

/** An empty offline store of its own, in a temporary directory. */
internal fun testOfflineStore(maxBrowseBytes: Long = Long.MAX_VALUE): OfflineStore {
    val root = Files.createTempDirectory("offline").toFile()
    return OfflineStore(File(root, "account"), File(root, "browse"), maxBrowseBytes)
}
