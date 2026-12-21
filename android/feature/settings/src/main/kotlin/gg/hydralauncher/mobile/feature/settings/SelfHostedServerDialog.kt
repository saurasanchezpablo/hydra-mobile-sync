package gg.hydralauncher.mobile.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import gg.hydralauncher.mobile.core.designsystem.theme.HydraColors
import gg.hydralauncher.mobile.core.model.SelfHostedServerStatus

/** The server's state in a line, for the Settings row and the dialog. */
@Composable
internal fun selfHostedLine(status: SelfHostedServerStatus): String = when (status.state) {
    SelfHostedServerStatus.State.Off -> stringResource(R.string.settings_self_hosted_off)
    SelfHostedServerStatus.State.Checking -> stringResource(R.string.settings_self_hosted_checking)
    SelfHostedServerStatus.State.Online -> status.version?.let { stringResource(R.string.settings_self_hosted_online_version, it) }
        ?: stringResource(R.string.settings_self_hosted_online)
    SelfHostedServerStatus.State.Outdated -> stringResource(R.string.settings_self_hosted_outdated)
    SelfHostedServerStatus.State.Unreachable -> stringResource(R.string.settings_self_hosted_unreachable)
}

/** Sets up, changes or removes the self-hosted server. [onSave] reports false for an address that isn't http(s). */
@Composable
internal fun SelfHostedServerDialog(
    status: SelfHostedServerStatus,
    saving: Boolean,
    invalid: Boolean,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var url by rememberSaveable { mutableStateOf(status.url.orEmpty()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = HydraColors.SurfaceHigh,
        titleContentColor = HydraColors.Muted,
        textContentColor = HydraColors.Body,
        title = { Text(stringResource(R.string.settings_self_hosted)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.settings_self_hosted_text), style = MaterialTheme.typography.bodyMedium)
                UrlField(value = url, onValueChange = { url = it }, enabled = !saving)
                when {
                    invalid -> Text(stringResource(R.string.settings_self_hosted_invalid), style = MaterialTheme.typography.bodySmall, color = HydraColors.ErrorText)
                    status.url != null -> Text(selfHostedLine(status), style = MaterialTheme.typography.bodySmall, color = HydraColors.Secondary)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(url) }, enabled = !saving) {
                Text(stringResource(R.string.settings_self_hosted_save), color = HydraColors.Muted)
            }
        },
        dismissButton = {
            if (status.url != null) {
                TextButton(onClick = { onSave("") }, enabled = !saving) {
                    Text(stringResource(R.string.settings_self_hosted_remove), color = HydraColors.ErrorText)
                }
            } else {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_cancel), color = HydraColors.Muted) }
            }
        },
    )
}

@Composable
private fun UrlField(value: String, onValueChange: (String) -> Unit, enabled: Boolean) {
    val shape = RoundedCornerShape(8.dp)
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        enabled = enabled,
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
        textStyle = MaterialTheme.typography.bodyMedium.copy(color = HydraColors.Muted),
        cursorBrush = SolidColor(HydraColors.Muted),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
        decorationBox = { inner ->
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(HydraColors.Background, shape)
                    .border(1.dp, HydraColors.BorderStrong, shape)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                if (value.isEmpty()) {
                    Text(stringResource(R.string.settings_self_hosted_hint), style = MaterialTheme.typography.bodyMedium, color = HydraColors.Placeholder)
                }
                inner()
            }
        },
    )
}
