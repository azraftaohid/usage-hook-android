package me.azraftaohid.usagehook.usage

import android.app.usage.UsageEvents
import android.app.usage.UsageStats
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
    data class Success(
        val earliestRetainedDate: LocalDate?,
        val earliestEventDate: LocalDate? = earliestRetainedDate,
        val earliestDailyStatsDate: LocalDate? = null,
        val observedEventDates: Set<LocalDate>? = null,
        val observedDailyStatsDates: Set<LocalDate>? = null
    ) : RetentionProbeResult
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
        nowMs: Long = System.currentTimeMillis(),
        earliestEventDate: LocalDate? = null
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
            val earliestAllowed = today.minusDays(MAX_HISTORY_LOOKBACK_DAYS)
            val probeStartMs = earliestAllowed
                .atStartOfDay(zoneId)
                .toInstant()
                .toEpochMilli()
                .coerceAtLeast(0L)
            val minDailyBucketStartMs = (probeStartMs - DAILY_STATS_START_TOLERANCE_MS).coerceAtLeast(0L)

            val runCache = appMetadataResolver.newRunCache()

            // 1. Lightweight IPC: probe coarse INTERVAL_DAILY buckets across the full lookback span.
            val dailyStats = usageStatsManager.queryUsageStats(
                UsageStatsManager.INTERVAL_DAILY,
                minDailyBucketStartMs,
                nowMs
            ) ?: return RetentionProbeResult.UserLocked

            val dailyStatsDates = DailyUsageStatsAggregator.findQualifyingDates(
                stats = toRawDailyUsageStats(dailyStats),
                minDate = earliestAllowed,
                maxDate = today,
                zoneId = zoneId,
                defaultHomeLauncherPackage = runCache.defaultHomeLauncherPackage
            )
            val earliestDailyStatsDate = dailyStatsDates.minOrNull()

            // 2. Binder-safe backward probing of raw UsageEvents in bounded 7-day chunks.
            val eventDates = LinkedHashSet<LocalDate>()
            var consecutiveEmptyChunks = 0
            var chunkEndDate = today
            val event = UsageEvents.Event()
            var cachedDay: LocalDate? = null
            var cachedDayStartMs = Long.MIN_VALUE
            var cachedDayEndMs = Long.MIN_VALUE

            while (!chunkEndDate.isBefore(earliestAllowed)) {
                val candidateStart = chunkEndDate.minusDays(EVENT_QUERY_CHUNK_DAYS - 1L)
                val chunkStartDate = if (candidateStart.isBefore(earliestAllowed)) {
                    earliestAllowed
                } else {
                    candidateStart
                }
                val chunkStartMs = chunkStartDate
                    .atStartOfDay(zoneId)
                    .toInstant()
                    .toEpochMilli()
                    .coerceAtLeast(probeStartMs)
                val chunkEndMs = if (chunkEndDate == today) {
                    nowMs
                } else {
                    minOf(
                        chunkEndDate.plusDays(1L).atStartOfDay(zoneId).toInstant().toEpochMilli(),
                        nowMs
                    )
                }

                if (chunkEndMs > chunkStartMs) {
                    val usageEvents = usageStatsManager.queryEvents(chunkStartMs, chunkEndMs)
                        ?: return RetentionProbeResult.UserLocked

                    var chunkFoundQualifyingEvent = false
                    while (usageEvents.hasNextEvent()) {
                        usageEvents.getNextEvent(event)
                        if (mapEventType(event.eventType) == UsageEventType.OTHER) continue
                        val ts = event.timeStamp
                        if (ts < chunkStartMs || ts >= chunkEndMs) continue

                        var observedDate = cachedDay
                        if (observedDate == null || ts < cachedDayStartMs || ts >= cachedDayEndMs) {
                            val resolved = Instant.ofEpochMilli(ts).atZone(zoneId).toLocalDate()
                            cachedDay = resolved
                            cachedDayStartMs = resolved.atStartOfDay(zoneId).toInstant().toEpochMilli()
                            cachedDayEndMs = resolved.plusDays(1L).atStartOfDay(zoneId).toInstant().toEpochMilli()
                            observedDate = resolved
                        }
                        if (!observedDate.isBefore(earliestAllowed) && !observedDate.isAfter(today)) {
                            eventDates.add(observedDate)
                            chunkFoundQualifyingEvent = true
                        }
                    }

                    if (chunkFoundQualifyingEvent) {
                        consecutiveEmptyChunks = 0
                    } else {
                        val chunkHasDailyStats = dailyStatsDates.any { date ->
                            !date.isBefore(chunkStartDate) && !date.isAfter(chunkEndDate)
                        }
                        if (chunkHasDailyStats) {
                            break
                        }
                        consecutiveEmptyChunks++
                        if (consecutiveEmptyChunks >= MAX_CONSECUTIVE_EMPTY_PROBE_CHUNKS) {
                            break
                        }
                    }
                }

                if (!chunkStartDate.isAfter(earliestAllowed)) break
                chunkEndDate = chunkStartDate.minusDays(1L)
            }

            val observedEventDates = eventDates.toSet()
            val earliestEventDate = observedEventDates.minOrNull()
            val earliestRetainedDate = minDateOrNull(earliestEventDate, earliestDailyStatsDate)
            RetentionProbeResult.Success(
                earliestRetainedDate = earliestRetainedDate,
                earliestEventDate = earliestEventDate,
                earliestDailyStatsDate = earliestDailyStatsDate,
                observedEventDates = observedEventDates,
                observedDailyStatsDates = dailyStatsDates
            )
        } catch (_: SecurityException) {
            RetentionProbeResult.PermissionMissing
        } catch (e: Exception) {
            RetentionProbeResult.Error(e.message ?: "Failed to probe usage retention.")
        }
    }

    override fun readSnapshotsForDates(
        dates: List<LocalDate>,
        zoneId: ZoneId,
        nowMs: Long,
        earliestEventDate: LocalDate?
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
            val metadataProvider: (String) -> ResolvedAppMetadata = { pkg -> runCache.resolve(pkg) }

            val snapshotsByDate = LinkedHashMap<LocalDate, DailyUsageSnapshot>(sortedDates.size)
            val eventQueryDates = ArrayList<LocalDate>(sortedDates.size)

            for (date in sortedDates) {
                val dayStartMs = date.atStartOfDay(zoneId).toInstant().toEpochMilli()
                val nextMidnightMs = date.plusDays(1L).atStartOfDay(zoneId).toInstant().toEpochMilli()
                val isFinal = date.isBefore(today) && nextMidnightMs <= nowMs
                if (earliestEventDate != null && date.isBefore(earliestEventDate) && isFinal) {
                    snapshotsByDate[date] = DailyUsageSnapshot(
                        date = date.toString(),
                        timezone = zoneId.id,
                        windowStartMs = dayStartMs,
                        windowEndMs = minOf(nextMidnightMs, nowMs),
                        isFinal = true,
                        totalScreenOnMs = 0L,
                        totalAppForegroundMs = 0L,
                        screenOnCount = 0,
                        unlockCount = 0,
                        hadObservedData = false,
                        apps = emptyList()
                    )
                } else {
                    eventQueryDates.add(date)
                }
            }

            val dateChunks = partitionDateChunks(eventQueryDates, EVENT_QUERY_CHUNK_DAYS)

            for (chunk in dateChunks) {
                val chunkFirstStartMs = chunk.first()
                    .atStartOfDay(zoneId)
                    .toInstant()
                    .toEpochMilli()
                val queryStartMs = (chunkFirstStartMs - LOOKBACK_WINDOW_MS).coerceAtLeast(0L)

                val chunkLastNextMidnightMs = chunk.last()
                    .plusDays(1L)
                    .atStartOfDay(zoneId)
                    .toInstant()
                    .toEpochMilli()
                val queryEndMs = minOf(chunkLastNextMidnightMs, nowMs)

                val rawEvents = queryRawEvents(usageStatsManager, queryStartMs, queryEndMs)
                    ?: return UsageReadResult.UserLocked

                val windows = chunk.map { date ->
                    val dayStartMs = date.atStartOfDay(zoneId).toInstant().toEpochMilli()
                    val nextMidnightMs = date.plusDays(1L).atStartOfDay(zoneId).toInstant().toEpochMilli()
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

                val chunkSnapshots = UsageEventAggregator.aggregateWindows(
                    events = rawEvents,
                    windows = windows,
                    defaultHomeLauncherPackage = defaultLauncher,
                    metadataProvider = metadataProvider
                )
                chunk.forEachIndexed { idx, date ->
                    snapshotsByDate[date] = chunkSnapshots[idx]
                }
            }

            // Fill finalized past days missing raw events from INTERVAL_DAILY fallback buckets.
            val missingPastDates = sortedDates.filter { date ->
                val snapshot = snapshotsByDate[date]
                snapshot != null && snapshot.isFinal && !snapshot.hadObservedData
            }
            if (missingPastDates.isNotEmpty()) {
                val rawMissingStartMs = missingPastDates.first()
                    .atStartOfDay(zoneId)
                    .toInstant()
                    .toEpochMilli()
                val rawMissingEndMs = missingPastDates.last()
                    .plusDays(1L)
                    .atStartOfDay(zoneId)
                    .toInstant()
                    .toEpochMilli()
                val missingStartMs = (rawMissingStartMs - DAILY_STATS_START_TOLERANCE_MS).coerceAtLeast(0L)
                val missingEndMs = (rawMissingEndMs + DAILY_STATS_START_TOLERANCE_MS).coerceAtMost(nowMs)
                if (missingEndMs > missingStartMs) {
                    val dailyStats = usageStatsManager.queryUsageStats(
                        UsageStatsManager.INTERVAL_DAILY,
                        missingStartMs,
                        missingEndMs
                    ) ?: return UsageReadResult.UserLocked

                    val rawDailyStats = toRawDailyUsageStats(dailyStats)

                    val fallbackByDate = DailyUsageStatsAggregator.aggregateFallbackDays(
                        stats = rawDailyStats,
                        targetDates = missingPastDates.toSet(),
                        zoneId = zoneId,
                        defaultHomeLauncherPackage = defaultLauncher,
                        metadataProvider = metadataProvider
                    )
                    for ((date, fallbackSnapshot) in fallbackByDate) {
                        if (snapshotsByDate[date]?.hadObservedData != true) {
                            snapshotsByDate[date] = fallbackSnapshot
                        }
                    }
                }
            }

            UsageReadResult.Success(sortedDates.mapNotNull { snapshotsByDate[it] })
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

    private fun toRawDailyUsageStats(dailyStats: List<UsageStats>): List<RawDailyUsageStat> {
        return dailyStats.map { stat ->
            RawDailyUsageStat(
                packageName = stat.packageName.orEmpty(),
                bucketStartMs = stat.firstTimeStamp,
                bucketEndMs = stat.lastTimeStamp,
                totalTimeInForegroundMs = stat.totalTimeInForeground,
                lastTimeUsedMs = stat.lastTimeUsed
            )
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
        const val MAX_HISTORY_LOOKBACK_DAYS = 365L
        const val EVENT_QUERY_CHUNK_DAYS = 7L
        const val DEFAULT_RECENT_DAYS = 7
        internal val LOOKBACK_WINDOW_MS = TimeUnit.HOURS.toMillis(2)
        private const val MAX_CONSECUTIVE_EMPTY_PROBE_CHUNKS = 2
        private val DAILY_STATS_START_TOLERANCE_MS = TimeUnit.DAYS.toMillis(1)
        private val DEBUG_EXPORT_WINDOW_MS = TimeUnit.HOURS.toMillis(48)

        internal fun buildRecentDates(
            maxDays: Int = DEFAULT_RECENT_DAYS,
            zoneId: ZoneId = ZoneId.systemDefault(),
            nowMs: Long = System.currentTimeMillis()
        ): List<LocalDate> {
            if (maxDays <= 0) return emptyList()
            val dayCount = maxDays.coerceAtMost(DEFAULT_RECENT_DAYS)
            val today = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
            return (dayCount - 1 downTo 0).map { offset -> today.minusDays(offset.toLong()) }
        }

        /**
         * Partitions chronologically sorted dates into contiguous chunks of at most [maxChunkDays]
         * days so each UsageStatsManager.queryEvents IPC stays bounded and Binder-safe.
         */
        internal fun partitionDateChunks(
            sortedDates: List<LocalDate>,
            maxChunkDays: Long = EVENT_QUERY_CHUNK_DAYS
        ): List<List<LocalDate>> {
            if (sortedDates.isEmpty()) return emptyList()
            require(maxChunkDays > 0L) { "maxChunkDays must be positive." }

            val chunks = mutableListOf<List<LocalDate>>()
            var currentChunk = mutableListOf<LocalDate>()

            for (date in sortedDates) {
                if (currentChunk.isEmpty()) {
                    currentChunk.add(date)
                } else {
                    val prev = currentChunk.last()
                    val isContiguous = date == prev.plusDays(1L)
                    if (isContiguous && currentChunk.size < maxChunkDays.toInt()) {
                        currentChunk.add(date)
                    } else {
                        chunks.add(currentChunk)
                        currentChunk = mutableListOf(date)
                    }
                }
            }
            if (currentChunk.isNotEmpty()) {
                chunks.add(currentChunk)
            }
            return chunks
        }

        private fun minDateOrNull(a: LocalDate?, b: LocalDate?): LocalDate? = when {
            a == null -> b
            b == null -> a
            a.isBefore(b) -> a
            else -> b
        }
    }
}
