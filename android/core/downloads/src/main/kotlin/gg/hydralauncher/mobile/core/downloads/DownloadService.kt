package gg.hydralauncher.mobile.core.downloads

import android.annotation.SuppressLint
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.getSystemService
import dagger.hilt.android.AndroidEntryPoint
import gg.hydralauncher.mobile.core.model.GameDownload
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** The queue on Android 13 and older, which don't have [DownloadJobService]'s kind of job. */
@AndroidEntryPoint
internal class DownloadService : Service() {

    @Inject lateinit var queue: DownloadQueue
    @Inject lateinit var host: AndroidDownloadHost
    @Inject lateinit var notifications: DownloadNotifications

    private var work: Job? = null

    private val wakeLock by lazy {
        getSystemService<PowerManager>()?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "hydra:downloads")?.apply { setReferenceCounted(false) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            show(queue.downloads.value)
        } catch (error: IllegalStateException) {
            // Android brought the service back by itself, and won't let it run in the background;
            // the queue goes on when the app is next opened
            Log.w("Downloads", "Can't go on in the background", error)
            stopSelf()
            return START_NOT_STICKY
        }
        if (work?.isActive != true) {
            work = CoroutineScope(Dispatchers.Main.immediate).launch { host.serve(queue, ::show, done = ::stopSelf) }
        }
        return START_STICKY
    }

    @SuppressLint("InlinedApi") // ServiceCompat leaves the type out before Android 10
    private fun show(downloads: List<GameDownload>) {
        val notification = notifications.progress(downloads)
        ServiceCompat.startForeground(this, DownloadNotifications.PROGRESS_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        // renewed with every bit of progress, so the phone can sleep while the queue waits for a network
        wakeLock?.acquire(WAKE_MS)
    }

    override fun onDestroy() {
        work?.cancel()
        wakeLock?.release()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private companion object {
        const val WAKE_MS = 5 * 60_000L
    }
}
