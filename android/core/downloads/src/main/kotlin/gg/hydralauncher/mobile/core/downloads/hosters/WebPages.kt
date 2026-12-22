package gg.hydralauncher.mobile.core.downloads.hosters

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Opens pages in the phone's browser engine, unseen, for hosters whose own scripts have to run. */
internal interface WebPages {
    /** The page is still loading when [use] starts, and is closed after it. */
    suspend fun <T> open(url: String, use: suspend (WebPage) -> T): T
}

internal fun interface WebPage {
    /** What [script] comes to, as JSON. It can't wait for a promise. */
    suspend fun run(script: String): String
}

internal class AndroidWebPages @Inject constructor(@ApplicationContext private val context: Context) : WebPages {

    /** A browser takes a lot of memory. */
    private val oneAtATime = Mutex()

    override suspend fun <T> open(url: String, use: suspend (WebPage) -> T): T = oneAtATime.withLock {
        val view = withContext(NonCancellable + Dispatchers.Main) { load(url) }
        try {
            use { script ->
                withContext(Dispatchers.Main) {
                    suspendCancellableCoroutine { waiting -> view.evaluateJavascript(script) { if (waiting.isActive) waiting.resume(it ?: "null") } }
                }
            }
        } finally {
            withContext(NonCancellable + Dispatchers.Main) { view.destroy() }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun load(url: String): WebView {
        val view = try {
            WebView(context)
        } catch (error: RuntimeException) {
            // missing, or being updated right now
            throw IOException("The phone's WebView isn't available", error)
        }
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowContentAccess = false
            allowFileAccess = false
        }
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = request.url.scheme != "https"

            // or else the app goes down with the page
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail) = true
        }
        view.loadUrl(url)
        return view
    }
}
