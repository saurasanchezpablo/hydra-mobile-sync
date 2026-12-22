package gg.hydralauncher.mobile.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import gg.hydralauncher.mobile.core.designsystem.component.Avatar
import gg.hydralauncher.mobile.core.designsystem.component.HydraCard
import gg.hydralauncher.mobile.core.designsystem.component.HydraDivider
import gg.hydralauncher.mobile.core.designsystem.component.HydraSwitch
import gg.hydralauncher.mobile.core.designsystem.component.HydraTopAppBar
import gg.hydralauncher.mobile.core.designsystem.component.NetworkImage
import gg.hydralauncher.mobile.core.designsystem.icon.HydraIcons
import gg.hydralauncher.mobile.core.designsystem.theme.HydraColors
import gg.hydralauncher.mobile.core.model.CommentsPolicy
import gg.hydralauncher.mobile.core.model.SelfHostedServerStatus
import gg.hydralauncher.mobile.core.model.UserSettings
import gg.hydralauncher.mobile.core.model.UserSummary
import gg.hydralauncher.mobile.core.ui.ScrollToTopOnTabReselect
import gg.hydralauncher.mobile.core.ui.avatarColor
import gg.hydralauncher.mobile.core.ui.avatarImageUrl
import gg.hydralauncher.mobile.core.ui.sharedAvatar
import java.text.DateFormat
import java.util.Date

@Composable
internal fun SettingsScreen(
    onMyProfileClick: (me: UserSummary) -> Unit,
    onSectionClick: (SettingsSection) -> Unit,
    onCloudSavesClick: () -> Unit,
    onDownloadsClick: () -> Unit,
    onDownloadSourcesClick: () -> Unit,
    onDebridClick: () -> Unit,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val selfHosted by viewModel.selfHosted.collectAsStateWithLifecycle()
    val selfHostedSaving by viewModel.selfHostedSaving.collectAsStateWithLifecycle()
    var editingSelfHosted by rememberSaveable { mutableStateOf(false) }
    var selfHostedInvalid by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(viewModel) {
        viewModel.selfHostedSaved.collect { saved ->
            selfHostedInvalid = !saved
            if (saved) editingSelfHosted = false
        }
    }
    SettingsContent(
        uiState = uiState,
        selfHosted = selfHosted,
        onMyProfileClick = onMyProfileClick,
        onSectionClick = onSectionClick,
        onCloudSavesClick = onCloudSavesClick,
        onDownloadsClick = onDownloadsClick,
        onDownloadSourcesClick = onDownloadSourcesClick,
        onDebridClick = onDebridClick,
        onSelfHostedClick = {
            selfHostedInvalid = false
            editingSelfHosted = true
            viewModel.checkSelfHosted()
        },
        onSignOut = viewModel::signOut,
    )
    if (editingSelfHosted) {
        SelfHostedServerDialog(
            status = selfHosted,
            saving = selfHostedSaving,
            invalid = selfHostedInvalid,
            onSave = viewModel::saveSelfHostedUrl,
            onDismiss = { editingSelfHosted = false },
        )
    }
}

@Composable
internal fun SettingsContent(
    uiState: SettingsUiState,
    selfHosted: SelfHostedServerStatus,
    onMyProfileClick: (me: UserSummary) -> Unit,
    onSectionClick: (SettingsSection) -> Unit,
    onCloudSavesClick: () -> Unit,
    onDownloadsClick: () -> Unit,
    onDownloadSourcesClick: () -> Unit,
    onDebridClick: () -> Unit,
    onSelfHostedClick: () -> Unit,
    onSignOut: () -> Unit,
) {
    var showSignOutDialog by rememberSaveable { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().background(HydraColors.Background)) {
        HydraTopAppBar(title = stringResource(R.string.settings_title))
        when (uiState) {
            SettingsUiState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = HydraColors.Muted)
            }
            is SettingsUiState.Success -> {
                val settings = uiState.settings
                val listState = rememberLazyListState()
                ScrollToTopOnTabReselect(listState)
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    state = listState,
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
                ) {
                    if (uiState.signedIn) {
                        item {
                            AccountCard(
                                me = uiState.me,
                                title = uiState.me.displayName,
                                subtitle = settings.username?.let { stringResource(R.string.settings_username_handle, it) }
                                    ?: stringResource(R.string.settings_view_profile),
                                bannerUrl = uiState.bannerUrl,
                                onClick = { onMyProfileClick(uiState.me) },
                            )
                        }
                        item {
                            CloudCard(
                                settings = settings,
                                selfHosted = selfHosted.url != null,
                                onClick = onCloudSavesClick,
                                modifier = Modifier.padding(top = 12.dp),
                            )
                        }
                        item {
                            HydraCard(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                                SettingsRow(
                                    icon = HydraIcons.Sync,
                                    title = stringResource(R.string.settings_self_hosted),
                                    subtitle = selfHostedLine(selfHosted),
                                    onClick = onSelfHostedClick,
                                )
                            }
                        }
                    }
                    item {
                        HydraCard(Modifier.fillMaxWidth().padding(top = if (uiState.signedIn) 12.dp else 8.dp)) {
                            SettingsRow(icon = HydraIcons.Download, title = stringResource(R.string.settings_downloads), onClick = onDownloadsClick)
                            HydraDivider()
                            SettingsRow(icon = HydraIcons.Globe, title = stringResource(R.string.settings_download_sources), onClick = onDownloadSourcesClick)
                            HydraDivider()
                            SettingsRow(icon = HydraIcons.Key, title = stringResource(R.string.settings_debrid), onClick = onDebridClick)
                        }
                    }
                    item {
                        val sections = SettingsSection.entries.filter { uiState.signedIn || !it.needsAccount }
                        HydraCard(Modifier.fillMaxWidth().padding(top = 24.dp)) {
                            sections.forEachIndexed { index, section ->
                                if (index > 0) HydraDivider()
                                SettingsRow(
                                    icon = section.icon,
                                    title = stringResource(section.titleRes),
                                    onClick = { onSectionClick(section) },
                                )
                            }
                        }
                    }
                    item {
                        OutlinedButton(
                            onClick = { showSignOutDialog = true },
                            modifier = Modifier.padding(top = 24.dp).fillMaxWidth().height(48.dp),
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, HydraColors.Border),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = HydraColors.ErrorText),
                        ) {
                            Icon(
                                HydraIcons.LogOut,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                stringResource(R.string.settings_sign_out),
                                style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier.padding(start = 10.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    if (showSignOutDialog) {
        AlertDialog(
            onDismissRequest = { showSignOutDialog = false },
            containerColor = HydraColors.SurfaceHigh,
            titleContentColor = HydraColors.Muted,
            textContentColor = HydraColors.Body,
            title = { Text(stringResource(R.string.settings_sign_out_title)) },
            text = { Text(stringResource(R.string.settings_sign_out_text)) },
            confirmButton = {
                TextButton(onClick = {
                    showSignOutDialog = false
                    onSignOut()
                }) { Text(stringResource(R.string.settings_sign_out), color = HydraColors.ErrorText) }
            },
            dismissButton = {
                TextButton(onClick = { showSignOutDialog = false }) {
                    Text(stringResource(R.string.settings_cancel), color = HydraColors.Muted)
                }
            },
        )
    }
}

@Composable
private fun AccountCard(me: UserSummary, title: String, subtitle: String, bannerUrl: String?, onClick: () -> Unit) {
    HydraCard(Modifier.fillMaxWidth(), onClick = onClick) {
        Box(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
            if (bannerUrl != null) {
                NetworkImage(url = bannerUrl, contentDescription = null, modifier = Modifier.matchParentSize())
                Box(Modifier.matchParentSize().background(AccountBannerScrim))
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Avatar(me.displayName, avatarColor(me), Modifier.sharedAvatar(me.id), size = 48.dp, imageUrl = me.avatarImageUrl)
                Column(Modifier.weight(1f)) {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(subtitle, style = MaterialTheme.typography.bodySmall, color = if (bannerUrl != null) HydraColors.Body else HydraColors.Secondary)
                }
                Icon(HydraIcons.ChevronRight, contentDescription = null, tint = HydraColors.Body, modifier = Modifier.size(20.dp))
            }
        }
    }
}

private val AccountBannerScrim = Brush.horizontalGradient(
    0f to HydraColors.SurfaceLow,
    0.45f to HydraColors.SurfaceLow.copy(alpha = 0.85f),
    1f to HydraColors.SurfaceLow.copy(alpha = 0.35f),
)

@Composable
private fun CloudCard(
    settings: UserSettings,
    selfHosted: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(8.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(HydraColors.SurfaceLow)
            .border(1.dp, HydraColors.Border, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 64.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(HydraIcons.HydraLogo, contentDescription = null, tint = HydraColors.Body, modifier = Modifier.size(width = 22.dp, height = 20.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.settings_hydra_cloud), style = MaterialTheme.typography.bodyLarge.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold))
            val cloud = settings.cloud
            val date = cloud?.let { DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(it.expiresAt)) }
            val subtitle = when {
                selfHosted && cloud?.active != true -> stringResource(R.string.settings_cloud_self_hosted)
                cloud == null -> stringResource(R.string.settings_cloud_not_subscribed)
                cloud.renewing -> stringResource(R.string.settings_cloud_renews_on, date.orEmpty())
                cloud.active -> stringResource(R.string.settings_cloud_active_until, date.orEmpty())
                else -> stringResource(R.string.settings_cloud_expired_on, date.orEmpty())
            }
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = HydraColors.Secondary)
        }
        Icon(HydraIcons.ChevronRight, contentDescription = null, tint = HydraColors.Secondary, modifier = Modifier.size(18.dp))
    }
}

@Composable
internal fun SettingsRow(
    icon: ImageVector,
    title: String,
    onClick: (() -> Unit)?,
    subtitle: String? = null,
    trailingText: String? = null,
    showChevron: Boolean = true,
    trailingIcon: ImageVector = HydraIcons.ChevronRight,
    /** Paints the icon and title in the error colour, for actions that can't be undone. */
    destructive: Boolean = false,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = if (subtitle != null) 64.dp else 56.dp)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(icon, contentDescription = null, tint = if (destructive) HydraColors.ErrorText else HydraColors.Body, modifier = Modifier.size(20.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = if (destructive) HydraColors.ErrorText else Color.Unspecified)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = HydraColors.Secondary)
        }
        if (trailingText != null) Text(trailingText, style = MaterialTheme.typography.bodySmall, color = HydraColors.Secondary)
        if (showChevron) Icon(trailingIcon, contentDescription = null, tint = HydraColors.Secondary, modifier = Modifier.size(18.dp))
    }
}

@Composable
internal fun SettingsSwitchRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(icon, contentDescription = null, tint = HydraColors.Body, modifier = Modifier.size(20.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = HydraColors.Secondary)
        }
        HydraSwitch(checked = checked, onCheckedChange = null)
    }
}

internal val CommentsPolicy.labelRes: Int
    get() = when (this) {
        CommentsPolicy.Everyone -> R.string.settings_comments_everyone
        CommentsPolicy.Friends -> R.string.settings_comments_friends
        CommentsPolicy.Nobody -> R.string.settings_comments_nobody
    }

@Composable
internal fun <T> ChoiceDialog(
    title: String,
    options: List<Pair<T, String>>,
    current: T?,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = HydraColors.SurfaceHigh,
        titleContentColor = HydraColors.Muted,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                options.forEach { (option, label) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .selectable(
                                selected = option == current,
                                role = Role.RadioButton,
                                onClick = { onSelect(option) },
                            )
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = option == current,
                            onClick = null,
                            colors = RadioButtonDefaults.colors(selectedColor = HydraColors.Muted, unselectedColor = HydraColors.Secondary),
                        )
                        Text(label, style = MaterialTheme.typography.bodyLarge, color = HydraColors.Muted, modifier = Modifier.padding(start = 12.dp))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_cancel), color = HydraColors.Muted) }
        },
    )
}
