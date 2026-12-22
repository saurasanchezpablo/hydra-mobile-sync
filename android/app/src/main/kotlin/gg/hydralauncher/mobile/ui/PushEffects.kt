package gg.hydralauncher.mobile.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import gg.hydralauncher.mobile.core.model.NotificationKind
import gg.hydralauncher.mobile.core.model.UserSummary
import gg.hydralauncher.mobile.core.ui.isSettled
import gg.hydralauncher.mobile.feature.cloud.navigation.navigateToCloudGift
import gg.hydralauncher.mobile.feature.downloads.navigation.navigateToDownloads
import gg.hydralauncher.mobile.feature.friends.navigation.navigateToConversation
import gg.hydralauncher.mobile.feature.friends.navigation.navigateToOfficialChat
import gg.hydralauncher.mobile.feature.game.navigation.navigateToGame
import gg.hydralauncher.mobile.feature.game.navigation.navigateToReviewThread
import gg.hydralauncher.mobile.feature.notifications.navigation.navigateToNotifications
import gg.hydralauncher.mobile.feature.notifications.openNotificationTarget
import gg.hydralauncher.mobile.feature.profile.navigation.navigateToProfile
import gg.hydralauncher.mobile.feature.screenshots.navigation.navigateToScreenshot

sealed interface PushTarget {
    data class Conversation(val friend: UserSummary) : PushTarget
    data object OfficialChat : PushTarget
    data class Notification(val kind: NotificationKind) : PushTarget
    data object FriendRequests : PushTarget
    data object Downloads : PushTarget
}

@Composable
internal fun PushNavigationEffect(
    viewModel: HydraAppViewModel,
    navController: NavHostController,
    onMyProfileClick: () -> Unit,
    onSouvenirClick: (ownerId: String, souvenirId: String) -> Unit,
    onFriendRequestsClick: () -> Unit,
) {
    val target by viewModel.pushTarget.collectAsStateWithLifecycle()
    LaunchedEffect(target) {
        val current = target ?: return@LaunchedEffect
        while (!navController.isSettled) withFrameNanos { }
        when (current) {
            is PushTarget.Conversation -> navController.navigateToConversation(current.friend)
            PushTarget.OfficialChat -> navController.navigateToOfficialChat()
            PushTarget.FriendRequests -> onFriendRequestsClick()
            PushTarget.Downloads -> navController.navigateToDownloads()
            is PushTarget.Notification -> {
                val opened = openNotificationTarget(
                    current.kind,
                    onProfileClick = navController::navigateToProfile,
                    onMyProfileClick = onMyProfileClick,
                    onGameClick = navController::navigateToGame,
                    onReviewClick = navController::navigateToReviewThread,
                    onScreenshotClick = navController::navigateToScreenshot,
                    onCloudGiftClick = navController::navigateToCloudGift,
                    onSouvenirClick = onSouvenirClick,
                )
                if (!opened) navController.navigateToNotifications()
            }
        }
        viewModel.consumePushTarget()
    }
}

@Composable
internal fun NotificationPermissionEffect(viewModel: HydraAppViewModel) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val available by viewModel.pushAvailable.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(available) {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (available && !granted && viewModel.claimNotificationPermissionPrompt()) {
            launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}
