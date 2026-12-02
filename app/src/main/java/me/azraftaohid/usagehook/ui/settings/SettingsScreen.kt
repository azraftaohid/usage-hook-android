package me.azraftaohid.usagehook.ui.settings

import android.os.Build
import android.text.format.DateFormat
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.azraftaohid.usagehook.BuildConfig
import me.azraftaohid.usagehook.R
import me.azraftaohid.usagehook.data.SyncScheduleMode
import me.azraftaohid.usagehook.ui.AppTab
import me.azraftaohid.usagehook.ui.formatHomeScheduleBadgeText
import me.azraftaohid.usagehook.ui.formatNextScheduleTime
import me.azraftaohid.usagehook.ui.formatSettingsSchedulePrimaryText
import me.azraftaohid.usagehook.usage.UsagePermissionHelper

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    snackbarHostState: SnackbarHostState,
    onSelectTab: (AppTab) -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val layoutDirection = LocalLayoutDirection.current

    var showResetWatermarksDialog by rememberSaveable { mutableStateOf(false) }
    var showClearLogsDialog by rememberSaveable { mutableStateOf(false) }
    var showResetCredentialsDialog by rememberSaveable { mutableStateOf(false) }
    var showScheduleSheet by rememberSaveable { mutableStateOf(false) }
    var is24Hour by remember { mutableStateOf(DateFormat.is24HourFormat(context)) }

    LifecycleResumeEffect(Unit) {
        is24Hour = DateFormat.is24HourFormat(context)
        viewModel.refreshRuntimeState()
        onPauseOrDispose { }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground
                ),
                title = {
                    Text(
                        text = stringResource(R.string.tab_settings),
                        style = MaterialTheme.typography.titleLarge
                    )
                }
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = innerPadding.calculateTopPadding())
                .consumeWindowInsets(innerPadding)
                .imePadding(),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 720.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(
                        start = 16.dp + innerPadding.calculateStartPadding(layoutDirection),
                        end = 16.dp + innerPadding.calculateEndPadding(layoutDirection),
                        top = 8.dp,
                        bottom = 24.dp + innerPadding.calculateBottomPadding()
                    ),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                ScheduleSettingsCard(
                    uiState = uiState,
                    is24Hour = is24Hour,
                    onToggleAutoSync = { viewModel.setAutoSyncEnabled(it) },
                    onOpenScheduleSheet = { showScheduleSheet = true },
                    onToggleWifiOnly = { viewModel.setWifiOnly(it) },
                    onOpenWebhooks = { onSelectTab(AppTab.WEBHOOKS) }
                )

                DeviceIdentityCard(
                    deviceLabel = uiState.deviceLabel,
                    onSaveDeviceLabel = { viewModel.saveDeviceLabel(it) }
                )

                PermissionsCard(
                    hasUsagePermission = uiState.hasUsagePermission,
                    onOpenUsageAccess = { UsagePermissionHelper.openUsageAccessSettings(context) },
                    onOpenAppInfo = { UsagePermissionHelper.openAppDetailsSettings(context) }
                )

                ExclusionsInfoCard(
                    defaultLauncherPackage = uiState.defaultLauncherPackage
                )

                DataMaintenanceCard(
                    hasAnyWatermark = uiState.hasAnyWatermark,
                    deliveryLogsCount = uiState.deliveryLogsCount,
                    retainSentPayloads = uiState.retainSentPayloads,
                    credentialsCorrupted = uiState.credentialsCorrupted,
                    onResetWatermarksClick = { showResetWatermarksDialog = true },
                    onToggleRetainSentPayloads = { viewModel.setRetainSentPayloads(it) },
                    onClearLogsClick = { showClearLogsDialog = true },
                    onResetCredentialsClick = { showResetCredentialsDialog = true }
                )

                AboutCard()
            }
        }
    }

    if (showResetWatermarksDialog) {
        AlertDialog(
            onDismissRequest = { showResetWatermarksDialog = false },
            title = { Text(stringResource(R.string.maintenance_reset_watermarks_dialog_title)) },
            text = { Text(stringResource(R.string.maintenance_reset_watermarks_dialog_body)) },
            confirmButton = {
                Button(
                    onClick = {
                        showResetWatermarksDialog = false
                        viewModel.resetAllWatermarks()
                    },
                    modifier = Modifier.testTag("confirm_reset_watermarks_button")
                ) {
                    Text(stringResource(R.string.action_reset))
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetWatermarksDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    if (showClearLogsDialog) {
        AlertDialog(
            onDismissRequest = { showClearLogsDialog = false },
            title = { Text(stringResource(R.string.maintenance_clear_logs_dialog_title)) },
            text = { Text(stringResource(R.string.maintenance_clear_logs_dialog_body)) },
            confirmButton = {
                Button(
                    onClick = {
                        showClearLogsDialog = false
                        viewModel.clearDeliveryLogs()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    modifier = Modifier.testTag("confirm_clear_logs_button")
                ) {
                    Text(stringResource(R.string.action_clear))
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearLogsDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    if (showResetCredentialsDialog) {
        AlertDialog(
            onDismissRequest = { showResetCredentialsDialog = false },
            title = { Text(stringResource(R.string.maintenance_reset_credentials_dialog_title)) },
            text = { Text(stringResource(R.string.maintenance_reset_credentials_dialog_body)) },
            confirmButton = {
                Button(
                    onClick = {
                        showResetCredentialsDialog = false
                        viewModel.resetCorruptedCredentials()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    modifier = Modifier.testTag("confirm_reset_credentials_button")
                ) {
                    Text(stringResource(R.string.action_reset))
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetCredentialsDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    if (showScheduleSheet) {
        SyncScheduleSheet(
            autoSyncEnabled = uiState.autoSyncEnabled,
            scheduleConfig = uiState.scheduleConfig,
            nextScheduledAtMs = uiState.nextScheduledAtMs,
            is24Hour = is24Hour,
            onSelectScheduleMode = { viewModel.setScheduleMode(it) },
            onSelectIntervalMinutes = { viewModel.setSyncIntervalMinutes(it) },
            onSaveDailyTime = { candidate, editingTarget ->
                viewModel.saveDailySyncTime(
                    candidate = candidate,
                    editingTarget = editingTarget
                )
            },
            onRemoveDailyTime = { viewModel.removeDailySyncTime(it) },
            onDismiss = { showScheduleSheet = false }
        )
    }
}

@Composable
private fun ScheduleSettingsCard(
    uiState: SettingsUiState,
    is24Hour: Boolean,
    onToggleAutoSync: (Boolean) -> Unit,
    onOpenScheduleSheet: () -> Unit,
    onToggleWifiOnly: (Boolean) -> Unit,
    onOpenWebhooks: () -> Unit
) {
    val badgeContainerColor = when {
        !uiState.autoSyncEnabled -> MaterialTheme.colorScheme.surfaceContainerHigh
        uiState.hasNoScheduledTimes -> MaterialTheme.colorScheme.tertiaryContainer
        else -> MaterialTheme.colorScheme.primaryContainer
    }
    val badgeContentColor = when {
        !uiState.autoSyncEnabled -> MaterialTheme.colorScheme.onSurfaceVariant
        uiState.hasNoScheduledTimes -> MaterialTheme.colorScheme.onTertiaryContainer
        else -> MaterialTheme.colorScheme.onPrimaryContainer
    }

    SettingsCardContainer(
        title = stringResource(R.string.settings_schedule_title),
        headerEnd = {
            Surface(
                shape = CircleShape,
                color = badgeContainerColor,
                contentColor = badgeContentColor,
                modifier = Modifier.testTag("settings_schedule_status_badge")
            ) {
                Text(
                    text = formatHomeScheduleBadgeText(
                        autoSyncEnabled = uiState.autoSyncEnabled,
                        config = uiState.scheduleConfig,
                        is24Hour = is24Hour
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
        },
        modifier = Modifier.testTag("settings_schedule_card")
    ) {
        AnimatedVisibility(
            visible = uiState.autoSyncEnabled && uiState.hasNoScheduledTimes,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.tertiaryContainer,
                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.small)
                    .clickable(role = Role.Button, onClick = onOpenScheduleSheet)
                    .testTag("settings_no_scheduled_times_hint")
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_warning),
                        contentDescription = stringResource(R.string.cd_warning_icon),
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = stringResource(R.string.auto_sync_no_scheduled_times_hint),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        painter = painterResource(R.drawable.ic_chevron_right),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = uiState.autoSyncEnabled && uiState.enabledWebhooksCount == 0,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.tertiaryContainer,
                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.small)
                    .clickable(role = Role.Button, onClick = onOpenWebhooks)
                    .testTag("settings_no_webhooks_hint")
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_warning),
                        contentDescription = stringResource(R.string.cd_warning_icon),
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = stringResource(R.string.auto_sync_no_webhooks_hint),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        painter = painterResource(R.drawable.ic_chevron_right),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }

        val autoSyncStatusSubtitle = when {
            !uiState.autoSyncEnabled -> stringResource(R.string.status_next_paused)
            uiState.hasNoScheduledTimes -> stringResource(R.string.status_next_add_times)
            uiState.nextScheduledAtMs != null -> stringResource(
                R.string.status_next_scheduled,
                formatNextScheduleTime(uiState.nextScheduledAtMs, is24Hour = is24Hour)
            )
            else -> stringResource(R.string.status_next_pending)
        }

        val schedulePrimaryText = formatSettingsSchedulePrimaryText(
            config = uiState.scheduleConfig,
            is24Hour = is24Hour
        )
        val scheduleSecondaryText = when (uiState.scheduleConfig.mode) {
            SyncScheduleMode.INTERVAL -> stringResource(R.string.settings_schedule_row_subtitle_interval)
            SyncScheduleMode.DAILY_TIMES -> pluralStringResource(
                R.plurals.settings_schedule_row_subtitle_daily,
                uiState.scheduleConfig.scheduledTimes.size,
                uiState.scheduleConfig.scheduledTimes.size
            )
        }
        val scheduleIconTint = when {
            !uiState.autoSyncEnabled -> MaterialTheme.colorScheme.onSurfaceVariant
            uiState.hasNoScheduledTimes -> MaterialTheme.colorScheme.tertiary
            else -> MaterialTheme.colorScheme.primary
        }
        val pausedRowAlpha = if (uiState.autoSyncEnabled) 1f else 0.6f

        Surface(
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
            modifier = Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.small)
        ) {
            Column {
                SettingsToggleRow(
                    iconRes = R.drawable.ic_sync,
                    iconTint = if (uiState.autoSyncEnabled) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    title = stringResource(R.string.auto_sync_title),
                    subtitle = autoSyncStatusSubtitle,
                    checked = uiState.autoSyncEnabled,
                    onCheckedChange = onToggleAutoSync,
                    switchTag = "settings_auto_sync_switch"
                )

                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable(role = Role.Button, onClick = onOpenScheduleSheet)
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                        .alpha(pausedRowAlpha)
                        .testTag("settings_schedule_row")
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_schedule),
                        contentDescription = null,
                        tint = scheduleIconTint,
                        modifier = Modifier.size(18.dp)
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = schedulePrimaryText,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = scheduleSecondaryText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Icon(
                        painter = painterResource(R.drawable.ic_chevron_right),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }

                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                )

                SettingsToggleRow(
                    iconRes = R.drawable.ic_wifi,
                    iconTint = MaterialTheme.colorScheme.onSurfaceVariant,
                    title = stringResource(R.string.wifi_only_title),
                    subtitle = stringResource(
                        if (uiState.wifiOnly) {
                            R.string.wifi_only_subtitle_unmetered
                        } else {
                            R.string.wifi_only_subtitle_any
                        }
                    ),
                    checked = uiState.wifiOnly,
                    onCheckedChange = onToggleWifiOnly,
                    switchTag = "settings_wifi_only_switch",
                    contentAlpha = pausedRowAlpha
                )
            }
        }
    }
}

@Composable
private fun SettingsToggleRow(
    @DrawableRes iconRes: Int,
    iconTint: Color,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    switchTag: String,
    contentAlpha: Float = 1f
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .alpha(contentAlpha)
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(18.dp)
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(switchTag)
        )
    }
}

@Composable
private fun DeviceIdentityCard(
    deviceLabel: String,
    onSaveDeviceLabel: (String) -> Unit
) {
    val focusManager = LocalFocusManager.current
    var draftDeviceLabel by rememberSaveable { mutableStateOf(deviceLabel) }
    var lastPersistedLabel by rememberSaveable { mutableStateOf(deviceLabel) }
    var labelInitialized by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(deviceLabel) {
        if (!labelInitialized || draftDeviceLabel == lastPersistedLabel) {
            draftDeviceLabel = deviceLabel
            lastPersistedLabel = deviceLabel
            if (deviceLabel.isNotBlank()) {
                labelInitialized = true
            }
        }
    }

    val isDirty = draftDeviceLabel.trim() != deviceLabel.trim() && draftDeviceLabel.isNotBlank()

    SettingsCardContainer(
        title = stringResource(R.string.settings_device_title),
        modifier = Modifier.testTag("settings_device_card")
    ) {
        OutlinedTextField(
            value = draftDeviceLabel,
            onValueChange = { draftDeviceLabel = it },
            label = { Text(stringResource(R.string.device_label_title)) },
            placeholder = { Text(stringResource(R.string.device_label_placeholder)) },
            supportingText = { Text(stringResource(R.string.device_label_helper)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(
                onDone = {
                    if (draftDeviceLabel.isNotBlank()) {
                        onSaveDeviceLabel(draftDeviceLabel)
                    }
                    focusManager.clearFocus()
                }
            ),
            trailingIcon = {
                if (isDirty) {
                    IconButton(
                        onClick = {
                            onSaveDeviceLabel(draftDeviceLabel)
                            focusManager.clearFocus()
                        },
                        modifier = Modifier.testTag("settings_save_device_label_button")
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_check),
                            contentDescription = stringResource(R.string.action_save),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings_device_label_input")
        )
    }
}

@Composable
private fun PermissionsCard(
    hasUsagePermission: Boolean,
    onOpenUsageAccess: () -> Unit,
    onOpenAppInfo: () -> Unit
) {
    SettingsCardContainer(
        title = stringResource(R.string.settings_permissions_title),
        modifier = Modifier.testTag("settings_permissions_card")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.usage_access_title),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )

            Surface(
                shape = CircleShape,
                color = if (hasUsagePermission) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.tertiaryContainer
                },
                contentColor = if (hasUsagePermission) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onTertiaryContainer
                },
                modifier = Modifier.testTag("settings_usage_access_badge")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        painter = painterResource(
                            if (hasUsagePermission) {
                                R.drawable.ic_check_circle
                            } else {
                                R.drawable.ic_warning
                            }
                        ),
                        contentDescription = stringResource(R.string.cd_status_icon),
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = stringResource(
                            if (hasUsagePermission) {
                                R.string.usage_access_granted
                            } else {
                                R.string.usage_access_missing
                            }
                        ),
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = !hasUsagePermission && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.tertiaryContainer,
                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = stringResource(R.string.usage_access_sideload_hint),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (hasUsagePermission) {
                FilledTonalButton(
                    onClick = onOpenUsageAccess,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("settings_open_usage_access_button")
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_open_in_new),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.action_usage_access_settings))
                }
            } else {
                Button(
                    onClick = onOpenUsageAccess,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("settings_open_usage_access_button")
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_open_in_new),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.action_usage_access_settings))
                }
            }

            OutlinedButton(
                onClick = onOpenAppInfo,
                modifier = Modifier
                    .weight(1f)
                    .testTag("settings_open_app_info_button")
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_settings),
                    contentDescription = stringResource(R.string.cd_open_settings),
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.action_app_info))
            }
        }

        Text(
            text = stringResource(R.string.battery_optimization_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ExclusionsInfoCard(
    defaultLauncherPackage: String?
) {
    SettingsCardContainer(
        title = stringResource(R.string.settings_exclusions_title),
        modifier = Modifier.testTag("settings_exclusions_card")
    ) {
        Text(
            text = stringResource(R.string.settings_exclusions_body),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ExcludedPackageRow(packageName = "android")
            ExcludedPackageRow(packageName = "com.android.systemui")
            ExcludedPackageRow(
                packageName = defaultLauncherPackage
                    ?: stringResource(R.string.settings_exclusions_launcher_unresolved)
            )
        }

        Text(
            text = stringResource(R.string.settings_exclusions_fixed_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ExcludedPackageRow(packageName: String) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = packageName,
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
        )
    }
}

@Composable
private fun DataMaintenanceCard(
    hasAnyWatermark: Boolean,
    deliveryLogsCount: Int,
    retainSentPayloads: Boolean,
    credentialsCorrupted: Boolean,
    onResetWatermarksClick: () -> Unit,
    onToggleRetainSentPayloads: (Boolean) -> Unit,
    onClearLogsClick: () -> Unit,
    onResetCredentialsClick: () -> Unit
) {
    SettingsCardContainer(
        title = stringResource(R.string.settings_maintenance_title),
        modifier = Modifier.testTag("settings_maintenance_card")
    ) {
        MaintenanceActionRow(
            title = stringResource(R.string.maintenance_reset_watermarks_title),
            subtitle = stringResource(R.string.maintenance_reset_watermarks_subtitle),
            buttonText = stringResource(R.string.action_reset),
            enabled = hasAnyWatermark,
            isDestructive = false,
            buttonTag = "settings_reset_watermarks_button",
            onClick = onResetWatermarksClick
        )

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 12.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = stringResource(R.string.maintenance_retain_payloads_title),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.maintenance_retain_payloads_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = retainSentPayloads,
                onCheckedChange = onToggleRetainSentPayloads,
                modifier = Modifier.testTag("settings_retain_payloads_switch")
            )
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

        MaintenanceActionRow(
            title = stringResource(R.string.maintenance_clear_logs_title),
            subtitle = if (deliveryLogsCount > 0) {
                pluralStringResource(
                    R.plurals.maintenance_clear_logs_subtitle_count,
                    deliveryLogsCount,
                    deliveryLogsCount
                )
            } else {
                stringResource(R.string.maintenance_clear_logs_subtitle_empty)
            },
            buttonText = stringResource(R.string.action_clear),
            enabled = deliveryLogsCount > 0,
            isDestructive = true,
            buttonTag = "settings_clear_logs_button",
            onClick = onClearLogsClick
        )

        if (credentialsCorrupted) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            MaintenanceActionRow(
                title = stringResource(R.string.maintenance_reset_credentials_title),
                subtitle = stringResource(R.string.maintenance_reset_credentials_subtitle),
                buttonText = stringResource(R.string.action_reset),
                enabled = true,
                isDestructive = true,
                buttonTag = "settings_reset_credentials_button",
                onClick = onResetCredentialsClick
            )
        }
    }
}

@Composable
private fun MaintenanceActionRow(
    title: String,
    subtitle: String,
    buttonText: String,
    enabled: Boolean,
    isDestructive: Boolean,
    buttonTag: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = if (enabled) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        OutlinedButton(
            onClick = onClick,
            enabled = enabled,
            colors = if (isDestructive) {
                ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.error
                )
            } else {
                ButtonDefaults.outlinedButtonColors()
            },
            modifier = Modifier.testTag(buttonTag)
        ) {
            Text(buttonText)
        }
    }
}

@Composable
private fun AboutCard() {
    SettingsCardContainer(
        title = stringResource(R.string.settings_about_title),
        modifier = Modifier.testTag("settings_about_card")
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.surfaceContainerHigh
            ) {
                Text(
                    text = "v${BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                )
            }
        }
        Text(
            text = stringResource(R.string.settings_about_body),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun SettingsCardContainer(
    title: String,
    modifier: Modifier = Modifier,
    headerEnd: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    OutlinedCard(
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                headerEnd?.invoke()
            }
            content()
        }
    }
}
