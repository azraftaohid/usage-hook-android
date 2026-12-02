package me.azraftaohid.usagehook.ui.logs

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.azraftaohid.usagehook.R
import me.azraftaohid.usagehook.data.DeliveryLogEntry
import me.azraftaohid.usagehook.data.DeliveryOutcome
import me.azraftaohid.usagehook.ui.AppTab
import me.azraftaohid.usagehook.ui.formatByteSize
import me.azraftaohid.usagehook.ui.formatExactTimestamp
import me.azraftaohid.usagehook.ui.formatRelativeTime
import me.azraftaohid.usagehook.ui.formatTargetDatesSummary

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogsScreen(
    viewModel: LogsViewModel,
    snackbarHostState: SnackbarHostState,
    onSelectTab: (AppTab) -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val layoutDirection = LocalLayoutDirection.current
    var showClearLogsDialog by rememberSaveable { mutableStateOf(false) }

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
                            text = stringResource(R.string.tab_logs),
                            style = MaterialTheme.typography.titleLarge
                        )
                        if (uiState.allLogsCount > 0) {
                            val countText = if (uiState.hasActiveFilters) {
                                "${uiState.filteredLogs.size}/${uiState.allLogsCount}"
                            } else {
                                uiState.allLogsCount.toString()
                            }
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.surfaceContainerHigh
                            ) {
                                Text(
                                    text = countText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }
                },
                actions = {
                    if (uiState.allLogsCount > 0) {
                        TextButton(
                            onClick = { showClearLogsDialog = true },
                            modifier = Modifier.testTag("logs_clear_button")
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_delete),
                                contentDescription = stringResource(R.string.cd_clear_logs),
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(stringResource(R.string.logs_clear_button))
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = innerPadding.calculateTopPadding())
                .consumeWindowInsets(innerPadding)
        ) {
            OutcomeFilterRow(
                selectedOutcome = uiState.selectedOutcome,
                onSelectOutcome = { viewModel.setOutcomeFilter(it) }
            )

            if (uiState.webhooks.isNotEmpty()) {
                WebhookFilterRow(
                    webhooks = uiState.webhooks,
                    selectedWebhookId = uiState.selectedWebhookId,
                    onSelectWebhook = { viewModel.setWebhookFilter(it) }
                )
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 16.dp + innerPadding.calculateStartPadding(layoutDirection),
                    end = 16.dp + innerPadding.calculateEndPadding(layoutDirection),
                    top = 8.dp,
                    bottom = 24.dp + innerPadding.calculateBottomPadding()
                ),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                when {
                    uiState.allLogsCount == 0 -> {
                        item(key = "logs_empty_state") {
                            Box(modifier = Modifier.widthIn(max = 720.dp)) {
                                EmptyLogsCard(
                                    onOpenWebhooks = { onSelectTab(AppTab.WEBHOOKS) }
                                )
                            }
                        }
                    }

                    uiState.filteredLogs.isEmpty() -> {
                        item(key = "logs_filtered_empty_state") {
                            Box(modifier = Modifier.widthIn(max = 720.dp)) {
                                FilteredEmptyLogsCard(
                                    onClearFilters = { viewModel.clearFilters() }
                                )
                            }
                        }
                    }

                    else -> {
                        items(
                            items = uiState.filteredLogs,
                            key = { "${it.id}_${it.timestampMs}" }
                        ) { entry ->
                            Box(modifier = Modifier.widthIn(max = 720.dp)) {
                                DeliveryLogCard(
                                    entry = entry,
                                    onClick = { viewModel.openLog(entry) }
                                )
                            }
                        }
                    }
                }
            }
        }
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
                        viewModel.clearLogs()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    modifier = Modifier.testTag("logs_confirm_clear_button")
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

    val selectedEntry = uiState.selectedLogEntry
    if (selectedEntry != null) {
        DeliveryLogDetailSheet(
            entry = selectedEntry,
            payloadState = uiState.selectedLogPayloadState,
            onDismiss = { viewModel.dismissLogDetail() }
        )
    }
}

@Composable
private fun OutcomeFilterRow(
    selectedOutcome: DeliveryOutcome?,
    onSelectOutcome: (DeliveryOutcome?) -> Unit
) {
    val options: List<Pair<DeliveryOutcome?, Int>> = listOf(
        null to R.string.logs_filter_all,
        DeliveryOutcome.SUCCESS to R.string.logs_outcome_success,
        DeliveryOutcome.RETRYABLE_FAILURE to R.string.logs_outcome_retryable,
        DeliveryOutcome.PERMANENT_FAILURE to R.string.logs_outcome_permanent,
        DeliveryOutcome.USER_LOCKED to R.string.logs_outcome_user_locked
    )

    LazyRow(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("logs_outcome_filter_row"),
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(
            items = options,
            key = { it.first?.name ?: "ALL" }
        ) { (outcome, labelRes) ->
            val selected = selectedOutcome == outcome
            FilterChip(
                selected = selected,
                onClick = { onSelectOutcome(outcome) },
                label = {
                    Text(
                        text = stringResource(labelRes),
                        maxLines = 1
                    )
                },
                leadingIcon = if (selected) {
                    {
                        Icon(
                            painter = painterResource(R.drawable.ic_check),
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                } else {
                    null
                },
                modifier = Modifier.testTag(
                    "logs_filter_outcome_${outcome?.name?.lowercase() ?: "all"}"
                )
            )
        }
    }
}

@Composable
private fun WebhookFilterRow(
    webhooks: List<WebhookFilterOption>,
    selectedWebhookId: String?,
    onSelectWebhook: (String?) -> Unit
) {
    LazyRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 2.dp, bottom = 4.dp)
            .testTag("logs_webhook_filter_row"),
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item(key = "ALL_WEBHOOKS") {
            val selected = selectedWebhookId == null
            FilterChip(
                selected = selected,
                onClick = { onSelectWebhook(null) },
                label = {
                    Text(
                        text = stringResource(R.string.logs_filter_all_webhooks),
                        maxLines = 1
                    )
                },
                leadingIcon = if (selected) {
                    {
                        Icon(
                            painter = painterResource(R.drawable.ic_check),
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                } else {
                    null
                },
                modifier = Modifier.testTag("logs_filter_webhook_all")
            )
        }

        items(
            items = webhooks,
            key = { it.id }
        ) { webhook ->
            val selected = selectedWebhookId == webhook.id
            FilterChip(
                selected = selected,
                onClick = { onSelectWebhook(webhook.id) },
                label = {
                    Text(
                        text = webhook.name,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                leadingIcon = if (selected) {
                    {
                        Icon(
                            painter = painterResource(R.drawable.ic_check),
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                } else {
                    null
                },
                modifier = Modifier.testTag("logs_filter_webhook_${webhook.id}")
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DeliveryLogCard(
    entry: DeliveryLogEntry,
    onClick: () -> Unit
) {
    val outcomeStyle = when (entry.outcome) {
        DeliveryOutcome.SUCCESS -> OutcomeVisualStyle(
            iconRes = R.drawable.ic_check_circle,
            labelRes = R.string.logs_outcome_success,
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            iconTint = MaterialTheme.colorScheme.primary
        )
        DeliveryOutcome.RETRYABLE_FAILURE -> OutcomeVisualStyle(
            iconRes = R.drawable.ic_warning,
            labelRes = R.string.logs_outcome_retryable,
            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
            iconTint = MaterialTheme.colorScheme.tertiary
        )
        DeliveryOutcome.PERMANENT_FAILURE -> OutcomeVisualStyle(
            iconRes = R.drawable.ic_error,
            labelRes = R.string.logs_outcome_permanent,
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
            iconTint = MaterialTheme.colorScheme.error
        )
        DeliveryOutcome.USER_LOCKED -> OutcomeVisualStyle(
            iconRes = R.drawable.ic_lock,
            labelRes = R.string.logs_outcome_user_locked,
            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
            iconTint = MaterialTheme.colorScheme.tertiary
        )
    }

    val webhookDisplayName = entry.webhookName.ifBlank {
        stringResource(R.string.logs_all_webhooks_fallback)
    }
    val targetDateSummary = formatTargetDatesSummary(entry.targetDates)

    OutlinedCard(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.outlinedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("log_entry_${entry.id}")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        painter = painterResource(outcomeStyle.iconRes),
                        contentDescription = stringResource(outcomeStyle.labelRes),
                        tint = outcomeStyle.iconTint,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = webhookDisplayName,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Surface(
                    shape = CircleShape,
                    color = outcomeStyle.containerColor,
                    contentColor = outcomeStyle.contentColor
                ) {
                    Text(
                        text = stringResource(outcomeStyle.labelRes),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                LogMetadataPill(text = entry.trigger.name)

                entry.httpCode?.let { code ->
                    LogMetadataPill(text = stringResource(R.string.logs_http_status, code))
                }

                if (entry.durationMs > 0L) {
                    LogMetadataPill(text = stringResource(R.string.logs_duration_ms, entry.durationMs))
                }

                if (targetDateSummary != null) {
                    val datePill = if (entry.daysSent > 0) {
                        val daysLabel = pluralStringResource(
                            R.plurals.logs_days_sent,
                            entry.daysSent,
                            entry.daysSent
                        )
                        "$targetDateSummary · $daysLabel"
                    } else {
                        targetDateSummary
                    }
                    LogMetadataPill(text = datePill)
                } else if (entry.daysSent > 0) {
                    LogMetadataPill(
                        text = pluralStringResource(
                            R.plurals.logs_days_sent,
                            entry.daysSent,
                            entry.daysSent
                        )
                    )
                }

                if (entry.hasPayload) {
                    val payloadPillText = entry.payloadBytes?.let { bytes ->
                        stringResource(R.string.logs_payload_badge_size, formatByteSize(bytes))
                    } ?: stringResource(R.string.logs_payload_badge_saved)
                    LogMetadataPill(text = payloadPillText)
                }
            }

            if (entry.message.isNotBlank()) {
                Text(
                    text = entry.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (entry.outcome == DeliveryOutcome.PERMANENT_FAILURE) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${formatRelativeTime(entry.timestampMs)} · ${
                        formatExactTimestamp(entry.timestampMs)
                    }",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    painter = painterResource(R.drawable.ic_chevron_right),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

private data class OutcomeVisualStyle(
    val iconRes: Int,
    val labelRes: Int,
    val containerColor: androidx.compose.ui.graphics.Color,
    val contentColor: androidx.compose.ui.graphics.Color,
    val iconTint: androidx.compose.ui.graphics.Color
)

@Composable
private fun LogMetadataPill(text: String) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

@Composable
private fun EmptyLogsCard(
    onOpenWebhooks: () -> Unit
) {
    OutlinedCard(
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("logs_empty_card")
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
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_logs),
                    contentDescription = null,
                    modifier = Modifier
                        .padding(14.dp)
                        .size(28.dp)
                )
            }
            Text(
                text = stringResource(R.string.logs_empty_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center
            )
            Text(
                text = stringResource(R.string.logs_empty_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(4.dp))
            OutlinedButton(onClick = onOpenWebhooks) {
                Text(stringResource(R.string.logs_empty_open_webhooks))
            }
        }
    }
}

@Composable
private fun FilteredEmptyLogsCard(
    onClearFilters: () -> Unit
) {
    OutlinedCard(
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("logs_filtered_empty_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.logs_filtered_empty_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center
            )
            Text(
                text = stringResource(R.string.logs_filtered_empty_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(4.dp))
            OutlinedButton(
                onClick = onClearFilters,
                modifier = Modifier.testTag("logs_clear_filters_button")
            ) {
                Text(stringResource(R.string.logs_clear_filters))
            }
        }
    }
}
