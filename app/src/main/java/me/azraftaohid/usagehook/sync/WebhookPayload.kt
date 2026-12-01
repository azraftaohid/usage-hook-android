package me.azraftaohid.usagehook.sync

import kotlinx.serialization.Serializable
import me.azraftaohid.usagehook.usage.AppUsageSummary
import me.azraftaohid.usagehook.usage.DailyUsageSnapshot
import me.azraftaohid.usagehook.usage.SnapshotDataSource
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId

@Serializable
data class DevicePayload(
    val id: String,
    val label: String,
    val androidSdk: Int,
    val appVersion: String
)

@Serializable
data class AppUsagePayload(
    val packageName: String,
    val appName: String,
    val foregroundMs: Long,
    val launchCount: Int,
    val lastUsedAt: String,
    val isLaunchable: Boolean
)

@Serializable
data class DayUsagePayload(
    val date: String,
    val windowStart: String,
    val windowEnd: String,
    val isFinal: Boolean,
    val totalScreenOnMs: Long,
    val totalAppForegroundMs: Long,
    val screenOnCount: Int,
    val unlockCount: Int,
    val apps: List<AppUsagePayload>,
    val dataSource: String = "events"
)

@Serializable
data class SyncPayload(
    val schemaVersion: Int = SCHEMA_VERSION,
    val event: String = EVENT_SYNC,
    val syncId: String,
    val trigger: String,
    val sentAt: String,
    val device: DevicePayload,
    val timezone: String,
    val days: List<DayUsagePayload>
) {
    companion object {
        const val SCHEMA_VERSION = 1
        const val EVENT_SYNC = "usage_hook.sync"
    }
}

@Serializable
data class TestPayload(
    val schemaVersion: Int = SCHEMA_VERSION,
    val event: String = EVENT_TEST,
    val syncId: String,
    val trigger: String = "TEST",
    val sentAt: String,
    val device: DevicePayload
) {
    companion object {
        const val SCHEMA_VERSION = 1
        const val EVENT_TEST = "usage_hook.test"
    }
}

internal fun formatIsoOffset(epochMs: Long, zoneId: ZoneId): String {
    return OffsetDateTime.ofInstant(Instant.ofEpochMilli(epochMs), zoneId).toString()
}

internal fun DailyUsageSnapshot.toWirePayload(zoneId: ZoneId): DayUsagePayload {
    return DayUsagePayload(
        date = date,
        windowStart = formatIsoOffset(windowStartMs, zoneId),
        windowEnd = formatIsoOffset(windowEndMs, zoneId),
        isFinal = isFinal,
        totalScreenOnMs = totalScreenOnMs,
        totalAppForegroundMs = totalAppForegroundMs,
        screenOnCount = screenOnCount,
        unlockCount = unlockCount,
        apps = apps.map { it.toWirePayload(zoneId) },
        dataSource = when (dataSource) {
            SnapshotDataSource.EVENTS -> "events"
            SnapshotDataSource.DAILY_STATS -> "daily_stats"
        }
    )
}

internal fun AppUsageSummary.toWirePayload(zoneId: ZoneId): AppUsagePayload {
    return AppUsagePayload(
        packageName = packageName,
        appName = appName,
        foregroundMs = foregroundMs,
        launchCount = launchCount,
        lastUsedAt = formatIsoOffset(lastUsedMs, zoneId),
        isLaunchable = isLaunchable
    )
}
