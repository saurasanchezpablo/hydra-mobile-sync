package gg.hydralauncher.mobile.feature.onboarding

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import gg.hydralauncher.mobile.core.designsystem.component.HydraTopBarButton
import gg.hydralauncher.mobile.core.designsystem.icon.HydraIcons
import gg.hydralauncher.mobile.core.designsystem.theme.HydraColors
import gg.hydralauncher.mobile.core.ui.clearWebData

/**
 * Hydra's hosted sign-in page (which also handles sign-up) in a web view, like the
 * desktop's auth window. The page finishes by navigating to `hydralauncher://auth?…`;
 * that navigation is caught and handed to [onAuthCallback] instead of being loaded.
 *
 * The app deliberately registers no `hydralauncher://` intent filter: the tokens never leave
 * this web view, so no other app can claim the scheme and receive them.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun SignInSheet(
    url: String,
    returning: Boolean,
    isAuthCallback: (String) -> Boolean,
    isSignInHost: (String) -> Boolean,
    onAuthCallback: (String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val latestIsCallback by rememberUpdatedState(isAuthCallback)
    val latestIsSignInHost by rememberUpdatedState(isSignInHost)
    val latestOnCallback by rememberUpdatedState(onAuthCallback)
    val uriHandler = LocalUriHandler.current
    val authHost = remember(url) { Uri.parse(url).host.orEmpty() }
    var webView by remember { mutableStateOf<WebView?>(null) }
    var progress by remember { mutableIntStateOf(0) }
    var host by remember { mutableStateOf(Uri.parse(url).host.orEmpty()) }

    BackHandler {
        val view = webView
        if (view != null && view.canGoBack()) view.goBack() else onClose()
    }

    Column(
        modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(top = 8.dp)
            .clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
            .background(HydraColors.Background)
            .imePadding(),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(56.dp)
                .background(HydraColors.SurfaceLow)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            HydraTopBarButton(
                icon = HydraIcons.Close,
                contentDescription = stringResource(R.string.onboarding_close_sign_in),
                onClick = onClose,
            )
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.onboarding_sign_in_title), fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, color = HydraColors.Muted)
                if (returning) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        CircularProgressIndicator(Modifier.size(12.dp), color = HydraColors.CloudText, strokeWidth = 2.dp)
                        Text(stringResource(R.string.onboarding_returning), fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold, color = HydraColors.CloudText)
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Icon(HydraIcons.Lock, contentDescription = stringResource(R.string.onboarding_secure_connection), tint = HydraColors.Secondary, modifier = Modifier.size(12.dp))
                        Text(host, fontSize = 12.sp, lineHeight = 16.sp, color = HydraColors.Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        val barAlpha by animateFloatAsState(if (progress in 1..99) 1f else 0f, label = "progress")
        Box(Modifier.fillMaxWidth().height(2.dp).graphicsLayer { alpha = barAlpha }) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(progress / 100f).background(HydraColors.BrandTeal))
        }
        AndroidView(
            modifier = Modifier.fillMaxWidth().weight(1f),
            factory = { context ->
                // Start from a clean slate, so switching accounts can't pick up the last one's page state.
                clearWebData()
                WebView(context).apply {
                    // AndroidView's default WRAP_CONTENT makes Chromium lay the page out 0px tall
                    // (100vh and html{height:100%} resolve to 0), which collapses the auth page.
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    setBackgroundColor(HydraColors.Background.toArgb())
                    setLayerType(View.LAYER_TYPE_HARDWARE, null)
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                            val target = request.url
                            if (latestIsCallback(target.toString())) {
                                // Only the auth page itself may hand tokens back, not a page it linked to.
                                val fromAuthPage = Uri.parse(view.url.orEmpty()).host.equals(authHost, ignoreCase = true)
                                if (request.isForMainFrame && fromAuthPage) latestOnCallback(target.toString())
                                return true
                            }
                            // Other app links (hydralauncher://update-account, intent://…) have nothing to load here.
                            if (target.scheme != "https" && target.scheme != "http") return true
                            if (!request.isForMainFrame) return false
                            if (target.scheme == "https" && latestIsSignInHost(target.host.orEmpty())) return false
                            runCatching { uriHandler.openUri(target.toString()) }
                            return true
                        }

                        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                            host = Uri.parse(url).host.orEmpty()
                        }
                    }
                    webChromeClient = object : WebChromeClient() {
                        override fun onProgressChanged(view: WebView, newProgress: Int) {
                            progress = newProgress
                        }
                    }
                    loadUrl(url)
                    webView = this
                }
            },
            onRelease = { view ->
                webView = null
                // Social sign-in passes tokens through an https URL (`oauth_payload`); don't keep it around.
                view.clearCache(true)
                view.clearHistory()
                view.destroy()
                clearWebData()
            },
        )
    }
}
