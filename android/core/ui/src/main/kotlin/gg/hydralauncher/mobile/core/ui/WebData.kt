package gg.hydralauncher.mobile.core.ui

import android.webkit.CookieManager
import android.webkit.WebStorage

/** Forgets what the sign-in and account pages stored, such as Hydra, Discord and Steam cookies. Call it on the main thread. */
fun clearWebData() {
    // Throws while the phone's WebView is missing or being updated.
    runCatching {
        WebStorage.getInstance().deleteAllData()
        CookieManager.getInstance().apply {
            removeAllCookies(null)
            // Otherwise they stay on disk for up to half a minute.
            flush()
        }
    }
}
