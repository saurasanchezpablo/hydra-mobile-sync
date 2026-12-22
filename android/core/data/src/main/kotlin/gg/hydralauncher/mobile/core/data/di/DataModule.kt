package gg.hydralauncher.mobile.core.data.di

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import gg.hydralauncher.mobile.core.data.auth.DebridTokenStore
import gg.hydralauncher.mobile.core.data.auth.EncryptedDebridTokenStore
import gg.hydralauncher.mobile.core.data.auth.EncryptedSessionStore
import gg.hydralauncher.mobile.core.data.auth.KeystoreSessionCipher
import gg.hydralauncher.mobile.core.data.auth.SessionCipher
import gg.hydralauncher.mobile.core.data.auth.SessionManager
import gg.hydralauncher.mobile.core.data.auth.SessionStore
import gg.hydralauncher.mobile.core.data.chat.AndroidChatImagePreparer
import gg.hydralauncher.mobile.core.data.chat.ChatImagePreparer
import gg.hydralauncher.mobile.core.data.local.PreferencesDisplayRepository
import gg.hydralauncher.mobile.core.data.local.PreferencesLibrarySearchHistoryRepository
import gg.hydralauncher.mobile.core.data.local.PreferencesOnboardingRepository
import gg.hydralauncher.mobile.core.data.local.PreferencesSearchHistoryRepository
import gg.hydralauncher.mobile.core.data.network.ConnectivityNetworkMonitor
import gg.hydralauncher.mobile.core.data.network.NetworkCatalogueRepository
import gg.hydralauncher.mobile.core.data.network.NetworkChatRepository
import gg.hydralauncher.mobile.core.data.network.NetworkCloudRepository
import gg.hydralauncher.mobile.core.data.network.NetworkDebridRepository
import gg.hydralauncher.mobile.core.data.network.NetworkDownloadSourcesRepository
import gg.hydralauncher.mobile.core.data.network.NetworkFriendsRepository
import gg.hydralauncher.mobile.core.data.network.NetworkLeaderboardsRepository
import gg.hydralauncher.mobile.core.data.network.NetworkLibraryRepository
import gg.hydralauncher.mobile.core.data.network.NetworkNotificationsRepository
import gg.hydralauncher.mobile.core.data.network.NetworkOfficialChatRepository
import gg.hydralauncher.mobile.core.data.network.NetworkProfileRepository
import gg.hydralauncher.mobile.core.data.network.NetworkPushRepository
import gg.hydralauncher.mobile.core.data.network.NetworkRecompilationsRepository
import gg.hydralauncher.mobile.core.data.network.NetworkScreenshotsRepository
import gg.hydralauncher.mobile.core.data.network.NetworkSelfHostedRepository
import gg.hydralauncher.mobile.core.data.network.NetworkSettingsRepository
import gg.hydralauncher.mobile.core.data.repository.CatalogueRepository
import gg.hydralauncher.mobile.core.data.repository.ChatRepository
import gg.hydralauncher.mobile.core.data.repository.CloudRepository
import gg.hydralauncher.mobile.core.data.repository.DebridRepository
import gg.hydralauncher.mobile.core.data.repository.DisplayPreferencesRepository
import gg.hydralauncher.mobile.core.data.repository.DownloadSourcesRepository
import gg.hydralauncher.mobile.core.data.repository.FriendsRepository
import gg.hydralauncher.mobile.core.data.repository.LeaderboardsRepository
import gg.hydralauncher.mobile.core.data.repository.LibraryRepository
import gg.hydralauncher.mobile.core.data.repository.LibrarySearchHistoryRepository
import gg.hydralauncher.mobile.core.data.repository.NetworkMonitor
import gg.hydralauncher.mobile.core.data.repository.NotificationsRepository
import gg.hydralauncher.mobile.core.data.repository.OfficialChatRepository
import gg.hydralauncher.mobile.core.data.repository.OnboardingRepository
import gg.hydralauncher.mobile.core.data.repository.ProfileRepository
import gg.hydralauncher.mobile.core.data.repository.PushRepository
import gg.hydralauncher.mobile.core.data.repository.RecompilationsRepository
import gg.hydralauncher.mobile.core.data.repository.ScreenshotsRepository
import gg.hydralauncher.mobile.core.data.repository.SearchHistoryRepository
import gg.hydralauncher.mobile.core.data.repository.SelfHostedRepository
import gg.hydralauncher.mobile.core.data.repository.SessionRepository
import gg.hydralauncher.mobile.core.data.repository.SettingsRepository
import gg.hydralauncher.mobile.core.network.auth.AuthTokenSource

/**
 * Everything comes from the Hydra API. [SessionManager] holds the session and signs API calls
 * as [AuthTokenSource]; account data (library, friends, your profile, settings) follows it.
 * Recent searches stay on the device, and so do download sources without a server or Hydra Cloud.
 */
@Module
@InstallIn(SingletonComponent::class)
internal abstract class DataModule {
    @Binds abstract fun catalogue(impl: NetworkCatalogueRepository): CatalogueRepository
    @Binds abstract fun library(impl: NetworkLibraryRepository): LibraryRepository
    @Binds abstract fun friends(impl: NetworkFriendsRepository): FriendsRepository
    @Binds abstract fun chat(impl: NetworkChatRepository): ChatRepository
    @Binds abstract fun officialChat(impl: NetworkOfficialChatRepository): OfficialChatRepository
    @Binds abstract fun chatImages(impl: AndroidChatImagePreparer): ChatImagePreparer
    @Binds abstract fun profile(impl: NetworkProfileRepository): ProfileRepository
    @Binds abstract fun searchHistory(impl: PreferencesSearchHistoryRepository): SearchHistoryRepository
    @Binds abstract fun displayPreferences(impl: PreferencesDisplayRepository): DisplayPreferencesRepository
    @Binds abstract fun librarySearchHistory(impl: PreferencesLibrarySearchHistoryRepository): LibrarySearchHistoryRepository
    @Binds abstract fun settings(impl: NetworkSettingsRepository): SettingsRepository
    @Binds abstract fun notifications(impl: NetworkNotificationsRepository): NotificationsRepository
    @Binds abstract fun push(impl: NetworkPushRepository): PushRepository
    @Binds abstract fun screenshots(impl: NetworkScreenshotsRepository): ScreenshotsRepository
    @Binds abstract fun leaderboards(impl: NetworkLeaderboardsRepository): LeaderboardsRepository
    @Binds abstract fun cloud(impl: NetworkCloudRepository): CloudRepository
    @Binds abstract fun selfHosted(impl: NetworkSelfHostedRepository): SelfHostedRepository
    @Binds abstract fun downloadSources(impl: NetworkDownloadSourcesRepository): DownloadSourcesRepository
    @Binds abstract fun debrid(impl: NetworkDebridRepository): DebridRepository
    @Binds abstract fun debridTokens(impl: EncryptedDebridTokenStore): DebridTokenStore
    @Binds abstract fun recompilations(impl: NetworkRecompilationsRepository): RecompilationsRepository
    @Binds abstract fun session(impl: SessionManager): SessionRepository
    @Binds abstract fun authTokens(impl: SessionManager): AuthTokenSource
    @Binds abstract fun sessionStore(impl: EncryptedSessionStore): SessionStore
    @Binds abstract fun sessionCipher(impl: KeystoreSessionCipher): SessionCipher
    @Binds abstract fun onboarding(impl: PreferencesOnboardingRepository): OnboardingRepository
    @Binds abstract fun networkMonitor(impl: ConnectivityNetworkMonitor): NetworkMonitor
}
