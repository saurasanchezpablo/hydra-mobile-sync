package gg.hydralauncher.mobile.feature.play

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.amphora.sdk.AmphoraSdk
import app.amphora.sdk.session.EndedSession
import app.amphora.sdk.session.LaunchStep
import app.amphora.sdk.session.SessionProblem
import app.amphora.sdk.session.SessionState
import gg.hydralauncher.mobile.core.designsystem.component.HydraButton
import gg.hydralauncher.mobile.core.designsystem.component.HydraButtonStyle
import gg.hydralauncher.mobile.core.designsystem.component.HydraIconButton
import gg.hydralauncher.mobile.core.designsystem.component.HydraTextButton
import gg.hydralauncher.mobile.core.designsystem.icon.HydraIcons
import gg.hydralauncher.mobile.core.designsystem.theme.HydraColors
import gg.hydralauncher.mobile.core.model.Game
import gg.hydralauncher.mobile.core.model.SaveSyncStep
import gg.hydralauncher.mobile.core.ui.LocalSnackbarHostState
import java.io.File
import kotlinx.coroutines.launch

/** The game page's Play button. Nothing for console classics, or before Android 11. */
@Composable
fun PlaySection(game: Game) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || game.isClassic) return
    val viewModel: PlayViewModel = hiltViewModel()
    val activity = LocalActivity.current as? ComponentActivity ?: return
    val setups by viewModel.setups.collectAsStateWithLifecycle()
    val setup = setups[game.id]
    var sheetOpen by rememberSaveable { mutableStateOf(false) }
    var choosingSave by rememberSaveable { mutableStateOf(false) }
    var playOnceChosen by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(viewModel, game.id) { viewModel.setUpFromDownload(game.id) }

    val snackbar = LocalSnackbarHostState.current
    val resources = LocalResources.current
    LaunchedEffect(viewModel) {
        viewModel.results.collect { result ->
            when (result) {
                PlayResult.Started -> Unit
                PlayResult.NeedsSetup -> sheetOpen = true
                PlayResult.SaveConflict -> {
                    playOnceChosen = true
                    choosingSave = true
                }
                PlayResult.Busy -> launch { snackbar.showSnackbar(resources.getString(R.string.play_busy)) }
                PlayResult.Failed -> launch { snackbar.showSnackbar(resources.getString(R.string.play_failed)) }
                PlayResult.Refused -> launch { snackbar.showSnackbar(resources.getString(R.string.play_refused)) }
            }
        }
    }

    Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val sdk = if (setup?.player == GamePlayer.Hydra) viewModel.player.sdk else null
        val session = sdk?.sessions?.state?.collectAsStateWithLifecycle()?.value
        val startingId by viewModel.player.starting.collectAsStateWithLifecycle()
        val starting = startingId == game.id
        val running = setup != null && session != null && isRunning(session, setup)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            HydraButton(
                text = stringResource(
                    when {
                        setup == null -> R.string.play_on_phone
                        starting -> R.string.play_starting
                        running -> R.string.play_resume
                        else -> R.string.play_now
                    },
                ),
                onClick = {
                    // An installer goes through the sheet, which says where to install the game.
                    if (setup == null || (!running && isInstaller(File(setup.exe)))) sheetOpen = true else viewModel.play(activity, game)
                },
                style = if (setup == null) HydraButtonStyle.Outline else HydraButtonStyle.Primary,
                leadingIcon = HydraIcons.Play,
                enabled = !starting,
                modifier = Modifier.weight(1f),
            )
            if (setup != null) {
                HydraIconButton(
                    icon = HydraIcons.Sliders,
                    contentDescription = stringResource(R.string.play_options),
                    onClick = { sheetOpen = true },
                    size = 48.dp,
                )
            }
        }
        if (starting && session is SessionState.Launching && (session.step == LaunchStep.Template || session.step == LaunchStep.Shaders)) {
            Text(stringResource(R.string.play_preparing), style = MaterialTheme.typography.bodySmall, color = HydraColors.Secondary)
        }
        val savesOn by viewModel.saves.available.collectAsStateWithLifecycle(initialValue = false)
        val syncing by viewModel.saves.syncing.collectAsStateWithLifecycle()
        if (savesOn && setup != null) {
            SavesLine(
                setup = setup,
                syncing = syncing == game.id,
                onRetry = { viewModel.syncSaves(activity, game, SaveSyncStep.BothWays) },
                onChoose = {
                    playOnceChosen = false
                    choosingSave = true
                },
            )
        }
        val ended = (session as? SessionState.Idle)?.last?.takeIf { it.gameId != null && it.gameId == setup?.engineGameId }
        if (ended != null && setup != null) {
            when {
                ended.problem != null || !ended.reachedDesktop ->
                    EndedNote(sdk, ended, ended.problem?.let(::problemText) ?: R.string.play_crashed, HydraColors.ErrorText)
                // Only the person can tell whether it worked, so the log is always there.
                isInstaller(File(setup.exe)) -> EndedNote(sdk, ended, R.string.play_installer_closed, HydraColors.Secondary)
            }
        }
    }

    if (sheetOpen) {
        PlaySheet(
            game = game,
            setup = setup,
            viewModel = viewModel,
            activity = activity,
            onPlay = {
                sheetOpen = false
                viewModel.play(activity, game)
            },
            onDismiss = { sheetOpen = false },
        )
    }
    if (choosingSave && setup != null) {
        SaveConflictSheet(
            title = game.title,
            saves = setup.saves,
            onChoose = { side ->
                choosingSave = false
                viewModel.syncSaves(activity, game, side, thenPlay = playOnceChosen)
            },
            onDismiss = { choosingSave = false },
        )
    }
}

@Composable
private fun EndedNote(sdk: AmphoraSdk, ended: EndedSession, @StringRes text: Int, color: Color) {
    val context = LocalContext.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(text),
            style = MaterialTheme.typography.bodySmall,
            color = color,
            modifier = Modifier.weight(1f),
        )
        HydraTextButton(stringResource(R.string.play_share_log), onClick = { context.shareLog(sdk, ended.id) })
    }
}

/** Amphora's own texts are only in English and Chinese. */
@StringRes
private fun problemText(problem: SessionProblem): Int = when (problem) {
    SessionProblem.OutOfMemory -> R.string.play_problem_memory
    SessionProblem.NativeCrash -> R.string.play_problem_windows
    SessionProblem.Anr -> R.string.play_problem_stuck
    SessionProblem.AppCrash -> R.string.play_problem_game
    SessionProblem.MissingDll -> R.string.play_problem_dll
    SessionProblem.MissingMono -> R.string.play_problem_dotnet
    SessionProblem.VulkanFailed -> R.string.play_problem_graphics
}

private fun Context.shareLog(sdk: AmphoraSdk, sessionId: String) {
    val uri = sdk.logs.shareUri(sessionId)
    val send = Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    // The chooser only passes the read grant on with the clip.
    send.clipData = ClipData.newRawUri(null, uri)
    startActivity(Intent.createChooser(send, null))
}
