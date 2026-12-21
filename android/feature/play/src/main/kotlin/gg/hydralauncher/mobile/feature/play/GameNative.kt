package gg.hydralauncher.mobile.feature.play

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject

/**
 * Opens games in the GameNative app, which keeps its own copy of what it needs. Hydra never puts
 * a game in GameNative's own folder: GameNative would move the files out of Hydra's reach.
 */
internal class GameNative @Inject constructor(@ApplicationContext private val context: Context) {
    val isInstalled: Boolean get() = playIntent(1).resolveActivity(context.packageManager) != null

    /** The setup with the folder's number in GameNative, which GameNative may have changed. */
    fun identify(setup: PlaySetup): PlaySetup {
        val folder = File(setup.folder)
        return if (hasFileAccess() && folder.isDirectory) setup.copy(gameNativeId = gameNativeId(folder)) else setup
    }

    fun play(activity: Activity, setup: PlaySetup): PlayResult {
        val id = setup.gameNativeId
        if (id == null || !isInstalled) return PlayResult.NeedsSetup
        return start(activity, playIntent(id))
    }

    fun open(activity: Activity): PlayResult =
        context.packageManager.getLaunchIntentForPackage(PACKAGE)?.let { start(activity, it) } ?: PlayResult.NeedsSetup

    private fun start(activity: Activity, intent: Intent): PlayResult = try {
        activity.startActivity(intent)
        PlayResult.Started
    } catch (_: ActivityNotFoundException) {
        PlayResult.NeedsSetup
    }

    private fun playIntent(id: Int) = Intent("$PACKAGE.LAUNCH_GAME")
        .setPackage(PACKAGE)
        .putExtra("app_id", id)
        .putExtra("game_source", "CUSTOM_GAME")
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    companion object {
        private const val PACKAGE = "app.gamenative"
        const val DOWNLOAD_URL = "https://github.com/utkarshdalal/GameNative/releases/latest"
    }
}
