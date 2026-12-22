package gg.hydralauncher.mobile.feature.settings

import android.annotation.SuppressLint
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import gg.hydralauncher.mobile.core.designsystem.component.DrawDialogUnderDisplayCutout
import gg.hydralauncher.mobile.core.designsystem.component.HydraTopBarButton
import gg.hydralauncher.mobile.core.designsystem.icon.HydraIcons
import gg.hydralauncher.mobile.core.designsystem.theme.HydraColors
import gg.hydralauncher.mobile.core.ui.clearWebData

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun AccountUpdateSheet(
    url: String,
    title: String,
    isAuthHost: (String) -> Boolean,
    isDone: (String) -> Boolean,
    onDone: () -> Unit,
    onClose: () -> Unit,
) {
    val latestIsDone by rememberUpdatedState(isDone)
    val latestOnDone by rememberUpdatedState(onDone)
    val latestIsAuthHost by rememberUpdatedState(isAuthHost)
    val uriHandler = LocalUriHandler.current
    var webView by remember { mutableStateOf<WebView?>(null) }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        DrawDialogUnderDisplayCutout()
        BackHandler {
            val view = webView
            if (view != null && view.canGoBack()) view.goBack() else onClose()
        }
        Column(
            Modifier
                .fillMaxSize()
                .background(HydraColors.Background)
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            Row(
                Modifier.fillMaxWidth().height(56.dp).background(HydraColors.SurfaceLow).padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                HydraTopBarButton(
                    icon = HydraIcons.Close,
                    contentDescription = stringResource(R.string.settings_cancel),
                    onClick = onClose,
                )
                Text(title, style = MaterialTheme.typography.titleSmall, color = HydraColors.Muted)
            }
            AndroidView(
                modifier = Modifier.fillMaxWidth().weight(1f),
                factory = { context ->
                    WebView(context).apply {
                        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                        setBackgroundColor(HydraColors.Background.toArgb())
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                val target = request.url
                                if (latestIsDone(target.toString())) {
                                    if (request.isForMainFrame) latestOnDone()
                                    return true
                                }
                                if (target.scheme != "https" && target.scheme != "http") return true
                                if (!request.isForMainFrame) return false
                                if (target.scheme == "https" && latestIsAuthHost(target.host.orEmpty())) return false
                                runCatching { uriHandler.openUri(target.toString()) }
                                return true
                            }
                        }
                        loadUrl(url)
                        webView = this
                    }
                },
                onRelease = { view ->
                    webView = null
                    view.clearCache(true)
                    view.clearHistory()
                    view.destroy()
                    clearWebData()
                },
            )
        }
    }
}
