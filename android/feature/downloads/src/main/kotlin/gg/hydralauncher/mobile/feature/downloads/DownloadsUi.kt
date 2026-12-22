package gg.hydralauncher.mobile.feature.downloads

import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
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

@Composable
internal fun DialogField(
    value: String,
    onValueChange: (String) -> Unit,
    enabled: Boolean,
    hint: String,
    keyboardType: KeyboardType,
    visualTransformation: VisualTransformation = VisualTransformation.None,
) {
    val shape = RoundedCornerShape(8.dp)
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        enabled = enabled,
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
        textStyle = MaterialTheme.typography.bodyMedium.copy(color = HydraColors.Muted),
        visualTransformation = visualTransformation,
        cursorBrush = SolidColor(HydraColors.Muted),
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType, autoCorrectEnabled = false),
        decorationBox = { inner ->
            Box(
                Modifier
                    .fillMaxWidth()
                    .background(HydraColors.Background, shape)
                    .border(1.dp, HydraColors.BorderStrong, shape)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                if (value.isEmpty()) Text(hint, style = MaterialTheme.typography.bodyMedium, color = HydraColors.Placeholder)
                inner()
            }
        },
    )
}
