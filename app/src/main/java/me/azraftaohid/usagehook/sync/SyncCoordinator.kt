package me.azraftaohid.usagehook.sync

import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.azraftaohid.usagehook.BuildConfig
import me.azraftaohid.usagehook.data.AppSettings
import me.azraftaohid.usagehook.data.DeliveryLogEntry
import me.azraftaohid.usagehook.data.DeliveryOutcome
import me.azraftaohid.usagehook.data.SettingsStore
import me.azraftaohid.usagehook.data.SyncTrigger
import me.azraftaohid.usagehook.data.UrlValidator
import me.azraftaohid.usagehook.data.ValidationResult
import me.azraftaohid.usagehook.data.WebhookEndpoint
import me.azraftaohid.usagehook.usage.DailyUsageSnapshot
import me.azraftaohid.usagehook.usage.RetentionProbeResult
import me.azraftaohid.usagehook.usage.UsageDataSource
import me.azraftaohid.usagehook.usage.UsageReadResult
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

data class ActiveSyncState(
    val trigger: SyncTrigger,
    val webhookId: String? = null,
    val currentBatch: Int? = null,
    val totalBatches: Int? = null,
    val daysDelivered: Int? = null,
    val totalDays: Int? = null
)

data class WebhookSyncResult(
    val webhookId: String,
    val webhookName: String,
    val outcome: DeliveryOutcome,
    val entry: DeliveryLogEntry,
    val shouldRetry: Boolean,
    val daysDelivered: Int = if (outcome == DeliveryOutcome.SUCCESS) entry.daysSent else 0,
    val totalDays: Int = entry.daysSent,
    val batchesCompleted: Int = if (outcome == DeliveryOutcome.SUCCESS) 1 else 0,
    val totalBatches: Int = 1,
    val summary: String = entry.message
)

data class MultiSyncOutcome(
    val trigger: SyncTrigger,
    val results: List<WebhookSyncResult> = emptyList(),
    val shouldRetry: Boolean = false,
    val skippedReason: String? = null,
    val todayForegroundMs: Long? = null
) {
    val succeededCount: Int
        get() = results.count { it.outcome == DeliveryOutcome.SUCCESS }

    val failedCount: Int
        get() = results.count { it.outcome != DeliveryOutcome.SUCCESS }

    val hasAnyFailure: Boolean
        get() = failedCount > 0

    val totalDaysDelivered: Int
        get() = results.sumOf { it.daysDelivered }

    val totalBatchesCompleted: Int
        get() = results.sumOf { it.batchesCompleted }

    val totalBatches: Int
        get() = results.sumOf { it.totalBatches }
}

class SyncCoordinator(
    private val settingsRepository: SettingsStore,
    private val usageStatsReader: UsageDataSource,
    private val webhookClient: WebhookSender,
    private val json: Json,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
    private val androidSdk: Int = Build.VERSION.SDK_INT,
    private val appVersion: String = BuildConfig.VERSION_NAME
) {
    private val syncMutex = Mutex()
    private val _activeSyncState = MutableStateFlow<ActiveSyncState?>(null)
    val activeSyncState: StateFlow<ActiveSyncState?> = _activeSyncState.asStateFlow()

    suspend fun runSyncAll(
        trigger: SyncTrigger,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): MultiSyncOutcome = syncMutex.withLock {
        require(trigger != SyncTrigger.TEST) {
            "Use runTestWebhook() for TEST webhook deliveries."
        }
        _activeSyncState.value = ActiveSyncState(trigger = trigger, webhookId = null)
        try {
            val settings = settingsRepository.getCurrentSettings()
            val enabledWebhooks = settings.webhooks.filter { it.enabled }
            executeSyncForWebhooksLocked(
                settings = settings,
                targets = enabledWebhooks,
                trigger = trigger,
                singleTargetWebhook = null,
                zoneId = zoneId
            )
        } finally {
            _activeSyncState.value = null
        }
    }

    suspend fun runSyncWebhook(
        webhookId: String,
        trigger: SyncTrigger,
        zoneId: ZoneId = ZoneId.systemDefault(),
        prefetchedProbe: RetentionProbeResult.Success? = null
    ): MultiSyncOutcome = syncMutex.withLock {
        require(trigger == SyncTrigger.MANUAL || trigger == SyncTrigger.BACKFILL) {
            "runSyncWebhook only supports MANUAL or BACKFILL triggers."
        }
        _activeSyncState.value = ActiveSyncState(trigger = trigger, webhookId = webhookId)
        try {
            val settings = settingsRepository.getCurrentSettings()
            val target = settings.webhooks.firstOrNull { it.id == webhookId }
            if (target == null && !settings.credentialsCorrupted) {
                return@withLock MultiSyncOutcome(
                    trigger = trigger,
                    shouldRetry = false,
                    skippedReason = "Webhook not found."
                )
            }
            executeSyncForWebhooksLocked(
                settings = settings,
                targets = listOfNotNull(target),
                trigger = trigger,
                singleTargetWebhook = target,
                zoneId = zoneId,
                prefetchedProbe = if (trigger == SyncTrigger.BACKFILL) prefetchedProbe else null
            )
        } finally {
            _activeSyncState.value = null
        }
    }

    suspend fun runTestWebhook(
        webhookId: String,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): MultiSyncOutcome = syncMutex.withLock {
        _activeSyncState.value = ActiveSyncState(trigger = SyncTrigger.TEST, webhookId = webhookId)
        try {
            executeTestWebhookLocked(webhookId = webhookId, zoneId = zoneId)
        } finally {
            _activeSyncState.value = null
        }
    }

    private suspend fun executeSyncForWebhooksLocked(
        settings: AppSettings,
        targets: List<WebhookEndpoint>,
        trigger: SyncTrigger,
        singleTargetWebhook: WebhookEndpoint?,
        zoneId: ZoneId,
        prefetchedProbe: RetentionProbeResult.Success? = null
    ): MultiSyncOutcome {
        val nowMs = clockMs()

        if (settings.credentialsCorrupted) {
            val message = "Saved credentials could not be decrypted. Reset and re-enter your webhooks."
            if (trigger != SyncTrigger.AUTO) {
                val entry = DeliveryLogEntry(
                    id = idGenerator(),
                    timestampMs = nowMs,
                    webhookId = singleTargetWebhook?.id,
                    webhookName = singleTargetWebhook?.name ?: ALL_WEBHOOKS_LABEL,
                    trigger = trigger,
                    outcome = DeliveryOutcome.PERMANENT_FAILURE,
                    message = message
                )
                settingsRepository.recordWebhookDelivery(
                    webhookId = singleTargetWebhook?.id,
                    entry = entry
                )
            }
            return MultiSyncOutcome(
                trigger = trigger,
                shouldRetry = false,
                skippedReason = message
            )
        }

        if (targets.isEmpty()) {
            val reason = if (settings.webhooks.isEmpty()) {
                "Configure at least one webhook before syncing."
            } else {
                "Enable at least one webhook before syncing."
            }
            if (trigger != SyncTrigger.AUTO) {
                val entry = DeliveryLogEntry(
                    id = idGenerator(),
                    timestampMs = nowMs,
                    webhookId = singleTargetWebhook?.id,
                    webhookName = singleTargetWebhook?.name ?: ALL_WEBHOOKS_LABEL,
                    trigger = trigger,
                    outcome = DeliveryOutcome.PERMANENT_FAILURE,
                    message = reason
                )
                settingsRepository.recordWebhookDelivery(
                    webhookId = singleTargetWebhook?.id,
                    entry = entry
                )
            }
            return MultiSyncOutcome(
                trigger = trigger,
                shouldRetry = false,
                skippedReason = reason
            )
        }

        val allConfiguredUrls = settings.webhooks.map { it.url }
        val validationById = targets.associate { it.id to UrlValidator.validateWebhookUrl(it.url) }
        val validTargets = targets.filter { validationById[it.id] is ValidationResult.Valid }

        if (validTargets.isEmpty()) {
            val results = recordInvalidTargets(
                targets = targets,
                validationById = validationById,
                allConfiguredUrls = allConfiguredUrls,
                trigger = trigger
            )
            return MultiSyncOutcome(
                trigger = trigger,
                results = results,
                shouldRetry = false
            )
        }

        val today = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
        val todayStr = today.toString()

        val watermarksById = validTargets.associate { webhook ->
            val parsed = webhook.lastFinalizedDate?.let { raw ->
                runCatching { LocalDate.parse(raw) }.getOrNull()
            }
            webhook.id to parsed
        }

        val needsRetentionProbe = trigger == SyncTrigger.BACKFILL ||
            watermarksById.values.any { wm -> wm != null && wm.isBefore(today.minusDays(1L)) }

        val retentionProbe: RetentionProbeResult.Success? = if (needsRetentionProbe) {
            if (prefetchedProbe != null && trigger == SyncTrigger.BACKFILL) {
                prefetchedProbe
            } else {
                when (val probe = usageStatsReader.probeEarliestRetainedDate(nowMs = nowMs, zoneId = zoneId)) {
                    is RetentionProbeResult.Success -> probe
                    RetentionProbeResult.UserLocked -> {
                        return handleUserLocked(
                            trigger = trigger,
                            singleTargetWebhook = singleTargetWebhook,
                            targetDates = emptyList(),
                            nowMs = nowMs
                        )
                    }
                    RetentionProbeResult.PermissionMissing -> {
                        return handlePermissionMissing(
                            trigger = trigger,
                            singleTargetWebhook = singleTargetWebhook,
                            nowMs = nowMs
                        )
                    }
                    is RetentionProbeResult.Error -> {
                        val cleanMessage = WebhookClient.sanitizeErrorSnippet(probe.message, allConfiguredUrls)
                        val entry = DeliveryLogEntry(
                            id = idGenerator(),
                            timestampMs = nowMs,
                            webhookId = singleTargetWebhook?.id,
                            webhookName = singleTargetWebhook?.name ?: ALL_WEBHOOKS_LABEL,
                            trigger = trigger,
                            outcome = DeliveryOutcome.RETRYABLE_FAILURE,
                            message = cleanMessage
                        )
                        settingsRepository.recordWebhookDelivery(
                            webhookId = singleTargetWebhook?.id,
                            entry = entry
                        )
                        return MultiSyncOutcome(
                            trigger = trigger,
                            shouldRetry = true,
                            skippedReason = cleanMessage
                        )
                    }
                }
            }
        } else {
            null
        }
        val earliestRetainedDate = retentionProbe?.earliestRetainedDate
        val earliestEventDate = retentionProbe?.earliestEventDate

        val candidateDatesByWebhook = validTargets.associate { webhook ->
            webhook.id to computeCandidateDates(
                trigger = trigger,
                lastFinalizedDate = watermarksById[webhook.id],
                earliestRetainedDate = earliestRetainedDate,
                today = today
            )
        }
        val unionDates = candidateDatesByWebhook.values.flatten().distinct().sorted()

        val rawSnapshots = when (
            val readResult = usageStatsReader.readSnapshotsForDates(
                dates = unionDates,
                zoneId = zoneId,
                nowMs = nowMs,
                earliestEventDate = earliestEventDate
            )
        ) {
            is UsageReadResult.Success -> readResult.snapshots
            UsageReadResult.UserLocked -> {
                return handleUserLocked(
                    trigger = trigger,
                    singleTargetWebhook = singleTargetWebhook,
                    targetDates = unionDates.map { it.toString() },
                    nowMs = nowMs
                )
            }
            UsageReadResult.PermissionMissing -> {
                return handlePermissionMissing(
                    trigger = trigger,
                    singleTargetWebhook = singleTargetWebhook,
                    nowMs = nowMs
                )
            }
            is UsageReadResult.Error -> {
                val cleanMessage = WebhookClient.sanitizeErrorSnippet(readResult.message, allConfiguredUrls)
                val entry = DeliveryLogEntry(
                    id = idGenerator(),
                    timestampMs = nowMs,
                    webhookId = singleTargetWebhook?.id,
                    webhookName = singleTargetWebhook?.name ?: ALL_WEBHOOKS_LABEL,
                    targetDates = unionDates.map { it.toString() },
                    trigger = trigger,
                    outcome = DeliveryOutcome.RETRYABLE_FAILURE,
                    message = cleanMessage
                )
                settingsRepository.recordWebhookDelivery(
                    webhookId = singleTargetWebhook?.id,
                    entry = entry
                )
                return MultiSyncOutcome(
                    trigger = trigger,
                    shouldRetry = true,
                    skippedReason = cleanMessage
                )
            }
        }

        val deliverableSnapshots = filterSnapshotsForDelivery(
            snapshots = rawSnapshots,
            todayIso = todayStr
        )
        val deliverableByDate = deliverableSnapshots.associateBy { it.date }
        val todaySnapshotMs = deliverableByDate[todayStr]?.totalAppForegroundMs
        val devicePayload = buildDevicePayload(settings)

        val results = mutableListOf<WebhookSyncResult>()
        for (webhook in targets) {
            val validation = validationById[webhook.id]
            if (validation is ValidationResult.Invalid) {
                val cleanReason = WebhookClient.sanitizeErrorSnippet(validation.reason, allConfiguredUrls)
                val entry = DeliveryLogEntry(
                    id = idGenerator(),
                    timestampMs = clockMs(),
                    webhookId = webhook.id,
                    webhookName = webhook.name,
                    targetDates = emptyList(),
                    trigger = trigger,
                    outcome = DeliveryOutcome.PERMANENT_FAILURE,
                    message = cleanReason
                )
                settingsRepository.recordWebhookDelivery(
                    webhookId = webhook.id,
                    entry = entry
                )
                results.add(
                    WebhookSyncResult(
                        webhookId = webhook.id,
                        webhookName = webhook.name,
                        outcome = DeliveryOutcome.PERMANENT_FAILURE,
                        entry = entry,
                        shouldRetry = false
                    )
                )
                continue
            }

            val webhookDates = candidateDatesByWebhook[webhook.id].orEmpty()
            val snapshotsToSend = webhookDates.mapNotNull { deliverableByDate[it.toString()] }
            val batches = snapshotsToSend
                .chunked(MAX_DAYS_PER_PAYLOAD)
                .ifEmpty { listOf(emptyList()) }
            val totalBatches = batches.size
            val totalDays = snapshotsToSend.size

            if (totalBatches == 1) {
                _activeSyncState.value = ActiveSyncState(
                    trigger = trigger,
                    webhookId = singleTargetWebhook?.id
                )
            }

            var deliveredDays = 0
            var completedBatches = 0
            var totalDurationMs = 0L
            var lastSuccessEntry: DeliveryLogEntry? = null
            var failedResult: WebhookSyncResult? = null
            val deliveredDateStrings = mutableListOf<String>()

            for ((batchIdx, batch) in batches.withIndex()) {
                val batchNumber = batchIdx + 1
                if (totalBatches > 1) {
                    _activeSyncState.value = ActiveSyncState(
                        trigger = trigger,
                        webhookId = singleTargetWebhook?.id,
                        currentBatch = batchNumber,
                        totalBatches = totalBatches,
                        daysDelivered = deliveredDays,
                        totalDays = totalDays
                    )
                }

                val batchTargetDates = batch.map { it.date }
                val syncId = idGenerator()
                val sentAtMs = clockMs()
                val payload = SyncPayload(
                    syncId = syncId,
                    trigger = trigger.name,
                    sentAt = formatIsoOffset(sentAtMs, zoneId),
                    device = devicePayload,
                    timezone = zoneId.id,
                    days = batch.map { it.toWirePayload(zoneId) }
                )
                val jsonBody = json.encodeToString(payload)

                val deliveryResult = webhookClient.postJson(
                    url = webhook.url,
                    deliveryId = syncId,
                    customHeaders = webhook.headers,
                    jsonBody = jsonBody,
                    allConfiguredUrls = allConfiguredUrls
                )

                when (deliveryResult) {
                    is WebhookDeliveryResult.Success -> {
                        val newWatermark = computeBatchWatermark(batch = batch, today = today)
                        val batchMessage = if (totalBatches > 1) {
                            "Delivered ${batch.size} day(s) (batch $batchNumber/$totalBatches, HTTP ${deliveryResult.httpCode})."
                        } else {
                            "Delivered ${batch.size} day(s) (HTTP ${deliveryResult.httpCode})."
                        }
                        val batchEntry = DeliveryLogEntry(
                            id = syncId,
                            timestampMs = sentAtMs,
                            webhookId = webhook.id,
                            webhookName = webhook.name,
                            targetDates = batchTargetDates,
                            trigger = trigger,
                            outcome = DeliveryOutcome.SUCCESS,
                            httpCode = deliveryResult.httpCode,
                            durationMs = deliveryResult.durationMs,
                            daysSent = batch.size,
                            message = batchMessage
                        )
                        settingsRepository.recordWebhookDelivery(
                            webhookId = webhook.id,
                            entry = batchEntry,
                            newLastFinalizedDate = newWatermark,
                            syncedAtMs = sentAtMs,
                            sentPayloadJson = jsonBody
                        )
                        deliveredDays += batch.size
                        completedBatches += 1
                        totalDurationMs += deliveryResult.durationMs
                        deliveredDateStrings.addAll(batchTargetDates)
                        lastSuccessEntry = batchEntry
                    }

                    is WebhookDeliveryResult.RetryableFailure -> {
                        failedResult = recordBatchFailure(
                            webhook = webhook,
                            trigger = trigger,
                            outcome = DeliveryOutcome.RETRYABLE_FAILURE,
                            shouldRetry = true,
                            httpCode = deliveryResult.httpCode,
                            durationMs = deliveryResult.durationMs,
                            summary = deliveryResult.summary,
                            syncId = syncId,
                            sentAtMs = sentAtMs,
                            batchTargetDates = batchTargetDates,
                            batchSize = batch.size,
                            batchNumber = batchNumber,
                            totalBatches = totalBatches,
                            deliveredDays = deliveredDays,
                            totalDays = totalDays,
                            completedBatches = completedBatches,
                            sentPayloadJson = jsonBody
                        )
                        break
                    }

                    is WebhookDeliveryResult.PermanentFailure -> {
                        failedResult = recordBatchFailure(
                            webhook = webhook,
                            trigger = trigger,
                            outcome = DeliveryOutcome.PERMANENT_FAILURE,
                            shouldRetry = false,
                            httpCode = deliveryResult.httpCode,
                            durationMs = deliveryResult.durationMs,
                            summary = deliveryResult.summary,
                            syncId = syncId,
                            sentAtMs = sentAtMs,
                            batchTargetDates = batchTargetDates,
                            batchSize = batch.size,
                            batchNumber = batchNumber,
                            totalBatches = totalBatches,
                            deliveredDays = deliveredDays,
                            totalDays = totalDays,
                            completedBatches = completedBatches,
                            sentPayloadJson = jsonBody
                        )
                        break
                    }
                }
            }

            if (failedResult != null) {
                results.add(failedResult)
            } else {
                val finalEntry = requireNotNull(lastSuccessEntry)
                if (totalBatches > 1) {
                    val summaryMessage =
                        "Delivered $deliveredDays day(s) across $totalBatches batches (HTTP ${finalEntry.httpCode})."
                    results.add(
                        WebhookSyncResult(
                            webhookId = webhook.id,
                            webhookName = webhook.name,
                            outcome = DeliveryOutcome.SUCCESS,
                            entry = finalEntry.copy(
                                targetDates = deliveredDateStrings,
                                durationMs = totalDurationMs,
                                daysSent = deliveredDays,
                                message = summaryMessage
                            ),
                            shouldRetry = false,
                            daysDelivered = deliveredDays,
                            totalDays = totalDays,
                            batchesCompleted = completedBatches,
                            totalBatches = totalBatches,
                            summary = summaryMessage
                        )
                    )
                } else {
                    results.add(
                        WebhookSyncResult(
                            webhookId = webhook.id,
                            webhookName = webhook.name,
                            outcome = DeliveryOutcome.SUCCESS,
                            entry = finalEntry,
                            shouldRetry = false,
                            daysDelivered = deliveredDays,
                            totalDays = totalDays,
                            batchesCompleted = 1,
                            totalBatches = 1,
                            summary = finalEntry.message
                        )
                    )
                }
            }
        }

        return MultiSyncOutcome(
            trigger = trigger,
            results = results,
            shouldRetry = results.any { it.shouldRetry },
            skippedReason = null,
            todayForegroundMs = todaySnapshotMs
        )
    }

    private suspend fun recordBatchFailure(
        webhook: WebhookEndpoint,
        trigger: SyncTrigger,
        outcome: DeliveryOutcome,
        shouldRetry: Boolean,
        httpCode: Int?,
        durationMs: Long,
        summary: String,
        syncId: String,
        sentAtMs: Long,
        batchTargetDates: List<String>,
        batchSize: Int,
        batchNumber: Int,
        totalBatches: Int,
        deliveredDays: Int,
        totalDays: Int,
        completedBatches: Int,
        sentPayloadJson: String
    ): WebhookSyncResult {
        val batchLogMessage = if (totalBatches > 1) {
            truncateMessage("Batch $batchNumber/$totalBatches failed: $summary")
        } else {
            summary
        }
        val batchEntry = DeliveryLogEntry(
            id = syncId,
            timestampMs = sentAtMs,
            webhookId = webhook.id,
            webhookName = webhook.name,
            targetDates = batchTargetDates,
            trigger = trigger,
            outcome = outcome,
            httpCode = httpCode,
            durationMs = durationMs,
            daysSent = batchSize,
            message = batchLogMessage
        )
        settingsRepository.recordWebhookDelivery(
            webhookId = webhook.id,
            entry = batchEntry,
            sentPayloadJson = sentPayloadJson
        )
        val resultSummary = when {
            totalBatches == 1 -> summary
            deliveredDays > 0 -> truncateMessage(
                "Delivered $deliveredDays/$totalDays day(s) before batch $batchNumber/$totalBatches failed: $summary"
            )
            else -> batchLogMessage
        }
        return WebhookSyncResult(
            webhookId = webhook.id,
            webhookName = webhook.name,
            outcome = outcome,
            entry = if (totalBatches > 1) batchEntry.copy(message = resultSummary) else batchEntry,
            shouldRetry = shouldRetry,
            daysDelivered = deliveredDays,
            totalDays = totalDays,
            batchesCompleted = completedBatches,
            totalBatches = totalBatches,
            summary = resultSummary
        )
    }

    private suspend fun executeTestWebhookLocked(
        webhookId: String,
        zoneId: ZoneId
    ): MultiSyncOutcome {
        val settings = settingsRepository.getCurrentSettings()
        val nowMs = clockMs()

        if (settings.credentialsCorrupted) {
            val message = "Saved credentials could not be decrypted. Reset and re-enter your webhooks."
            val entry = DeliveryLogEntry(
                id = idGenerator(),
                timestampMs = nowMs,
                webhookId = webhookId,
                webhookName = "",
                trigger = SyncTrigger.TEST,
                outcome = DeliveryOutcome.PERMANENT_FAILURE,
                message = message
            )
            settingsRepository.recordWebhookDelivery(webhookId = webhookId, entry = entry)
            return MultiSyncOutcome(
                trigger = SyncTrigger.TEST,
                shouldRetry = false,
                skippedReason = message
            )
        }

        val webhook = settings.webhooks.firstOrNull { it.id == webhookId }
            ?: return MultiSyncOutcome(
                trigger = SyncTrigger.TEST,
                shouldRetry = false,
                skippedReason = "Webhook not found."
            )

        val allConfiguredUrls = settings.webhooks.map { it.url }
        val urlValidation = UrlValidator.validateWebhookUrl(webhook.url)
        if (urlValidation is ValidationResult.Invalid) {
            val cleanReason = WebhookClient.sanitizeErrorSnippet(urlValidation.reason, allConfiguredUrls)
            val entry = DeliveryLogEntry(
                id = idGenerator(),
                timestampMs = nowMs,
                webhookId = webhook.id,
                webhookName = webhook.name,
                trigger = SyncTrigger.TEST,
                outcome = DeliveryOutcome.PERMANENT_FAILURE,
                message = cleanReason
            )
            settingsRepository.recordWebhookDelivery(webhookId = webhook.id, entry = entry)
            return MultiSyncOutcome(
                trigger = SyncTrigger.TEST,
                results = listOf(
                    WebhookSyncResult(
                        webhookId = webhook.id,
                        webhookName = webhook.name,
                        outcome = DeliveryOutcome.PERMANENT_FAILURE,
                        entry = entry,
                        shouldRetry = false
                    )
                ),
                shouldRetry = false
            )
        }

        val syncId = idGenerator()
        val payload = TestPayload(
            syncId = syncId,
            sentAt = formatIsoOffset(nowMs, zoneId),
            device = buildDevicePayload(settings)
        )
        val jsonBody = json.encodeToString(payload)
        val deliveryResult = webhookClient.postJson(
            url = webhook.url,
            deliveryId = syncId,
            customHeaders = webhook.headers,
            jsonBody = jsonBody,
            allConfiguredUrls = allConfiguredUrls
        )

        val webhookResult = when (deliveryResult) {
            is WebhookDeliveryResult.Success -> {
                val entry = DeliveryLogEntry(
                    id = syncId,
                    timestampMs = nowMs,
                    webhookId = webhook.id,
                    webhookName = webhook.name,
                    trigger = SyncTrigger.TEST,
                    outcome = DeliveryOutcome.SUCCESS,
                    httpCode = deliveryResult.httpCode,
                    durationMs = deliveryResult.durationMs,
                    daysSent = 0,
                    message = "Test webhook succeeded (HTTP ${deliveryResult.httpCode})."
                )
                settingsRepository.recordWebhookDelivery(
                    webhookId = webhook.id,
                    entry = entry,
                    sentPayloadJson = jsonBody
                )
                WebhookSyncResult(
                    webhookId = webhook.id,
                    webhookName = webhook.name,
                    outcome = DeliveryOutcome.SUCCESS,
                    entry = entry,
                    shouldRetry = false
                )
            }

            is WebhookDeliveryResult.RetryableFailure -> {
                val entry = DeliveryLogEntry(
                    id = syncId,
                    timestampMs = nowMs,
                    webhookId = webhook.id,
                    webhookName = webhook.name,
                    trigger = SyncTrigger.TEST,
                    outcome = DeliveryOutcome.RETRYABLE_FAILURE,
                    httpCode = deliveryResult.httpCode,
                    durationMs = deliveryResult.durationMs,
                    daysSent = 0,
                    message = deliveryResult.summary
                )
                settingsRepository.recordWebhookDelivery(
                    webhookId = webhook.id,
                    entry = entry,
                    sentPayloadJson = jsonBody
                )
                WebhookSyncResult(
                    webhookId = webhook.id,
                    webhookName = webhook.name,
                    outcome = DeliveryOutcome.RETRYABLE_FAILURE,
                    entry = entry,
                    shouldRetry = false
                )
            }

            is WebhookDeliveryResult.PermanentFailure -> {
                val entry = DeliveryLogEntry(
                    id = syncId,
                    timestampMs = nowMs,
                    webhookId = webhook.id,
                    webhookName = webhook.name,
                    trigger = SyncTrigger.TEST,
                    outcome = DeliveryOutcome.PERMANENT_FAILURE,
                    httpCode = deliveryResult.httpCode,
                    durationMs = deliveryResult.durationMs,
                    daysSent = 0,
                    message = deliveryResult.summary
                )
                settingsRepository.recordWebhookDelivery(
                    webhookId = webhook.id,
                    entry = entry,
                    sentPayloadJson = jsonBody
                )
                WebhookSyncResult(
                    webhookId = webhook.id,
                    webhookName = webhook.name,
                    outcome = DeliveryOutcome.PERMANENT_FAILURE,
                    entry = entry,
                    shouldRetry = false
                )
            }
        }

        return MultiSyncOutcome(
            trigger = SyncTrigger.TEST,
            results = listOf(webhookResult),
            shouldRetry = false
        )
    }

    private suspend fun recordInvalidTargets(
        targets: List<WebhookEndpoint>,
        validationById: Map<String, ValidationResult>,
        allConfiguredUrls: List<String>,
        trigger: SyncTrigger
    ): List<WebhookSyncResult> {
        val results = mutableListOf<WebhookSyncResult>()
        for (webhook in targets) {
            val validation = validationById[webhook.id] as? ValidationResult.Invalid ?: continue
            val cleanReason = WebhookClient.sanitizeErrorSnippet(validation.reason, allConfiguredUrls)
            val entry = DeliveryLogEntry(
                id = idGenerator(),
                timestampMs = clockMs(),
                webhookId = webhook.id,
                webhookName = webhook.name,
                trigger = trigger,
                outcome = DeliveryOutcome.PERMANENT_FAILURE,
                message = cleanReason
            )
            settingsRepository.recordWebhookDelivery(
                webhookId = webhook.id,
                entry = entry
            )
            results.add(
                WebhookSyncResult(
                    webhookId = webhook.id,
                    webhookName = webhook.name,
                    outcome = DeliveryOutcome.PERMANENT_FAILURE,
                    entry = entry,
                    shouldRetry = false
                )
            )
        }
        return results
    }

    private suspend fun handleUserLocked(
        trigger: SyncTrigger,
        singleTargetWebhook: WebhookEndpoint?,
        targetDates: List<String>,
        nowMs: Long
    ): MultiSyncOutcome {
        val reason = "Device is locked; deferring usage read."
        val entry = DeliveryLogEntry(
            id = idGenerator(),
            timestampMs = nowMs,
            webhookId = singleTargetWebhook?.id,
            webhookName = singleTargetWebhook?.name ?: ALL_WEBHOOKS_LABEL,
            targetDates = targetDates,
            trigger = trigger,
            outcome = DeliveryOutcome.USER_LOCKED,
            message = reason
        )
        settingsRepository.recordWebhookDelivery(
            webhookId = singleTargetWebhook?.id,
            entry = entry
        )
        return MultiSyncOutcome(
            trigger = trigger,
            shouldRetry = true,
            skippedReason = reason
        )
    }

    private suspend fun handlePermissionMissing(
        trigger: SyncTrigger,
        singleTargetWebhook: WebhookEndpoint?,
        nowMs: Long
    ): MultiSyncOutcome {
        val message = "Usage Access permission is not granted."
        if (trigger != SyncTrigger.AUTO) {
            val entry = DeliveryLogEntry(
                id = idGenerator(),
                timestampMs = nowMs,
                webhookId = singleTargetWebhook?.id,
                webhookName = singleTargetWebhook?.name ?: ALL_WEBHOOKS_LABEL,
                trigger = trigger,
                outcome = DeliveryOutcome.PERMANENT_FAILURE,
                message = message
            )
            settingsRepository.recordWebhookDelivery(
                webhookId = singleTargetWebhook?.id,
                entry = entry
            )
        }
        return MultiSyncOutcome(
            trigger = trigger,
            shouldRetry = false,
            skippedReason = message
        )
    }

    private fun buildDevicePayload(settings: AppSettings): DevicePayload {
        return DevicePayload(
            id = settings.deviceId,
            label = settings.deviceLabel,
            androidSdk = androidSdk,
            appVersion = appVersion
        )
    }

    companion object {
        const val MAX_HISTORY_PAST_DAYS = 365L
        const val MAX_DAYS_PER_PAYLOAD = 7
        private const val ALL_WEBHOOKS_LABEL = "All Webhooks"

        internal fun computeBatchWatermark(
            batch: List<DailyUsageSnapshot>,
            today: LocalDate
        ): String? {
            if (batch.isEmpty()) return today.minusDays(1L).toString()
            val todayStr = today.toString()
            return if (batch.any { it.date == todayStr }) {
                today.minusDays(1L).toString()
            } else {
                batch.filter { it.isFinal }.maxOfOrNull { it.date }
            }
        }

        private fun truncateMessage(text: String): String {
            return if (text.length > WebhookClient.MAX_ERROR_SNIPPET_LENGTH) {
                text.take(WebhookClient.MAX_ERROR_SNIPPET_LENGTH - 1) + "…"
            } else {
                text
            }
        }

        internal fun computeCandidateDates(
            trigger: SyncTrigger,
            lastFinalizedDate: LocalDate?,
            earliestRetainedDate: LocalDate?,
            today: LocalDate
        ): List<LocalDate> {
            val yesterday = today.minusDays(1L)
            val maxRetentionStart = today.minusDays(MAX_HISTORY_PAST_DAYS)

            val pastDates: List<LocalDate> = when (trigger) {
                SyncTrigger.BACKFILL -> {
                    if (earliestRetainedDate == null || earliestRetainedDate.isAfter(yesterday)) {
                        emptyList()
                    } else {
                        val start = maxDate(earliestRetainedDate, maxRetentionStart)
                        buildDateRange(start, yesterday)
                    }
                }

                SyncTrigger.MANUAL,
                SyncTrigger.AUTO -> {
                    if (lastFinalizedDate == null) {
                        emptyList()
                    } else {
                        val nextAfterWatermark = lastFinalizedDate.plusDays(1L)
                        if (nextAfterWatermark.isAfter(yesterday) || earliestRetainedDate == null) {
                            emptyList()
                        } else {
                            val retentionFloor = maxDate(earliestRetainedDate, maxRetentionStart)
                            val start = maxDate(nextAfterWatermark, retentionFloor)
                            if (start.isAfter(yesterday)) emptyList() else buildDateRange(start, yesterday)
                        }
                    }
                }

                SyncTrigger.TEST -> emptyList()
            }

            return pastDates + today
        }

        internal fun filterSnapshotsForDelivery(
            snapshots: List<DailyUsageSnapshot>,
            todayIso: String
        ): List<DailyUsageSnapshot> {
            return snapshots.filter { snapshot ->
                (!snapshot.isFinal && snapshot.date == todayIso) || snapshot.hadObservedData
            }
        }

        private fun maxDate(a: LocalDate, b: LocalDate): LocalDate = if (a.isAfter(b)) a else b

        private fun buildDateRange(startInclusive: LocalDate, endInclusive: LocalDate): List<LocalDate> {
            if (startInclusive.isAfter(endInclusive)) return emptyList()
            val dates = mutableListOf<LocalDate>()
            var cursor = startInclusive
            while (!cursor.isAfter(endInclusive)) {
                dates.add(cursor)
                cursor = cursor.plusDays(1L)
            }
            return dates
        }
    }
}
