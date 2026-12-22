package gg.hydralauncher.mobile.core.downloads

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import dagger.hilt.android.AndroidEntryPoint
import gg.hydralauncher.mobile.core.data.di.ApplicationScope
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Picks the queue up again after the phone restarts or the app updates. From Android 14 the job does that itself. */
@AndroidEntryPoint
internal class RestartReceiver : BroadcastReceiver() {

    @Inject lateinit var queue: DownloadQueue

    @Inject @ApplicationScope
    lateinit var scope: CoroutineScope

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
        val result = goAsync()
        scope.launch {
            try {
                queue.resumeQueue()
            } finally {
                result.finish()
            }
        }
    }
}
