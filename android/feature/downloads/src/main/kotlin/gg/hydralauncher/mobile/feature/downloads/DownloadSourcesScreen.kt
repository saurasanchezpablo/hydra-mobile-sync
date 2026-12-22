package gg.hydralauncher.mobile.feature.downloads

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import gg.hydralauncher.mobile.core.designsystem.component.EmptyState
import gg.hydralauncher.mobile.core.designsystem.component.HydraCard
import gg.hydralauncher.mobile.core.designsystem.component.HydraIconButton
import gg.hydralauncher.mobile.core.designsystem.component.HydraIconButtonStyle
import gg.hydralauncher.mobile.core.designsystem.component.HydraPullToRefreshBox
import gg.hydralauncher.mobile.core.designsystem.component.HydraTopBarButton
import gg.hydralauncher.mobile.core.designsystem.icon.HydraIcons
import gg.hydralauncher.mobile.core.designsystem.theme.HydraColors
import gg.hydralauncher.mobile.core.model.AddSourceResult
import gg.hydralauncher.mobile.core.model.DownloadSource
import gg.hydralauncher.mobile.core.ui.LocalSnackbarHostState

@Composable
internal fun DownloadSourcesScreen(
    onBack: () -> Unit,
    viewModel: DownloadSourcesViewModel = hiltViewModel(),
) {
    val sources by viewModel.sources.collectAsStateWithLifecycle()
    val refreshing by viewModel.refreshing.collectAsStateWithLifecycle()
    val adding by viewModel.adding.collectAsStateWithLifecycle()
    val snackbar = LocalSnackbarHostState.current
    val resources = LocalResources.current
    var showAdd by rememberSaveable { mutableStateOf(false) }
    var addError by rememberSaveable { mutableStateOf<AddSourceResult?>(null) }
    var removingUrl by rememberSaveable { mutableStateOf<String?>(null) }

    LifecycleStartEffect(viewModel) {
        val following = viewModel.followMatching()
        onStopOrDispose { following.cancel() }
    }
    LaunchedEffect(viewModel) {
        viewModel.added.collect { result ->
            val done = result == AddSourceResult.Added || result == AddSourceResult.AddedOnDeviceOnly
            addError = result.takeUnless { done }
            if (done) showAdd = false
            if (result == AddSourceResult.AddedOnDeviceOnly) snackbar.showSnackbar(resources.getString(R.string.sources_added_here_only))
        }
    }
    LaunchedEffect(viewModel) {
        viewModel.failures.collect { failure ->
            snackbar.showSnackbar(
                resources.getString(
                    when (failure) {
                        DownloadSourcesViewModel.Failure.Refresh -> R.string.sources_refresh_failed
                        DownloadSourcesViewModel.Failure.Remove -> R.string.sources_remove_failed
                    },
                ),
            )
        }
    }

    Column(Modifier.fillMaxSize().background(HydraColors.Background)) {
        BackTopBar(stringResource(R.string.sources_title), onBack) {
            HydraTopBarButton(icon = HydraIcons.Plus, contentDescription = stringResource(R.string.sources_add), onClick = {
                addError = null
                showAdd = true
            })
        }
        HydraPullToRefreshBox(isRefreshing = refreshing, onRefresh = viewModel::refresh, modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "about") {
                    Text(stringResource(R.string.sources_about), style = MaterialTheme.typography.bodySmall, color = HydraColors.Secondary)
                }
                if (sources.isEmpty() && !refreshing) {
                    item(key = "empty") {
                        EmptyState(
                            icon = HydraIcons.Globe,
                            title = stringResource(R.string.sources_empty_title),
                            message = stringResource(R.string.sources_empty_message),
                        )
                    }
                }
                items(sources, key = { it.url }) { source -> SourceCard(source, onRemove = { removingUrl = source.url }) }
            }
        }
    }

    if (showAdd) AddSourceDialog(adding = adding, error = addError, onAdd = viewModel::add, onDismiss = { showAdd = false })
    sources.firstOrNull { it.url == removingUrl }?.let { source ->
        DeleteDialog(
            title = stringResource(R.string.sources_remove_title),
            text = stringResource(R.string.sources_remove_text, source.name),
            confirm = stringResource(R.string.sources_remove),
            onConfirm = { viewModel.remove(source) },
            onDismiss = { removingUrl = null },
        )
    }
}

@Composable
private fun SourceCard(source: DownloadSource, onRemove: () -> Unit) {
    HydraCard(Modifier.fillMaxWidth(), contentPadding = PaddingValues(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(source.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(source.url, style = MaterialTheme.typography.bodySmall, color = HydraColors.Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    when (source.status) {
                        DownloadSource.Status.Matching -> stringResource(R.string.sources_matching)
                        DownloadSource.Status.Failed -> stringResource(R.string.sources_failed)
                        DownloadSource.Status.Ready -> pluralStringResource(R.plurals.sources_count, source.downloadCount, source.downloadCount)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (source.status == DownloadSource.Status.Failed) HydraColors.ErrorText else HydraColors.Body,
                )
            }
            HydraIconButton(
                icon = HydraIcons.Trash,
                contentDescription = stringResource(R.string.sources_remove_named, source.name),
                onClick = onRemove,
                style = HydraIconButtonStyle.Plain,
            )
        }
    }
}

@Composable
private fun AddSourceDialog(adding: Boolean, error: AddSourceResult?, onAdd: (String) -> Unit, onDismiss: () -> Unit) {
    var url by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = HydraColors.SurfaceHigh,
        titleContentColor = HydraColors.Muted,
        textContentColor = HydraColors.Body,
        title = { Text(stringResource(R.string.sources_add)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.sources_add_text), style = MaterialTheme.typography.bodyMedium)
                UrlField(value = url, onValueChange = { url = it }, enabled = !adding)
                val message = when (error) {
                    AddSourceResult.InvalidUrl -> R.string.sources_invalid_url
                    AddSourceResult.AlreadyAdded -> R.string.sources_already_added
                    AddSourceResult.Failed -> R.string.sources_add_failed
                    else -> null
                }
                if (message != null) Text(stringResource(message), style = MaterialTheme.typography.bodySmall, color = HydraColors.ErrorText)
            }
        },
        confirmButton = {
            TextButton(onClick = { onAdd(url) }, enabled = !adding && url.isNotBlank()) {
                Text(stringResource(R.string.sources_add_confirm), color = HydraColors.Muted)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.downloads_dismiss), color = HydraColors.Muted) } },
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
                Modifier
                    .fillMaxWidth()
                    .background(HydraColors.Background, shape)
                    .border(1.dp, HydraColors.BorderStrong, shape)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                if (value.isEmpty()) Text(stringResource(R.string.sources_url_hint), style = MaterialTheme.typography.bodyMedium, color = HydraColors.Placeholder)
                inner()
            }
        },
    )
}
