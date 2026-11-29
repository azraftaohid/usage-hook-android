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
    SCHEDULED,
    MANUAL,
    HISTORY,
    TEST
}

@Serializable
data class CustomHeader(
    val name: String,
    val value: String
)

@Serializable
data class WebhookCredentials(
    val webhookUrl: String = "",
    val headers: List<CustomHeader> = emptyList()
)

@Serializable
data class DeliveryLogEntry(
    val id: String,
    val timestampMs: Long,
    val trigger: SyncTrigger,
    val success: Boolean,
    val httpCode: Int? = null,
    val durationMs: Long = 0L,
    val daysSent: Int = 0,
    val message: String = ""
)

data class AppSettings(
    val credentials: WebhookCredentials = WebhookCredentials(),
    val credentialsCorrupted: Boolean = false,
    val deviceId: String = "",
    val deviceLabel: String = "",
    val allowInsecureHttp: Boolean = false,
    val autoSyncEnabled: Boolean = false,
    val syncInterval: SyncInterval = SyncInterval.DEFAULT,
    val wifiOnly: Boolean = false,
    val lastFinalizedDate: String? = null,
    val lastSyncedAtMs: Long? = null,
    val deliveryLogs: List<DeliveryLogEntry> = emptyList()
)
