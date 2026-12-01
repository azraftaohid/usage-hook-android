package me.azraftaohid.usagehook.usage

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/**
 * Pure Kotlin aggregator with ZERO android.* imports.
 * Aggregates coarse Android INTERVAL_DAILY UsageStats buckets as a fallback for finalized
 * historical days whose raw UsageEvents have already been pruned by Android.
 */
object DailyUsageStatsAggregator {

    const val MIN_FOREGROUND_NOISE_MS = UsageEventAggregator.MIN_FOREGROUND_NOISE_MS
    internal val MAX_DAILY_BUCKET_DURATION_MS = TimeUnit.HOURS.toMillis(48)

    private class PackageAccumulator {
        var foregroundMs: Long = 0L
        var maxPositiveLastUsedMs: Long = 0L
        var maxBucketEndMs: Long = Long.MIN_VALUE
    }

    private fun buildExcludedPackages(defaultHomeLauncherPackage: String?): Set<String> = buildSet {
        addAll(UsageEventAggregator.ALWAYS_EXCLUDED_PACKAGES)
        if (!defaultHomeLauncherPackage.isNullOrBlank()) {
            add(defaultHomeLauncherPackage)
        }
    }

    /**
     * Maps a half-open daily bucket `[bucketStartMs, bucketEndMs)` to the local calendar date in
     * [zoneId] with the greatest time overlap. Returns null if the bucket is invalid or spans
     * longer than [MAX_DAILY_BUCKET_DURATION_MS].
     */
    internal fun resolveBucketDate(
        bucketStartMs: Long,
        bucketEndMs: Long,
        zoneId: ZoneId
    ): LocalDate? {
        if (bucketEndMs <= bucketStartMs) return null
        if (bucketEndMs - bucketStartMs > MAX_DAILY_BUCKET_DURATION_MS) return null

        val startDate = Instant.ofEpochMilli(bucketStartMs).atZone(zoneId).toLocalDate()
        val endInclusiveDate = Instant.ofEpochMilli(bucketEndMs - 1L).atZone(zoneId).toLocalDate()
        if (startDate == endInclusiveDate) return startDate

        var bestDate = startDate
        var bestOverlapMs = -1L
        var cursor = startDate
        while (!cursor.isAfter(endInclusiveDate)) {
            val dayStartMs = cursor.atStartOfDay(zoneId).toInstant().toEpochMilli()
            val dayEndMs = cursor.plusDays(1L).atStartOfDay(zoneId).toInstant().toEpochMilli()
            val overlapMs = minOf(bucketEndMs, dayEndMs) - maxOf(bucketStartMs, dayStartMs)
            if (overlapMs > bestOverlapMs) {
                bestOverlapMs = overlapMs
                bestDate = cursor
            }
            cursor = cursor.plusDays(1L)
        }
        return if (bestOverlapMs > 0L) bestDate else null
    }

    /**
     * Discovers all local calendar dates within `[minDate, maxDate]` that have at least one
     * non-excluded app meeting [MIN_FOREGROUND_NOISE_MS] after merging multiple buckets per
     * `(date, packageName)`, matching [aggregateFallbackDays] rules exactly.
     */
    fun findQualifyingDates(
        stats: List<RawDailyUsageStat>,
        minDate: LocalDate,
        maxDate: LocalDate,
        zoneId: ZoneId,
        defaultHomeLauncherPackage: String? = null
    ): Set<LocalDate> {
        if (stats.isEmpty() || minDate.isAfter(maxDate)) return emptySet()

        val excludedPackages = buildExcludedPackages(defaultHomeLauncherPackage)
        val foregroundByDateAndPkg = LinkedHashMap<LocalDate, LinkedHashMap<String, Long>>()

        for (stat in stats) {
            val pkg = stat.packageName
            if (pkg.isBlank() || pkg in excludedPackages) continue
            if (stat.bucketEndMs <= stat.bucketStartMs || stat.totalTimeInForegroundMs <= 0L) continue

            val mappedDate = resolveBucketDate(stat.bucketStartMs, stat.bucketEndMs, zoneId) ?: continue
            if (mappedDate.isBefore(minDate) || mappedDate.isAfter(maxDate)) continue

            val byPkg = foregroundByDateAndPkg.getOrPut(mappedDate) { LinkedHashMap() }
            byPkg[pkg] = (byPkg[pkg] ?: 0L) + stat.totalTimeInForegroundMs
        }

        val qualifyingDates = LinkedHashSet<LocalDate>()
        for ((date, byPkg) in foregroundByDateAndPkg) {
            if (byPkg.values.any { it >= MIN_FOREGROUND_NOISE_MS }) {
                qualifyingDates.add(date)
            }
        }
        return qualifyingDates
    }

    fun aggregateFallbackDays(
        stats: List<RawDailyUsageStat>,
        targetDates: Set<LocalDate>,
        zoneId: ZoneId,
        defaultHomeLauncherPackage: String? = null,
        metadataProvider: (String) -> ResolvedAppMetadata = { pkg ->
            ResolvedAppMetadata(appName = pkg, isLaunchable = false)
        }
    ): Map<LocalDate, DailyUsageSnapshot> {
        if (targetDates.isEmpty() || stats.isEmpty()) return emptyMap()

        val excludedPackages = buildExcludedPackages(defaultHomeLauncherPackage)

        val accumulatedByDate = LinkedHashMap<LocalDate, LinkedHashMap<String, PackageAccumulator>>()

        for (stat in stats) {
            val pkg = stat.packageName
            if (pkg.isBlank() || pkg in excludedPackages) continue
            if (stat.bucketEndMs <= stat.bucketStartMs || stat.totalTimeInForegroundMs <= 0L) continue

            val mappedDate = resolveBucketDate(stat.bucketStartMs, stat.bucketEndMs, zoneId) ?: continue
            if (mappedDate !in targetDates) continue

            val byPkg = accumulatedByDate.getOrPut(mappedDate) { LinkedHashMap() }
            val acc = byPkg.getOrPut(pkg) { PackageAccumulator() }
            acc.foregroundMs += stat.totalTimeInForegroundMs
            if (stat.lastTimeUsedMs > 0L && stat.lastTimeUsedMs > acc.maxPositiveLastUsedMs) {
                acc.maxPositiveLastUsedMs = stat.lastTimeUsedMs
            }
            if (stat.bucketEndMs > acc.maxBucketEndMs) {
                acc.maxBucketEndMs = stat.bucketEndMs
            }
        }

        val result = LinkedHashMap<LocalDate, DailyUsageSnapshot>()
        for (date in targetDates.sorted()) {
            val byPkg = accumulatedByDate[date] ?: continue
            val dayStartMs = date.atStartOfDay(zoneId).toInstant().toEpochMilli()
            val dayEndMs = date.plusDays(1L).atStartOfDay(zoneId).toInstant().toEpochMilli()

            val apps = byPkg.entries
                .asSequence()
                .filter { (pkg, acc) ->
                    pkg !in excludedPackages && acc.foregroundMs >= MIN_FOREGROUND_NOISE_MS
                }
                .map { (pkg, acc) ->
                    val metadata = metadataProvider(pkg)
                    val rawLastUsed = if (acc.maxPositiveLastUsedMs > 0L) {
                        acc.maxPositiveLastUsedMs
                    } else {
                        acc.maxBucketEndMs
                    }
                    val clampedLastUsedMs = if (dayEndMs > dayStartMs) {
                        rawLastUsed.coerceIn(dayStartMs, dayEndMs)
                    } else {
                        dayStartMs
                    }
                    AppUsageSummary(
                        packageName = pkg,
                        appName = metadata.appName.ifBlank { pkg },
                        foregroundMs = acc.foregroundMs,
                        launchCount = 0,
                        lastUsedMs = clampedLastUsedMs,
                        isLaunchable = metadata.isLaunchable
                    )
                }
                .sortedWith(
                    compareByDescending<AppUsageSummary> { it.foregroundMs }
                        .thenBy { it.packageName }
                )
                .toList()

            if (apps.isEmpty()) continue

            val totalAppForegroundMs = apps.sumOf { it.foregroundMs }
            result[date] = DailyUsageSnapshot(
                date = date.toString(),
                timezone = zoneId.id,
                windowStartMs = dayStartMs,
                windowEndMs = dayEndMs,
                isFinal = true,
                totalScreenOnMs = 0L,
                totalAppForegroundMs = totalAppForegroundMs,
                screenOnCount = 0,
                unlockCount = 0,
                hadObservedData = true,
                apps = apps,
                dataSource = SnapshotDataSource.DAILY_STATS
            )
        }

        return result
    }
}
