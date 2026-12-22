package gg.hydralauncher.mobile.feature.settings.navigation

import androidx.compose.runtime.Composable
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import gg.hydralauncher.mobile.core.model.UserSummary
import gg.hydralauncher.mobile.core.ui.ProvideNavTransition
import gg.hydralauncher.mobile.core.ui.navigateOnce
import gg.hydralauncher.mobile.feature.settings.BlockedUsersScreen
import gg.hydralauncher.mobile.feature.settings.SettingsScreen
import gg.hydralauncher.mobile.feature.settings.SettingsSection
import gg.hydralauncher.mobile.feature.settings.SettingsSectionScreen
import kotlinx.serialization.Serializable

/** The Settings tab's root. The app's tab shell hosts it, so it is not a navigation destination. */
@Composable
fun SettingsTab(
    onMyProfileClick: (me: UserSummary) -> Unit,
    onSectionClick: (SettingsSection) -> Unit,
    onCloudSavesClick: () -> Unit,
    onDownloadsClick: () -> Unit,
    onDownloadSourcesClick: () -> Unit,
    onDebridClick: () -> Unit,
) {
    SettingsScreen(
        onMyProfileClick = onMyProfileClick,
        onSectionClick = onSectionClick,
        onCloudSavesClick = onCloudSavesClick,
        onDownloadsClick = onDownloadsClick,
        onDownloadSourcesClick = onDownloadSourcesClick,
        onDebridClick = onDebridClick,
    )
}

@Serializable
data class SettingsSectionRoute(val section: SettingsSection)

fun NavController.navigateToSettingsSection(section: SettingsSection) = navigateOnce(SettingsSectionRoute(section))

fun NavGraphBuilder.settingsSectionScreen(
    onBack: () -> Unit,
    onBlockedUsersClick: () -> Unit,
) {
    composable<SettingsSectionRoute> { entry ->
        ProvideNavTransition {
            SettingsSectionScreen(section = entry.toRoute<SettingsSectionRoute>().section, onBack = onBack, onBlockedUsersClick = onBlockedUsersClick)
        }
    }
}

@Serializable
data object BlockedUsersRoute

fun NavController.navigateToBlockedUsers() = navigateOnce(BlockedUsersRoute)

fun NavGraphBuilder.blockedUsersScreen(
    onBack: () -> Unit,
    onProfileClick: (UserSummary) -> Unit,
) {
    composable<BlockedUsersRoute> {
        ProvideNavTransition {
            BlockedUsersScreen(onBack = onBack, onProfileClick = onProfileClick)
        }
    }
}
