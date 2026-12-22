package gg.hydralauncher.mobile.feature.downloads

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import gg.hydralauncher.mobile.core.designsystem.component.HydraCard
import gg.hydralauncher.mobile.core.designsystem.component.HydraIconButton
import gg.hydralauncher.mobile.core.designsystem.component.HydraIconButtonStyle
import gg.hydralauncher.mobile.core.designsystem.icon.HydraIcons
import gg.hydralauncher.mobile.core.designsystem.theme.HydraColors
import gg.hydralauncher.mobile.core.model.DebridAccount
import gg.hydralauncher.mobile.core.model.DebridAccount.State
import gg.hydralauncher.mobile.core.model.DebridService
import gg.hydralauncher.mobile.core.model.SetTokenResult
import java.text.DateFormat
import java.util.Date

/** The debrid services: which ones have a token, and what each says of it. */
@Composable
internal fun DebridScreen(onBack: () -> Unit, viewModel: DebridViewModel = hiltViewModel()) {
    val accounts by viewModel.accounts.collectAsStateWithLifecycle()
    val checking by viewModel.checking.collectAsStateWithLifecycle()
    val saving by viewModel.saving.collectAsStateWithLifecycle()
    var editing by rememberSaveable { mutableStateOf<DebridService?>(null) }
    var error by rememberSaveable { mutableStateOf<SetTokenResult?>(null) }
    var removing by rememberSaveable { mutableStateOf<DebridService?>(null) }

    LaunchedEffect(viewModel) {
        viewModel.saved.collect { result ->
            error = result.takeUnless { it == SetTokenResult.Saved }
            if (result == SetTokenResult.Saved) editing = null
        }
    }

    Column(Modifier.fillMaxSize().background(HydraColors.Background)) {
        BackTopBar(stringResource(R.string.debrid_title), onBack)
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "about") {
                Text(stringResource(R.string.debrid_about), style = MaterialTheme.typography.bodySmall, color = HydraColors.Secondary)
            }
            items(accounts, key = { it.service }) { account ->
                AccountCard(
                    account = account,
                    checking = checking,
                    onEdit = {
                        error = null
                        editing = account.service
                    },
                    onRemove = { removing = account.service },
                )
            }
        }
    }

    editing?.let { service ->
        TokenDialog(service, saving, error, onSave = { viewModel.save(service, it) }, onDismiss = { editing = null })
    }
    removing?.let { service ->
        DeleteDialog(
            title = stringResource(R.string.debrid_remove_title),
            text = stringResource(R.string.debrid_remove_text, service.title),
            confirm = stringResource(R.string.sources_remove),
            onConfirm = { viewModel.remove(service) },
            onDismiss = { removing = null },
        )
    }
}

@Composable
private fun AccountCard(account: DebridAccount, checking: Boolean, onEdit: () -> Unit, onRemove: () -> Unit) {
    val service = account.service.title
    HydraCard(
        modifier = Modifier.fillMaxWidth(),
        onClick = onEdit,
        onClickLabel = stringResource(if (account.state == State.NotSet) R.string.debrid_add else R.string.debrid_replace),
        contentPadding = PaddingValues(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 8.dp),
    ) {
        Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(service, style = MaterialTheme.typography.bodyLarge)
                Text(
                    when (account.state) {
                        State.NotSet -> stringResource(R.string.debrid_not_set)
                        State.Unknown -> stringResource(if (checking) R.string.debrid_checking else R.string.debrid_unknown, service)
                        State.Works -> account.paidUntil?.let {
                            stringResource(R.string.debrid_works_until, DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(it)))
                        } ?: stringResource(R.string.debrid_works)
                        State.Free -> stringResource(R.string.debrid_free)
                        State.Rejected -> stringResource(R.string.debrid_rejected, service)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (account.state == State.Rejected || account.state == State.Free) HydraColors.ErrorText else HydraColors.Secondary,
                )
            }
            if (account.state != State.NotSet) {
                HydraIconButton(
                    icon = HydraIcons.Trash,
                    contentDescription = stringResource(R.string.debrid_remove_named, service),
                    onClick = onRemove,
                    style = HydraIconButtonStyle.Plain,
                )
            }
        }
    }
}

@Composable
private fun TokenDialog(service: DebridService, saving: Boolean, error: SetTokenResult?, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    // not saveable: what's saved for a screen isn't encrypted
    var token by remember { mutableStateOf("") }
    val uriHandler = LocalUriHandler.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = HydraColors.SurfaceHigh,
        titleContentColor = HydraColors.Muted,
        textContentColor = HydraColors.Body,
        title = { Text(service.title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.debrid_token_text, service.title), style = MaterialTheme.typography.bodyMedium)
                DialogField(
                    value = token,
                    onValueChange = { token = it },
                    enabled = !saving,
                    hint = stringResource(R.string.debrid_token_hint),
                    keyboardType = KeyboardType.Password,
                    visualTransformation = PasswordVisualTransformation(),
                )
                when (error) {
                    SetTokenResult.Rejected -> R.string.debrid_token_rejected
                    SetTokenResult.Unreachable -> R.string.debrid_token_unreachable
                    SetTokenResult.NotSaved -> R.string.debrid_token_not_saved
                    else -> null
                }?.let { Text(stringResource(it, service.title), style = MaterialTheme.typography.bodySmall, color = HydraColors.ErrorText) }
                TextButton(onClick = { runCatching { uriHandler.openUri(service.tokenPage) } }, contentPadding = PaddingValues(0.dp)) {
                    Text(stringResource(R.string.debrid_token_page), color = HydraColors.Muted)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(token) }, enabled = !saving && token.isNotBlank()) {
                Text(stringResource(if (saving) R.string.debrid_checking else R.string.debrid_save), color = HydraColors.Muted)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.downloads_dismiss), color = HydraColors.Muted) } },
    )
}

/** Where the service shows its token. */
private val DebridService.tokenPage: String
    get() = when (this) {
        DebridService.RealDebrid -> "https://real-debrid.com/apitoken"
        DebridService.Premiumize -> "https://www.premiumize.me/account"
        DebridService.AllDebrid -> "https://alldebrid.com/apikeys/"
        DebridService.TorBox -> "https://torbox.app/settings"
    }
