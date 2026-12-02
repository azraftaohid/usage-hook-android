package me.azraftaohid.usagehook.ui.logs

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import me.azraftaohid.usagehook.R
import me.azraftaohid.usagehook.data.DeliveryLogEntry
import me.azraftaohid.usagehook.data.DeliveryOutcome
import me.azraftaohid.usagehook.data.SettingsStore
import me.azraftaohid.usagehook.ui.formatByteSize
import me.azraftaohid.usagehook.ui.formatExactTimestamp
import me.azraftaohid.usagehook.ui.formatRelativeTime
import me.azraftaohid.usagehook.ui.formatTargetDatesSummary

sealed interface LogPayloadLoadState {
    data object Idle : LogPayloadLoadState
    data object Loading : LogPayloadLoadState
    data class Loaded(
        val rawJson: String,
        val prettyJson: String,
        val lines: List<String>
    ) : LogPayloadLoadState
    data object Unavailable : LogPayloadLoadState
    data object NotRetained : LogPayloadLoadState
}

private const val COPY_FEEDBACK_DURATION_MS = 2_000L

private val prettyJsonFormatter = Json {
    prettyPrint = true
}

internal fun formatPayloadJsonForDisplay(rawJson: String): LogPayloadLoadState.Loaded {
    val pretty = runCatching {
        val element = prettyJsonFormatter.parseToJsonElement(rawJson)
        prettyJsonFormatter.encodeToString(JsonElement.serializer(), element)
    }.getOrDefault(rawJson)
    return LogPayloadLoadState.Loaded(
        rawJson = rawJson,
        prettyJson = pretty,
        lines = pretty.lines()
    )
}

internal suspend fun loadDeliveryLogPayload(
    entry: DeliveryLogEntry,
    settingsRepository: SettingsStore,
    computeDispatcher: CoroutineDispatcher = Dispatchers.Default
): LogPayloadLoadState {
    if (!entry.hasPayload) {
        return LogPayloadLoadState.NotRetained
    }
    val rawJson = settingsRepository.readDeliveryPayload(entry.id)
        ?: return LogPayloadLoadState.Unavailable
    return withContext(computeDispatcher) {
        formatPayloadJsonForDisplay(rawJson)
    }
}

private fun copyToClipboard(
    context: Context,
    label: String,
    text: String
): Boolean {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return false
    return runCatching {
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
        true
    }.getOrDefault(false)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeliveryLogDetailSheet(
    entry: DeliveryLogEntry,
    payloadState: LogPayloadLoadState,
    onDismiss: () -> Unit
) {
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)
    )
    val context = LocalContext.current

    var payloadCopyNonce by remember(entry.id) { mutableIntStateOf(0) }
    var showPayloadCopied by remember(entry.id) { mutableStateOf(false) }
    var payloadCopyFailed by remember(entry.id) { mutableStateOf(false) }

    LaunchedEffect(entry.id, payloadCopyNonce) {
        if (payloadCopyNonce > 0) {
            showPayloadCopied = true
            delay(COPY_FEEDBACK_DURATION_MS)
            showPayloadCopied = false
        }
    }

    val outcomeVisual = when (entry.outcome) {
        DeliveryOutcome.SUCCESS -> LogDetailOutcomeVisual(
            labelRes = R.string.logs_outcome_success,
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
        )
        DeliveryOutcome.RETRYABLE_FAILURE -> LogDetailOutcomeVisual(
            labelRes = R.string.logs_outcome_retryable,
            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
            contentColor = MaterialTheme.colorScheme.onTertiaryContainer
        )
        DeliveryOutcome.PERMANENT_FAILURE -> LogDetailOutcomeVisual(
            labelRes = R.string.logs_outcome_permanent,
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer
        )
        DeliveryOutcome.USER_LOCKED -> LogDetailOutcomeVisual(
            labelRes = R.string.logs_outcome_user_locked,
            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
            contentColor = MaterialTheme.colorScheme.onTertiaryContainer
        )
    }

    val webhookDisplayName = entry.webhookName.ifBlank {
        stringResource(R.string.logs_all_webhooks_fallback)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        modifier = Modifier.testTag("log_detail_sheet")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header: webhook name, outcome badge, close button
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = webhookDisplayName,
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Surface(
                        shape = CircleShape,
                        color = outcomeVisual.containerColor,
                        contentColor = outcomeVisual.contentColor
                    ) {
                        Text(
                            text = stringResource(outcomeVisual.labelRes),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp)
                        )
                    }
                }

                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("log_detail_close_button")
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_close),
                        contentDescription = stringResource(R.string.cd_close)
                    )
                }
            }

            // Scrollable metadata + line-by-line JSON payload
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .testTag("log_detail_payload_list"),
                contentPadding = PaddingValues(bottom = 4.dp)
            ) {
                item(key = "metadata") {
                    DeliveryLogMetadataCard(entry = entry)
                }

                item(key = "payload_header") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 14.dp, bottom = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = stringResource(R.string.log_detail_payload_section_title),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )

                            val loadedPayload = payloadState as? LogPayloadLoadState.Loaded
                            FilledTonalButton(
                                onClick = {
                                    val payload = loadedPayload ?: return@FilledTonalButton
                                    val copied = copyToClipboard(
                                        context = context,
                                        label = "Usage Hook Payload JSON",
                                        text = payload.prettyJson
                                    ) || copyToClipboard(
                                        context = context,
                                        label = "Usage Hook Payload JSON",
                                        text = payload.rawJson
                                    )
                                    if (copied) {
                                        payloadCopyFailed = false
                                        payloadCopyNonce++
                                    } else {
                                        showPayloadCopied = false
                                        payloadCopyFailed = true
                                    }
                                },
                                enabled = loadedPayload != null,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                modifier = Modifier.testTag("log_detail_copy_json_button")
                            ) {
                                Icon(
                                    painter = painterResource(
                                        if (showPayloadCopied) R.drawable.ic_check else R.drawable.ic_copy
                                    ),
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(
                                        if (showPayloadCopied) {
                                            R.string.log_detail_copied
                                        } else {
                                            R.string.log_detail_copy_json
                                        }
                                    ),
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }
                        }

                        if (payloadCopyFailed) {
                            Text(
                                text = stringResource(R.string.log_detail_copy_failed),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.testTag("log_detail_copy_error")
                            )
                        }
                    }
                }

                when (payloadState) {
                    LogPayloadLoadState.Idle,
                    LogPayloadLoadState.Loading -> {
                        item(key = "payload_loading") {
                            Surface(
                                shape = MaterialTheme.shapes.medium,
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                border = BorderStroke(
                                    1.dp,
                                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("log_detail_loading")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(16.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    CircularProgressIndicator(
                                        strokeWidth = 2.dp,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = stringResource(R.string.log_detail_loading_payload),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }

                    LogPayloadLoadState.NotRetained -> {
                        item(key = "payload_not_retained") {
                            PayloadNoticeBox(
                                text = stringResource(R.string.log_detail_not_retained),
                                tag = "log_detail_not_retained"
                            )
                        }
                    }

                    LogPayloadLoadState.Unavailable -> {
                        item(key = "payload_unavailable") {
                            PayloadNoticeBox(
                                text = stringResource(R.string.log_detail_unavailable),
                                tag = "log_detail_unavailable"
                            )
                        }
                    }

                    is LogPayloadLoadState.Loaded -> {
                        val lastIndex = payloadState.lines.lastIndex
                        itemsIndexed(
                            items = payloadState.lines,
                            key = { index, _ -> "json_line_$index" }
                        ) { index, line ->
                            val lineShape = when {
                                lastIndex == 0 -> RoundedCornerShape(12.dp)
                                index == 0 -> RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)
                                index == lastIndex -> RoundedCornerShape(
                                    bottomStart = 12.dp,
                                    bottomEnd = 12.dp
                                )
                                else -> RectangleShape
                            }
                            Text(
                                text = line.ifEmpty { " " },
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace
                                ),
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(lineShape)
                                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                    .padding(
                                        start = 12.dp,
                                        end = 12.dp,
                                        top = if (index == 0) 10.dp else 1.dp,
                                        bottom = if (index == lastIndex) 10.dp else 1.dp
                                    )
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DeliveryLogMetadataCard(entry: DeliveryLogEntry) {
    val targetDateSummary = formatTargetDatesSummary(entry.targetDates)
    val datesValue = when {
        targetDateSummary != null && entry.daysSent > 0 -> {
            val daysLabel = pluralStringResource(
                R.plurals.logs_days_sent,
                entry.daysSent,
                entry.daysSent
            )
            "$targetDateSummary · $daysLabel"
        }
        targetDateSummary != null -> targetDateSummary
        entry.daysSent > 0 -> pluralStringResource(
            R.plurals.logs_days_sent,
            entry.daysSent,
            entry.daysSent
        )
        else -> null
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
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            MetadataRow(
                label = stringResource(R.string.log_detail_trigger_label),
                value = entry.trigger.name
            )

            entry.httpCode?.let { code ->
                MetadataRow(
                    label = stringResource(R.string.log_detail_http_status_label),
                    value = stringResource(R.string.logs_http_status, code)
                )
            }

            if (entry.durationMs > 0L) {
                MetadataRow(
                    label = stringResource(R.string.log_detail_duration_label),
                    value = stringResource(R.string.logs_duration_ms, entry.durationMs)
                )
            }

            MetadataRow(
                label = stringResource(R.string.log_detail_timestamp_label),
                value = "${formatRelativeTime(entry.timestampMs)} · ${
                    formatExactTimestamp(entry.timestampMs)
                }"
            )

            if (datesValue != null) {
                MetadataRow(
                    label = stringResource(R.string.log_detail_dates_label),
                    value = datesValue
                )
            }

            entry.payloadBytes?.let { bytes ->
                MetadataRow(
                    label = stringResource(R.string.log_detail_payload_size_label),
                    value = formatByteSize(bytes)
                )
            }

            DeliveryIdMetadataSection(deliveryId = entry.id)

            if (entry.message.isNotBlank()) {
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                )
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = stringResource(R.string.log_detail_message_label),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = entry.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (entry.outcome == DeliveryOutcome.PERMANENT_FAILURE) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun DeliveryIdMetadataSection(deliveryId: String) {
    val context = LocalContext.current
    var copyNonce by remember(deliveryId) { mutableIntStateOf(0) }
    var showCopied by remember(deliveryId) { mutableStateOf(false) }

    LaunchedEffect(deliveryId, copyNonce) {
        if (copyNonce > 0) {
            showCopied = true
            delay(COPY_FEEDBACK_DURATION_MS)
            showCopied = false
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = stringResource(R.string.log_detail_delivery_id_label),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Surface(
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = deliveryId,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.MiddleEllipsis,
                    autoSize = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = 12.sp),
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = {
                        if (copyToClipboard(context, "Usage Hook Delivery ID", deliveryId)) {
                            copyNonce++
                        }
                    },
                    modifier = Modifier
                        .size(36.dp)
                        .testTag("log_detail_copy_delivery_id_button")
                ) {
                    Icon(
                        painter = painterResource(
                            if (showCopied) R.drawable.ic_check else R.drawable.ic_copy
                        ),
                        contentDescription = stringResource(R.string.cd_copy_delivery_id),
                        tint = if (showCopied) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun MetadataRow(
    label: String,
    value: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = 12.dp)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f, fill = false)
        )
    }
}

@Composable
private fun PayloadNoticeBox(
    text: String,
    tag: String
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(tag)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(14.dp)
        )
    }
}

private data class LogDetailOutcomeVisual(
    val labelRes: Int,
    val containerColor: Color,
    val contentColor: Color
)
