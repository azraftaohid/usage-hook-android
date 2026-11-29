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
import me.azraftaohid.usagehook.data.SettingsStore
import me.azraftaohid.usagehook.data.SyncTrigger
import me.azraftaohid.usagehook.data.UrlValidator
import me.azraftaohid.usagehook.data.ValidationResult
import me.azraftaohid.usagehook.usage.DailyUsageSnapshot
import me.azraftaohid.usagehook.usage.RetentionProbeResult
import me.azraftaohid.usagehook.usage.UsageDataSource
import me.azraftaohid.usagehook.usage.UsageReadResult
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

sealed interface SyncOutcome {
    data class Success(
        val entry: DeliveryLogEntry,
        val todayForegroundMs: Long? = null
    ) : SyncOutcome

    data class Failure(
        val entry: DeliveryLogEntry,
        val shouldRetry: Boolean
    ) : SyncOutcome

    data class Skipped(
        val reason: String,
        val shouldRetry: Boolean
    ) : SyncOutcome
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
    private val _activeTrigger = MutableStateFlow<SyncTrigger?>(null)
    val activeTrigger: StateFlow<SyncTrigger?> = _activeTrigger.asStateFlow()

    suspend fun runSync(
        trigger: SyncTrigger,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): SyncOutcome = syncMutex.withLock {
        require(trigger != SyncTrigger.TEST) {
            "Use runTest() for TEST webhook deliveries."
        }
        _activeTrigger.value = trigger
        try {
            executeSyncLocked(trigger, zoneId)
        } finally {
            _activeTrigger.value = null
        }
    }

    suspend fun runTest(
        zoneId: ZoneId = ZoneId.systemDefault()
    ): SyncOutcome = syncMutex.withLock {
        _activeTrigger.value = SyncTrigger.TEST
        try {
            executeTestLocked(zoneId)
        } finally {
            _activeTrigger.value = null
        }
    }

    private suspend fun executeSyncLocked(
        trigger: SyncTrigger,
        zoneId: ZoneId
    ): SyncOutcome {
        val settings = settingsRepository.getCurrentSettings()
        val nowMs = clockMs()

        val configError = validateConfigForDelivery(settings)
        if (configError != null) {
            if (trigger == SyncTrigger.SCHEDULED) {
                return SyncOutcome.Skipped(reason = configError, shouldRetry = false)
            }
            val entry = DeliveryLogEntry(
                id = idGenerator(),
                timestampMs = nowMs,
                trigger = trigger,
                success = false,
                message = configError
            )
            settingsRepository.recordSyncOutcome(entry = entry)
            return SyncOutcome.Failure(entry = entry, shouldRetry = false)
        }

        val today = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
        val parsedWatermark = settings.lastFinalizedDate?.let {
            runCatching { LocalDate.parse(it) }.getOrNull()
        }

        val needsRetentionProbe = trigger == SyncTrigger.HISTORY ||
            (parsedWatermark != null && parsedWatermark.isBefore(today.minusDays(1L)))

        val earliestRetainedDate: LocalDate? = if (needsRetentionProbe) {
            when (val probe = usageStatsReader.probeEarliestRetainedDate(nowMs = nowMs, zoneId = zoneId)) {
                is RetentionProbeResult.Success -> probe.earliestRetainedDate
                RetentionProbeResult.UserLocked -> {
                    return SyncOutcome.Skipped(
                        reason = "Device is locked; deferring usage read.",
                        shouldRetry = true
                    )
                }
                RetentionProbeResult.PermissionMissing -> {
                    return handlePermissionMissing(trigger, nowMs)
                }
                is RetentionProbeResult.Error -> {
                    val entry = DeliveryLogEntry(
                        id = idGenerator(),
                        timestampMs = nowMs,
                        trigger = trigger,
                        success = false,
                        message = probe.message
                    )
                    settingsRepository.recordSyncOutcome(entry = entry)
                    return SyncOutcome.Failure(entry = entry, shouldRetry = true)
                }
            }
        } else {
            null
        }

        val candidateDates = computeCandidateDates(
            trigger = trigger,
            lastFinalizedDate = parsedWatermark,
            earliestRetainedDate = earliestRetainedDate,
            today = today
        )

        val readResult = usageStatsReader.readSnapshotsForDates(
            dates = candidateDates,
            zoneId = zoneId,
            nowMs = nowMs
        )

        val rawSnapshots = when (readResult) {
            is UsageReadResult.Success -> readResult.snapshots
            UsageReadResult.UserLocked -> {
                return SyncOutcome.Skipped(
                    reason = "Device is locked; deferring usage read.",
                    shouldRetry = true
                )
            }
            UsageReadResult.PermissionMissing -> {
                return handlePermissionMissing(trigger, nowMs)
            }
            is UsageReadResult.Error -> {
                val entry = DeliveryLogEntry(
                    id = idGenerator(),
                    timestampMs = nowMs,
                    trigger = trigger,
                    success = false,
                    message = readResult.message
                )
                settingsRepository.recordSyncOutcome(entry = entry)
                return SyncOutcome.Failure(entry = entry, shouldRetry = true)
            }
        }

        val todayStr = today.toString()
        val snapshotsToSend = filterSnapshotsForDelivery(
            snapshots = rawSnapshots,
            todayIso = todayStr
        )

        val syncId = idGenerator()
        val sentAtMs = clockMs()
        val payload = SyncPayload(
            syncId = syncId,
            trigger = trigger.name,
            sentAt = formatIsoOffset(sentAtMs, zoneId),
            device = buildDevicePayload(settings),
            timezone = zoneId.id,
            days = snapshotsToSend.map { it.toWirePayload(zoneId) }
        )

        val jsonBody = json.encodeToString(payload)
        val result = webhookClient.postJson(
            url = settings.credentials.webhookUrl,
            allowInsecureHttp = settings.allowInsecureHttp,
            deliveryId = syncId,
            customHeaders = settings.credentials.headers,
            jsonBody = jsonBody
        )

        val todaySnapshotMs = snapshotsToSend
            .firstOrNull { it.date == todayStr }
            ?.totalAppForegroundMs

        return when (result) {
            is WebhookDeliveryResult.Success -> {
                val newWatermark = today.minusDays(1L).toString()
                val entry = DeliveryLogEntry(
                    id = syncId,
                    timestampMs = sentAtMs,
                    trigger = trigger,
                    success = true,
                    httpCode = result.httpCode,
                    durationMs = result.durationMs,
                    daysSent = snapshotsToSend.size,
                    message = "Delivered ${snapshotsToSend.size} day(s) (HTTP ${result.httpCode})."
                )
                settingsRepository.recordSyncOutcome(
                    entry = entry,
                    newLastFinalizedDate = newWatermark,
                    syncedAtMs = sentAtMs
                )
                SyncOutcome.Success(entry = entry, todayForegroundMs = todaySnapshotMs)
            }

            is WebhookDeliveryResult.RetryableFailure -> {
                val entry = DeliveryLogEntry(
                    id = syncId,
                    timestampMs = sentAtMs,
                    trigger = trigger,
                    success = false,
                    httpCode = result.httpCode,
                    durationMs = result.durationMs,
                    daysSent = snapshotsToSend.size,
                    message = result.summary
                )
                settingsRepository.recordSyncOutcome(entry = entry)
                SyncOutcome.Failure(entry = entry, shouldRetry = true)
            }

            is WebhookDeliveryResult.PermanentFailure -> {
                val entry = DeliveryLogEntry(
                    id = syncId,
                    timestampMs = sentAtMs,
                    trigger = trigger,
                    success = false,
                    httpCode = result.httpCode,
                    durationMs = result.durationMs,
                    daysSent = snapshotsToSend.size,
                    message = result.summary
                )
                settingsRepository.recordSyncOutcome(entry = entry)
                SyncOutcome.Failure(entry = entry, shouldRetry = false)
            }
        }
    }

    private suspend fun executeTestLocked(zoneId: ZoneId): SyncOutcome {
        val settings = settingsRepository.getCurrentSettings()
        val nowMs = clockMs()

        val configError = validateConfigForDelivery(settings)
        if (configError != null) {
            val entry = DeliveryLogEntry(
                id = idGenerator(),
                timestampMs = nowMs,
                trigger = SyncTrigger.TEST,
                success = false,
                message = configError
            )
            settingsRepository.recordSyncOutcome(entry = entry)
            return SyncOutcome.Failure(entry = entry, shouldRetry = false)
        }

        val syncId = idGenerator()
        val payload = TestPayload(
            syncId = syncId,
            sentAt = formatIsoOffset(nowMs, zoneId),
            device = buildDevicePayload(settings)
        )
        val jsonBody = json.encodeToString(payload)
        val result = webhookClient.postJson(
            url = settings.credentials.webhookUrl,
            allowInsecureHttp = settings.allowInsecureHttp,
            deliveryId = syncId,
            customHeaders = settings.credentials.headers,
            jsonBody = jsonBody
        )

        return when (result) {
            is WebhookDeliveryResult.Success -> {
                val entry = DeliveryLogEntry(
                    id = syncId,
                    timestampMs = nowMs,
                    trigger = SyncTrigger.TEST,
                    success = true,
                    httpCode = result.httpCode,
                    durationMs = result.durationMs,
                    daysSent = 0,
                    message = "Test webhook succeeded (HTTP ${result.httpCode})."
                )
                settingsRepository.recordSyncOutcome(entry = entry)
                SyncOutcome.Success(entry = entry)
            }

            is WebhookDeliveryResult.RetryableFailure -> {
                val entry = DeliveryLogEntry(
                    id = syncId,
                    timestampMs = nowMs,
                    trigger = SyncTrigger.TEST,
                    success = false,
                    httpCode = result.httpCode,
                    durationMs = result.durationMs,
                    daysSent = 0,
                    message = result.summary
                )
                settingsRepository.recordSyncOutcome(entry = entry)
                SyncOutcome.Failure(entry = entry, shouldRetry = false)
            }

            is WebhookDeliveryResult.PermanentFailure -> {
                val entry = DeliveryLogEntry(
                    id = syncId,
                    timestampMs = nowMs,
                    trigger = SyncTrigger.TEST,
                    success = false,
                    httpCode = result.httpCode,
                    durationMs = result.durationMs,
                    daysSent = 0,
                    message = result.summary
                )
                settingsRepository.recordSyncOutcome(entry = entry)
                SyncOutcome.Failure(entry = entry, shouldRetry = false)
            }
        }
    }

    private suspend fun handlePermissionMissing(
        trigger: SyncTrigger,
        nowMs: Long
    ): SyncOutcome {
        val message = "Usage Access permission is not granted."
        if (trigger == SyncTrigger.SCHEDULED) {
            return SyncOutcome.Skipped(reason = message, shouldRetry = false)
        }
        val entry = DeliveryLogEntry(
            id = idGenerator(),
            timestampMs = nowMs,
            trigger = trigger,
            success = false,
            message = message
        )
        settingsRepository.recordSyncOutcome(entry = entry)
        return SyncOutcome.Failure(entry = entry, shouldRetry = false)
    }

    private fun validateConfigForDelivery(settings: AppSettings): String? {
        if (settings.credentialsCorrupted) {
            return "Saved credentials could not be decrypted. Reset and re-enter your webhook."
        }
        val url = settings.credentials.webhookUrl
        if (url.isBlank()) {
            return "Configure a webhook URL before syncing."
        }
        val validation = UrlValidator.validateWebhookUrl(url, settings.allowInsecureHttp)
        if (validation is ValidationResult.Invalid) {
            return validation.reason
        }
        return null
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

        internal fun computeCandidateDates(
            trigger: SyncTrigger,
            lastFinalizedDate: LocalDate?,
            earliestRetainedDate: LocalDate?,
            today: LocalDate
        ): List<LocalDate> {
            val yesterday = today.minusDays(1L)
            val maxRetentionStart = today.minusDays(MAX_HISTORY_PAST_DAYS)

            val pastDates: List<LocalDate> = when (trigger) {
                SyncTrigger.HISTORY -> {
                    if (earliestRetainedDate == null || earliestRetainedDate.isAfter(yesterday)) {
                        emptyList()
                    } else {
                        val start = maxDate(earliestRetainedDate, maxRetentionStart)
                        buildDateRange(start, yesterday)
                    }
                }

                SyncTrigger.MANUAL,
                SyncTrigger.SCHEDULED -> {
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
