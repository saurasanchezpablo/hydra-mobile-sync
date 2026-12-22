package gg.hydralauncher.mobile.feature.downloads.navigation

import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import gg.hydralauncher.mobile.core.ui.ProvideNavTransition
import gg.hydralauncher.mobile.core.ui.navigateOnce
import gg.hydralauncher.mobile.feature.downloads.DebridScreen
import gg.hydralauncher.mobile.feature.downloads.DownloadOptionsScreen
import gg.hydralauncher.mobile.feature.downloads.DownloadSourcesScreen
import gg.hydralauncher.mobile.feature.downloads.DownloadsScreen
import kotlinx.serialization.Serializable

@Serializable
data object DownloadsRoute

@Serializable
data object DownloadSourcesRoute

@Serializable
data object DebridRoute

@Serializable
data class DownloadOptionsRoute(val gameId: String, val title: String, val coverUrl: String? = null)

fun NavController.navigateToDownloads() = navigateOnce(DownloadsRoute)

fun NavController.navigateToDownloadSources() = navigateOnce(DownloadSourcesRoute)

fun NavController.navigateToDebrid() = navigateOnce(DebridRoute)

fun NavController.navigateToDownloadOptions(gameId: String, title: String, coverUrl: String?) =
    navigateOnce(DownloadOptionsRoute(gameId, title, coverUrl))

fun NavGraphBuilder.downloadScreens(
    onBack: () -> Unit,
    onGameClick: (gameId: String) -> Unit,
    onDownloadsClick: () -> Unit,
    onSourcesClick: () -> Unit,
    onDebridClick: () -> Unit,
) {
    composable<DownloadsRoute> {
        ProvideNavTransition {
            DownloadsScreen(onBack = onBack, onGameClick = onGameClick)
        }
    }
    composable<DownloadSourcesRoute> {
        ProvideNavTransition {
            DownloadSourcesScreen(onBack = onBack)
        }
    }
    composable<DebridRoute> {
        ProvideNavTransition {
            DebridScreen(onBack = onBack)
        }
    }
    composable<DownloadOptionsRoute> {
        ProvideNavTransition {
            DownloadOptionsScreen(onBack = onBack, onDownloadsClick = onDownloadsClick, onSourcesClick = onSourcesClick, onDebridClick = onDebridClick)
        }
    }
}
