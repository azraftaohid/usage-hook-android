package me.azraftaohid.usagehook.ui

import android.content.pm.ApplicationInfo
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.azraftaohid.usagehook.BuildConfig
import me.azraftaohid.usagehook.R
import me.azraftaohid.usagehook.data.SyncInterval
import me.azraftaohid.usagehook.data.SyncTrigger
import me.azraftaohid.usagehook.data.ValidationResult
import me.azraftaohid.usagehook.usage.UsagePermissionHelper
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UsageHookScreen(
    viewModel: MainViewModel
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    var showHeadersSheet by rememberSaveable { mutableStateOf(false) }
    var showLogsSheet by rememberSaveable { mutableStateOf(false) }
    var showResendConfirm by rememberSaveable { mutableStateOf(false) }

    val isDebuggable = remember(context) {
        (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    }
    val createRawEventsDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            viewModel.exportRawEventsToUri(uri)
        }
    }

    LifecycleResumeEffect(Unit) {
        viewModel.onResume()
        onPauseOrDispose { }
    }

    LaunchedEffect(uiState.snackbarMessage) {
        val message = uiState.snackbarMessage
        if (message != null) {
            snackbarHostState.showSnackbar(message)
            viewModel.consumeSnackbar()
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground
                ),
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.app_name),
                            style = MaterialTheme.typography.titleLarge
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
                }
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding(),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .padding(top = 4.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // 1. Conditional Permission Banner
                AnimatedVisibility(
                    visible = !uiState.hasUsagePermission,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    PermissionBanner(
                        onGrantClick = { UsagePermissionHelper.openUsageAccessSettings(context) }
                    )
                }

                // 2. Conditional Credentials Recovery Banner
                AnimatedVisibility(
                    visible = uiState.credentialsCorrupted,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    CredentialsRecoveryBanner(
                        onResetClick = { viewModel.resetCorruptedCredentials() }
                    )
                }

                // 3. Status & Quick Actions Card
                StatusAndActionsCard(
                    uiState = uiState,
                    isDebuggable = isDebuggable,
                    onSyncNow = { viewModel.syncNow() },
                    onTest = { viewModel.sendTest() },
                    onViewLogs = { showLogsSheet = true },
                    onResendHistory = { showResendConfirm = true },
                    onExportRawEvents = {
                        createRawEventsDocumentLauncher.launch("usage_hook_raw_events.json")
                    }
                )

                // 4. Webhook Configuration Card
                WebhookConfigurationCard(
                    uiState = uiState,
                    onSaveWebhookUrl = { viewModel.saveWebhookUrl(it) },
                    onSaveDeviceLabel = { viewModel.saveDeviceLabel(it) },
                    onManageHeaders = { showHeadersSheet = true },
                    onToggleAllowInsecureHttp = { viewModel.setAllowInsecureHttp(it) }
                )

                // 5. Sync Schedule Card
                SyncScheduleCard(
                    uiState = uiState,
                    onToggleAutoSync = { viewModel.setAutoSyncEnabled(it) },
                    onSelectInterval = { viewModel.setSyncInterval(it) },
                    onToggleWifiOnly = { viewModel.setWifiOnly(it) },
                    onOpenBatterySettings = { UsagePermissionHelper.openAppDetailsSettings(context) }
                )
            }
        }
    }

    if (showHeadersSheet) {
        HeadersBottomSheet(
            headers = uiState.customHeaders,
            onAddHeader = { name, value -> viewModel.addCustomHeader(name, value) },
            onRemoveHeader = { name -> viewModel.removeCustomHeader(name) },
            onDismiss = { showHeadersSheet = false }
        )
    }

    if (showLogsSheet) {
        LogsBottomSheet(
            logs = uiState.deliveryLogs,
            onClearLogs = { viewModel.clearDeliveryLogs() },
            onDismiss = { showLogsSheet = false }
        )
    }

    if (showResendConfirm) {
        AlertDialog(
            onDismissRequest = { showResendConfirm = false },
            title = { Text(stringResource(R.string.resend_confirm_title)) },
            text = { Text(stringResource(R.string.resend_confirm_body)) },
            confirmButton = {
                Button(
                    onClick = {
                        showResendConfirm = false
                        viewModel.resendHistory()
                    },
                    modifier = Modifier.testTag("confirm_resend_history_button")
                ) {
                    Text(stringResource(R.string.action_resend))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showResendConfirm = false },
                    modifier = Modifier.testTag("cancel_resend_history_button")
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

@Composable
private fun PermissionBanner(
    onGrantClick: () -> Unit
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.35f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("permission_banner")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.Warning,
                    contentDescription = stringResource(R.string.cd_warning_icon),
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = stringResource(R.string.permission_banner_title),
                    style = MaterialTheme.typography.titleMedium
                )
            }
            Text(
                text = stringResource(R.string.permission_banner_body),
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                text = stringResource(R.string.permission_banner_sideload_hint),
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.SansSerif),
                color = MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.85f)
            )
            Spacer(modifier = Modifier.height(2.dp))
            Button(
                onClick = onGrantClick,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.tertiary,
                    contentColor = MaterialTheme.colorScheme.onTertiary
                ),
                modifier = Modifier.testTag("grant_usage_access_button")
            ) {
                Text(stringResource(R.string.permission_banner_action))
            }
        }
    }
}

@Composable
private fun CredentialsRecoveryBanner(
    onResetClick: () -> Unit
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.35f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("credentials_recovery_banner")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.Lock,
                    contentDescription = stringResource(R.string.cd_warning_icon),
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = stringResource(R.string.recovery_banner_title),
                    style = MaterialTheme.typography.titleMedium
                )
            }
            Text(
                text = stringResource(R.string.recovery_banner_body),
                style = MaterialTheme.typography.bodySmall
            )
            Button(
                onClick = onResetClick,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                ),
                modifier = Modifier.testTag("reset_credentials_button")
            ) {
                Text(stringResource(R.string.recovery_banner_action))
            }
        }
    }
}

@Composable
private fun StatusAndActionsCard(
    uiState: MainUiState,
    isDebuggable: Boolean,
    onSyncNow: () -> Unit,
    onTest: () -> Unit,
    onViewLogs: () -> Unit,
    onResendHistory: () -> Unit,
    onExportRawEvents: () -> Unit
) {
    OutlinedCard(
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("status_actions_card")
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
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.card_status_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                StatusPill(uiState = uiState)
            }

            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                val lastSyncedText = formatLastSynced(
                    lastSyncedAtMs = uiState.lastSyncedAtMs,
                    neverText = stringResource(R.string.status_never_synced)
                )
                val todayText = formatDuration(uiState.todayForegroundMs)
                Text(
                    text = stringResource(
                        R.string.status_summary_format,
                        lastSyncedText,
                        todayText
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )

                val scheduleText = if (uiState.autoSyncEnabled && uiState.nextScheduledAtMs != null) {
                    stringResource(
                        R.string.status_next_scheduled,
                        formatNextScheduleTime(uiState.nextScheduledAtMs)
                    )
                } else if (uiState.autoSyncEnabled) {
                    stringResource(R.string.status_next_scheduled, "Pending")
                } else {
                    stringResource(R.string.status_next_not_scheduled)
                }

                Text(
                    text = scheduleText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = onSyncNow,
                    enabled = !uiState.isSyncing && uiState.hasUsagePermission && uiState.isWebhookUrlValid,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("sync_now_button")
                ) {
                    if (uiState.isSyncing && uiState.activeTrigger == SyncTrigger.MANUAL) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp),
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = stringResource(R.string.cd_refresh_icon),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.action_sync_now))
                }

                OutlinedButton(
                    onClick = onTest,
                    enabled = !uiState.isSyncing && uiState.isWebhookUrlValid,
                    modifier = Modifier
                        .weight(0.75f)
                        .testTag("test_webhook_button")
                ) {
                    if (uiState.isSyncing && uiState.activeTrigger == SyncTrigger.TEST) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp)
                        )
                    } else {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Send,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.action_test))
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    onClick = onViewLogs,
                    modifier = Modifier.testTag("view_logs_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.List,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.action_view_logs, uiState.deliveryLogs.size))
                }

                TextButton(
                    onClick = onResendHistory,
                    enabled = !uiState.isSyncing && uiState.hasUsagePermission && uiState.isWebhookUrlValid,
                    modifier = Modifier.testTag("resend_history_button")
                ) {
                    Text(stringResource(R.string.action_resend_history))
                }
            }

            if (isDebuggable) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Start
                ) {
                    TextButton(
                        onClick = onExportRawEvents,
                        enabled = uiState.hasUsagePermission,
                        modifier = Modifier.testTag("export_raw_events_button")
                    ) {
                        Text(stringResource(R.string.action_export_raw_events))
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusPill(uiState: MainUiState) {
    val (bg, fg, dotColor, label) = when (uiState.statusPillType) {
        StatusPillType.PERMISSION_NEEDED -> StatusPillStyle(
            bg = MaterialTheme.colorScheme.tertiaryContainer,
            fg = MaterialTheme.colorScheme.onTertiaryContainer,
            dotColor = MaterialTheme.colorScheme.tertiary,
            label = stringResource(R.string.status_permission_needed)
        )
        StatusPillType.SYNCING -> StatusPillStyle(
            bg = MaterialTheme.colorScheme.secondaryContainer,
            fg = MaterialTheme.colorScheme.onSecondaryContainer,
            dotColor = MaterialTheme.colorScheme.primary,
            label = stringResource(R.string.status_syncing)
        )
        StatusPillType.FAILED -> StatusPillStyle(
            bg = MaterialTheme.colorScheme.errorContainer,
            fg = MaterialTheme.colorScheme.onErrorContainer,
            dotColor = MaterialTheme.colorScheme.error,
            label = when (val code = uiState.lastFailedHttpCode) {
                in 300..399 -> stringResource(R.string.status_last_sync_failed_redirect, code!!)
                null -> stringResource(R.string.status_last_sync_failed)
                else -> stringResource(R.string.status_last_sync_failed_http, code)
            }
        )
        StatusPillType.ACTIVE -> StatusPillStyle(
            bg = MaterialTheme.colorScheme.primaryContainer,
            fg = MaterialTheme.colorScheme.onPrimaryContainer,
            dotColor = MaterialTheme.colorScheme.primary,
            label = stringResource(R.string.status_active_every, uiState.syncInterval.label)
        )
        StatusPillType.PAUSED -> StatusPillStyle(
            bg = MaterialTheme.colorScheme.surfaceContainerHigh,
            fg = MaterialTheme.colorScheme.onSurfaceVariant,
            dotColor = MaterialTheme.colorScheme.outline,
            label = stringResource(R.string.status_paused)
        )
    }

    Surface(
        shape = CircleShape,
        color = bg,
        contentColor = fg,
        modifier = Modifier.testTag("status_pill")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private data class StatusPillStyle(
    val bg: androidx.compose.ui.graphics.Color,
    val fg: androidx.compose.ui.graphics.Color,
    val dotColor: androidx.compose.ui.graphics.Color,
    val label: String
)

@Composable
private fun WebhookConfigurationCard(
    uiState: MainUiState,
    onSaveWebhookUrl: (String) -> ValidationResult,
    onSaveDeviceLabel: (String) -> Unit,
    onManageHeaders: () -> Unit,
    onToggleAllowInsecureHttp: (Boolean) -> Unit
) {
    val focusManager = LocalFocusManager.current
    var isEditingUrl by rememberSaveable { mutableStateOf(false) }
    var draftUrl by rememberSaveable { mutableStateOf("") }
    var urlError by rememberSaveable { mutableStateOf<String?>(null) }

    var draftDeviceLabel by rememberSaveable { mutableStateOf(uiState.deviceLabel) }
    var deviceLabelInitialized by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(uiState.deviceLabel) {
        if (!deviceLabelInitialized && uiState.deviceLabel.isNotBlank()) {
            draftDeviceLabel = uiState.deviceLabel
            deviceLabelInitialized = true
        }
    }

    fun commitUrl() {
        val result = onSaveWebhookUrl(draftUrl)
        when (result) {
            ValidationResult.Valid -> {
                isEditingUrl = false
                urlError = null
                focusManager.clearFocus()
            }
            is ValidationResult.Invalid -> {
                urlError = result.reason
            }
        }
    }

    OutlinedCard(
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("webhook_config_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = stringResource(R.string.card_webhook_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )

            // Webhook URL Display / Edit flow
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.webhook_url_label),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (!isEditingUrl) {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                draftUrl = uiState.webhookUrl
                                urlError = null
                                isEditingUrl = true
                            }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            val displayUrl = uiState.maskedWebhookUrl.ifBlank {
                                stringResource(R.string.webhook_url_not_set)
                            }
                            Text(
                                text = displayUrl,
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontFamily = if (uiState.maskedWebhookUrl.isNotBlank()) {
                                        FontFamily.Monospace
                                    } else {
                                        FontFamily.SansSerif
                                    }
                                ),
                                color = if (uiState.maskedWebhookUrl.isNotBlank()) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )

                            TextButton(
                                onClick = {
                                    draftUrl = uiState.webhookUrl
                                    urlError = null
                                    isEditingUrl = true
                                },
                                modifier = Modifier.testTag("edit_webhook_url_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Edit,
                                    contentDescription = stringResource(R.string.cd_edit_url),
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(stringResource(R.string.action_edit))
                            }
                        }
                    }

                    if (uiState.savedUrlWarning != null) {
                        Text(
                            text = uiState.savedUrlWarning,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                } else {
                    OutlinedTextField(
                        value = draftUrl,
                        onValueChange = {
                            draftUrl = it
                            urlError = null
                        },
                        placeholder = { Text(stringResource(R.string.webhook_url_placeholder)) },
                        singleLine = true,
                        isError = urlError != null,
                        supportingText = urlError?.let { msg -> { Text(msg) } },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Uri,
                            imeAction = ImeAction.Done
                        ),
                        keyboardActions = KeyboardActions(onDone = { commitUrl() }),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("webhook_url_input")
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(
                            onClick = {
                                isEditingUrl = false
                                urlError = null
                                focusManager.clearFocus()
                            },
                            modifier = Modifier.testTag("cancel_webhook_url_button")
                        ) {
                            Text(stringResource(R.string.action_cancel))
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Button(
                            onClick = { commitUrl() },
                            modifier = Modifier.testTag("save_webhook_url_button")
                        ) {
                            Text(stringResource(R.string.action_save))
                        }
                    }
                }
            }

            // Device Label field
            val isDeviceLabelDirty = draftDeviceLabel.trim() != uiState.deviceLabel.trim() &&
                draftDeviceLabel.isNotBlank()

            OutlinedTextField(
                value = draftDeviceLabel,
                onValueChange = { draftDeviceLabel = it },
                label = { Text(stringResource(R.string.device_label_title)) },
                placeholder = { Text(stringResource(R.string.device_label_placeholder)) },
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
                    if (isDeviceLabelDirty) {
                        IconButton(
                            onClick = {
                                onSaveDeviceLabel(draftDeviceLabel)
                                focusManager.clearFocus()
                            },
                            modifier = Modifier.testTag("save_device_label_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = stringResource(R.string.action_save),
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("device_label_input")
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

            // Custom Headers row + Manage button
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.custom_headers_label),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = if (uiState.customHeaders.isEmpty()) {
                            stringResource(R.string.custom_headers_count_zero)
                        } else {
                            stringResource(R.string.custom_headers_count, uiState.customHeaders.size)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                OutlinedButton(
                    onClick = onManageHeaders,
                    modifier = Modifier.testTag("manage_headers_button")
                ) {
                    Text(stringResource(R.string.action_manage))
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

            // Allow insecure HTTP switch + inline warning
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.allow_insecure_http_title),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 12.dp)
                    )
                    Switch(
                        checked = uiState.allowInsecureHttp,
                        onCheckedChange = onToggleAllowInsecureHttp,
                        modifier = Modifier.testTag("allow_insecure_http_switch")
                    )
                }

                AnimatedVisibility(
                    visible = uiState.allowInsecureHttp,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Warning,
                                contentDescription = stringResource(R.string.cd_warning_icon),
                                modifier = Modifier
                                    .padding(top = 1.dp)
                                    .size(16.dp)
                            )
                            Text(
                                text = stringResource(R.string.allow_insecure_http_warning),
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SyncScheduleCard(
    uiState: MainUiState,
    onToggleAutoSync: (Boolean) -> Unit,
    onSelectInterval: (SyncInterval) -> Unit,
    onToggleWifiOnly: (Boolean) -> Unit,
    onOpenBatterySettings: () -> Unit
) {
    OutlinedCard(
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("sync_schedule_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = stringResource(R.string.card_schedule_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )

            // Automatic Sync switch (disabled when no valid webhook URL is saved)
            val canToggleAutoSync = uiState.isWebhookUrlValid || uiState.autoSyncEnabled
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp)
                ) {
                    Text(
                        text = stringResource(R.string.auto_sync_title),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = if (canToggleAutoSync) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                    Text(
                        text = if (canToggleAutoSync) {
                            stringResource(R.string.auto_sync_subtitle)
                        } else {
                            stringResource(R.string.auto_sync_requires_url)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = uiState.autoSyncEnabled,
                    onCheckedChange = onToggleAutoSync,
                    enabled = canToggleAutoSync,
                    modifier = Modifier.testTag("auto_sync_switch")
                )
            }

            // Interval selector
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.interval_label),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                val intervals = SyncInterval.entries
                SingleChoiceSegmentedButtonRow(
                    modifier = Modifier.fillMaxWidth()
                ) {
                    intervals.forEachIndexed { index, interval ->
                        SegmentedButton(
                            selected = uiState.syncInterval == interval,
                            onClick = { onSelectInterval(interval) },
                            shape = SegmentedButtonDefaults.itemShape(
                                index = index,
                                count = intervals.size
                            ),
                            icon = {},
                            modifier = Modifier.testTag("interval_${interval.label}")
                        ) {
                            Text(
                                text = interval.label,
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1
                            )
                        }
                    }
                }
            }

            // Wi-Fi only switch
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp)
                ) {
                    Text(
                        text = stringResource(R.string.wifi_only_title),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = stringResource(R.string.wifi_only_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = uiState.wifiOnly,
                    onCheckedChange = onToggleWifiOnly,
                    modifier = Modifier.testTag("wifi_only_switch")
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

            // Muted footer link for Battery Optimization in App Info
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.small)
                    .clickable(onClick = onOpenBatterySettings)
                    .padding(vertical = 8.dp, horizontal = 4.dp)
                    .testTag("battery_optimization_link"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Settings,
                        contentDescription = stringResource(R.string.cd_open_settings),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = stringResource(R.string.battery_optimization_link),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

private fun formatDuration(durationMs: Long?): String {
    if (durationMs == null) return "—"
    val totalMinutes = TimeUnit.MILLISECONDS.toMinutes(durationMs.coerceAtLeast(0L))
    val hours = totalMinutes / 60L
    val minutes = totalMinutes % 60L
    return if (hours > 0L) {
        "${hours}h ${minutes}m"
    } else {
        "${minutes}m"
    }
}

private fun formatLastSynced(lastSyncedAtMs: Long?, neverText: String): String {
    if (lastSyncedAtMs == null) return neverText
    val nowMs = System.currentTimeMillis()
    val diffMs = (nowMs - lastSyncedAtMs).coerceAtLeast(0L)
    val minutes = TimeUnit.MILLISECONDS.toMinutes(diffMs)
    return when {
        minutes < 1L -> "just now"
        minutes < 60L -> "${minutes}m ago"
        minutes < 24L * 60L -> "${minutes / 60L}h ago"
        else -> {
            val formatter = DateTimeFormatter.ofPattern("MMM d, HH:mm", Locale.getDefault())
            Instant.ofEpochMilli(lastSyncedAtMs)
                .atZone(ZoneId.systemDefault())
                .format(formatter)
        }
    }
}

private fun formatNextScheduleTime(nextScheduledAtMs: Long): String {
    val zone = ZoneId.systemDefault()
    val scheduled = Instant.ofEpochMilli(nextScheduledAtMs).atZone(zone)
    val today = LocalDate.now(zone)
    val timeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.getDefault())
    return if (scheduled.toLocalDate() == today) {
        scheduled.format(timeFormatter)
    } else {
        val dateTimeFormatter = DateTimeFormatter.ofPattern("MMM d, HH:mm", Locale.getDefault())
        scheduled.format(dateTimeFormatter)
    }
}
