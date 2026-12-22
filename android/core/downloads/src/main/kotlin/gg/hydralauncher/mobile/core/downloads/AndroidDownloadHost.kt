package gg.hydralauncher.mobile.core.downloads

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import gg.hydralauncher.mobile.core.model.GameDownload
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

/**
 * Runs the queue in [DownloadJobService] from Android 14, and in [DownloadService] before that.
 * Android 15 stops a data sync service after 6 hours a day; a transfer the user asked for, which is
 * what the job is, has no such limit.
 */
@Singleton
internal class AndroidDownloadHost @Inject constructor(
    @ApplicationContext private val context: Context,
    private val notifications: DownloadNotifications,
) : DownloadHost {

    /** The latest [serve]; one that Android stopped can still be closing its connections. Main thread only. */
    private var service: Job? = null

    /** A service of this process is running the queue. */
    val serving: Boolean get() = service != null

    override fun start(mobileData: Boolean, networksChanged: Boolean) = ContextCompat.getMainExecutor(context).execute {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            // scheduling it again stops the running job, so only when its network rule is out of date
            if (!serving || networksChanged) schedule(mobileData)
        } else if (!serving) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java))
            } catch (error: IllegalStateException) {
                // not allowed from the background; the queue goes on when the app is next opened
                Log.w(TAG, "Can't start the download service", error)
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun schedule(mobileData: Boolean) {
        val job = JobInfo.Builder(JOB_ID, ComponentName(context, DownloadJobService::class.java))
            .setUserInitiated(true)
            .setRequiredNetworkType(if (mobileData) JobInfo.NETWORK_TYPE_ANY else JobInfo.NETWORK_TYPE_UNMETERED)
            .setPersisted(true)
            .build()
        if (context.getSystemService(JobScheduler::class.java).schedule(job) != JobScheduler.RESULT_SUCCESS) {
            Log.w(TAG, "The download job wasn't accepted")
        }
    }

    /**
     * Runs [queue] until it has nothing left, then calls [done]. On the main thread, so that a
     * download added at the last moment either finds the queue still going or starts a new service.
     */
    suspend fun serve(queue: DownloadQueue, show: (List<GameDownload>) -> Unit, done: () -> Unit) = coroutineScope {
        val self = coroutineContext.job
        service = self
        val updates = launch {
            queue.downloads.collect {
                show(it)
                delay(UPDATE_MS)
            }
        }
        try {
            while (queue.hasWork) queue.run()
        } finally {
            if (service === self) service = null
        }
        done()
        updates.cancel()
    }

    override fun finished(download: GameDownload) = notifications.showFinished(download)

    override fun removed(id: String) = notifications.dismissFinished(id)

    private companion object {
        const val TAG = "Downloads"
        const val JOB_ID = 41_001
        const val UPDATE_MS = 1_000L
    }
}
