package gg.hydralauncher.mobile.feature.downloads

import android.text.format.Formatter
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import gg.hydralauncher.mobile.core.designsystem.component.HydraTopAppBar
import gg.hydralauncher.mobile.core.designsystem.component.HydraTopBarButton
import gg.hydralauncher.mobile.core.designsystem.icon.HydraIcons
import gg.hydralauncher.mobile.core.designsystem.theme.HydraColors

@Composable
internal fun bytes(value: Long): String = Formatter.formatShortFileSize(LocalContext.current, value)

@Composable
internal fun BackTopBar(title: String, onBack: () -> Unit, subtitle: String? = null, actions: @Composable () -> Unit = {}) {
    HydraTopAppBar(
        title = title,
        subtitle = subtitle,
        navigationIcon = {
            HydraTopBarButton(icon = HydraIcons.ArrowBack, contentDescription = stringResource(R.string.downloads_back), onClick = onBack)
        },
        actions = { actions() },
    )
}

/** Asks before something is deleted. */
@Composable
internal fun DeleteDialog(title: String, text: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = HydraColors.SurfaceHigh,
        titleContentColor = HydraColors.Muted,
        textContentColor = HydraColors.Body,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            TextButton(onClick = {
                onConfirm()
                onDismiss()
            }) { Text(confirm, color = HydraColors.ErrorText) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.downloads_keep), color = HydraColors.Muted) } },
    )
}
