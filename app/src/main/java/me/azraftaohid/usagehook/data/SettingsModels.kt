package me.azraftaohid.usagehook.data

import kotlinx.serialization.Serializable

@Serializable
enum class SyncScheduleMode {
    INTERVAL,
    DAILY_TIMES
}

@Serializable
data class DailySyncTime(
    val hour: Int,
    val minute: Int
) : Comparable<DailySyncTime> {
    init {
        require(hour in 0..23) { "Hour must be in 0..23, got $hour" }
        require(minute in 0..59) { "Minute must be in 0..59, got $minute" }
    }

    val minutesOfDay: Int
        get() = hour * 60 + minute

    override fun compareTo(other: DailySyncTime): Int {
        return minutesOfDay.compareTo(other.minutesOfDay)
    }
}

data class SyncScheduleConfig(
    val mode: SyncScheduleMode = SyncScheduleMode.INTERVAL,
    val intervalMinutes: Long = DEFAULT_INTERVAL_MINUTES,
    val scheduledTimes: List<DailySyncTime> = emptyList()
) {
    val hasNoScheduledTimes: Boolean
        get() = mode == SyncScheduleMode.DAILY_TIMES && scheduledTimes.isEmpty()

    companion object {
        const val MIN_INTERVAL_MINUTES = 15L
        const val MAX_INTERVAL_MINUTES = 24L * 60L
        const val DEFAULT_INTERVAL_MINUTES = 60L
        val INTERVAL_PRESET_MINUTES = listOf(30L, 60L, 180L, 360L, 720L, 1440L)
        const val MAX_DAILY_SYNC_TIMES = 12
        const val MIN_DAILY_TIME_GAP_MINUTES = 15

        fun normalizeDailyTimes(times: List<DailySyncTime>): List<DailySyncTime> {
            return times.distinct().sorted()
        }
    }
}

@Serializable
enum class SyncTrigger {
    AUTO,
    MANUAL,
    TEST,
    BACKFILL
}

@Serializable
enum class DeliveryOutcome {
    SUCCESS,
    RETRYABLE_FAILURE,
    PERMANENT_FAILURE,
    USER_LOCKED
}

@Serializable
data class CustomHeader(
    val name: String,
    val value: String
)

@Serializable
data class WebhookSecret(
    val url: String,
    val headers: List<CustomHeader> = emptyList()
)

@Serializable
data class WebhookMetadata(
    val id: String,
    val name: String,
    val enabled: Boolean = true,
    val lastFinalizedDate: String? = null,
    val lastSyncedAtMs: Long? = null
)

data class WebhookEndpoint(
    val id: String,
    val name: String,
    val url: String,
    val headers: List<CustomHeader> = emptyList(),
    val enabled: Boolean = true,
    val lastFinalizedDate: String? = null,
    val lastSyncedAtMs: Long? = null
) {
    val isCleartextHttp: Boolean
        get() = UrlValidator.isCleartextHttp(url)
}

@Serializable
data class DeliveryLogEntry(
    val id: String,
    val timestampMs: Long,
    val webhookId: String? = null,
    val webhookName: String = "",
    val targetDates: List<String> = emptyList(),
    val trigger: SyncTrigger,
    val outcome: DeliveryOutcome,
    val httpCode: Int? = null,
    val durationMs: Long = 0L,
    val daysSent: Int = 0,
    val message: String = "",
    val hasPayload: Boolean = false,
    val payloadBytes: Int? = null
) {
    val isSuccess: Boolean
        get() = outcome == DeliveryOutcome.SUCCESS
}

data class AppSettings(
    val webhooks: List<WebhookEndpoint> = emptyList(),
    val credentialsCorrupted: Boolean = false,
    val deviceId: String = "",
    val deviceLabel: String = "",
    val autoSyncEnabled: Boolean = false,
    val scheduleConfig: SyncScheduleConfig = SyncScheduleConfig(),
    val wifiOnly: Boolean = false,
    val retainSentPayloads: Boolean = true,
    val deliveryLogs: List<DeliveryLogEntry> = emptyList()
)
