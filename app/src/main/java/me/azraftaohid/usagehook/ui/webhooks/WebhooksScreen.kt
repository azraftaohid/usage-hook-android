package me.azraftaohid.usagehook.ui.webhooks

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.azraftaohid.usagehook.R
import me.azraftaohid.usagehook.data.DeliveryOutcome
import me.azraftaohid.usagehook.data.SyncTrigger
import me.azraftaohid.usagehook.sync.ActiveSyncState
import me.azraftaohid.usagehook.ui.formatDateRange
import me.azraftaohid.usagehook.ui.formatRelativeTime
import me.azraftaohid.usagehook.ui.formatShortIsoDate

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WebhooksScreen(
    viewModel: WebhooksViewModel,
    snackbarHostState: SnackbarHostState,
    openAddEditorOnEntry: Boolean = false,
    onAddEditorRequestConsumed: () -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    var selectedWebhookId by rememberSaveable { mutableStateOf<String?>(null) }
    var isEditorOpen by rememberSaveable { mutableStateOf(false) }
    var editingWebhookId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingDeleteId by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(openAddEditorOnEntry) {
        if (openAddEditorOnEntry) {
            if (!uiState.credentialsCorrupted) {
                editingWebhookId = null
                isEditorOpen = true
            }
            onAddEditorRequestConsumed()
        }
    }

    LifecycleResumeEffect(Unit) {
        viewModel.refreshPermission()
        onPauseOrDispose { }
    }

    val selectedItem = selectedWebhookId?.let { id ->
        uiState.webhookItems.firstOrNull { it.endpoint.id == id }
    }
    LaunchedEffect(selectedWebhookId, selectedItem) {
        if (selectedWebhookId != null && selectedItem == null) {
            selectedWebhookId = null
        }
    }

    val editingWebhook = editingWebhookId?.let { id ->
        uiState.webhooks.firstOrNull { it.id == id }
    }
    val pendingDeleteWebhook = pendingDeleteId?.let { id ->
        uiState.webhooks.firstOrNull { it.id == id }
    }
    val backfillWebhookId = when (val probe = uiState.backfillProbeState) {
        BackfillProbeUiState.Idle -> null
        is BackfillProbeUiState.Loading -> probe.webhookId
        is BackfillProbeUiState.Ready -> probe.webhookId
        is BackfillProbeUiState.UserLocked -> probe.webhookId
        is BackfillProbeUiState.PermissionMissing -> probe.webhookId
        is BackfillProbeUiState.Error -> probe.webhookId
    }
    val pendingBackfillWebhook = backfillWebhookId?.let { id ->
        uiState.webhooks.firstOrNull { it.id == id }
    }

    val layoutDirection = LocalLayoutDirection.current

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
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.tab_webhooks),
                            style = MaterialTheme.typography.titleLarge,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (uiState.webhooks.isNotEmpty()) {
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.surfaceContainerHigh
                            ) {
                                Text(
                                    text = stringResource(
                                        R.string.webhooks_active_count_pill,
                                        uiState.enabledWebhooksCount,
                                        uiState.webhooks.size
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }
                },
                actions = {
                    if (uiState.webhooks.isNotEmpty()) {
                        FilledTonalButton(
                            onClick = { viewModel.syncAllNow() },
                            enabled = uiState.canSyncAll,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier
                                .padding(end = 12.dp)
                                .testTag("webhooks_sync_all_button")
                        ) {
                            if (uiState.isSyncingAll) {
                                CircularProgressIndicator(
                                    strokeWidth = 2.dp,
                                    color = LocalContentColor.current,
                                    modifier = Modifier.size(14.dp)
                                )
                            } else {
                                Icon(
                                    painter = painterResource(R.drawable.ic_sync),
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.action_sync_all),
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    }
                }
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = {
                    editingWebhookId = null
                    isEditorOpen = true
                },
                icon = {
                    Icon(
                        painter = painterResource(R.drawable.ic_add),
                        contentDescription = null
                    )
                },
                text = { Text(stringResource(R.string.webhooks_add_button)) },
                modifier = Modifier.testTag("add_webhook_fab")
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .consumeWindowInsets(innerPadding),
            contentPadding = PaddingValues(
                start = 16.dp + innerPadding.calculateStartPadding(layoutDirection),
                end = 16.dp + innerPadding.calculateEndPadding(layoutDirection),
                top = 8.dp + innerPadding.calculateTopPadding(),
                bottom = 96.dp + innerPadding.calculateBottomPadding()
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (uiState.credentialsCorrupted) {
                item(key = "recovery_banner") {
                    Box(modifier = Modifier.widthIn(max = 720.dp)) {
                        CredentialsRecoveryBanner(
                            onResetClick = { viewModel.resetCorruptedCredentials() }
                        )
                    }
                }
            }

            if (!uiState.hasUsagePermission && uiState.webhookItems.isNotEmpty()) {
                item(key = "permission_notice") {
                    Box(modifier = Modifier.widthIn(max = 720.dp)) {
                        UsagePermissionNotice()
                    }
                }
            }

            if (uiState.webhookItems.isEmpty()) {
                item(key = "empty_state") {
                    Box(modifier = Modifier.widthIn(max = 720.dp)) {
                        EmptyWebhooksCard(
                            onAddClick = {
                                editingWebhookId = null
                                isEditorOpen = true
                            }
                        )
                    }
                }
            } else {
                item(key = "webhooks_grouped_list") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 720.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            shape = MaterialTheme.shapes.large,
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            border = BorderStroke(
                                1.dp,
                                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                uiState.webhookItems.forEachIndexed { index, item ->
                                    key(item.endpoint.id) {
                                        val isSyncingThisWebhook =
                                            (uiState.isSyncingAll && item.endpoint.enabled) ||
                                                uiState.syncingWebhookId == item.endpoint.id
                                        WebhookListRow(
                                            item = item,
                                            isSyncingThisWebhook = isSyncingThisWebhook,
                                            activeSyncState = if (isSyncingThisWebhook) {
                                                uiState.activeSyncState
                                            } else {
                                                null
                                            },
                                            onClick = { selectedWebhookId = item.endpoint.id },
                                            onToggleEnabled = { enabled ->
                                                viewModel.toggleWebhookEnabled(
                                                    item.endpoint.id,
                                                    enabled
                                                )
                                            }
                                        )
                                        if (index < uiState.webhookItems.lastIndex) {
                                            HorizontalDivider(
                                                color = MaterialTheme.colorScheme.outlineVariant.copy(
                                                    alpha = 0.5f
                                                ),
                                                modifier = Modifier.padding(horizontal = 16.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        Text(
                            text = stringResource(R.string.webhooks_list_helper),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
                    }
                }
            }
        }
    }

    if (selectedItem != null) {
        val isSyncingThisWebhook =
            (uiState.isSyncingAll && selectedItem.endpoint.enabled) ||
                uiState.syncingWebhookId == selectedItem.endpoint.id
        WebhookActionsSheet(
            item = selectedItem,
            hasUsagePermission = uiState.hasUsagePermission,
            credentialsCorrupted = uiState.credentialsCorrupted,
            isAnySyncActive = uiState.isAnySyncActive,
            isSyncingThisWebhook = isSyncingThisWebhook,
            activeSyncState = if (isSyncingThisWebhook) uiState.activeSyncState else null,
            onDismiss = { selectedWebhookId = null },
            onSyncNow = {
                selectedWebhookId = null
                viewModel.syncWebhookNow(selectedItem.endpoint.id)
            },
            onTest = {
                selectedWebhookId = null
                viewModel.testWebhook(selectedItem.endpoint.id)
            },
            onBackfill = {
                selectedWebhookId = null
                viewModel.prepareBackfill(selectedItem.endpoint.id)
            },
            onEdit = {
                val targetId = selectedItem.endpoint.id
                selectedWebhookId = null
                editingWebhookId = targetId
                isEditorOpen = true
            },
            onDelete = {
                val targetId = selectedItem.endpoint.id
                selectedWebhookId = null
                pendingDeleteId = targetId
            }
        )
    }

    if (isEditorOpen) {
        WebhookEditorSheet(
            editingWebhook = editingWebhook,
            onSave = { id, name, url, headers, enabled ->
                viewModel.saveWebhook(
                    id = id,
                    name = name,
                    url = url,
                    headers = headers,
                    enabled = enabled
                )
            },
            onDismiss = {
                isEditorOpen = false
                editingWebhookId = null
            }
        )
    }

    if (pendingBackfillWebhook != null && uiState.backfillProbeState !is BackfillProbeUiState.Idle) {
        val probeState = uiState.backfillProbeState
        AlertDialog(
            onDismissRequest = { viewModel.dismissBackfillPrompt() },
            title = {
                Text(stringResource(R.string.webhook_backfill_title, pendingBackfillWebhook.name))
            },
            text = {
                when (probeState) {
                    is BackfillProbeUiState.Loading -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.testTag("backfill_probe_loading")
                        ) {
                            CircularProgressIndicator(
                                strokeWidth = 2.5.dp,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = stringResource(R.string.webhook_backfill_checking),
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }

                    is BackfillProbeUiState.Ready -> {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.testTag("backfill_probe_ready")
                        ) {
                            val summaryText = if (
                                probeState.pastDaysCount > 0 &&
                                probeState.earliestRetainedDate != null &&
                                probeState.rangeEndDate != null
                            ) {
                                pluralStringResource(
                                    R.plurals.webhook_backfill_ready_past_days,
                                    probeState.pastDaysCount,
                                    probeState.pastDaysCount,
                                    formatDateRange(
                                        start = probeState.earliestRetainedDate,
                                        end = probeState.rangeEndDate
                                    ),
                                    pendingBackfillWebhook.name
                                )
                            } else {
                                stringResource(
                                    R.string.webhook_backfill_ready_today_only,
                                    pendingBackfillWebhook.name
                                )
                            }
                            Text(
                                text = summaryText,
                                style = MaterialTheme.typography.bodyMedium
                            )

                            if (probeState.summaryOnlyDaysCount > 0) {
                                Text(
                                    text = pluralStringResource(
                                        R.plurals.webhook_backfill_summary_fallback_note,
                                        probeState.summaryOnlyDaysCount,
                                        probeState.summaryOnlyDaysCount
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            Text(
                                text = stringResource(R.string.webhook_backfill_retention_helper),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    is BackfillProbeUiState.UserLocked -> {
                        Text(
                            text = stringResource(R.string.webhook_backfill_user_locked),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }

                    is BackfillProbeUiState.PermissionMissing -> {
                        Text(
                            text = stringResource(R.string.webhook_backfill_permission_missing),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }

                    is BackfillProbeUiState.Error -> {
                        Text(
                            text = probeState.message.ifBlank {
                                stringResource(R.string.webhook_backfill_error_generic)
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error
                        )
                    }

                    BackfillProbeUiState.Idle -> Unit
                }
            },
            confirmButton = {
                Button(
                    onClick = { viewModel.backfillWebhook(pendingBackfillWebhook.id) },
                    enabled = probeState is BackfillProbeUiState.Ready && !uiState.isAnySyncActive,
                    modifier = Modifier.testTag("confirm_backfill_button")
                ) {
                    Text(stringResource(R.string.action_backfill))
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissBackfillPrompt() }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    if (pendingDeleteWebhook != null) {
        AlertDialog(
            onDismissRequest = { pendingDeleteId = null },
            title = {
                Text(stringResource(R.string.webhook_delete_title, pendingDeleteWebhook.name))
            },
            text = {
                Text(stringResource(R.string.webhook_delete_body, pendingDeleteWebhook.name))
            },
            confirmButton = {
                Button(
                    onClick = {
                        val targetId = pendingDeleteWebhook.id
                        pendingDeleteId = null
                        viewModel.deleteWebhook(targetId)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    modifier = Modifier.testTag("confirm_delete_webhook_button")
                ) {
                    Text(stringResource(R.string.action_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteId = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

@Composable
private fun WebhookListRow(
    item: WebhookItemUiState,
    isSyncingThisWebhook: Boolean,
    activeSyncState: ActiveSyncState?,
    onClick: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit
) {
    val endpoint = item.endpoint
    val lastDelivery = item.lastDelivery

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("webhook_row_${endpoint.id}")
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .alpha(if (!endpoint.enabled) 0.75f else 1f),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = endpoint.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                WebhookInlineStatus(
                    item = item,
                    isSyncingThisWebhook = isSyncingThisWebhook,
                    activeSyncState = activeSyncState
                )
            }

            Text(
                text = item.maskedUrl,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            val showFailureSnippet = endpoint.enabled &&
                lastDelivery != null &&
                lastDelivery.outcome != DeliveryOutcome.SUCCESS &&
                lastDelivery.message.isNotBlank()

            if (showFailureSnippet) {
                Text(
                    text = lastDelivery.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (lastDelivery.outcome == DeliveryOutcome.PERMANENT_FAILURE) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            } else {
                val formattedFinalizedDate = endpoint.lastFinalizedDate?.let { date ->
                    remember(date) { formatShortIsoDate(date) }
                }
                val summaryParts = buildList {
                    formattedFinalizedDate?.let { shortDate ->
                        add(stringResource(R.string.webhook_finalized_short_format, shortDate))
                    }
                    if (endpoint.headers.isNotEmpty()) {
                        add(
                            pluralStringResource(
                                R.plurals.webhook_headers_count,
                                endpoint.headers.size,
                                endpoint.headers.size
                            )
                        )
                    }
                }
                if (summaryParts.isNotEmpty()) {
                    Text(
                        text = summaryParts.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Switch(
                checked = endpoint.enabled,
                onCheckedChange = onToggleEnabled,
                modifier = Modifier.testTag("webhook_enabled_switch_${endpoint.id}")
            )
            Icon(
                painter = painterResource(R.drawable.ic_chevron_right),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun WebhookInlineStatus(
    item: WebhookItemUiState,
    isSyncingThisWebhook: Boolean,
    activeSyncState: ActiveSyncState?
) {
    val endpoint = item.endpoint
    val lastDelivery = item.lastDelivery

    when {
        isSyncingThisWebhook -> {
            val statusLabel = when (activeSyncState?.trigger) {
                SyncTrigger.TEST -> stringResource(R.string.action_testing)
                SyncTrigger.BACKFILL -> {
                    val current = activeSyncState.currentBatch
                    val total = activeSyncState.totalBatches
                    if (current != null && total != null && total > 1) {
                        stringResource(R.string.action_backfilling_batch, current, total)
                    } else {
                        stringResource(R.string.action_backfilling)
                    }
                }
                else -> stringResource(R.string.action_syncing)
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                CircularProgressIndicator(
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(12.dp)
                )
                Text(
                    text = statusLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        !endpoint.enabled -> {
            Text(
                text = stringResource(R.string.webhook_badge_paused),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        lastDelivery?.outcome == DeliveryOutcome.PERMANENT_FAILURE -> {
            val label = lastDelivery.httpCode?.let { code ->
                stringResource(R.string.logs_http_status, code)
            } ?: stringResource(R.string.webhook_status_failed)
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                )
            }
        }

        lastDelivery?.outcome == DeliveryOutcome.RETRYABLE_FAILURE -> {
            val label = lastDelivery.httpCode?.let { code ->
                stringResource(R.string.logs_http_status, code)
            } ?: stringResource(R.string.webhook_status_retryable)
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.tertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        lastDelivery?.outcome == DeliveryOutcome.USER_LOCKED -> {
            Text(
                text = stringResource(R.string.webhook_status_locked),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.tertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        lastDelivery?.outcome == DeliveryOutcome.SUCCESS -> {
            Text(
                text = stringResource(
                    R.string.webhook_status_synced_format,
                    formatRelativeTime(lastDelivery.timestampMs)
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        endpoint.lastSyncedAtMs != null -> {
            Text(
                text = formatRelativeTime(endpoint.lastSyncedAtMs),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        else -> {
            Text(
                text = stringResource(R.string.webhook_never_synced),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WebhookActionsSheet(
    item: WebhookItemUiState,
    hasUsagePermission: Boolean,
    credentialsCorrupted: Boolean,
    isAnySyncActive: Boolean,
    isSyncingThisWebhook: Boolean,
    activeSyncState: ActiveSyncState?,
    onDismiss: () -> Unit,
    onSyncNow: () -> Unit,
    onTest: () -> Unit,
    onBackfill: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)
    )
    val endpoint = item.endpoint
    val activeTrigger = activeSyncState?.trigger

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = endpoint.name,
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = item.maskedUrl,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("actions_sheet_close_button")
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_close),
                        contentDescription = stringResource(R.string.cd_close)
                    )
                }
            }

            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(
                    1.dp,
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = stringResource(R.string.webhook_sheet_last_delivery_label),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        LastDeliveryStatusRow(item = item)
                    }

                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.webhook_sheet_finalized_label),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = endpoint.lastFinalizedDate
                                ?: stringResource(R.string.webhook_watermark_none),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.webhook_sheet_headers_label),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = if (endpoint.headers.isEmpty()) {
                                stringResource(R.string.webhook_watermark_none)
                            } else {
                                pluralStringResource(
                                    R.plurals.webhook_headers_count,
                                    endpoint.headers.size,
                                    endpoint.headers.size
                                )
                            },
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = onSyncNow,
                    enabled = !isAnySyncActive && hasUsagePermission && !credentialsCorrupted,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("webhook_sync_now_${endpoint.id}")
                ) {
                    if (isSyncingThisWebhook &&
                        (activeTrigger == SyncTrigger.MANUAL || activeTrigger == SyncTrigger.AUTO)
                    ) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            color = LocalContentColor.current,
                            modifier = Modifier.size(16.dp)
                        )
                    } else {
                        Icon(
                            painter = painterResource(R.drawable.ic_sync),
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.action_sync_now))
                }

                FilledTonalButton(
                    onClick = onTest,
                    enabled = !isAnySyncActive && !credentialsCorrupted,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("webhook_test_${endpoint.id}")
                ) {
                    if (isSyncingThisWebhook && activeTrigger == SyncTrigger.TEST) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            color = LocalContentColor.current,
                            modifier = Modifier.size(16.dp)
                        )
                    } else {
                        Icon(
                            painter = painterResource(R.drawable.ic_send),
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.action_send_test))
                }
            }

            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
            )

            val isBackfillingThisWebhook =
                isSyncingThisWebhook && activeTrigger == SyncTrigger.BACKFILL
            val backfillActionLabel = if (isBackfillingThisWebhook) {
                val current = activeSyncState.currentBatch
                val total = activeSyncState.totalBatches
                if (current != null && total != null && total > 1) {
                    stringResource(R.string.action_backfilling_batch, current, total)
                } else {
                    stringResource(R.string.action_backfilling)
                }
            } else {
                stringResource(R.string.webhook_sheet_action_backfill)
            }

            Column(modifier = Modifier.fillMaxWidth()) {
                SheetActionRow(
                    iconRes = R.drawable.ic_history,
                    label = backfillActionLabel,
                    enabled = !isAnySyncActive && hasUsagePermission && !credentialsCorrupted,
                    isLoading = isBackfillingThisWebhook,
                    onClick = onBackfill,
                    modifier = Modifier.testTag("webhook_backfill_${endpoint.id}")
                )
                SheetActionRow(
                    iconRes = R.drawable.ic_edit,
                    label = stringResource(R.string.webhook_sheet_action_edit),
                    enabled = true,
                    onClick = onEdit,
                    modifier = Modifier.testTag("webhook_edit_${endpoint.id}")
                )
                SheetActionRow(
                    iconRes = R.drawable.ic_delete,
                    label = stringResource(R.string.webhook_sheet_action_delete),
                    enabled = true,
                    tint = MaterialTheme.colorScheme.error,
                    onClick = onDelete,
                    modifier = Modifier.testTag("webhook_delete_${endpoint.id}")
                )
            }
        }
    }
}

@Composable
private fun SheetActionRow(
    @DrawableRes iconRes: Int,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isLoading: Boolean = false,
    tint: Color = MaterialTheme.colorScheme.onSurface
) {
    val contentColor = if (enabled) {
        tint
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (isLoading) {
            CircularProgressIndicator(
                strokeWidth = 2.dp,
                color = contentColor,
                modifier = Modifier.size(18.dp)
            )
        } else {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(20.dp)
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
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
            .testTag("webhooks_recovery_banner")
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
                    painter = painterResource(R.drawable.ic_lock),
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
                modifier = Modifier.testTag("webhooks_reset_credentials_button")
            ) {
                Text(stringResource(R.string.recovery_banner_action))
            }
        }
    }
}

@Composable
private fun UsagePermissionNotice() {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.3f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Top
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_warning),
                contentDescription = stringResource(R.string.cd_warning_icon),
                modifier = Modifier
                    .padding(top = 1.dp)
                    .size(18.dp)
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.webhooks_permission_notice_title),
                    style = MaterialTheme.typography.titleSmall
                )
                Text(
                    text = stringResource(R.string.webhooks_permission_notice_body),
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

@Composable
private fun EmptyWebhooksCard(
    onAddClick: () -> Unit
) {
    OutlinedCard(
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("webhooks_empty_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_webhook),
                    contentDescription = null,
                    modifier = Modifier
                        .padding(14.dp)
                        .size(28.dp)
                )
            }
            Text(
                text = stringResource(R.string.webhooks_empty_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center
            )
            Text(
                text = stringResource(R.string.webhooks_empty_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(4.dp))
            Button(
                onClick = onAddClick,
                modifier = Modifier.testTag("empty_add_webhook_button")
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_add),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.webhooks_add_button))
            }
        }
    }
}

@Composable
private fun LastDeliveryStatusRow(
    item: WebhookItemUiState
) {
    val lastDelivery = item.lastDelivery
    val lastSyncedAtMs = item.endpoint.lastSyncedAtMs

    if (lastDelivery == null) {
        val label = if (lastSyncedAtMs != null) {
            stringResource(R.string.webhook_last_synced_format, formatRelativeTime(lastSyncedAtMs))
        } else {
            stringResource(R.string.webhook_never_synced)
        }
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        return
    }

    val (iconRes, iconTint) = when (lastDelivery.outcome) {
        DeliveryOutcome.SUCCESS -> R.drawable.ic_check_circle to MaterialTheme.colorScheme.primary
        DeliveryOutcome.PERMANENT_FAILURE -> R.drawable.ic_error to MaterialTheme.colorScheme.error
        DeliveryOutcome.RETRYABLE_FAILURE,
        DeliveryOutcome.USER_LOCKED -> R.drawable.ic_warning to MaterialTheme.colorScheme.tertiary
    }

    val summaryHeader = buildString {
        append(lastDelivery.trigger.name)
        lastDelivery.httpCode?.let { append(" · HTTP $it") }
        append(" · ")
        append(formatRelativeTime(lastDelivery.timestampMs))
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = stringResource(R.string.cd_status_icon),
                tint = iconTint,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = summaryHeader,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (lastDelivery.message.isNotBlank()) {
            Text(
                text = lastDelivery.message,
                style = MaterialTheme.typography.bodySmall,
                color = if (lastDelivery.outcome == DeliveryOutcome.PERMANENT_FAILURE) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }
    }
}
