package me.azraftaohid.usagehook.usage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit

class DailyUsageStatsAggregatorTest {

    @Test
    fun `maps daily buckets to local date with greatest overlap across timezone offsets and DST`() {
        // UTC daily bucket [2026-11-10T00:00Z, 2026-11-11T00:00Z)
        val utcBucketStart = Instant.parse("2026-11-10T00:00:00Z").toEpochMilli()
        val utcBucketEnd = Instant.parse("2026-11-11T00:00:00Z").toEpochMilli()

        // America/New_York (UTC-5 in Nov): 5h on Nov 9 (19:00..24:00), 19h on Nov 10 (00:00..19:00) -> Nov 10
        assertEquals(
            LocalDate.of(2026, 11, 10),
            DailyUsageStatsAggregator.resolveBucketDate(
                bucketStartMs = utcBucketStart,
                bucketEndMs = utcBucketEnd,
                zoneId = ZoneId.of("America/New_York")
            )
        )

        // Pacific/Auckland (UTC+13 NZDT in Nov): 11h on Nov 10 (13:00..24:00), 13h on Nov 11 (00:00..13:00) -> Nov 11
        assertEquals(
            LocalDate.of(2026, 11, 11),
            DailyUsageStatsAggregator.resolveBucketDate(
                bucketStartMs = utcBucketStart,
                bucketEndMs = utcBucketEnd,
                zoneId = ZoneId.of("Pacific/Auckland")
            )
        )

        // Invalid inverted / zero-length buckets return null
        assertNull(
            DailyUsageStatsAggregator.resolveBucketDate(
                bucketStartMs = utcBucketEnd,
                bucketEndMs = utcBucketStart,
                zoneId = ZoneId.of("UTC")
            )
        )
        assertNull(
            DailyUsageStatsAggregator.resolveBucketDate(
                bucketStartMs = utcBucketStart,
                bucketEndMs = utcBucketStart,
                zoneId = ZoneId.of("UTC")
            )
        )

        // Corrupt multi-day buckets (> 48h) return null; exactly 48h is accepted
        val fortyEightHoursMs = TimeUnit.HOURS.toMillis(48)
        assertEquals(
            LocalDate.of(2026, 11, 10),
            DailyUsageStatsAggregator.resolveBucketDate(
                bucketStartMs = utcBucketStart,
                bucketEndMs = utcBucketStart + fortyEightHoursMs,
                zoneId = ZoneId.of("UTC")
            )
        )
        assertNull(
            DailyUsageStatsAggregator.resolveBucketDate(
                bucketStartMs = utcBucketStart,
                bucketEndMs = utcBucketStart + fortyEightHoursMs + 1L,
                zoneId = ZoneId.of("UTC")
            )
        )
        assertNull(
            DailyUsageStatsAggregator.resolveBucketDate(
                bucketStartMs = utcBucketStart,
                bucketEndMs = utcBucketStart + TimeUnit.DAYS.toMillis(10),
                zoneId = ZoneId.of("UTC")
            )
        )
    }

    @Test
    fun `findQualifyingDates merges split buckets per package and matches aggregateFallbackDays filtering`() {
        val zone = ZoneId.of("UTC")
        val mergedDay = LocalDate.of(2026, 11, 10)
        val noiseOnlyDay = LocalDate.of(2026, 11, 11)
        val excludedOnlyDay = LocalDate.of(2026, 11, 12)
        val corruptMultiDay = LocalDate.of(2026, 11, 13)
        val outOfRangeDay = LocalDate.of(2026, 11, 15)

        fun dayBounds(d: LocalDate): Pair<Long, Long> =
            d.atStartOfDay(zone).toInstant().toEpochMilli() to
                d.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()

        val (d10Start, d10End) = dayBounds(mergedDay)
        val (d11Start, d11End) = dayBounds(noiseOnlyDay)
        val (d12Start, d12End) = dayBounds(excludedOnlyDay)
        val (d13Start, _) = dayBounds(corruptMultiDay)
        val (d15Start, d15End) = dayBounds(outOfRangeDay)

        val stats = listOf(
            // Two 600ms buckets for the same app on Nov 10 -> 1200ms >= 1000ms -> qualifies
            RawDailyUsageStat("com.app.split", d10Start, d10Start + 3_600_000L, 600L, d10Start + 1_000L),
            RawDailyUsageStat("com.app.split", d10Start + 3_600_000L, d10End, 600L, d10Start + 5_000L),
            // Two different apps with 600ms each on Nov 11 -> neither reaches 1000ms -> does NOT qualify
            RawDailyUsageStat("com.app.one", d11Start, d11End, 600L, d11End),
            RawDailyUsageStat("com.app.two", d11Start, d11End, 600L, d11End),
            // Excluded system / launcher packages on Nov 12 -> does NOT qualify
            RawDailyUsageStat("android", d12Start, d12End, 60_000L, d12End),
            RawDailyUsageStat("com.android.systemui", d12Start, d12End, 60_000L, d12End),
            RawDailyUsageStat("com.app.launcher", d12Start, d12End, 60_000L, d12End),
            // Corrupt >48h bucket on Nov 13 -> rejected
            RawDailyUsageStat("com.app.corrupt", d13Start, d13Start + TimeUnit.HOURS.toMillis(72), 60_000L, d13Start + 60_000L),
            // Outside maxDate bound (Nov 15) -> excluded
            RawDailyUsageStat("com.app.future", d15Start, d15End, 60_000L, d15End)
        )

        val qualifyingDates = DailyUsageStatsAggregator.findQualifyingDates(
            stats = stats,
            minDate = LocalDate.of(2026, 11, 10),
            maxDate = LocalDate.of(2026, 11, 14),
            zoneId = zone,
            defaultHomeLauncherPackage = "com.app.launcher"
        )

        assertEquals(setOf(mergedDay), qualifyingDates)

        val aggregated = DailyUsageStatsAggregator.aggregateFallbackDays(
            stats = stats,
            targetDates = setOf(mergedDay, noiseOnlyDay, excludedOnlyDay, corruptMultiDay),
            zoneId = zone,
            defaultHomeLauncherPackage = "com.app.launcher"
        )
        assertEquals(aggregated.keys, qualifyingDates)
    }

    @Test
    fun `merges multiple buckets for the same local date, sums foregroundMs, and clamps lastUsedMs`() {
        val zone = ZoneId.of("America/New_York")
        val targetDate = LocalDate.of(2026, 11, 10)
        val dayStartMs = targetDate.atStartOfDay(zone).toInstant().toEpochMilli()
        val dayEndMs = targetDate.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()

        // Two buckets whose majority overlap falls on 2026-11-10
        val bucket1Start = Instant.parse("2026-11-10T00:00:00Z").toEpochMilli()
        val bucket1End = Instant.parse("2026-11-10T18:00:00Z").toEpochMilli()
        val bucket2Start = Instant.parse("2026-11-10T18:00:00Z").toEpochMilli()
        val bucket2End = Instant.parse("2026-11-11T04:00:00Z").toEpochMilli()

        val stats = listOf(
            // App A split across 2 buckets with valid lastTimeUsedMs
            RawDailyUsageStat(
                packageName = "com.app.alpha",
                bucketStartMs = bucket1Start,
                bucketEndMs = bucket1End,
                totalTimeInForegroundMs = 12_000L,
                lastTimeUsedMs = dayStartMs + 60_000L
            ),
            RawDailyUsageStat(
                packageName = "com.app.alpha",
                bucketStartMs = bucket2Start,
                bucketEndMs = bucket2End,
                totalTimeInForegroundMs = 8_000L,
                lastTimeUsedMs = dayStartMs + 300_000L
            ),
            // App B has lastTimeUsedMs past windowEndMs -> clamped to dayEndMs
            RawDailyUsageStat(
                packageName = "com.app.beta",
                bucketStartMs = bucket1Start,
                bucketEndMs = bucket2End,
                totalTimeInForegroundMs = 5_000L,
                lastTimeUsedMs = dayEndMs + TimeUnit.HOURS.toMillis(2)
            ),
            // App C has lastTimeUsedMs = 0 -> falls back to clamped bucketEndMs
            RawDailyUsageStat(
                packageName = "com.app.gamma",
                bucketStartMs = bucket1Start,
                bucketEndMs = bucket1End,
                totalTimeInForegroundMs = 3_000L,
                lastTimeUsedMs = 0L
            ),
            // Invalid buckets ignored
            RawDailyUsageStat(
                packageName = "com.app.alpha",
                bucketStartMs = bucket1End,
                bucketEndMs = bucket1Start,
                totalTimeInForegroundMs = 999_999L,
                lastTimeUsedMs = dayStartMs
            ),
            RawDailyUsageStat(
                packageName = "com.app.zero",
                bucketStartMs = bucket1Start,
                bucketEndMs = bucket1End,
                totalTimeInForegroundMs = 0L,
                lastTimeUsedMs = dayStartMs
            )
        )

        val result = DailyUsageStatsAggregator.aggregateFallbackDays(
            stats = stats,
            targetDates = setOf(targetDate),
            zoneId = zone,
            metadataProvider = { pkg ->
                when (pkg) {
                    "com.app.alpha" -> ResolvedAppMetadata("Alpha", isLaunchable = true)
                    "com.app.beta" -> ResolvedAppMetadata("Beta", isLaunchable = true)
                    else -> ResolvedAppMetadata("", isLaunchable = false)
                }
            }
        )

        assertEquals(setOf(targetDate), result.keys)
        val snapshot = result.getValue(targetDate)
        assertEquals(targetDate.toString(), snapshot.date)
        assertEquals(zone.id, snapshot.timezone)
        assertEquals(dayStartMs, snapshot.windowStartMs)
        assertEquals(dayEndMs, snapshot.windowEndMs)
        assertTrue(snapshot.isFinal)
        assertTrue(snapshot.hadObservedData)
        assertEquals(SnapshotDataSource.DAILY_STATS, snapshot.dataSource)
        assertEquals(0L, snapshot.totalScreenOnMs)
        assertEquals(0, snapshot.screenOnCount)
        assertEquals(0, snapshot.unlockCount)
        assertEquals(28_000L, snapshot.totalAppForegroundMs)
        assertEquals(snapshot.apps.sumOf { it.foregroundMs }, snapshot.totalAppForegroundMs)

        assertEquals(3, snapshot.apps.size)
        assertEquals(
            AppUsageSummary(
                packageName = "com.app.alpha",
                appName = "Alpha",
                foregroundMs = 20_000L,
                launchCount = 0,
                lastUsedMs = dayStartMs + 300_000L,
                isLaunchable = true
            ),
            snapshot.apps[0]
        )
        assertEquals(
            AppUsageSummary(
                packageName = "com.app.beta",
                appName = "Beta",
                foregroundMs = 5_000L,
                launchCount = 0,
                lastUsedMs = dayEndMs,
                isLaunchable = true
            ),
            snapshot.apps[1]
        )
        assertEquals(
            AppUsageSummary(
                packageName = "com.app.gamma",
                appName = "com.app.gamma",
                foregroundMs = 3_000L,
                launchCount = 0,
                lastUsedMs = bucket1End,
                isLaunchable = false
            ),
            snapshot.apps[2]
        )
    }

    @Test
    fun `excludes system packages, launcher, and sub-1000ms noise while guaranteeing post-filter sum and sort order`() {
        val zone = ZoneId.of("UTC")
        val day = LocalDate.of(2026, 11, 15)
        val startMs = day.atStartOfDay(zone).toInstant().toEpochMilli()
        val endMs = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()

        val stats = listOf(
            RawDailyUsageStat("android", startMs, endMs, 60_000L, endMs),
            RawDailyUsageStat("com.android.systemui", startMs, endMs, 45_000L, endMs),
            RawDailyUsageStat("com.google.android.apps.nexuslauncher", startMs, endMs, 30_000L, endMs),
            // 999ms noise -> dropped
            RawDailyUsageStat("com.app.noise", startMs, endMs, 999L, endMs),
            // Two 600ms buckets for same package -> merged to 1200ms -> kept
            RawDailyUsageStat("com.app.merged", startMs, startMs + 10_000L, 600L, startMs + 5_000L),
            RawDailyUsageStat("com.app.merged", startMs + 10_000L, endMs, 600L, startMs + 15_000L),
            // Tied foregroundMs -> sorted alphabetically by packageName
            RawDailyUsageStat("com.app.zeta", startMs, endMs, 5_000L, endMs),
            RawDailyUsageStat("com.app.alpha", startMs, endMs, 5_000L, endMs),
            // Exactly 1000ms threshold -> kept
            RawDailyUsageStat("com.app.threshold", startMs, endMs, 1_000L, endMs)
        )

        val result = DailyUsageStatsAggregator.aggregateFallbackDays(
            stats = stats,
            targetDates = setOf(day),
            zoneId = zone,
            defaultHomeLauncherPackage = "com.google.android.apps.nexuslauncher"
        )

        val snapshot = result.getValue(day)
        assertEquals(
            listOf("com.app.alpha", "com.app.zeta", "com.app.merged", "com.app.threshold"),
            snapshot.apps.map { it.packageName }
        )
        assertEquals(12_200L, snapshot.totalAppForegroundMs)
        assertEquals(snapshot.apps.sumOf { it.foregroundMs }, snapshot.totalAppForegroundMs)
        assertTrue(snapshot.apps.all { it.launchCount == 0 })
    }

    @Test
    fun `zero-overwrite protection omits target dates with no qualifying apps and ignores non-target dates`() {
        val zone = ZoneId.of("UTC")
        val excludedOnlyDay = LocalDate.of(2026, 11, 10)
        val emptyDay = LocalDate.of(2026, 11, 11)
        val validDay = LocalDate.of(2026, 11, 12)
        val nonTargetDay = LocalDate.of(2026, 11, 13)

        fun dayRange(d: LocalDate): Pair<Long, Long> =
            d.atStartOfDay(zone).toInstant().toEpochMilli() to
                d.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()

        val (d10Start, d10End) = dayRange(excludedOnlyDay)
        val (d12Start, d12End) = dayRange(validDay)
        val (d13Start, d13End) = dayRange(nonTargetDay)

        val stats = listOf(
            RawDailyUsageStat("com.android.systemui", d10Start, d10End, 50_000L, d10End),
            RawDailyUsageStat("com.app.launcher", d10Start, d10End, 20_000L, d10End),
            RawDailyUsageStat("com.app.tiny", d10Start, d10End, 500L, d10End),
            RawDailyUsageStat("com.app.valid", d12Start, d12End, 15_000L, d12End),
            RawDailyUsageStat("com.app.other", d13Start, d13End, 25_000L, d13End)
        )

        val result = DailyUsageStatsAggregator.aggregateFallbackDays(
            stats = stats,
            targetDates = setOf(excludedOnlyDay, emptyDay, validDay),
            zoneId = zone,
            defaultHomeLauncherPackage = "com.app.launcher"
        )

        assertEquals(setOf(validDay), result.keys)
        assertFalse(result.containsKey(excludedOnlyDay))
        assertFalse(result.containsKey(emptyDay))
        assertFalse(result.containsKey(nonTargetDay))
        assertEquals(15_000L, result.getValue(validDay).totalAppForegroundMs)
    }

    @Test
    fun `UsageStatsReader partitionDateChunks splits contiguous and gapped ranges into bounded 7-day chunks`() {
        val base = LocalDate.of(2026, 11, 1)
        val contiguous22 = (0L until 22L).map { base.plusDays(it) }
        val contiguousChunks = UsageStatsReader.partitionDateChunks(contiguous22)
        assertEquals(listOf(7, 7, 7, 1), contiguousChunks.map { it.size })
        assertEquals(contiguous22, contiguousChunks.flatten())

        val gapped = listOf(
            base,
            base.plusDays(1),
            base.plusDays(10),
            base.plusDays(11),
            base.plusDays(12)
        )
        val gappedChunks = UsageStatsReader.partitionDateChunks(gapped)
        assertEquals(
            listOf(
                listOf(base, base.plusDays(1)),
                listOf(base.plusDays(10), base.plusDays(11), base.plusDays(12))
            ),
            gappedChunks
        )
    }

    @Test
    fun `DailyUsageStatsAggregator source file has zero android imports`() {
        val relativePath = "src/main/java/me/azraftaohid/usagehook/usage/DailyUsageStatsAggregator.kt"
        val sourceFile = listOf(File(relativePath), File("app/$relativePath")).firstOrNull { it.exists() }
        assertTrue("Expected DailyUsageStatsAggregator.kt to exist", sourceFile != null)

        val androidImports = sourceFile!!.readLines()
            .map { it.trim() }
            .filter { it.startsWith("import android.") || it.startsWith("import androidx.") }
        assertTrue(
            "DailyUsageStatsAggregator must have zero android.* imports, found: $androidImports",
            androidImports.isEmpty()
        )
    }
}
