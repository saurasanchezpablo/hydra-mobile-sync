package gg.hydralauncher.mobile.feature.downloads

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import gg.hydralauncher.mobile.core.designsystem.component.EmptyState
import gg.hydralauncher.mobile.core.designsystem.component.HydraCard
import gg.hydralauncher.mobile.core.designsystem.component.HydraIconButton
import gg.hydralauncher.mobile.core.designsystem.component.HydraIconButtonStyle
import gg.hydralauncher.mobile.core.designsystem.component.HydraProgressBar
import gg.hydralauncher.mobile.core.designsystem.component.HydraSwitch
import gg.hydralauncher.mobile.core.designsystem.component.NetworkImage
import gg.hydralauncher.mobile.core.designsystem.icon.HydraIcons
import gg.hydralauncher.mobile.core.designsystem.theme.HydraColors
import gg.hydralauncher.mobile.core.model.DownloadFailure
import gg.hydralauncher.mobile.core.model.GameDownload
import gg.hydralauncher.mobile.core.model.GameDownload.Status
import gg.hydralauncher.mobile.core.ui.formatPercent

@Composable
internal fun DownloadsScreen(
    onBack: () -> Unit,
    onGameClick: (gameId: String) -> Unit,
    viewModel: DownloadsViewModel = hiltViewModel(),
) {
    val downloads by viewModel.downloads.collectAsStateWithLifecycle()
    val mobileData by viewModel.mobileDataAllowed.collectAsStateWithLifecycle()
    var deletingId by rememberSaveable { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxSize().background(HydraColors.Background)) {
        BackTopBar(stringResource(R.string.downloads_title), onBack)
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "mobile-data") { MobileDataRow(mobileData, viewModel::setMobileDataAllowed) }
            if (downloads.isEmpty()) {
                item(key = "empty") {
                    EmptyState(
                        icon = HydraIcons.Download,
                        title = stringResource(R.string.downloads_empty_title),
                        message = stringResource(if (viewModel.supported) R.string.downloads_empty_message else R.string.downloads_unsupported),
                    )
                }
            }
            items(downloads, key = { it.id }) { download ->
                DownloadCard(
                    download = download,
                    onClick = { onGameClick(download.gameId) },
                    onPause = { viewModel.pause(download.id) },
                    onResume = { viewModel.resume(download.id) },
                    onDelete = { deletingId = download.id },
                )
            }
        }
    }

    downloads.firstOrNull { it.id == deletingId }?.let { download ->
        val completed = download.status == Status.Completed
        DeleteDialog(
            title = stringResource(if (completed) R.string.downloads_delete_title else R.string.downloads_cancel_title),
            text = stringResource(R.string.downloads_delete_text, download.gameTitle, download.folder),
            confirm = stringResource(if (completed) R.string.downloads_delete else R.string.downloads_cancel),
            onConfirm = { viewModel.delete(download.id) },
            onDismiss = { deletingId = null },
        )
    }
}

@Composable
private fun MobileDataRow(allowed: Boolean, onChange: (Boolean) -> Unit) {
    HydraCard(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .toggleable(value = allowed, role = Role.Switch, onValueChange = onChange)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.downloads_mobile_data), style = MaterialTheme.typography.bodyLarge)
                Text(
                    stringResource(if (allowed) R.string.downloads_mobile_data_on else R.string.downloads_mobile_data_off),
                    style = MaterialTheme.typography.bodySmall,
                    color = HydraColors.Secondary,
                )
            }
            HydraSwitch(checked = allowed, onCheckedChange = null)
        }
    }
}

@Composable
private fun DownloadCard(
    download: GameDownload,
    onClick: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onDelete: () -> Unit,
) {
    HydraCard(Modifier.fillMaxWidth(), onClick = onClick, contentPadding = PaddingValues(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            NetworkImage(
                url = download.coverUrl,
                contentDescription = null,
                modifier = Modifier.size(width = 45.dp, height = 60.dp).clip(RoundedCornerShape(4.dp)),
                placeholderColor = HydraColors.SurfaceHigh,
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(download.gameTitle, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    download.optionTitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = HydraColors.Secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    statusLine(download),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (download.status == Status.Failed) HydraColors.ErrorText else HydraColors.Body,
                )
            }
            when (download.status) {
                Status.Completed, Status.Unpacking -> Unit
                Status.Paused -> CardButton(HydraIcons.Play, R.string.downloads_resume, onResume)
                Status.Failed -> CardButton(HydraIcons.Sync, R.string.downloads_retry, onResume)
                else -> CardButton(HydraIcons.Pause, R.string.downloads_pause, onPause)
            }
            if (download.status == Status.Completed) {
                CardButton(HydraIcons.Trash, R.string.downloads_delete, onDelete)
            } else {
                CardButton(HydraIcons.Close, R.string.downloads_cancel, onDelete)
            }
        }
        val progress = download.progress
        if (progress != null && download.status != Status.Completed) {
            HydraProgressBar(progress, Modifier.padding(top = 10.dp))
        }
    }
}

@Composable
private fun CardButton(icon: ImageVector, label: Int, onClick: () -> Unit) {
    HydraIconButton(icon = icon, contentDescription = stringResource(label), onClick = onClick, style = HydraIconButtonStyle.Plain)
}

@Composable
private fun statusLine(download: GameDownload): String = when (download.status) {
    Status.Queued -> stringResource(R.string.downloads_status_queued)
    Status.WaitingForNetwork -> stringResource(R.string.downloads_status_waiting)
    Status.FetchingDetails -> stringResource(R.string.downloads_status_details)
    Status.Preparing -> download.progress?.let {
        stringResource(R.string.downloads_status_preparing_percent, download.downloader.title, formatPercent(it * 100.0))
    } ?: stringResource(R.string.downloads_status_preparing, download.downloader.title)
    Status.Checking -> stringResource(R.string.downloads_status_checking)
    Status.Downloading -> stringResource(
        R.string.downloads_status_downloading,
        bytes(download.doneBytes),
        bytes(download.totalBytes),
        bytes(download.bytesPerSecond),
    )
    Status.Unpacking -> download.progress?.let { stringResource(R.string.downloads_status_unpacking_percent, formatPercent(it * 100.0)) }
        ?: stringResource(R.string.downloads_status_unpacking)
    Status.Paused -> if (download.totalBytes > 0) {
        stringResource(R.string.downloads_status_paused_at, bytes(download.doneBytes), bytes(download.totalBytes))
    } else {
        stringResource(R.string.downloads_status_paused)
    }
    Status.Completed -> stringResource(R.string.downloads_status_completed, download.folder)
    Status.Failed -> listOfNotNull(failureLine(download), download.failedLink).joinToString("\n")
}

/** What went wrong, and what to do about it. */
@Composable
private fun failureLine(download: GameDownload): String {
    val service = download.downloader.title
    return when (download.failure) {
        DownloadFailure.NoSpace -> stringResource(R.string.downloads_failed_space, bytes(download.missingBytes))
        DownloadFailure.NoPeers -> stringResource(R.string.downloads_failed_peers)
        DownloadFailure.PasswordProtected -> stringResource(R.string.downloads_failed_password, download.folder)
        DownloadFailure.BadArchive -> stringResource(R.string.downloads_failed_archive, download.folder)
        DownloadFailure.Storage -> stringResource(R.string.downloads_failed_storage)
        DownloadFailure.Torrent, null -> stringResource(R.string.downloads_failed_torrent)
        DownloadFailure.LinkDead -> stringResource(R.string.downloads_failed_link_dead, service)
        DownloadFailure.LinkRefused -> stringResource(R.string.downloads_failed_link_refused, service)
        DownloadFailure.TokenRejected -> stringResource(R.string.downloads_failed_token, service)
        DownloadFailure.NotPremium -> stringResource(R.string.downloads_failed_not_premium, service)
        DownloadFailure.StillPreparing -> stringResource(R.string.downloads_failed_still_preparing, service)
        DownloadFailure.NeedsSignIn -> stringResource(R.string.downloads_failed_sign_in, service)
        DownloadFailure.NeedsHydraCloud -> stringResource(R.string.downloads_failed_cloud, service)
        DownloadFailure.Connection -> stringResource(R.string.downloads_failed_connection, service)
    }
}
