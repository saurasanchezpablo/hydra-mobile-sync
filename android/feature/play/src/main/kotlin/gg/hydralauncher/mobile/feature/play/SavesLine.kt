package gg.hydralauncher.mobile.feature.play

import android.text.format.DateUtils
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import gg.hydralauncher.mobile.core.designsystem.component.HydraBottomSheet
import gg.hydralauncher.mobile.core.designsystem.component.HydraButton
import gg.hydralauncher.mobile.core.designsystem.component.HydraButtonStyle
import gg.hydralauncher.mobile.core.designsystem.component.HydraTextButton
import gg.hydralauncher.mobile.core.designsystem.theme.HydraColors
import gg.hydralauncher.mobile.core.model.SaveSyncResult
import gg.hydralauncher.mobile.core.model.SaveSyncStep
import gg.hydralauncher.mobile.core.ui.SheetTitle
import gg.hydralauncher.mobile.core.ui.formatRelativeTime

/** Under Play: when the game's saves were last synced, or what is in the way and what to do about it. */
@Composable
internal fun SavesLine(setup: PlaySetup, syncing: Boolean, onRetry: () -> Unit, onChoose: () -> Unit) {
    val saves = setup.saves
    val problem = if (setup.player == GamePlayer.GameNative) R.string.play_saves_gamenative else saves.result?.let(::saveProblem)
    val text = when {
        syncing -> stringResource(R.string.play_saves_syncing)
        problem != null -> stringResource(problem)
        saves.syncedAt != null -> stringResource(R.string.play_saves_synced, formatRelativeTime(saves.syncedAt))
        else -> return
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.bodySmall, color = HydraColors.Secondary, modifier = Modifier.weight(1f))
        if (syncing || problem == null || setup.player == GamePlayer.GameNative) return@Row
        if (saves.result == SaveSyncResult.Conflict) {
            HydraTextButton(stringResource(R.string.play_saves_choose), onClick = onChoose)
        } else {
            HydraTextButton(stringResource(R.string.play_runtime_retry), onClick = onRetry)
        }
    }
}

/** Null when there's nothing to say, or only when it was. */
@StringRes
internal fun saveProblem(result: SaveSyncResult): Int? = when (result) {
    SaveSyncResult.InSync, SaveSyncResult.NeverStarted -> null
    SaveSyncResult.Conflict -> R.string.play_saves_conflict
    SaveSyncResult.Incomplete -> R.string.play_saves_incomplete
    SaveSyncResult.Offline -> R.string.play_saves_offline
    SaveSyncResult.Unavailable -> R.string.play_saves_unavailable
    SaveSyncResult.PhoneAhead, SaveSyncResult.Failed -> R.string.play_saves_failed
}

/** Both sides have progress the other doesn't: only the player can say which one goes on. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SaveConflictSheet(title: String, saves: SaveState, onChoose: (SaveSyncStep) -> Unit, onDismiss: () -> Unit) {
    HydraBottomSheet(onDismissRequest = onDismiss) {
        SheetTitle(stringResource(R.string.play_saves_conflict_title), subtitle = title)
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Text(stringResource(R.string.play_saves_conflict_message), style = MaterialTheme.typography.bodyMedium, color = HydraColors.Body)
            SaveChoice(R.string.play_saves_keep_phone, saves.phoneChangedAt) { onChoose(SaveSyncStep.KeepPhone) }
            SaveChoice(R.string.play_saves_keep_server, saves.serverChangedAt) { onChoose(SaveSyncStep.KeepServer) }
        }
    }
}

@Composable
private fun SaveChoice(@StringRes label: Int, changedAt: Long?, onClick: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HydraButton(stringResource(label), onClick = onClick, style = HydraButtonStyle.Outline, modifier = Modifier.fillMaxWidth())
        if (changedAt != null) {
            // Not "2 hours ago": the two may be close together.
            val date = DateUtils.formatDateTime(LocalContext.current, changedAt, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME)
            Text(stringResource(R.string.play_saves_changed, date), style = MaterialTheme.typography.bodySmall, color = HydraColors.Secondary)
        }
    }
}
