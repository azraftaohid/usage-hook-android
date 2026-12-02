package me.azraftaohid.usagehook.ui.settings

import android.os.Build
import android.text.format.DateFormat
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
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.azraftaohid.usagehook.BuildConfig
import me.azraftaohid.usagehook.R
import me.azraftaohid.usagehook.data.DailySyncTime
import me.azraftaohid.usagehook.data.SyncScheduleConfig
import me.azraftaohid.usagehook.data.SyncScheduleMode
import me.azraftaohid.usagehook.sync.DailyTimeValidationResult
import me.azraftaohid.usagehook.sync.IntervalValidationResult
import me.azraftaohid.usagehook.sync.ScheduleCalculator
import me.azraftaohid.usagehook.ui.AppTab
import me.azraftaohid.usagehook.ui.formatDailySyncTime
import me.azraftaohid.usagehook.ui.formatIntervalMinutes
import me.azraftaohid.usagehook.ui.formatNextScheduleTime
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
    var showCustomIntervalDialog by rememberSaveable { mutableStateOf(false) }
    var showDailyTimeDialog by rememberSaveable { mutableStateOf(false) }
    var editingDailyTimeMinutes by rememberSaveable { mutableStateOf<Int?>(null) }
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
                    onSelectScheduleMode = { viewModel.setScheduleMode(it) },
                    onSelectIntervalMinutes = { viewModel.setSyncIntervalMinutes(it) },
                    onOpenCustomInterval = { showCustomIntervalDialog = true },
                    onAddDailyTimeClick = {
                        editingDailyTimeMinutes = null
                        showDailyTimeDialog = true
                    },
                    onEditDailyTimeClick = { time ->
                        editingDailyTimeMinutes = time.minutesOfDay
                        showDailyTimeDialog = true
                    },
                    onRemoveDailyTime = { viewModel.removeDailySyncTime(it) },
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

    if (showCustomIntervalDialog) {
        CustomIntervalDialog(
            initialIntervalMinutes = uiState.scheduleConfig.intervalMinutes,
            onDismiss = { showCustomIntervalDialog = false },
            onConfirm = { totalMinutes ->
                val result = viewModel.setSyncIntervalMinutes(totalMinutes)
                if (result is IntervalValidationResult.Valid) {
                    showCustomIntervalDialog = false
                }
            }
        )
    }

    if (showDailyTimeDialog) {
        val editingTarget = editingDailyTimeMinutes?.let { minutes ->
            DailySyncTime(hour = minutes / 60, minute = minutes % 60)
        }
        DailyTimePickerDialog(
            existingTimes = uiState.scheduleConfig.scheduledTimes,
            editingTarget = editingTarget,
            is24Hour = is24Hour,
            onDismiss = {
                showDailyTimeDialog = false
                editingDailyTimeMinutes = null
            },
            onConfirm = { candidate ->
                val result = viewModel.saveDailySyncTime(
                    candidate = candidate,
                    editingTarget = editingTarget
                )
                if (result == DailyTimeValidationResult.Valid) {
                    showDailyTimeDialog = false
                    editingDailyTimeMinutes = null
                }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ScheduleSettingsCard(
    uiState: SettingsUiState,
    is24Hour: Boolean,
    onToggleAutoSync: (Boolean) -> Unit,
    onSelectScheduleMode: (SyncScheduleMode) -> Unit,
    onSelectIntervalMinutes: (Long) -> Unit,
    onOpenCustomInterval: () -> Unit,
    onAddDailyTimeClick: () -> Unit,
    onEditDailyTimeClick: (DailySyncTime) -> Unit,
    onRemoveDailyTime: (DailySyncTime) -> Unit,
    onToggleWifiOnly: (Boolean) -> Unit,
    onOpenWebhooks: () -> Unit
) {
    SettingsCardContainer(
        title = stringResource(R.string.settings_schedule_title),
        modifier = Modifier.testTag("settings_schedule_card")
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
                    text = stringResource(R.string.auto_sync_title),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.auto_sync_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = uiState.autoSyncEnabled,
                onCheckedChange = onToggleAutoSync,
                modifier = Modifier.testTag("settings_auto_sync_switch")
            )
        }

        val scheduleStatusText = when {
            !uiState.autoSyncEnabled -> stringResource(R.string.status_next_paused)
            uiState.hasNoScheduledTimes -> stringResource(R.string.status_next_add_times)
            uiState.nextScheduledAtMs != null -> stringResource(
                R.string.status_next_scheduled,
                formatNextScheduleTime(uiState.nextScheduledAtMs, is24Hour = is24Hour)
            )
            else -> stringResource(R.string.status_next_pending)
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_schedule),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = scheduleStatusText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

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
                    .clickable(onClick = onOpenWebhooks)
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

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.schedule_mode_label),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = uiState.scheduleConfig.mode == SyncScheduleMode.INTERVAL,
                    onClick = { onSelectScheduleMode(SyncScheduleMode.INTERVAL) },
                    shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                    icon = {},
                    modifier = Modifier.testTag("settings_mode_interval")
                ) {
                    Text(
                        text = stringResource(R.string.schedule_mode_interval),
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1
                    )
                }
                SegmentedButton(
                    selected = uiState.scheduleConfig.mode == SyncScheduleMode.DAILY_TIMES,
                    onClick = { onSelectScheduleMode(SyncScheduleMode.DAILY_TIMES) },
                    shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                    icon = {},
                    modifier = Modifier.testTag("settings_mode_daily_times")
                ) {
                    Text(
                        text = stringResource(R.string.schedule_mode_daily_times),
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1
                    )
                }
            }
        }

        when (uiState.scheduleConfig.mode) {
            SyncScheduleMode.INTERVAL -> {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.interval_label),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    val presets = SyncScheduleConfig.INTERVAL_PRESET_MINUTES
                    val currentMinutes = uiState.scheduleConfig.intervalMinutes
                    val isCustomSelected = currentMinutes !in presets

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        presets.forEach { minutes ->
                            val label = formatIntervalMinutes(minutes)
                            FilterChip(
                                selected = currentMinutes == minutes,
                                onClick = { onSelectIntervalMinutes(minutes) },
                                label = { Text(label) },
                                modifier = Modifier.testTag("settings_interval_$label")
                            )
                        }

                        FilterChip(
                            selected = isCustomSelected,
                            onClick = onOpenCustomInterval,
                            label = {
                                Text(
                                    if (isCustomSelected) {
                                        stringResource(
                                            R.string.interval_custom_chip_value,
                                            formatIntervalMinutes(currentMinutes)
                                        )
                                    } else {
                                        stringResource(R.string.interval_custom_chip)
                                    }
                                )
                            },
                            modifier = Modifier.testTag("settings_interval_custom")
                        )
                    }
                }
            }

            SyncScheduleMode.DAILY_TIMES -> {
                val scheduledTimes = uiState.scheduleConfig.scheduledTimes
                val isLimitReached = scheduledTimes.size >= SyncScheduleConfig.MAX_DAILY_SYNC_TIMES

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.daily_times_label),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    if (scheduledTimes.isEmpty()) {
                        Text(
                            text = stringResource(R.string.daily_times_empty),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            scheduledTimes.forEach { time ->
                                val formatted = formatDailySyncTime(time, is24Hour = is24Hour)
                                InputChip(
                                    selected = false,
                                    onClick = { onEditDailyTimeClick(time) },
                                    label = { Text(formatted) },
                                    trailingIcon = {
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier
                                                .size(28.dp)
                                                .clip(CircleShape)
                                                .clickable(role = Role.Button) { onRemoveDailyTime(time) }
                                                .testTag("settings_remove_time_${time.minutesOfDay}")
                                        ) {
                                            Icon(
                                                painter = painterResource(R.drawable.ic_close),
                                                contentDescription = stringResource(
                                                    R.string.cd_remove_daily_time,
                                                    formatted
                                                ),
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    },
                                    modifier = Modifier.testTag("settings_daily_time_${time.minutesOfDay}")
                                )
                            }
                        }
                    }

                    FilledTonalButton(
                        onClick = onAddDailyTimeClick,
                        enabled = !isLimitReached,
                        modifier = Modifier.testTag("settings_add_daily_time_button")
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_add),
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.daily_times_add_button))
                    }

                    if (isLimitReached) {
                        Text(
                            text = stringResource(R.string.daily_times_limit_reached),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    Text(
                        text = stringResource(R.string.daily_times_doze_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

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
                    text = stringResource(R.string.wifi_only_title),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(
                        if (uiState.wifiOnly) {
                            R.string.wifi_only_subtitle_unmetered
                        } else {
                            R.string.wifi_only_subtitle_any
                        }
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = uiState.wifiOnly,
                onCheckedChange = onToggleWifiOnly,
                modifier = Modifier.testTag("settings_wifi_only_switch")
            )
        }
    }
}

@Composable
private fun CustomIntervalDialog(
    initialIntervalMinutes: Long,
    onDismiss: () -> Unit,
    onConfirm: (Long) -> Unit
) {
    var hoursText by rememberSaveable { mutableStateOf((initialIntervalMinutes / 60L).toString()) }
    var minutesText by rememberSaveable { mutableStateOf((initialIntervalMinutes % 60L).toString()) }

    val hoursValue = hoursText.toLongOrNull() ?: 0L
    val minutesValue = minutesText.toLongOrNull() ?: 0L
    val totalMinutes = hoursValue * 60L + minutesValue

    val errorMessage = when {
        minutesValue > 59L -> stringResource(R.string.custom_interval_error_invalid_minutes)
        else -> when (ScheduleCalculator.validateIntervalMinutes(totalMinutes)) {
            is IntervalValidationResult.Valid -> null
            IntervalValidationResult.TooShort -> stringResource(R.string.custom_interval_error_too_short)
            IntervalValidationResult.TooLong -> stringResource(R.string.custom_interval_error_too_long)
        }
    }
    val isValid = errorMessage == null

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.custom_interval_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedTextField(
                        value = hoursText,
                        onValueChange = { input ->
                            hoursText = input.filter(Char::isDigit).take(2)
                        },
                        label = { Text(stringResource(R.string.custom_interval_hours_label)) },
                        singleLine = true,
                        isError = !isValid && minutesValue <= 59L,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                            imeAction = ImeAction.Next
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("custom_interval_hours_input")
                    )

                    OutlinedTextField(
                        value = minutesText,
                        onValueChange = { input ->
                            minutesText = input.filter(Char::isDigit).take(2)
                        },
                        label = { Text(stringResource(R.string.custom_interval_minutes_label)) },
                        singleLine = true,
                        isError = !isValid,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                            imeAction = ImeAction.Done
                        ),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                if (isValid) {
                                    onConfirm(totalMinutes)
                                }
                            }
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("custom_interval_minutes_input")
                    )
                }

                if (errorMessage != null) {
                    Text(
                        text = errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("custom_interval_error_text")
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(totalMinutes) },
                enabled = isValid,
                modifier = Modifier.testTag("custom_interval_save_button")
            ) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DailyTimePickerDialog(
    existingTimes: List<DailySyncTime>,
    editingTarget: DailySyncTime?,
    is24Hour: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (DailySyncTime) -> Unit
) {
    val initialTime = remember(existingTimes, editingTarget) {
        editingTarget ?: ScheduleCalculator.suggestDefaultDailyTime(existingTimes)
    }

    val timePickerState = rememberTimePickerState(
        initialHour = initialTime.hour,
        initialMinute = initialTime.minute,
        is24Hour = is24Hour
    )
    var useKeyboardInput by rememberSaveable { mutableStateOf(false) }

    val candidate = DailySyncTime(hour = timePickerState.hour, minute = timePickerState.minute)
    val validation = ScheduleCalculator.validateDailyTimeCandidate(
        candidate = candidate,
        existing = existingTimes,
        editingTarget = editingTarget
    )
    val errorText = when (validation) {
        DailyTimeValidationResult.Valid -> null
        DailyTimeValidationResult.Duplicate -> stringResource(R.string.daily_time_error_duplicate)
        DailyTimeValidationResult.MaxSlotsReached -> stringResource(R.string.daily_time_error_max_slots)
        is DailyTimeValidationResult.TooClose -> stringResource(
            R.string.daily_time_error_too_close,
            formatDailySyncTime(validation.conflictingTime, is24Hour = is24Hour)
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(
                        if (editingTarget != null) {
                            R.string.daily_time_dialog_edit_title
                        } else {
                            R.string.daily_time_dialog_add_title
                        }
                    )
                )
                IconButton(
                    onClick = { useKeyboardInput = !useKeyboardInput },
                    modifier = Modifier.testTag("daily_time_toggle_input_mode")
                ) {
                    Icon(
                        painter = painterResource(
                            if (useKeyboardInput) R.drawable.ic_schedule else R.drawable.ic_keyboard
                        ),
                        contentDescription = stringResource(
                            if (useKeyboardInput) {
                                R.string.cd_switch_to_clock_dial
                            } else {
                                R.string.cd_switch_to_keyboard_input
                            }
                        )
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (useKeyboardInput) {
                    TimeInput(state = timePickerState)
                } else {
                    TimePicker(state = timePickerState)
                }

                if (errorText != null) {
                    Text(
                        text = errorText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("daily_time_error_text")
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(candidate) },
                enabled = validation == DailyTimeValidationResult.Valid,
                modifier = Modifier.testTag("daily_time_save_button")
            ) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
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
    content: @Composable () -> Unit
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
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            content()
        }
    }
}
