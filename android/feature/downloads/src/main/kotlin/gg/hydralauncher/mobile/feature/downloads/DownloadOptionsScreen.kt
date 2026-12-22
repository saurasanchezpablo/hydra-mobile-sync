package gg.hydralauncher.mobile.feature.downloads

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import gg.hydralauncher.mobile.core.designsystem.component.EmptyState
import gg.hydralauncher.mobile.core.designsystem.component.HydraButton
import gg.hydralauncher.mobile.core.designsystem.component.HydraButtonStyle
import gg.hydralauncher.mobile.core.designsystem.component.HydraCard
import gg.hydralauncher.mobile.core.designsystem.component.HydraTopBarButton
import gg.hydralauncher.mobile.core.designsystem.icon.HydraIcons
import gg.hydralauncher.mobile.core.designsystem.theme.HydraColors
import gg.hydralauncher.mobile.core.model.DownloadOption
import gg.hydralauncher.mobile.core.model.StartDownloadResult
import gg.hydralauncher.mobile.core.ui.LocalSnackbarHostState
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.launch

@Composable
internal fun DownloadOptionsScreen(
    onBack: () -> Unit,
    onDownloadsClick: () -> Unit,
    onSourcesClick: () -> Unit,
    viewModel: DownloadOptionsViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbarHostState.current
    val resources = LocalResources.current
    val context = LocalContext.current
    LaunchedEffect(viewModel) {
        viewModel.started.collect { result ->
            when (result) {
                StartDownloadResult.Started -> onDownloadsClick()
                StartDownloadResult.AlreadyAdded -> snackbar.showSnackbar(resources.getString(R.string.options_already_added))
                is StartDownloadResult.NoSpace -> snackbar.showSnackbar(
                    resources.getString(R.string.downloads_failed_space, Formatter.formatShortFileSize(context, result.missingBytes)),
                )
            }
        }
    }
    val scope = rememberCoroutineScope()
    val start = rememberStart(viewModel::start, onRefused = {
        scope.launch { snackbar.showSnackbar(resources.getString(R.string.options_needs_storage)) }
    })

    Column(Modifier.fillMaxSize().background(HydraColors.Background)) {
        BackTopBar(stringResource(R.string.options_title), onBack, subtitle = viewModel.title) {
            HydraTopBarButton(icon = HydraIcons.Download, contentDescription = stringResource(R.string.downloads_title), onClick = onDownloadsClick)
        }
        when (val state = uiState) {
            DownloadOptionsUiState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = HydraColors.Muted)
            }
            DownloadOptionsUiState.Failed -> Message(R.string.options_failed_title, R.string.options_failed_message, R.string.downloads_retry, viewModel::retry)
            DownloadOptionsUiState.NoSources -> Message(R.string.sources_empty_title, R.string.sources_empty_message, R.string.options_manage_sources, onSourcesClick)
            is DownloadOptionsUiState.Ready -> if (state.options.isEmpty()) {
                Message(R.string.options_empty_title, R.string.options_empty_message, R.string.options_manage_sources, onSourcesClick)
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (!viewModel.supported) {
                        item(key = "unsupported") {
                            Text(stringResource(R.string.downloads_unsupported), style = MaterialTheme.typography.bodySmall, color = HydraColors.ErrorText)
                        }
                    }
                    items(state.options, key = { it.id }) { option ->
                        OptionCard(option, enabled = viewModel.supported && option.magnet != null, onClick = { start(option) })
                    }
                }
            }
        }
    }
}

/**
 * Asks for what a download needs before starting it: from Android 13 to show its notification,
 * which it can go without, and up to Android 10 to write to the Download folder, which it can't.
 */
@Composable
private fun rememberStart(onStart: (DownloadOption) -> Unit, onRefused: () -> Unit): (DownloadOption) -> Unit {
    val context = LocalContext.current
    var waiting by remember { mutableStateOf<DownloadOption?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted || Build.VERSION.SDK_INT > Build.VERSION_CODES.Q) waiting?.let(onStart) else onRefused()
        waiting = null
    }
    return { option ->
        val permission = neededPermission(context)
        if (permission == null) {
            onStart(option)
        } else {
            waiting = option
            launcher.launch(permission)
        }
    }
}

private fun neededPermission(context: Context): String? = when {
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> Manifest.permission.POST_NOTIFICATIONS
    Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q -> Manifest.permission.WRITE_EXTERNAL_STORAGE
    else -> null
}?.takeIf { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }

@Composable
private fun OptionCard(option: DownloadOption, enabled: Boolean, onClick: () -> Unit) {
    HydraCard(
        modifier = Modifier.fillMaxWidth(),
        onClick = if (enabled) onClick else null,
        onClickLabel = stringResource(R.string.options_download),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(option.title, style = MaterialTheme.typography.bodyMedium, color = if (enabled) HydraColors.Muted else HydraColors.Secondary)
                val date = option.uploadedAt?.let { DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(it)) }
                Text(
                    listOfNotNull(option.sizeLabel, date, option.sourceName).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = HydraColors.Secondary,
                )
                if (option.magnet == null) {
                    Text(stringResource(R.string.options_not_supported), style = MaterialTheme.typography.bodySmall, color = HydraColors.Secondary)
                }
            }
            if (enabled) Icon(HydraIcons.Download, contentDescription = null, tint = HydraColors.Body, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun Message(title: Int, message: Int, action: Int, onAction: () -> Unit) {
    EmptyState(
        icon = HydraIcons.Download,
        title = stringResource(title),
        message = stringResource(message),
        action = { HydraButton(text = stringResource(action), onClick = onAction, style = HydraButtonStyle.Outline, height = 40.dp) },
    )
}
