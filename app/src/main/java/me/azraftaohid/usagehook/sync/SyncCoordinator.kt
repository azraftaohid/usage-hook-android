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
    val webhookId: String? = null
)

data class WebhookSyncResult(
    val webhookId: String,
    val webhookName: String,
    val outcome: DeliveryOutcome,
    val entry: DeliveryLogEntry,
    val shouldRetry: Boolean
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
        zoneId: ZoneId = ZoneId.systemDefault()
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
                zoneId = zoneId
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
        zoneId: ZoneId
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

        val earliestRetainedDate: LocalDate? = if (needsRetentionProbe) {
            when (val probe = usageStatsReader.probeEarliestRetainedDate(nowMs = nowMs, zoneId = zoneId)) {
                is RetentionProbeResult.Success -> probe.earliestRetainedDate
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
        } else {
            null
        }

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
                nowMs = nowMs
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
            val targetDateStrings = snapshotsToSend.map { it.date }

            val syncId = idGenerator()
            val sentAtMs = clockMs()
            val payload = SyncPayload(
                syncId = syncId,
                trigger = trigger.name,
                sentAt = formatIsoOffset(sentAtMs, zoneId),
                device = devicePayload,
                timezone = zoneId.id,
                days = snapshotsToSend.map { it.toWirePayload(zoneId) }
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
                    val newWatermark = today.minusDays(1L).toString()
                    val entry = DeliveryLogEntry(
                        id = syncId,
                        timestampMs = sentAtMs,
                        webhookId = webhook.id,
                        webhookName = webhook.name,
                        targetDates = targetDateStrings,
                        trigger = trigger,
                        outcome = DeliveryOutcome.SUCCESS,
                        httpCode = deliveryResult.httpCode,
                        durationMs = deliveryResult.durationMs,
                        daysSent = snapshotsToSend.size,
                        message = "Delivered ${snapshotsToSend.size} day(s) (HTTP ${deliveryResult.httpCode})."
                    )
                    settingsRepository.recordWebhookDelivery(
                        webhookId = webhook.id,
                        entry = entry,
                        newLastFinalizedDate = newWatermark,
                        syncedAtMs = sentAtMs
                    )
                    results.add(
                        WebhookSyncResult(
                            webhookId = webhook.id,
                            webhookName = webhook.name,
                            outcome = DeliveryOutcome.SUCCESS,
                            entry = entry,
                            shouldRetry = false
                        )
                    )
                }

                is WebhookDeliveryResult.RetryableFailure -> {
                    val entry = DeliveryLogEntry(
                        id = syncId,
                        timestampMs = sentAtMs,
                        webhookId = webhook.id,
                        webhookName = webhook.name,
                        targetDates = targetDateStrings,
                        trigger = trigger,
                        outcome = DeliveryOutcome.RETRYABLE_FAILURE,
                        httpCode = deliveryResult.httpCode,
                        durationMs = deliveryResult.durationMs,
                        daysSent = snapshotsToSend.size,
                        message = deliveryResult.summary
                    )
                    settingsRepository.recordWebhookDelivery(
                        webhookId = webhook.id,
                        entry = entry
                    )
                    results.add(
                        WebhookSyncResult(
                            webhookId = webhook.id,
                            webhookName = webhook.name,
                            outcome = DeliveryOutcome.RETRYABLE_FAILURE,
                            entry = entry,
                            shouldRetry = true
                        )
                    )
                }

                is WebhookDeliveryResult.PermanentFailure -> {
                    val entry = DeliveryLogEntry(
                        id = syncId,
                        timestampMs = sentAtMs,
                        webhookId = webhook.id,
                        webhookName = webhook.name,
                        targetDates = targetDateStrings,
                        trigger = trigger,
                        outcome = DeliveryOutcome.PERMANENT_FAILURE,
                        httpCode = deliveryResult.httpCode,
                        durationMs = deliveryResult.durationMs,
                        daysSent = snapshotsToSend.size,
                        message = deliveryResult.summary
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
                settingsRepository.recordWebhookDelivery(webhookId = webhook.id, entry = entry)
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
                settingsRepository.recordWebhookDelivery(webhookId = webhook.id, entry = entry)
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
                settingsRepository.recordWebhookDelivery(webhookId = webhook.id, entry = entry)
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
        const val MAX_HISTORY_PAST_DAYS = 7L
        private const val ALL_WEBHOOKS_LABEL = "All Webhooks"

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
