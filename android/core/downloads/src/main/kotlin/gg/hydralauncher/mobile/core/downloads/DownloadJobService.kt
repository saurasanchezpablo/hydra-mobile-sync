package gg.hydralauncher.mobile.core.downloads

import android.app.job.JobParameters
import android.app.job.JobService
import android.os.Build
import androidx.annotation.RequiresApi
import dagger.hilt.android.AndroidEntryPoint
import gg.hydralauncher.mobile.core.model.GameDownload
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** The queue as a transfer the user started: it has no time limit, and Android runs it again after a restart. */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
@AndroidEntryPoint
internal class DownloadJobService : JobService() {

    @Inject lateinit var queue: DownloadQueue
    @Inject lateinit var host: AndroidDownloadHost
    @Inject lateinit var notifications: DownloadNotifications

    private var work: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        fun show(downloads: List<GameDownload>) =
            setNotification(params, DownloadNotifications.PROGRESS_ID, notifications.progress(downloads), JOB_END_NOTIFICATION_POLICY_REMOVE)
        // Android wants one right away
        show(queue.downloads.value)
        work = CoroutineScope(Dispatchers.Main.immediate).launch {
            host.serve(queue, ::show) { jobFinished(params, false) }
        }
        return true
    }

    /** The allowed network is gone, or Android needs the phone for something else. True: run it again later. */
    override fun onStopJob(params: JobParameters): Boolean {
        work?.cancel()
        return queue.hasWork
    }

    override fun onDestroy() {
        work?.cancel()
        super.onDestroy()
    }
}
