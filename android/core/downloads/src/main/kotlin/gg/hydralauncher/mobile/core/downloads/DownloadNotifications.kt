package gg.hydralauncher.mobile.core.downloads

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.text.format.Formatter
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import gg.hydralauncher.mobile.core.model.GameDownload
import gg.hydralauncher.mobile.core.model.GameDownload.Status
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

/** Opens the app on its Downloads screen. */
const val ACTION_OPEN_DOWNLOADS = "gg.hydralauncher.mobile.action.OPEN_DOWNLOADS"

@Singleton
internal class DownloadNotifications @Inject constructor(@ApplicationContext private val context: Context) {

    private val manager = NotificationManagerCompat.from(context)

    /** The one shown while the queue runs, about the download being worked on. */
    fun progress(downloads: List<GameDownload>): Notification {
        val pending = downloads.filter { it.status !in Idle }
        val current = pending.firstOrNull { it.status != Status.Queued } ?: pending.firstOrNull()
        val percent = current?.progress?.let { (it * 100).roundToInt() }
        val line = when (current?.status) {
            Status.Downloading -> listOfNotNull(
                percent?.let { "$it%" },
                context.getString(R.string.downloads_speed, Formatter.formatShortFileSize(context, current.bytesPerSecond)),
            ).joinToString(" · ")
            Status.Unpacking -> context.getString(R.string.downloads_unpacking)
            Status.WaitingForNetwork -> context.getString(R.string.downloads_waiting)
            Status.WaitingForGame -> context.getString(R.string.downloads_waiting_game)
            else -> context.getString(R.string.downloads_preparing)
        }
        val others = pending.size - 1
        return builder()
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(current?.gameTitle ?: context.getString(R.string.downloads_channel))
            .setContentText(line)
            .setSubText(if (others > 0) context.resources.getQuantityString(R.plurals.downloads_queued, others, others) else null)
            .setProgress(100, percent ?: 0, percent == null && current?.status !in Waiting)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    // without the permission the system drops it, and the Downloads screen says the same
    @SuppressLint("MissingPermission")
    fun showFinished(download: GameDownload) {
        val failed = download.status == Status.Failed
        manager.notify(
            download.id,
            FINISHED_ID,
            builder()
                .setSmallIcon(if (failed) android.R.drawable.stat_notify_error else android.R.drawable.stat_sys_download_done)
                .setContentTitle(download.gameTitle)
                .setContentText(context.getString(if (failed) R.string.downloads_failed else R.string.downloads_completed))
                .setAutoCancel(true)
                .build(),
        )
    }

    fun dismissFinished(id: String) = manager.cancel(id, FINISHED_ID)

    private fun builder(): NotificationCompat.Builder {
        manager.createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName(context.getString(R.string.downloads_channel))
                .build(),
        )
        val open = Intent(ACTION_OPEN_DOWNLOADS)
            .setPackage(context.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return NotificationCompat.Builder(context, CHANNEL)
            .setContentIntent(PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
    }

    companion object {
        const val PROGRESS_ID = 41_001
        private const val FINISHED_ID = 41_002
        private const val CHANNEL = "downloads"
        private val Waiting = setOf(Status.WaitingForNetwork, Status.WaitingForGame)
        private val Idle = setOf(Status.Paused, Status.Completed, Status.Failed)
    }
}
