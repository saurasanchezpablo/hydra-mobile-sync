package gg.hydralauncher.mobile

import android.app.Application
import android.os.Build
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import dagger.Lazy
import dagger.hilt.android.HiltAndroidApp
import gg.hydralauncher.mobile.analytics.Analytics
import gg.hydralauncher.mobile.feature.play.DownloadPauser
import gg.hydralauncher.mobile.feature.play.PlaytimeReporter
import gg.hydralauncher.mobile.feature.play.SaveSyncer
import gg.hydralauncher.mobile.push.AppForeground
import gg.hydralauncher.mobile.push.PushNotifier
import gg.hydralauncher.mobile.push.PushRegistrar
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

@HiltAndroidApp
class HydraApplication : Application(), SingletonImageLoader.Factory {

    // Lazy, so the process a game runs in doesn't build them.
    @Inject lateinit var imagePrefetcher: Lazy<ImagePrefetcher>
    @Inject lateinit var appForeground: Lazy<AppForeground>
    @Inject lateinit var pushNotifier: Lazy<PushNotifier>
    @Inject lateinit var pushRegistrar: Lazy<PushRegistrar>
    @Inject lateinit var analytics: Lazy<Analytics>
    @Inject lateinit var playtimeReporter: Lazy<PlaytimeReporter>
    @Inject lateinit var saveSyncer: Lazy<SaveSyncer>
    @Inject lateinit var downloadPauser: Lazy<DownloadPauser>

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        if (!isMainProcess()) return
        imagePrefetcher.get().start(scope)
        registerActivityLifecycleCallbacks(appForeground.get())
        pushNotifier.get().createChannels()
        pushRegistrar.get().start()
        analytics.get().start()
        playtimeReporter.get().start(scope)
        saveSyncer.get().start(scope)
        downloadPauser.get().start(scope)
    }

    /** Windows games run in a process of their own, which Android also starts with this class. */
    private fun isMainProcess() = Build.VERSION.SDK_INT < Build.VERSION_CODES.P || getProcessName() == packageName

    /**
     * Coil keeps every image it downloads on disk and serves it from there even offline. The
     * cache is sized for a large library's covers, heroes and logos (see [ImagePrefetcher]).
     */
    override fun newImageLoader(context: PlatformContext): ImageLoader = ImageLoader.Builder(context)
        .diskCache {
            DiskCache.Builder()
                .directory(context.cacheDir.resolve(IMAGE_CACHE_DIRECTORY))
                .maxSizeBytes(IMAGE_CACHE_BYTES)
                .build()
        }
        .build()

    private companion object {
        /** Coil's default location, so images cached before this loader existed are kept. */
        const val IMAGE_CACHE_DIRECTORY = "image_cache"
        const val IMAGE_CACHE_BYTES = 250L * 1024 * 1024
    }
}
