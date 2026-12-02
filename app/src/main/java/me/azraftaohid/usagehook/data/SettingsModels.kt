package me.azraftaohid.usagehook.data

import kotlinx.serialization.Serializable

@Serializable
enum class SyncInterval(val hours: Long, val label: String) {
    ONE_HOUR(1L, "1h"),
    THREE_HOURS(3L, "3h"),
    SIX_HOURS(6L, "6h"),
    TWELVE_HOURS(12L, "12h"),
    TWENTY_FOUR_HOURS(24L, "24h");

    companion object {
        val DEFAULT: SyncInterval = ONE_HOUR

        fun fromHours(hours: Long): SyncInterval {
            return entries.firstOrNull { it.hours == hours } ?: DEFAULT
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
    val syncInterval: SyncInterval = SyncInterval.DEFAULT,
    val wifiOnly: Boolean = false,
    val retainSentPayloads: Boolean = true,
    val deliveryLogs: List<DeliveryLogEntry> = emptyList()
)
