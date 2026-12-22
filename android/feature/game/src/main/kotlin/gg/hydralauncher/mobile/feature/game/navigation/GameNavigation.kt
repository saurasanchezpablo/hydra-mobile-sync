package gg.hydralauncher.mobile.feature.game.navigation

import androidx.compose.runtime.Composable
import androidx.navigation.NavController
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import gg.hydralauncher.mobile.core.model.Game
import gg.hydralauncher.mobile.core.model.LeaderboardPeriod
import gg.hydralauncher.mobile.core.model.LeaderboardScope
import gg.hydralauncher.mobile.core.model.LibraryGame
import gg.hydralauncher.mobile.core.model.ScreenshotRef
import gg.hydralauncher.mobile.core.model.UserSummary
import gg.hydralauncher.mobile.core.ui.ProvideNavTransition
import gg.hydralauncher.mobile.core.ui.navigateOnce
import gg.hydralauncher.mobile.core.ui.popOnce
import gg.hydralauncher.mobile.feature.game.AchievementsScreen
import gg.hydralauncher.mobile.feature.game.CompareAchievementsScreen
import gg.hydralauncher.mobile.feature.game.GameScreen
import gg.hydralauncher.mobile.feature.game.ReviewThreadScreen
import gg.hydralauncher.mobile.feature.game.ReviewsScreen
import kotlinx.serialization.Serializable

@Serializable
data class GameRoute(val gameId: String, val fromSurprise: Boolean = false)

@Serializable
data class AchievementsRoute(val gameId: String)

@Serializable
data class CompareAchievementsRoute(val gameId: String, val userId: String)

@Serializable
data class ReviewsRoute(val gameId: String, val recompilationSlug: String? = null, val recompilationName: String? = null)

@Serializable
data class ReviewThreadRoute(val gameId: String, val reviewId: String, val recompilationSlug: String? = null)

fun NavController.navigateToGame(gameId: String) = navigateOnce(GameRoute(gameId))

fun NavController.navigateToSurpriseGame(gameId: String) = navigateOnce(GameRoute(gameId, fromSurprise = true))

fun NavController.replaceWithSurpriseGame(gameId: String) {
    val current = currentBackStackEntry?.destination?.id
    navigateOnce(GameRoute(gameId, fromSurprise = true)) {
        if (current != null) popUpTo(current) { inclusive = true }
    }
}

fun NavController.navigateBackToGame(gameId: String) {
    val previous = previousBackStackEntry
    if (previous?.destination?.hasRoute<GameRoute>() == true && previous.toRoute<GameRoute>().gameId == gameId) {
        popOnce()
    } else {
        navigateToGame(gameId)
    }
}

fun NavController.navigateToAchievements(gameId: String) = navigateOnce(AchievementsRoute(gameId))

fun NavController.navigateToReviews(gameId: String) = navigateOnce(ReviewsRoute(gameId))

fun NavController.navigateToCompareAchievements(gameId: String, userId: String) =
    navigateOnce(CompareAchievementsRoute(gameId, userId))

fun NavController.navigateToRecompilationReviews(objectId: String, slug: String, name: String) =
    navigateOnce(ReviewsRoute("${LibraryGame.CLASSICS_SHOP}:$objectId", recompilationSlug = slug, recompilationName = name))

fun NavController.navigateToReviewThread(gameId: String, reviewId: String, recompilationSlug: String? = null) =
    navigateOnce(ReviewThreadRoute(gameId, reviewId, recompilationSlug))

/** The game page plus its "See all" pages (achievements, reviews) and review threads. */
fun NavGraphBuilder.gameScreen(
    onBack: () -> Unit,
    onProfileClick: (UserSummary) -> Unit,
    onGameClick: (gameId: String) -> Unit,
    onAchievementsClick: (gameId: String) -> Unit,
    onReviewsClick: (gameId: String) -> Unit,
    onReviewClick: (gameId: String, reviewId: String, recompilationSlug: String?) -> Unit,
    onScreenshotClick: (screenshot: ScreenshotRef, browse: List<ScreenshotRef>) -> Unit,
    onScreenshotsClick: (gameId: String, title: String, mine: Boolean) -> Unit,
    onRankingClick: (gameId: String, title: String, coverUrl: String?, period: LeaderboardPeriod, scope: LeaderboardScope, metricId: String) -> Unit,
    onRecompilationClick: (objectId: String, slug: String) -> Unit,
    onDownloadOptionsClick: (Game) -> Unit,
    gameMenu: @Composable (gameId: String, open: Boolean, onOpened: () -> Unit) -> Unit,
    playSection: @Composable (game: Game) -> Unit,
    onNextSuggestion: (gameId: String) -> Unit,
) {
    composable<GameRoute> {
        ProvideNavTransition {
            GameScreen(
                onBack = onBack,
                onProfileClick = onProfileClick,
                onGameClick = onGameClick,
                onAchievementsClick = onAchievementsClick,
                onReviewsClick = onReviewsClick,
                onReviewClick = { gameId, reviewId -> onReviewClick(gameId, reviewId, null) },
                onScreenshotClick = onScreenshotClick,
                onScreenshotsClick = onScreenshotsClick,
                onRankingClick = onRankingClick,
                onRecompilationClick = onRecompilationClick,
                onDownloadOptionsClick = onDownloadOptionsClick,
                gameMenu = gameMenu,
                playSection = playSection,
                onNextSuggestion = onNextSuggestion,
            )
        }
    }
    composable<AchievementsRoute> {
        ProvideNavTransition {
            AchievementsScreen(onBack = onBack)
        }
    }
    composable<CompareAchievementsRoute> {
        ProvideNavTransition {
            CompareAchievementsScreen(onBack = onBack, onGameClick = onGameClick)
        }
    }
    composable<ReviewsRoute> { entry ->
        val slug = entry.toRoute<ReviewsRoute>().recompilationSlug
        ProvideNavTransition {
            ReviewsScreen(
                onBack = onBack,
                onProfileClick = onProfileClick,
                onReviewClick = { gameId, reviewId -> onReviewClick(gameId, reviewId, slug) },
            )
        }
    }
    composable<ReviewThreadRoute> {
        ProvideNavTransition {
            ReviewThreadScreen(onBack = onBack, onProfileClick = onProfileClick)
        }
    }
}
