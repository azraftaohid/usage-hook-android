package me.azraftaohid.usagehook.usage

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.UserManager
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit

sealed interface UsageReadResult {
    data class Success(val snapshots: List<DailyUsageSnapshot>) : UsageReadResult
    data object UserLocked : UsageReadResult
    data object PermissionMissing : UsageReadResult
    data class Error(val message: String) : UsageReadResult
}

sealed interface RetentionProbeResult {
    data class Success(val earliestRetainedDate: LocalDate?) : RetentionProbeResult
    data object UserLocked : RetentionProbeResult
    data object PermissionMissing : RetentionProbeResult
    data class Error(val message: String) : RetentionProbeResult
}

sealed interface RawEventsExportResult {
    data class Success(val jsonContent: String, val eventCount: Int) : RawEventsExportResult
    data object UserLocked : RawEventsExportResult
    data object PermissionMissing : RawEventsExportResult
    data class Error(val message: String) : RawEventsExportResult
}

@Serializable
private data class DebugRawEventsDump(
    val exportedAtMs: Long,
    val windowStartMs: Long,
    val windowEndMs: Long,
    val eventCount: Int,
    val events: List<RawUsageEvent>
)

interface UsageDataSource {
    fun probeEarliestRetainedDate(
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): RetentionProbeResult

    fun readSnapshotsForDates(
        dates: List<LocalDate>,
        zoneId: ZoneId = ZoneId.systemDefault(),
        nowMs: Long = System.currentTimeMillis()
    ): UsageReadResult

    fun readRecentSnapshots(
        maxDays: Int = UsageStatsReader.DEFAULT_RECENT_DAYS,
        zoneId: ZoneId = ZoneId.systemDefault(),
        nowMs: Long = System.currentTimeMillis()
    ): UsageReadResult {
        val dates = UsageStatsReader.buildRecentDates(
            maxDays = maxDays,
            zoneId = zoneId,
            nowMs = nowMs
        )
        return when (val result = readSnapshotsForDates(dates, zoneId, nowMs)) {
            is UsageReadResult.Success -> UsageReadResult.Success(
                result.snapshots.dropWhile { it.isFinal && !it.hadObservedData }
            )
            else -> result
        }
    }

    fun readTodayTotalMs(
        zoneId: ZoneId = ZoneId.systemDefault(),
        nowMs: Long = System.currentTimeMillis()
    ): Long?

    fun readRawEventsForDebugExport(
        nowMs: Long = System.currentTimeMillis()
    ): RawEventsExportResult
}

class UsageStatsReader(
    context: Context,
    private val appMetadataResolver: AppMetadataResolver
) : UsageDataSource {
    private val appContext = context.applicationContext

    override fun probeEarliestRetainedDate(
        nowMs: Long,
        zoneId: ZoneId
    ): RetentionProbeResult {
        if (!isUserUnlocked()) {
            return RetentionProbeResult.UserLocked
        }
        if (!UsagePermissionHelper.hasUsageStatsPermission(appContext)) {
            return RetentionProbeResult.PermissionMissing
        }

        val usageStatsManager =
            appContext.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
                ?: return RetentionProbeResult.Error("UsageStatsManager service unavailable.")

        return try {
            val today = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
            val earliestAllowed = today.minusDays(MAX_RETENTION_DAYS)
            val probeStartMs = earliestAllowed
                .atStartOfDay(zoneId)
                .toInstant()
                .toEpochMilli()
                .coerceAtLeast(0L)
            val usageEvents = usageStatsManager.queryEvents(probeStartMs, nowMs)
                ?: return RetentionProbeResult.UserLocked

            var minTimestampMs = Long.MAX_VALUE
            val event = UsageEvents.Event()
            while (usageEvents.hasNextEvent()) {
                usageEvents.getNextEvent(event)
                if (mapEventType(event.eventType) == UsageEventType.OTHER) continue
                val ts = event.timeStamp
                if (ts in probeStartMs..nowMs && ts < minTimestampMs) {
                    minTimestampMs = ts
                }
            }

            if (minTimestampMs == Long.MAX_VALUE) {
                RetentionProbeResult.Success(earliestRetainedDate = null)
            } else {
                val observedDate = Instant.ofEpochMilli(minTimestampMs).atZone(zoneId).toLocalDate()
                val clampedDate = if (observedDate.isBefore(earliestAllowed)) {
                    earliestAllowed
                } else {
                    observedDate
                }
                RetentionProbeResult.Success(earliestRetainedDate = clampedDate)
            }
        } catch (_: SecurityException) {
            RetentionProbeResult.PermissionMissing
        } catch (e: Exception) {
            RetentionProbeResult.Error(e.message ?: "Failed to probe usage retention.")
        }
    }

    override fun readSnapshotsForDates(
        dates: List<LocalDate>,
        zoneId: ZoneId,
        nowMs: Long
    ): UsageReadResult {
        if (!isUserUnlocked()) {
            return UsageReadResult.UserLocked
        }
        if (!UsagePermissionHelper.hasUsageStatsPermission(appContext)) {
            return UsageReadResult.PermissionMissing
        }
        if (dates.isEmpty()) {
            return UsageReadResult.Success(emptyList())
        }

        val usageStatsManager =
            appContext.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
                ?: return UsageReadResult.Error("UsageStatsManager service unavailable.")

        return try {
            val sortedDates = dates.distinct().sorted()
            val today = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
            val runCache = appMetadataResolver.newRunCache()
            val defaultLauncher = runCache.defaultHomeLauncherPackage

            val firstDayStartMs = sortedDates.first()
                .atStartOfDay(zoneId)
                .toInstant()
                .toEpochMilli()
            val queryStartMs = (firstDayStartMs - LOOKBACK_WINDOW_MS).coerceAtLeast(0L)

            val lastDayNextMidnightMs = sortedDates.last()
                .plusDays(1)
                .atStartOfDay(zoneId)
                .toInstant()
                .toEpochMilli()
            val queryEndMs = minOf(lastDayNextMidnightMs, nowMs)

            val rawEvents = queryRawEvents(usageStatsManager, queryStartMs, queryEndMs)
                ?: return UsageReadResult.UserLocked

            val windows = sortedDates.map { date ->
                val dayStartMs = date.atStartOfDay(zoneId).toInstant().toEpochMilli()
                val nextMidnightMs = date.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
                val effectiveWindowEndMs = minOf(nextMidnightMs, nowMs)
                val isFinal = date.isBefore(today) && nextMidnightMs <= nowMs

                AggregationWindow(
                    date = date.toString(),
                    timezone = zoneId.id,
                    windowStartMs = dayStartMs,
                    windowEndMs = effectiveWindowEndMs,
                    isFinal = isFinal
                )
            }

            val snapshots = UsageEventAggregator.aggregateWindows(
                events = rawEvents,
                windows = windows,
                defaultHomeLauncherPackage = defaultLauncher,
                metadataProvider = { pkg -> runCache.resolve(pkg) }
            )

            UsageReadResult.Success(snapshots)
        } catch (_: SecurityException) {
            UsageReadResult.PermissionMissing
        } catch (e: Exception) {
            UsageReadResult.Error(e.message ?: "Failed to read usage events.")
        }
    }

    override fun readRecentSnapshots(
        maxDays: Int,
        zoneId: ZoneId,
        nowMs: Long
    ): UsageReadResult {
        val dates = buildRecentDates(
            maxDays = maxDays,
            zoneId = zoneId,
            nowMs = nowMs
        )
        return when (val result = readSnapshotsForDates(dates, zoneId, nowMs)) {
            is UsageReadResult.Success -> UsageReadResult.Success(
                result.snapshots.dropWhile { it.isFinal && !it.hadObservedData }
            )
            else -> result
        }
    }

    override fun readTodayTotalMs(
        zoneId: ZoneId,
        nowMs: Long
    ): Long? {
        val today = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
        return when (val result = readSnapshotsForDates(listOf(today), zoneId, nowMs)) {
            is UsageReadResult.Success -> result.snapshots.firstOrNull()?.totalAppForegroundMs ?: 0L
            else -> null
        }
    }

    override fun readRawEventsForDebugExport(
        nowMs: Long
    ): RawEventsExportResult {
        if (!isUserUnlocked()) {
            return RawEventsExportResult.UserLocked
        }
        if (!UsagePermissionHelper.hasUsageStatsPermission(appContext)) {
            return RawEventsExportResult.PermissionMissing
        }

        val usageStatsManager =
            appContext.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
                ?: return RawEventsExportResult.Error("UsageStatsManager service unavailable.")

        return try {
            val startMs = (nowMs - DEBUG_EXPORT_WINDOW_MS).coerceAtLeast(0L)
            val rawEvents = queryRawEvents(
                usageStatsManager = usageStatsManager,
                startMs = startMs,
                endMs = nowMs,
                includeOtherTypes = true
            ) ?: return RawEventsExportResult.UserLocked

            val prettyJson = Json {
                prettyPrint = true
                encodeDefaults = true
            }
            val dump = DebugRawEventsDump(
                exportedAtMs = nowMs,
                windowStartMs = startMs,
                windowEndMs = nowMs,
                eventCount = rawEvents.size,
                events = rawEvents
            )
            RawEventsExportResult.Success(
                jsonContent = prettyJson.encodeToString(dump),
                eventCount = rawEvents.size
            )
        } catch (_: SecurityException) {
            RawEventsExportResult.PermissionMissing
        } catch (e: Exception) {
            RawEventsExportResult.Error(e.message ?: "Failed to export raw usage events.")
        }
    }

    private fun isUserUnlocked(): Boolean {
        val userManager = appContext.getSystemService(Context.USER_SERVICE) as? UserManager
        return userManager?.isUserUnlocked == true
    }

    /**
     * Returns null if UsageStatsManager.queryEvents returns null (treated as UserLocked).
     */
    private fun queryRawEvents(
        usageStatsManager: UsageStatsManager,
        startMs: Long,
        endMs: Long,
        includeOtherTypes: Boolean = false
    ): List<RawUsageEvent>? {
        if (endMs <= startMs) return emptyList()
        val usageEvents = usageStatsManager.queryEvents(startMs, endMs) ?: return null
        val result = ArrayList<RawUsageEvent>(256)
        val event = UsageEvents.Event()
        while (usageEvents.hasNextEvent()) {
            usageEvents.getNextEvent(event)
            val mappedType = mapEventType(event.eventType)
            if (includeOtherTypes || mappedType != UsageEventType.OTHER) {
                result.add(
                    RawUsageEvent(
                        packageName = event.packageName.orEmpty(),
                        timestampMs = event.timeStamp,
                        type = mappedType,
                        className = event.className,
                        // UsageEvents.Event.getInstanceId() is @SystemApi (not in the public Android SDK),
                        // so UsageStatsReader passes 0 and UsageEventAggregator falls back to (packageName, className).
                        instanceId = 0
                    )
                )
            }
        }
        return result
    }

    private fun mapEventType(eventType: Int): UsageEventType {
        return when (eventType) {
            UsageEvents.Event.ACTIVITY_RESUMED -> UsageEventType.ACTIVITY_RESUMED
            UsageEvents.Event.ACTIVITY_PAUSED -> UsageEventType.ACTIVITY_PAUSED
            UsageEvents.Event.ACTIVITY_STOPPED -> UsageEventType.ACTIVITY_STOPPED
            UsageEvents.Event.SCREEN_INTERACTIVE -> UsageEventType.SCREEN_INTERACTIVE
            UsageEvents.Event.SCREEN_NON_INTERACTIVE -> UsageEventType.SCREEN_NON_INTERACTIVE
            UsageEvents.Event.KEYGUARD_SHOWN -> UsageEventType.KEYGUARD_SHOWN
            UsageEvents.Event.KEYGUARD_HIDDEN -> UsageEventType.KEYGUARD_HIDDEN
            UsageEvents.Event.DEVICE_SHUTDOWN -> UsageEventType.DEVICE_SHUTDOWN
            UsageEvents.Event.DEVICE_STARTUP -> UsageEventType.DEVICE_STARTUP
            else -> UsageEventType.OTHER
        }
    }

    companion object {
        const val MAX_RETENTION_DAYS = 7L
        const val DEFAULT_RECENT_DAYS = 7
        internal val LOOKBACK_WINDOW_MS = TimeUnit.HOURS.toMillis(2)
        private val DEBUG_EXPORT_WINDOW_MS = TimeUnit.HOURS.toMillis(48)

        internal fun buildRecentDates(
            maxDays: Int = DEFAULT_RECENT_DAYS,
            zoneId: ZoneId = ZoneId.systemDefault(),
            nowMs: Long = System.currentTimeMillis()
        ): List<LocalDate> {
            if (maxDays <= 0) return emptyList()
            val dayCount = maxDays.coerceAtMost(MAX_RETENTION_DAYS.toInt())
            val today = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
            return (dayCount - 1 downTo 0).map { offset -> today.minusDays(offset.toLong()) }
        }
    }
}
