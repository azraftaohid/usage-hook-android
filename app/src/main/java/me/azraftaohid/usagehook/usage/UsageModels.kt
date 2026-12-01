package me.azraftaohid.usagehook.usage

import kotlinx.serialization.Serializable

@Serializable
enum class UsageEventType {
    ACTIVITY_RESUMED,
    ACTIVITY_PAUSED,
    ACTIVITY_STOPPED,
    SCREEN_INTERACTIVE,
    SCREEN_NON_INTERACTIVE,
    KEYGUARD_SHOWN,
    KEYGUARD_HIDDEN,
    DEVICE_SHUTDOWN,
    DEVICE_STARTUP,
    OTHER
}

@Serializable
data class RawUsageEvent(
    val packageName: String,
    val timestampMs: Long,
    val type: UsageEventType,
    val className: String? = null,
    val instanceId: Int = 0
)

data class AggregationWindow(
    val date: String,
    val timezone: String,
    val windowStartMs: Long,
    val windowEndMs: Long,
    val isFinal: Boolean
)

data class ResolvedAppMetadata(
    val appName: String,
    val isLaunchable: Boolean
)

@Serializable
data class AppUsageSummary(
    val packageName: String,
    val appName: String,
    val foregroundMs: Long,
    val launchCount: Int,
    val lastUsedMs: Long,
    val isLaunchable: Boolean
)

@Serializable
enum class SnapshotDataSource {
    EVENTS,
    DAILY_STATS
}

data class RawDailyUsageStat(
    val packageName: String,
    val bucketStartMs: Long,
    val bucketEndMs: Long,
    val totalTimeInForegroundMs: Long,
    val lastTimeUsedMs: Long
)

@Serializable
data class DailyUsageSnapshot(
    val date: String,
    val timezone: String,
    val windowStartMs: Long,
    val windowEndMs: Long,
    val isFinal: Boolean,
    val totalScreenOnMs: Long,
    val totalAppForegroundMs: Long,
    val screenOnCount: Int,
    val unlockCount: Int,
    val hadObservedData: Boolean,
    val apps: List<AppUsageSummary>,
    val dataSource: SnapshotDataSource = SnapshotDataSource.EVENTS
)
