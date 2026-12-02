package me.azraftaohid.usagehook.ui.settings

import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import me.azraftaohid.usagehook.R
import me.azraftaohid.usagehook.data.DailySyncTime
import me.azraftaohid.usagehook.data.SyncScheduleConfig
import me.azraftaohid.usagehook.data.SyncScheduleMode
import me.azraftaohid.usagehook.sync.DailyTimeValidationResult
import me.azraftaohid.usagehook.sync.IntervalValidationResult
import me.azraftaohid.usagehook.sync.ScheduleCalculator
import me.azraftaohid.usagehook.ui.formatDailySyncTime
import me.azraftaohid.usagehook.ui.formatIntervalMinutes
import me.azraftaohid.usagehook.ui.theme.UsageHookTheme
import java.time.Instant
import java.time.ZoneId

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SyncScheduleSheet(
    autoSyncEnabled: Boolean,
    scheduleConfig: SyncScheduleConfig,
    nextScheduledAtMs: Long?,
    is24Hour: Boolean,
    onSelectScheduleMode: (SyncScheduleMode) -> Unit,
    onSelectIntervalMinutes: (Long) -> IntervalValidationResult,
    onSaveDailyTime: (DailySyncTime, DailySyncTime?) -> DailyTimeValidationResult,
    onRemoveDailyTime: (DailySyncTime) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)
    )

    var showCustomIntervalDialog by rememberSaveable { mutableStateOf(false) }
    var showDailyTimeDialog by rememberSaveable { mutableStateOf(false) }
    var editingDailyTimeMinutes by rememberSaveable { mutableStateOf<Int?>(null) }

    val nextSlot = remember(autoSyncEnabled, scheduleConfig.scheduledTimes, nextScheduledAtMs) {
        if (autoSyncEnabled && scheduleConfig.scheduledTimes.isNotEmpty()) {
            ScheduleCalculator.nextScheduledSlot(
                now = Instant.now(),
                zoneId = ZoneId.systemDefault(),
                times = scheduleConfig.scheduledTimes
            )
        } else {
            null
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        SyncScheduleSheetContent(
            autoSyncEnabled = autoSyncEnabled,
            scheduleConfig = scheduleConfig,
            nextSlot = nextSlot,
            is24Hour = is24Hour,
            onSelectScheduleMode = onSelectScheduleMode,
            onSelectIntervalMinutes = { onSelectIntervalMinutes(it) },
            onOpenCustomInterval = { showCustomIntervalDialog = true },
            onAddDailyTimeClick = {
                editingDailyTimeMinutes = null
                showDailyTimeDialog = true
            },
            onEditDailyTimeClick = { time ->
                editingDailyTimeMinutes = time.minutesOfDay
                showDailyTimeDialog = true
            },
            onRemoveDailyTime = onRemoveDailyTime,
            onDismiss = onDismiss
        )
    }

    if (showCustomIntervalDialog) {
        CustomIntervalDialog(
            initialIntervalMinutes = scheduleConfig.intervalMinutes,
            onDismiss = { showCustomIntervalDialog = false },
            onConfirm = { totalMinutes ->
                val result = onSelectIntervalMinutes(totalMinutes)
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
            existingTimes = scheduleConfig.scheduledTimes,
            editingTarget = editingTarget,
            is24Hour = is24Hour,
            onDismiss = {
                showDailyTimeDialog = false
                editingDailyTimeMinutes = null
            },
            onConfirm = { candidate ->
                val result = onSaveDailyTime(candidate, editingTarget)
                if (result == DailyTimeValidationResult.Valid) {
                    showDailyTimeDialog = false
                    editingDailyTimeMinutes = null
                }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SyncScheduleSheetContent(
    autoSyncEnabled: Boolean,
    scheduleConfig: SyncScheduleConfig,
    nextSlot: DailySyncTime?,
    is24Hour: Boolean,
    onSelectScheduleMode: (SyncScheduleMode) -> Unit,
    onSelectIntervalMinutes: (Long) -> Unit,
    onOpenCustomInterval: () -> Unit,
    onAddDailyTimeClick: () -> Unit,
    onEditDailyTimeClick: (DailySyncTime) -> Unit,
    onRemoveDailyTime: (DailySyncTime) -> Unit,
    onDismiss: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(bottom = 24.dp)
            .testTag("settings_schedule_sheet"),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.settings_schedule_sheet_title),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("settings_schedule_sheet_done")
            ) {
                Text(
                    text = stringResource(R.string.action_done),
                    maxLines = 1,
                    softWrap = false
                )
            }
        }

        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            SegmentedButton(
                selected = scheduleConfig.mode == SyncScheduleMode.INTERVAL,
                onClick = { onSelectScheduleMode(SyncScheduleMode.INTERVAL) },
                shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                icon = {},
                modifier = Modifier.testTag("settings_mode_interval")
            ) {
                Text(
                    text = stringResource(R.string.schedule_mode_interval),
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
            SegmentedButton(
                selected = scheduleConfig.mode == SyncScheduleMode.DAILY_TIMES,
                onClick = { onSelectScheduleMode(SyncScheduleMode.DAILY_TIMES) },
                shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                icon = {},
                modifier = Modifier.testTag("settings_mode_daily_times")
            ) {
                Text(
                    text = stringResource(R.string.schedule_mode_daily_times),
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        when (scheduleConfig.mode) {
            SyncScheduleMode.INTERVAL -> {
                IntervalSelectorGrid(
                    currentMinutes = scheduleConfig.intervalMinutes,
                    onSelectIntervalMinutes = onSelectIntervalMinutes,
                    onOpenCustomInterval = onOpenCustomInterval
                )
            }

            SyncScheduleMode.DAILY_TIMES -> {
                DailyTimesSection(
                    autoSyncEnabled = autoSyncEnabled,
                    scheduledTimes = scheduleConfig.scheduledTimes,
                    nextSlot = nextSlot,
                    is24Hour = is24Hour,
                    onAddDailyTimeClick = onAddDailyTimeClick,
                    onEditDailyTimeClick = onEditDailyTimeClick,
                    onRemoveDailyTime = onRemoveDailyTime
                )
            }
        }
    }
}

@Composable
private fun IntervalSelectorGrid(
    currentMinutes: Long,
    onSelectIntervalMinutes: (Long) -> Unit,
    onOpenCustomInterval: () -> Unit
) {
    val presets = SyncScheduleConfig.INTERVAL_PRESET_MINUTES
    val isCustomSelected = currentMinutes !in presets
    val customLabel = if (isCustomSelected) {
        stringResource(
            R.string.interval_custom_chip_value,
            formatIntervalMinutes(currentMinutes)
        )
    } else {
        stringResource(R.string.interval_custom_chip)
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                IntervalOptionTile(
                    label = formatIntervalMinutes(30L),
                    selected = currentMinutes == 30L,
                    onClick = { onSelectIntervalMinutes(30L) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("settings_interval_${formatIntervalMinutes(30L)}")
                )
                IntervalOptionTile(
                    label = formatIntervalMinutes(60L),
                    selected = currentMinutes == 60L,
                    onClick = { onSelectIntervalMinutes(60L) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("settings_interval_${formatIntervalMinutes(60L)}")
                )
            }
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                IntervalOptionTile(
                    label = formatIntervalMinutes(180L),
                    selected = currentMinutes == 180L,
                    onClick = { onSelectIntervalMinutes(180L) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("settings_interval_${formatIntervalMinutes(180L)}")
                )
                IntervalOptionTile(
                    label = formatIntervalMinutes(360L),
                    selected = currentMinutes == 360L,
                    onClick = { onSelectIntervalMinutes(360L) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("settings_interval_${formatIntervalMinutes(360L)}")
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                IntervalOptionTile(
                    label = formatIntervalMinutes(720L),
                    selected = currentMinutes == 720L,
                    onClick = { onSelectIntervalMinutes(720L) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("settings_interval_${formatIntervalMinutes(720L)}")
                )
                IntervalOptionTile(
                    label = formatIntervalMinutes(1440L),
                    selected = currentMinutes == 1440L,
                    onClick = { onSelectIntervalMinutes(1440L) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("settings_interval_${formatIntervalMinutes(1440L)}")
                )
            }
            IntervalOptionTile(
                label = customLabel,
                selected = isCustomSelected,
                onClick = onOpenCustomInterval,
                modifier = Modifier
                    .weight(1f)
                    .testTag("settings_interval_custom")
            )
        }
    }
}

@Composable
private fun IntervalOptionTile(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val containerColor = if (selected) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }
    val contentColor = if (selected) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    val borderColor = if (selected) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
    } else {
        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
    }

    Surface(
        shape = MaterialTheme.shapes.small,
        color = containerColor,
        contentColor = contentColor,
        border = BorderStroke(1.dp, borderColor),
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(MaterialTheme.shapes.small)
            .clickable(role = Role.RadioButton, onClick = onClick)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 10.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun DailyTimesSection(
    autoSyncEnabled: Boolean,
    scheduledTimes: List<DailySyncTime>,
    nextSlot: DailySyncTime?,
    is24Hour: Boolean,
    onAddDailyTimeClick: () -> Unit,
    onEditDailyTimeClick: (DailySyncTime) -> Unit,
    onRemoveDailyTime: (DailySyncTime) -> Unit
) {
    val isLimitReached = scheduledTimes.size >= SyncScheduleConfig.MAX_DAILY_SYNC_TIMES

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (scheduledTimes.isEmpty()) {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(
                    1.dp,
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = stringResource(R.string.daily_times_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 16.dp)
                )
            }
        } else {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                scheduledTimes.forEach { time ->
                    val formatted = formatDailySyncTime(time, is24Hour = is24Hour)
                    val isNext = autoSyncEnabled && time == nextSlot

                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(
                            1.dp,
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.small)
                            .clickable(role = Role.Button) { onEditDailyTimeClick(time) }
                            .testTag("settings_daily_time_${time.minutesOfDay}")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    text = formatted,
                                    style = MaterialTheme.typography.titleMedium.copy(
                                        fontFeatureSettings = "tnum"
                                    ),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (isNext) {
                                    Surface(
                                        shape = CircleShape,
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                        modifier = Modifier.testTag(
                                            "settings_daily_time_next_${time.minutesOfDay}"
                                        )
                                    ) {
                                        Text(
                                            text = stringResource(R.string.daily_times_next_badge),
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 1,
                                            softWrap = false,
                                            modifier = Modifier.padding(
                                                horizontal = 8.dp,
                                                vertical = 2.dp
                                            )
                                        )
                                    }
                                }
                            }

                            IconButton(
                                onClick = { onRemoveDailyTime(time) },
                                modifier = Modifier.testTag(
                                    "settings_remove_time_${time.minutesOfDay}"
                                )
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_delete),
                                    contentDescription = stringResource(
                                        R.string.cd_remove_daily_time,
                                        formatted
                                    ),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        FilledTonalButton(
            onClick = onAddDailyTimeClick,
            enabled = !isLimitReached,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings_add_daily_time_button")
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_add),
                contentDescription = null,
                modifier = Modifier.size(18.dp)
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

@Preview(name = "Interval · Light", showBackground = true, widthDp = 360)
@Preview(
    name = "Interval · Dark",
    showBackground = true,
    widthDp = 360,
    uiMode = Configuration.UI_MODE_NIGHT_YES
)
@Composable
private fun SyncScheduleSheetIntervalPreview() {
    UsageHookTheme(dynamicColor = false) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            SyncScheduleSheetContent(
                autoSyncEnabled = true,
                scheduleConfig = SyncScheduleConfig(
                    mode = SyncScheduleMode.INTERVAL,
                    intervalMinutes = 90L
                ),
                nextSlot = null,
                is24Hour = true,
                onSelectScheduleMode = {},
                onSelectIntervalMinutes = {},
                onOpenCustomInterval = {},
                onAddDailyTimeClick = {},
                onEditDailyTimeClick = {},
                onRemoveDailyTime = {},
                onDismiss = {}
            )
        }
    }
}

@Preview(name = "Daily Times · Light", showBackground = true, widthDp = 360)
@Preview(
    name = "Daily Times · Dark",
    showBackground = true,
    widthDp = 360,
    uiMode = Configuration.UI_MODE_NIGHT_YES
)
@Composable
private fun SyncScheduleSheetDailyTimesPreview() {
    UsageHookTheme(dynamicColor = false) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            SyncScheduleSheetContent(
                autoSyncEnabled = true,
                scheduleConfig = SyncScheduleConfig(
                    mode = SyncScheduleMode.DAILY_TIMES,
                    scheduledTimes = listOf(
                        DailySyncTime(8, 0),
                        DailySyncTime(14, 0),
                        DailySyncTime(22, 0)
                    )
                ),
                nextSlot = DailySyncTime(14, 0),
                is24Hour = true,
                onSelectScheduleMode = {},
                onSelectIntervalMinutes = {},
                onOpenCustomInterval = {},
                onAddDailyTimeClick = {},
                onEditDailyTimeClick = {},
                onRemoveDailyTime = {},
                onDismiss = {}
            )
        }
    }
}

@Preview(name = "Daily Times Empty · Light", showBackground = true, widthDp = 360)
@Preview(
    name = "Daily Times Empty · Dark",
    showBackground = true,
    widthDp = 360,
    uiMode = Configuration.UI_MODE_NIGHT_YES
)
@Composable
private fun SyncScheduleSheetDailyTimesEmptyPreview() {
    UsageHookTheme(dynamicColor = false) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            SyncScheduleSheetContent(
                autoSyncEnabled = true,
                scheduleConfig = SyncScheduleConfig(
                    mode = SyncScheduleMode.DAILY_TIMES,
                    scheduledTimes = emptyList()
                ),
                nextSlot = null,
                is24Hour = true,
                onSelectScheduleMode = {},
                onSelectIntervalMinutes = {},
                onOpenCustomInterval = {},
                onAddDailyTimeClick = {},
                onEditDailyTimeClick = {},
                onRemoveDailyTime = {},
                onDismiss = {}
            )
        }
    }
}
