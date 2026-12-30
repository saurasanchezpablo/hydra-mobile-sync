package gg.hydralauncher.mobile.feature.play

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.Settings
import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.amphora.sdk.engine.InstallPhase
import app.amphora.sdk.engine.RuntimeError
import app.amphora.sdk.engine.RuntimeManager
import app.amphora.sdk.engine.RuntimeState
import gg.hydralauncher.mobile.core.designsystem.component.HydraBottomSheet
import gg.hydralauncher.mobile.core.designsystem.component.HydraButton
import gg.hydralauncher.mobile.core.designsystem.component.HydraButtonStyle
import gg.hydralauncher.mobile.core.designsystem.component.HydraChip
import gg.hydralauncher.mobile.core.designsystem.component.HydraProgressBar
import gg.hydralauncher.mobile.core.designsystem.component.HydraSwitch
import gg.hydralauncher.mobile.core.designsystem.component.Overline
import gg.hydralauncher.mobile.core.designsystem.theme.HydraColors
import gg.hydralauncher.mobile.core.model.Game
import gg.hydralauncher.mobile.core.ui.SheetTitle
import java.io.File

private val PickerStart: Uri =
    DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Download")

/** Where the game's files are and what plays them, with whatever is still missing to press Play. */
@RequiresApi(Build.VERSION_CODES.R)
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlaySheet(
    game: Game,
    setup: PlaySetup?,
    viewModel: PlayViewModel,
    activity: ComponentActivity,
    onPlay: () -> Unit,
    onDismiss: () -> Unit,
) {
    var fileAccess by remember { mutableStateOf(hasFileAccess()) }
    var gameNativeInstalled by remember { mutableStateOf(viewModel.gameNativeInstalled) }
    // Both change in other apps while the sheet is open.
    LifecycleResumeEffect(viewModel) {
        fileAccess = hasFileAccess()
        gameNativeInstalled = viewModel.gameNativeInstalled
        onPauseOrDispose {}
    }
    LaunchedEffect(viewModel) { viewModel.checkSupport() }
    val support by viewModel.support.collectAsStateWithLifecycle()

    HydraBottomSheet(onDismissRequest = onDismiss) {
        SheetTitle(stringResource(R.string.play_on_phone), subtitle = game.title)
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            if (!fileAccess) {
                Note(stringResource(R.string.play_access_message))
                HydraButton(
                    stringResource(R.string.play_access_button),
                    onClick = { activity.askForFileAccess() },
                    modifier = Modifier.fillMaxWidth(),
                )
                return@Column
            }
            FilesSection(game.id, setup, viewModel)
            if (setup == null) return@Column
            Group(stringResource(R.string.play_player)) {
                PlayerRow(R.string.play_player_hydra, R.string.play_player_hydra_note, setup.player == GamePlayer.Hydra) {
                    viewModel.choosePlayer(game.id, GamePlayer.Hydra)
                }
                PlayerRow(R.string.play_player_gamenative, R.string.play_player_gamenative_note, setup.player == GamePlayer.GameNative) {
                    viewModel.choosePlayer(game.id, GamePlayer.GameNative)
                }
            }
            val ready = when (setup.player) {
                GamePlayer.Hydra -> hydraPlayerReady(support, viewModel.player.sdk?.runtime)
                GamePlayer.GameNative -> {
                    GameNativeSteps(setup, gameNativeInstalled, onOpen = { viewModel.openGameNative(activity) })
                    gameNativeInstalled
                }
            }
            if (setup.player == GamePlayer.Hydra && support != PlayerSupport.Unsupported && !isInstaller(File(setup.exe))) {
                PerformanceSection(setup.performance, onChange = { viewModel.setPerformance(game.id, it) })
            }
            HydraButton(stringResource(R.string.play_now), onClick = onPlay, enabled = ready, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun FilesSection(gameId: String, setup: PlaySetup?, viewModel: PlayViewModel) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) viewModel.chooseFolder(gameId, tree)
    }
    val error by viewModel.folderError.collectAsStateWithLifecycle()
    Group(stringResource(R.string.play_files)) {
        Note(setup?.folder ?: stringResource(R.string.play_files_message))
        error?.let { Note(stringResource(it), HydraColors.ErrorText) }
        HydraButton(
            stringResource(if (setup == null) R.string.play_files_choose else R.string.play_files_change),
            onClick = { picker.launch(PickerStart) },
            style = if (setup == null) HydraButtonStyle.Primary else HydraButtonStyle.Outline,
            modifier = Modifier.fillMaxWidth(),
        )
    }
    if (setup == null) return
    LaunchedEffect(setup.folder) { viewModel.loadPrograms(setup.folder) }
    val programs by viewModel.programs.collectAsStateWithLifecycle()
    val found = programs ?: return
    if (found.none { it.path == setup.exe }) Note(stringResource(R.string.play_files_missing), HydraColors.ErrorText)
    if (found.size > 1) {
        Group(stringResource(R.string.play_program)) {
            found.forEach { program ->
                ChoiceRow(program.relativeTo(File(setup.folder)).path, note = null, selected = program.path == setup.exe) {
                    viewModel.chooseProgram(gameId, program)
                }
            }
        }
    }
    if (isInstaller(File(setup.exe))) Note(stringResource(R.string.play_installer_note))
}

/** Explains what the built-in player still needs; true when it can start a game. */
@Composable
private fun hydraPlayerReady(support: PlayerSupport?, runtime: RuntimeManager?): Boolean {
    if (support == null) return false
    if (support == PlayerSupport.Unsupported || runtime == null) {
        Note(stringResource(R.string.play_unsupported), HydraColors.ErrorText)
        return false
    }
    if (support == PlayerSupport.Untested) Note(stringResource(R.string.play_untested), HydraColors.Warning)
    val state by runtime.state.collectAsStateWithLifecycle()
    when (val current = state) {
        RuntimeState.Checking, is RuntimeState.Ready -> Unit
        is RuntimeState.Missing -> {
            Note(stringResource(R.string.play_runtime_message, size(current.artifact.size), size(current.artifact.bytes)))
            HydraButton(stringResource(R.string.play_runtime_download), onClick = runtime::install, modifier = Modifier.fillMaxWidth())
        }
        is RuntimeState.Working -> {
            val label = if (current.phase == InstallPhase.Downloading) R.string.play_runtime_downloading else R.string.play_runtime_installing
            Note(stringResource(label, (current.fraction * 100).toInt()))
            HydraProgressBar(current.fraction)
            HydraButton(
                stringResource(R.string.play_runtime_cancel),
                onClick = runtime::cancel,
                style = HydraButtonStyle.Outline,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        is RuntimeState.Failed -> {
            val error = current.error
            val text = runtimeErrorText(error)
            Note(if (error is RuntimeError.Storage) stringResource(text, size(error.needed)) else stringResource(text), HydraColors.ErrorText)
            HydraButton(stringResource(R.string.play_runtime_retry), onClick = runtime::install, modifier = Modifier.fillMaxWidth())
        }
    }
    return state is RuntimeState.Ready
}

@Composable
private fun PerformanceSection(performance: Performance, onChange: (Performance) -> Unit) {
    Group(stringResource(R.string.play_performance)) {
        Note(stringResource(R.string.play_performance_note))
        Text(stringResource(R.string.play_resolution), style = MaterialTheme.typography.bodyLarge, color = HydraColors.Muted)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PlayResolution.entries.forEach {
                HydraChip(it.label, onClick = { onChange(performance.copy(resolution = it)) }, selected = it == performance.resolution)
            }
        }
        SmallNote(stringResource(R.string.play_resolution_note))
        Text(stringResource(R.string.play_frame_rate), style = MaterialTheme.typography.bodyLarge, color = HydraColors.Muted)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FrameRates.forEach {
                HydraChip(
                    it?.toString() ?: stringResource(R.string.play_frame_rate_screen),
                    onClick = { onChange(performance.copy(frameRate = it)) },
                    selected = it == performance.frameRate,
                )
            }
        }
        SmallNote(stringResource(R.string.play_frame_rate_note))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .toggleable(value = performance.fastCpu, role = Role.Switch) { onChange(performance.copy(fastCpu = it)) },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.play_fast_cpu), style = MaterialTheme.typography.bodyLarge, color = HydraColors.Muted)
                SmallNote(stringResource(R.string.play_fast_cpu_note))
            }
            HydraSwitch(checked = performance.fastCpu, onCheckedChange = null)
        }
    }
}

@Composable
private fun GameNativeSteps(setup: PlaySetup, installed: Boolean, onOpen: () -> Unit) {
    if (!installed) {
        val uriHandler = LocalUriHandler.current
        Note(stringResource(R.string.play_gamenative_missing))
        HydraButton(
            stringResource(R.string.play_gamenative_get),
            onClick = { uriHandler.openUri(GameNative.DOWNLOAD_URL) },
            style = HydraButtonStyle.Outline,
            modifier = Modifier.fillMaxWidth(),
        )
        return
    }
    Note(stringResource(R.string.play_gamenative_steps, setup.folder))
    HydraButton(
        stringResource(R.string.play_gamenative_open),
        onClick = onOpen,
        style = HydraButtonStyle.Outline,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun Group(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Overline(title)
        content()
    }
}

@Composable
private fun Note(text: String, color: Color = HydraColors.Body) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = color)
}

@Composable
private fun SmallNote(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = HydraColors.Secondary)

@Composable
private fun PlayerRow(name: Int, note: Int, selected: Boolean, onClick: () -> Unit) =
    ChoiceRow(stringResource(name), stringResource(note), selected, onClick)

@Composable
private fun ChoiceRow(label: String, note: String?, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
            colors = RadioButtonDefaults.colors(selectedColor = HydraColors.Muted, unselectedColor = HydraColors.Secondary),
        )
        Column(Modifier.padding(start = 12.dp)) {
            Text(label, style = MaterialTheme.typography.bodyLarge, color = HydraColors.Muted)
            if (note != null) SmallNote(note)
        }
    }
}

@Composable
private fun size(bytes: Long): String = Formatter.formatShortFileSize(LocalContext.current, bytes)

@RequiresApi(Build.VERSION_CODES.R)
private fun ComponentActivity.askForFileAccess() {
    try {
        startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.fromParts("package", packageName, null)))
    } catch (_: ActivityNotFoundException) {
        // Some phones only have the list of all apps.
        startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
    }
}
