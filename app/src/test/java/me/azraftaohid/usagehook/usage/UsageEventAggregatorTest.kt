package me.azraftaohid.usagehook.usage

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

class UsageEventAggregatorTest {

    @Test
    fun `same-package switch where ActivityB resumes before ActivityA stops keeps session open and launchCount 1`() {
        val windowStart = 0L
        val windowEnd = 60_000L

        val events = listOf(
            RawUsageEvent("com.app.a", 1_000L, UsageEventType.ACTIVITY_RESUMED, "ActA"),
            RawUsageEvent("com.app.a", 5_000L, UsageEventType.ACTIVITY_RESUMED, "ActB"),
            RawUsageEvent("com.app.a", 5_500L, UsageEventType.ACTIVITY_STOPPED, "ActA"),
            RawUsageEvent("com.app.a", 11_000L, UsageEventType.ACTIVITY_PAUSED, "ActB")
        )

        val snapshot = UsageEventAggregator.aggregate(
            events = events,
            date = "2026-11-29",
            timezone = "UTC",
            windowStartMs = windowStart,
            windowEndMs = windowEnd,
            isFinal = true
        )

        assertEquals(1, snapshot.apps.size)
        assertEquals(10_000L, snapshot.apps[0].foregroundMs)
        assertEquals(1, snapshot.apps[0].launchCount)
        assertEquals(11_000L, snapshot.apps[0].lastUsedMs)
        assertEquals(10_000L, snapshot.totalAppForegroundMs)
        assertTrue(snapshot.hadObservedData)
    }

    @Test
    fun `cross-midnight active session credits 15m before midnight on finalized day and 15m after midnight via lookback`() {
        val zone = ZoneId.of("UTC")
        val day1 = LocalDate.of(2026, 11, 28)
        val day2 = LocalDate.of(2026, 11, 29)
        val day1Start = day1.atStartOfDay(zone).toInstant().toEpochMilli()
        val day2Start = day2.atStartOfDay(zone).toInstant().toEpochMilli()
        val day3Start = day2.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()

        val resumedAt2345 = day2Start - 15 * 60_000L
        val pausedAt0015 = day2Start + 15 * 60_000L

        val fullStream = listOf(
            RawUsageEvent("android", resumedAt2345 - 5_000L, UsageEventType.SCREEN_INTERACTIVE),
            RawUsageEvent("com.app.reader", resumedAt2345, UsageEventType.ACTIVITY_RESUMED, "Reader"),
            RawUsageEvent("com.app.reader", pausedAt0015, UsageEventType.ACTIVITY_PAUSED, "Reader"),
            RawUsageEvent("android", pausedAt0015 + 5_000L, UsageEventType.SCREEN_NON_INTERACTIVE)
        )

        val finalizedDay1 = UsageEventAggregator.aggregate(
            events = fullStream,
            date = day1.toString(),
            timezone = zone.id,
            windowStartMs = day1Start,
            windowEndMs = day2Start,
            isFinal = true
        )

        assertTrue(finalizedDay1.isFinal)
        assertTrue(finalizedDay1.hadObservedData)
        assertEquals(1, finalizedDay1.apps.size)
        assertEquals(15 * 60_000L, finalizedDay1.apps[0].foregroundMs)
        assertEquals(1, finalizedDay1.apps[0].launchCount)
        assertEquals(day2Start, finalizedDay1.apps[0].lastUsedMs)
        assertEquals(15 * 60_000L, finalizedDay1.totalAppForegroundMs)

        // Day 2 receives 24h lookback events (including 23:45 RESUMED from Day 1)
        val day2Snapshot = UsageEventAggregator.aggregate(
            events = fullStream,
            date = day2.toString(),
            timezone = zone.id,
            windowStartMs = day2Start,
            windowEndMs = day3Start,
            isFinal = false
        )

        assertFalse(day2Snapshot.isFinal)
        assertTrue(day2Snapshot.hadObservedData)
        assertEquals(1, day2Snapshot.apps.size)
        assertEquals(15 * 60_000L, day2Snapshot.apps[0].foregroundMs)
        assertEquals(0, day2Snapshot.apps[0].launchCount)
        assertEquals(pausedAt0015, day2Snapshot.apps[0].lastUsedMs)
        assertEquals(15 * 60_000L, day2Snapshot.totalAppForegroundMs)
        assertEquals(15 * 60_000L + 5_000L, day2Snapshot.totalScreenOnMs)
    }

    @Test
    fun `overnight SCREEN_NON_INTERACTIVE and KEYGUARD_SHOWN close open foreground sessions without phantom hours`() {
        val windowStart = 0L
        val windowEnd = 86_400_000L

        val screenOffEvents = listOf(
            RawUsageEvent("android", 1_000L, UsageEventType.SCREEN_INTERACTIVE),
            RawUsageEvent("com.app.chat", 2_000L, UsageEventType.ACTIVITY_RESUMED, "Chat"),
            // OEM dropped ACTIVITY_PAUSED, screen goes off 10s later -> no overnight phantom time
            RawUsageEvent("android", 12_000L, UsageEventType.SCREEN_NON_INTERACTIVE)
        )
        val screenOffSnapshot = UsageEventAggregator.aggregate(
            events = screenOffEvents,
            date = "2026-11-28",
            timezone = "UTC",
            windowStartMs = windowStart,
            windowEndMs = windowEnd,
            isFinal = true
        )
        assertEquals(10_000L, screenOffSnapshot.totalAppForegroundMs)
        assertEquals(11_000L, screenOffSnapshot.totalScreenOnMs)

        val keyguardEvents = listOf(
            RawUsageEvent("android", 100_000L, UsageEventType.SCREEN_INTERACTIVE),
            RawUsageEvent("com.app.video", 105_000L, UsageEventType.ACTIVITY_RESUMED, "Player"),
            RawUsageEvent("android", 125_000L, UsageEventType.KEYGUARD_SHOWN)
        )
        val keyguardSnapshot = UsageEventAggregator.aggregate(
            events = keyguardEvents,
            date = "2026-11-28",
            timezone = "UTC",
            windowStartMs = windowStart,
            windowEndMs = windowEnd,
            isFinal = true
        )
        assertEquals(20_000L, keyguardSnapshot.totalAppForegroundMs)
        assertEquals(25_000L, keyguardSnapshot.totalScreenOnMs)
    }

    @Test
    fun `DEVICE_SHUTDOWN closes both open app sessions and screen-on intervals`() {
        val windowStart = 0L
        val windowEnd = 86_400_000L

        val events = listOf(
            RawUsageEvent("android", 10_000L, UsageEventType.SCREEN_INTERACTIVE),
            RawUsageEvent("com.app.notes", 15_000L, UsageEventType.ACTIVITY_RESUMED, "Editor"),
            RawUsageEvent("android", 45_000L, UsageEventType.DEVICE_SHUTDOWN)
        )

        val snapshot = UsageEventAggregator.aggregate(
            events = events,
            date = "2026-11-28",
            timezone = "UTC",
            windowStartMs = windowStart,
            windowEndMs = windowEnd,
            isFinal = true
        )

        assertEquals(1, snapshot.apps.size)
        assertEquals(30_000L, snapshot.apps[0].foregroundMs)
        assertEquals(30_000L, snapshot.totalAppForegroundMs)
        assertEquals(35_000L, snapshot.totalScreenOnMs)
    }

    @Test
    fun `DEVICE_STARTUP without prior DEVICE_SHUTDOWN drops dangling session without crediting powered-off hours`() {
        val windowStart = 0L
        val windowEnd = 3_600_000L

        val events = listOf(
            RawUsageEvent("android", 10_000L, UsageEventType.SCREEN_INTERACTIVE),
            RawUsageEvent("android", 11_000L, UsageEventType.KEYGUARD_HIDDEN),
            RawUsageEvent("com.app.crashed", 12_000L, UsageEventType.ACTIVITY_RESUMED, "Main"),
            // Hard reboot 30 minutes later without DEVICE_SHUTDOWN
            RawUsageEvent("android", 1_800_000L, UsageEventType.DEVICE_STARTUP),
            RawUsageEvent("android", 1_810_000L, UsageEventType.SCREEN_INTERACTIVE),
            RawUsageEvent("android", 1_811_000L, UsageEventType.KEYGUARD_HIDDEN),
            RawUsageEvent("com.app.afterboot", 1_812_000L, UsageEventType.ACTIVITY_RESUMED, "Home"),
            RawUsageEvent("android", 1_822_000L, UsageEventType.SCREEN_NON_INTERACTIVE)
        )

        val snapshot = UsageEventAggregator.aggregate(
            events = events,
            date = "2026-11-28",
            timezone = "UTC",
            windowStartMs = windowStart,
            windowEndMs = windowEnd,
            isFinal = true
        )

        assertEquals(1, snapshot.apps.size)
        assertEquals("com.app.afterboot", snapshot.apps[0].packageName)
        assertEquals(10_000L, snapshot.apps[0].foregroundMs)
        assertEquals(10_000L, snapshot.totalAppForegroundMs)
        assertEquals(12_000L, snapshot.totalScreenOnMs)
        assertEquals(2, snapshot.screenOnCount)
        assertEquals(2, snapshot.unlockCount)
    }

    @Test
    fun `OEM dropped ACTIVITY_PAUSED flushes App A at App B ACTIVITY_RESUMED timestamp`() {
        val events = listOf(
            RawUsageEvent("com.app.a", 1_000L, UsageEventType.ACTIVITY_RESUMED, "Main"),
            RawUsageEvent("com.app.b", 6_000L, UsageEventType.ACTIVITY_RESUMED, "Feed"),
            RawUsageEvent("com.app.b", 16_000L, UsageEventType.ACTIVITY_PAUSED, "Feed")
        )

        val snapshot = UsageEventAggregator.aggregate(
            events = events,
            date = "2026-11-29",
            timezone = "UTC",
            windowStartMs = 0L,
            windowEndMs = 60_000L,
            isFinal = true
        )

        assertEquals(2, snapshot.apps.size)
        assertEquals("com.app.b", snapshot.apps[0].packageName)
        assertEquals(10_000L, snapshot.apps[0].foregroundMs)
        assertEquals("com.app.a", snapshot.apps[1].packageName)
        assertEquals(5_000L, snapshot.apps[1].foregroundMs)
        assertEquals(15_000L, snapshot.totalAppForegroundMs)
    }

    @Test
    fun `DST spring-forward 23h and fall-back 25h in America_New_York compute exact spans with zero off-by-1ms error`() {
        val nyZone = ZoneId.of("America/New_York")

        // Spring forward: 2026-03-08 (02:00 EST -> 03:00 EDT), 23-hour day = 82_800_000ms
        val springDate = LocalDate.of(2026, 3, 8)
        val springStart = springDate.atStartOfDay(nyZone).toInstant().toEpochMilli()
        val springNextMidnight = springDate.plusDays(1).atStartOfDay(nyZone).toInstant().toEpochMilli()
        assertEquals(23L * 3_600_000L, springNextMidnight - springStart)

        val spring0130Est = ZonedDateTime.of(2026, 3, 8, 1, 30, 0, 0, nyZone).toInstant().toEpochMilli()
        val spring0330Edt = ZonedDateTime.of(2026, 3, 8, 3, 30, 0, 0, nyZone).toInstant().toEpochMilli()
        assertEquals(3_600_000L, spring0330Edt - spring0130Est)

        val springEvents = listOf(
            RawUsageEvent("android", springStart, UsageEventType.SCREEN_INTERACTIVE),
            RawUsageEvent("com.app.dst", spring0130Est, UsageEventType.ACTIVITY_RESUMED, "Main"),
            RawUsageEvent("com.app.dst", spring0330Edt, UsageEventType.ACTIVITY_PAUSED, "Main"),
            // Exact nextMidnight event belongs to next half-open window and must be excluded
            RawUsageEvent("com.app.nextday", springNextMidnight, UsageEventType.ACTIVITY_RESUMED, "Next")
        )
        val springSnapshot = UsageEventAggregator.aggregate(
            events = springEvents,
            date = springDate.toString(),
            timezone = nyZone.id,
            windowStartMs = springStart,
            windowEndMs = springNextMidnight,
            isFinal = true
        )
        assertEquals(23L * 3_600_000L, springSnapshot.windowEndMs - springSnapshot.windowStartMs)
        assertEquals(23L * 3_600_000L, springSnapshot.totalScreenOnMs)
        assertEquals(1, springSnapshot.apps.size)
        assertEquals(3_600_000L, springSnapshot.apps[0].foregroundMs)

        // Fall back: 2026-11-01 (02:00 EDT -> 01:00 EST), 25-hour day = 90_000_000ms
        val fallDate = LocalDate.of(2026, 11, 1)
        val fallStart = fallDate.atStartOfDay(nyZone).toInstant().toEpochMilli()
        val fallNextMidnight = fallDate.plusDays(1).atStartOfDay(nyZone).toInstant().toEpochMilli()
        assertEquals(25L * 3_600_000L, fallNextMidnight - fallStart)

        val fall0130Edt = ZonedDateTime.of(2026, 11, 1, 1, 30, 0, 0, nyZone)
            .withEarlierOffsetAtOverlap().toInstant().toEpochMilli()
        val fall0130Est = ZonedDateTime.of(2026, 11, 1, 1, 30, 0, 0, nyZone)
            .withLaterOffsetAtOverlap().toInstant().toEpochMilli()
        assertEquals(3_600_000L, fall0130Est - fall0130Edt)

        val fallEvents = listOf(
            RawUsageEvent("android", fallStart, UsageEventType.SCREEN_INTERACTIVE),
            RawUsageEvent("com.app.dst", fall0130Edt, UsageEventType.ACTIVITY_RESUMED, "Main"),
            RawUsageEvent("com.app.dst", fall0130Est, UsageEventType.ACTIVITY_PAUSED, "Main"),
            RawUsageEvent("com.app.nextday", fallNextMidnight, UsageEventType.ACTIVITY_RESUMED, "Next")
        )
        val fallSnapshot = UsageEventAggregator.aggregate(
            events = fallEvents,
            date = fallDate.toString(),
            timezone = nyZone.id,
            windowStartMs = fallStart,
            windowEndMs = fallNextMidnight,
            isFinal = true
        )
        assertEquals(25L * 3_600_000L, fallSnapshot.windowEndMs - fallSnapshot.windowStartMs)
        assertEquals(25L * 3_600_000L, fallSnapshot.totalScreenOnMs)
        assertEquals(1, fallSnapshot.apps.size)
        assertEquals(3_600_000L, fallSnapshot.apps[0].foregroundMs)
    }

    @Test
    fun `backward clock jump clamps negative intervals to zero`() {
        // Case 1: Inverted window boundaries (nowMs jumped before windowStartMs)
        val invertedSnapshot = UsageEventAggregator.aggregate(
            events = listOf(
                RawUsageEvent("android", 90_000L, UsageEventType.SCREEN_INTERACTIVE),
                RawUsageEvent("com.app.a", 95_000L, UsageEventType.ACTIVITY_RESUMED, "Main")
            ),
            date = "2026-11-29",
            timezone = "UTC",
            windowStartMs = 100_000L,
            windowEndMs = 80_000L,
            isFinal = false
        )
        assertEquals(0L, invertedSnapshot.totalAppForegroundMs)
        assertEquals(0L, invertedSnapshot.totalScreenOnMs)
        assertFalse(invertedSnapshot.hadObservedData)
        assertTrue(invertedSnapshot.apps.isEmpty())

        // Case 2: Lookback events close before windowStartMs (clampedEnd < clampedStart)
        val preWindowCloseSnapshot = UsageEventAggregator.aggregate(
            events = listOf(
                RawUsageEvent("android", 80_000L, UsageEventType.SCREEN_INTERACTIVE),
                RawUsageEvent("com.app.a", 82_000L, UsageEventType.ACTIVITY_RESUMED, "Main"),
                RawUsageEvent("com.app.a", 90_000L, UsageEventType.ACTIVITY_PAUSED, "Main"),
                RawUsageEvent("android", 95_000L, UsageEventType.SCREEN_NON_INTERACTIVE)
            ),
            date = "2026-11-29",
            timezone = "UTC",
            windowStartMs = 100_000L,
            windowEndMs = 200_000L,
            isFinal = true
        )
        assertEquals(0L, preWindowCloseSnapshot.totalAppForegroundMs)
        assertEquals(0L, preWindowCloseSnapshot.totalScreenOnMs)
        assertFalse(preWindowCloseSnapshot.hadObservedData)

        // Case 3: Lookback session started at 90_000L followed by backward-jumped pause at 85_000L -> sorted pause is harmless, never negative
        val backwardTimestampSnapshot = UsageEventAggregator.aggregate(
            events = listOf(
                RawUsageEvent("com.app.a", 90_000L, UsageEventType.ACTIVITY_RESUMED, "Main"),
                RawUsageEvent("com.app.a", 85_000L, UsageEventType.ACTIVITY_PAUSED, "Main"),
                RawUsageEvent("com.app.a", 105_000L, UsageEventType.ACTIVITY_PAUSED, "Main")
            ),
            date = "2026-11-29",
            timezone = "UTC",
            windowStartMs = 100_000L,
            windowEndMs = 200_000L,
            isFinal = true
        )
        assertEquals(5_000L, backwardTimestampSnapshot.totalAppForegroundMs)
        assertTrue(backwardTimestampSnapshot.totalAppForegroundMs >= 0L)
    }

    @Test
    fun `out-of-order and same-millisecond events are stable-sorted safely`() {
        val events = listOf(
            // Out of order: PAUSED appears before RESUMED in input list
            RawUsageEvent("com.app.ooo", 20_000L, UsageEventType.ACTIVITY_PAUSED, "Main"),
            RawUsageEvent("com.app.ooo", 10_000L, UsageEventType.ACTIVITY_RESUMED, "Main"),
            // Same millisecond RESUMED then PAUSED: stable sort preserves order -> 0ms (not dangling open)
            RawUsageEvent("com.app.same", 25_000L, UsageEventType.ACTIVITY_RESUMED, "Main"),
            RawUsageEvent("com.app.same", 25_000L, UsageEventType.ACTIVITY_PAUSED, "Main"),
            // Same millisecond handoff: A closes at 40s and B opens at 40s
            RawUsageEvent("com.app.handoffA", 30_000L, UsageEventType.ACTIVITY_RESUMED, "Main"),
            RawUsageEvent("com.app.handoffA", 40_000L, UsageEventType.ACTIVITY_PAUSED, "Main"),
            RawUsageEvent("com.app.handoffB", 40_000L, UsageEventType.ACTIVITY_RESUMED, "Main"),
            RawUsageEvent("com.app.handoffB", 45_000L, UsageEventType.ACTIVITY_PAUSED, "Main")
        )

        val snapshot = UsageEventAggregator.aggregate(
            events = events,
            date = "2026-11-29",
            timezone = "UTC",
            windowStartMs = 0L,
            windowEndMs = 100_000L,
            isFinal = true
        )

        val byPkg = snapshot.apps.associateBy { it.packageName }
        assertEquals(setOf("com.app.ooo", "com.app.handoffA", "com.app.handoffB"), byPkg.keys)
        assertEquals(10_000L, byPkg["com.app.ooo"]?.foregroundMs)
        assertEquals(10_000L, byPkg["com.app.handoffA"]?.foregroundMs)
        assertEquals(5_000L, byPkg["com.app.handoffB"]?.foregroundMs)
        assertEquals(25_000L, snapshot.totalAppForegroundMs)
    }

    @Test
    fun `excludes system packages, launcher, and sub-1000ms noise while preserving post-filter sum invariant`() {
        val events = listOf(
            RawUsageEvent("android", 1_000L, UsageEventType.ACTIVITY_RESUMED, "Resolver"),
            RawUsageEvent("android", 10_000L, UsageEventType.ACTIVITY_PAUSED, "Resolver"),
            RawUsageEvent("com.android.systemui", 11_000L, UsageEventType.ACTIVITY_RESUMED, "Shade"),
            RawUsageEvent("com.android.systemui", 20_000L, UsageEventType.ACTIVITY_PAUSED, "Shade"),
            RawUsageEvent("com.google.android.apps.nexuslauncher", 21_000L, UsageEventType.ACTIVITY_RESUMED, "Launcher"),
            RawUsageEvent("com.google.android.apps.nexuslauncher", 35_000L, UsageEventType.ACTIVITY_PAUSED, "Launcher"),
            // 999ms noise -> dropped
            RawUsageEvent("com.app.noise", 40_000L, UsageEventType.ACTIVITY_RESUMED, "Splash"),
            RawUsageEvent("com.app.noise", 40_999L, UsageEventType.ACTIVITY_PAUSED, "Splash"),
            // Exactly 1000ms -> retained
            RawUsageEvent("com.app.threshold", 42_000L, UsageEventType.ACTIVITY_RESUMED, "Min"),
            RawUsageEvent("com.app.threshold", 43_000L, UsageEventType.ACTIVITY_PAUSED, "Min"),
            RawUsageEvent("com.app.main", 50_000L, UsageEventType.ACTIVITY_RESUMED, "Main"),
            RawUsageEvent("com.app.main", 62_345L, UsageEventType.ACTIVITY_PAUSED, "Main")
        )

        val snapshot = UsageEventAggregator.aggregate(
            events = events,
            date = "2026-11-29",
            timezone = "UTC",
            windowStartMs = 0L,
            windowEndMs = 100_000L,
            isFinal = true,
            defaultHomeLauncherPackage = "com.google.android.apps.nexuslauncher"
        )

        assertEquals(listOf("com.app.main", "com.app.threshold"), snapshot.apps.map { it.packageName })
        assertEquals(13_345L, snapshot.totalAppForegroundMs)
        assertEquals(snapshot.apps.sumOf { it.foregroundMs }, snapshot.totalAppForegroundMs)
    }

    @Test
    fun `counts screenOnCount and unlockCount strictly in window including zero unlocks on swipe-none lock screen`() {
        val windowStart = 100_000L
        val windowEnd = 200_000L

        // Normal lock screen: 1 lookback wake/unlock before windowStart (not counted) + 2 in window
        val pinLockEvents = listOf(
            RawUsageEvent("android", 50_000L, UsageEventType.SCREEN_INTERACTIVE),
            RawUsageEvent("android", 51_000L, UsageEventType.KEYGUARD_HIDDEN),
            RawUsageEvent("android", 60_000L, UsageEventType.SCREEN_NON_INTERACTIVE),
            RawUsageEvent("android", 110_000L, UsageEventType.SCREEN_INTERACTIVE),
            RawUsageEvent("android", 111_000L, UsageEventType.KEYGUARD_HIDDEN),
            RawUsageEvent("android", 120_000L, UsageEventType.SCREEN_NON_INTERACTIVE),
            RawUsageEvent("android", 150_000L, UsageEventType.SCREEN_INTERACTIVE),
            RawUsageEvent("android", 151_000L, UsageEventType.KEYGUARD_HIDDEN),
            RawUsageEvent("android", 160_000L, UsageEventType.SCREEN_NON_INTERACTIVE)
        )
        val pinSnapshot = UsageEventAggregator.aggregate(
            events = pinLockEvents,
            date = "2026-11-29",
            timezone = "UTC",
            windowStartMs = windowStart,
            windowEndMs = windowEnd,
            isFinal = true
        )
        assertEquals(2, pinSnapshot.screenOnCount)
        assertEquals(2, pinSnapshot.unlockCount)
        assertEquals(20_000L, pinSnapshot.totalScreenOnMs)

        // Swipe/None lock screen: screen wakes 3 times with 0 KEYGUARD_HIDDEN events
        val noKeyguardEvents = listOf(
            RawUsageEvent("android", 105_000L, UsageEventType.SCREEN_INTERACTIVE),
            RawUsageEvent("android", 110_000L, UsageEventType.SCREEN_NON_INTERACTIVE),
            RawUsageEvent("android", 120_000L, UsageEventType.SCREEN_INTERACTIVE),
            RawUsageEvent("android", 125_000L, UsageEventType.SCREEN_NON_INTERACTIVE),
            RawUsageEvent("android", 140_000L, UsageEventType.SCREEN_INTERACTIVE),
            RawUsageEvent("android", 150_000L, UsageEventType.SCREEN_NON_INTERACTIVE)
        )
        val noKeyguardSnapshot = UsageEventAggregator.aggregate(
            events = noKeyguardEvents,
            date = "2026-11-29",
            timezone = "UTC",
            windowStartMs = windowStart,
            windowEndMs = windowEnd,
            isFinal = true
        )
        assertEquals(3, noKeyguardSnapshot.screenOnCount)
        assertEquals(0, noKeyguardSnapshot.unlockCount)
        assertEquals(20_000L, noKeyguardSnapshot.totalScreenOnMs)
    }

    @Test
    fun `empty event stream yields hadObservedData false and zero totals`() {
        val snapshot = UsageEventAggregator.aggregate(
            events = emptyList(),
            date = "2026-11-29",
            timezone = "UTC",
            windowStartMs = 100_000L,
            windowEndMs = 200_000L,
            isFinal = true
        )

        assertFalse(snapshot.hadObservedData)
        assertTrue(snapshot.apps.isEmpty())
        assertEquals(0L, snapshot.totalAppForegroundMs)
        assertEquals(0L, snapshot.totalScreenOnMs)
        assertEquals(0, snapshot.screenOnCount)
        assertEquals(0, snapshot.unlockCount)
    }

    @Test
    fun `golden replay test deserializes realistic JSON array of RawUsageEvent and produces deterministic output`() {
        val rawEventsJson = """
            [
              {"packageName":"android","timestampMs":1764403200000,"type":"SCREEN_INTERACTIVE"},
              {"packageName":"android","timestampMs":1764403201000,"type":"KEYGUARD_HIDDEN"},
              {"packageName":"com.launcher.pixel","timestampMs":1764403201500,"type":"ACTIVITY_RESUMED","className":"Launcher"},
              {"packageName":"com.social.app","timestampMs":1764403205000,"type":"ACTIVITY_RESUMED","className":"FeedActivity"},
              {"packageName":"com.social.app","timestampMs":1764403265000,"type":"ACTIVITY_RESUMED","className":"DetailActivity"},
              {"packageName":"com.social.app","timestampMs":1764403265200,"type":"ACTIVITY_STOPPED","className":"FeedActivity"},
              {"packageName":"com.social.app","timestampMs":1764403325000,"type":"ACTIVITY_PAUSED","className":"DetailActivity"},
              {"packageName":"com.tiny.flash","timestampMs":1764403326000,"type":"ACTIVITY_RESUMED","className":"Splash"},
              {"packageName":"com.tiny.flash","timestampMs":1764403326500,"type":"ACTIVITY_PAUSED","className":"Splash"},
              {"packageName":"com.notes.app","timestampMs":1764403330000,"type":"ACTIVITY_RESUMED","className":"NoteList"},
              {"packageName":"android","timestampMs":1764403390000,"type":"SCREEN_NON_INTERACTIVE"}
            ]
        """.trimIndent()

        val json = Json { ignoreUnknownKeys = true }
        val events = json.decodeFromString<List<RawUsageEvent>>(rawEventsJson)

        val windowStart = 1764403190000L
        val windowEnd = 1764489590000L
        val metadata = mapOf(
            "com.social.app" to ResolvedAppMetadata("Social", isLaunchable = true),
            "com.notes.app" to ResolvedAppMetadata("Notes", isLaunchable = true)
        )

        val snapshot = UsageEventAggregator.aggregate(
            events = events,
            date = "2026-11-29",
            timezone = "UTC",
            windowStartMs = windowStart,
            windowEndMs = windowEnd,
            isFinal = true,
            defaultHomeLauncherPackage = "com.launcher.pixel",
            metadataProvider = { pkg -> metadata[pkg] ?: ResolvedAppMetadata(pkg, isLaunchable = false) }
        )

        assertTrue(snapshot.hadObservedData)
        assertEquals(190_000L, snapshot.totalScreenOnMs)
        assertEquals(180_000L, snapshot.totalAppForegroundMs)
        assertEquals(1, snapshot.screenOnCount)
        assertEquals(1, snapshot.unlockCount)
        assertEquals(2, snapshot.apps.size)

        assertEquals(
            AppUsageSummary(
                packageName = "com.social.app",
                appName = "Social",
                foregroundMs = 120_000L,
                launchCount = 1,
                lastUsedMs = 1764403325000L,
                isLaunchable = true
            ),
            snapshot.apps[0]
        )
        assertEquals(
            AppUsageSummary(
                packageName = "com.notes.app",
                appName = "Notes",
                foregroundMs = 60_000L,
                launchCount = 1,
                lastUsedMs = 1764403390000L,
                isLaunchable = true
            ),
            snapshot.apps[1]
        )
        assertEquals(snapshot.apps.sumOf { it.foregroundMs }, snapshot.totalAppForegroundMs)
    }

    @Test
    fun `multiple concurrent instances of same package and className distinguished by instanceId stay open until last closes`() {
        val events = listOf(
            RawUsageEvent("com.app.docs", 1_000L, UsageEventType.ACTIVITY_RESUMED, "DocActivity", instanceId = 101),
            RawUsageEvent("com.app.docs", 5_000L, UsageEventType.ACTIVITY_RESUMED, "DocActivity", instanceId = 202),
            // Closing instance 101 must NOT close the package while instance 202 is still open
            RawUsageEvent("com.app.docs", 8_000L, UsageEventType.ACTIVITY_PAUSED, "DocActivity", instanceId = 101),
            // Instance 202 closes with null className; matching by instanceId still closes cleanly
            RawUsageEvent("com.app.docs", 16_000L, UsageEventType.ACTIVITY_PAUSED, className = null, instanceId = 202),
            // Negative identityHashCode instanceId must also be treated as non-zero
            RawUsageEvent("com.app.neg", 20_000L, UsageEventType.ACTIVITY_RESUMED, "NegActivity", instanceId = -42),
            RawUsageEvent("com.app.neg", 25_000L, UsageEventType.ACTIVITY_PAUSED, "NegActivity", instanceId = -42)
        )

        val snapshot = UsageEventAggregator.aggregate(
            events = events,
            date = "2026-11-29",
            timezone = "UTC",
            windowStartMs = 0L,
            windowEndMs = 60_000L,
            isFinal = true
        )

        assertEquals(2, snapshot.apps.size)
        assertEquals("com.app.docs", snapshot.apps[0].packageName)
        assertEquals(15_000L, snapshot.apps[0].foregroundMs)
        assertEquals(1, snapshot.apps[0].launchCount)
        assertEquals(16_000L, snapshot.apps[0].lastUsedMs)
        assertEquals("com.app.neg", snapshot.apps[1].packageName)
        assertEquals(5_000L, snapshot.apps[1].foregroundMs)
        assertEquals(1, snapshot.apps[1].launchCount)
        assertEquals(25_000L, snapshot.apps[1].lastUsedMs)
        assertEquals(20_000L, snapshot.totalAppForegroundMs)
        assertEquals(snapshot.apps.sumOf { it.foregroundMs }, snapshot.totalAppForegroundMs)
    }

    @Test
    fun `instanceId zero falls back to packageName and className tracking`() {
        val events = listOf(
            RawUsageEvent("com.app.legacy", 1_000L, UsageEventType.ACTIVITY_RESUMED, "ActivityOne", instanceId = 0),
            RawUsageEvent("com.app.legacy", 4_000L, UsageEventType.ACTIVITY_RESUMED, "ActivityTwo", instanceId = 0),
            // Stray pause for an unrelated className must not close the active session
            RawUsageEvent("com.app.legacy", 5_000L, UsageEventType.ACTIVITY_PAUSED, "Unrelated", instanceId = 0),
            // Closing ActivityOne keeps package open while ActivityTwo remains open
            RawUsageEvent("com.app.legacy", 6_000L, UsageEventType.ACTIVITY_PAUSED, "ActivityOne", instanceId = 0),
            RawUsageEvent("com.app.legacy", 11_000L, UsageEventType.ACTIVITY_PAUSED, "ActivityTwo", instanceId = 0)
        )

        val snapshot = UsageEventAggregator.aggregate(
            events = events,
            date = "2026-11-29",
            timezone = "UTC",
            windowStartMs = 0L,
            windowEndMs = 60_000L,
            isFinal = true
        )

        assertEquals(1, snapshot.apps.size)
        assertEquals("com.app.legacy", snapshot.apps[0].packageName)
        assertEquals(10_000L, snapshot.apps[0].foregroundMs)
        assertEquals(1, snapshot.apps[0].launchCount)
        assertEquals(11_000L, snapshot.apps[0].lastUsedMs)
        assertEquals(10_000L, snapshot.totalAppForegroundMs)
        assertEquals(snapshot.apps.sumOf { it.foregroundMs }, snapshot.totalAppForegroundMs)
    }

    @Test
    fun `ACTIVITY_STOPPED closes open activity when ACTIVITY_PAUSED is absent`() {
        val events = listOf(
            // Non-zero instanceId closed solely via ACTIVITY_STOPPED
            RawUsageEvent("com.app.byid", 2_000L, UsageEventType.ACTIVITY_RESUMED, "Main", instanceId = 777),
            RawUsageEvent("com.app.byid", 12_000L, UsageEventType.ACTIVITY_STOPPED, "Main", instanceId = 777),
            // Fallback className (instanceId == 0) closed solely via ACTIVITY_STOPPED
            RawUsageEvent("com.app.byclass", 20_000L, UsageEventType.ACTIVITY_RESUMED, "Viewer", instanceId = 0),
            RawUsageEvent("com.app.byclass", 35_000L, UsageEventType.ACTIVITY_STOPPED, "Viewer", instanceId = 0)
        )

        val snapshot = UsageEventAggregator.aggregate(
            events = events,
            date = "2026-11-29",
            timezone = "UTC",
            windowStartMs = 0L,
            windowEndMs = 120_000L,
            isFinal = true
        )

        val byPkg = snapshot.apps.associateBy { it.packageName }
        assertEquals(setOf("com.app.byid", "com.app.byclass"), byPkg.keys)
        assertEquals(10_000L, byPkg["com.app.byid"]?.foregroundMs)
        assertEquals(12_000L, byPkg["com.app.byid"]?.lastUsedMs)
        assertEquals(15_000L, byPkg["com.app.byclass"]?.foregroundMs)
        assertEquals(35_000L, byPkg["com.app.byclass"]?.lastUsedMs)
        assertEquals(25_000L, snapshot.totalAppForegroundMs)
        assertEquals(snapshot.apps.sumOf { it.foregroundMs }, snapshot.totalAppForegroundMs)
    }

    @Test
    fun `midnight-crossing lookback session clamps credited duration strictly to half-open window`() {
        val zone = ZoneId.of("UTC")
        val day = LocalDate.of(2026, 11, 29)
        val windowStart = day.atStartOfDay(zone).toInstant().toEpochMilli()
        val windowEnd = windowStart + TimeUnit.HOURS.toMillis(1) // partial day: 00:00..01:00

        // Session started 90m before midnight (within 2h lookback) and ended 30m after windowEnd
        val startedBeforeMidnight = windowStart - TimeUnit.MINUTES.toMillis(90)
        val pausedAfterWindowEnd = windowEnd + TimeUnit.MINUTES.toMillis(30)

        val events = listOf(
            RawUsageEvent("android", startedBeforeMidnight, UsageEventType.SCREEN_INTERACTIVE),
            RawUsageEvent("com.app.stream", startedBeforeMidnight, UsageEventType.ACTIVITY_RESUMED, "Player", instanceId = 31),
            RawUsageEvent("com.app.stream", pausedAfterWindowEnd, UsageEventType.ACTIVITY_PAUSED, "Player", instanceId = 31),
            RawUsageEvent("android", pausedAfterWindowEnd, UsageEventType.SCREEN_NON_INTERACTIVE)
        )

        val snapshot = UsageEventAggregator.aggregate(
            events = events,
            date = day.toString(),
            timezone = zone.id,
            windowStartMs = windowStart,
            windowEndMs = windowEnd,
            isFinal = false
        )

        assertTrue(snapshot.hadObservedData)
        assertEquals(1, snapshot.apps.size)
        assertEquals(TimeUnit.HOURS.toMillis(1), snapshot.apps[0].foregroundMs)
        assertEquals(0, snapshot.apps[0].launchCount)
        assertEquals(windowEnd, snapshot.apps[0].lastUsedMs)
        assertEquals(TimeUnit.HOURS.toMillis(1), snapshot.totalAppForegroundMs)
        assertEquals(TimeUnit.HOURS.toMillis(1), snapshot.totalScreenOnMs)
        assertEquals(0, snapshot.screenOnCount)
        assertEquals(snapshot.apps.sumOf { it.foregroundMs }, snapshot.totalAppForegroundMs)
    }

    @Test
    fun `aggregateWindows carries multi-hour midnight-crossing session across contiguous days in one pass`() {
        val zone = ZoneId.of("UTC")
        val day1 = LocalDate.of(2026, 11, 27)
        val day2 = LocalDate.of(2026, 11, 28)
        val day3 = LocalDate.of(2026, 11, 29)

        val d1Start = day1.atStartOfDay(zone).toInstant().toEpochMilli()
        val d2Start = day2.atStartOfDay(zone).toInstant().toEpochMilli()
        val d3Start = day3.atStartOfDay(zone).toInstant().toEpochMilli()
        val d3End = d3Start + TimeUnit.HOURS.toMillis(12)

        // Started 4 hours before midnight (beyond 2h lookback) on day1, stopped at 01:30 on day2
        val startedAt2000 = d2Start - TimeUnit.HOURS.toMillis(4)
        val stoppedAt0130 = d2Start + TimeUnit.MINUTES.toMillis(90)

        val events = listOf(
            RawUsageEvent("android", startedAt2000, UsageEventType.SCREEN_INTERACTIVE),
            RawUsageEvent("com.app.movie", startedAt2000, UsageEventType.ACTIVITY_RESUMED, "Movie", instanceId = 55),
            RawUsageEvent("com.app.movie", stoppedAt0130, UsageEventType.ACTIVITY_STOPPED, "Movie", instanceId = 55),
            RawUsageEvent("android", stoppedAt0130, UsageEventType.SCREEN_NON_INTERACTIVE),
            RawUsageEvent("android", d3Start + 10_000L, UsageEventType.SCREEN_INTERACTIVE),
            RawUsageEvent("com.app.news", d3Start + 10_000L, UsageEventType.ACTIVITY_RESUMED, "Feed", instanceId = 88),
            RawUsageEvent("com.app.news", d3Start + 70_000L, UsageEventType.ACTIVITY_PAUSED, "Feed", instanceId = 88),
            RawUsageEvent("android", d3Start + 70_000L, UsageEventType.SCREEN_NON_INTERACTIVE)
        )

        val windows = listOf(
            AggregationWindow(day1.toString(), zone.id, d1Start, d2Start, isFinal = true),
            AggregationWindow(day2.toString(), zone.id, d2Start, d3Start, isFinal = true),
            AggregationWindow(day3.toString(), zone.id, d3Start, d3End, isFinal = false)
        )

        val snapshots = UsageEventAggregator.aggregateWindows(events = events, windows = windows)

        assertEquals(3, snapshots.size)

        // Day 1: 4 hours before midnight
        assertEquals(TimeUnit.HOURS.toMillis(4), snapshots[0].totalAppForegroundMs)
        assertEquals(TimeUnit.HOURS.toMillis(4), snapshots[0].totalScreenOnMs)
        assertEquals(1, snapshots[0].apps[0].launchCount)
        assertEquals(d2Start, snapshots[0].apps[0].lastUsedMs)
        assertEquals(snapshots[0].apps.sumOf { it.foregroundMs }, snapshots[0].totalAppForegroundMs)

        // Day 2: 1.5 hours carried across midnight without re-counting launch
        assertEquals(TimeUnit.MINUTES.toMillis(90), snapshots[1].totalAppForegroundMs)
        assertEquals(TimeUnit.MINUTES.toMillis(90), snapshots[1].totalScreenOnMs)
        assertEquals(0, snapshots[1].apps[0].launchCount)
        assertEquals(stoppedAt0130, snapshots[1].apps[0].lastUsedMs)
        assertEquals(snapshots[1].apps.sumOf { it.foregroundMs }, snapshots[1].totalAppForegroundMs)

        // Day 3: 60s normal session
        assertEquals(60_000L, snapshots[2].totalAppForegroundMs)
        assertEquals(1, snapshots[2].apps[0].launchCount)
        assertEquals(snapshots[2].apps.sumOf { it.foregroundMs }, snapshots[2].totalAppForegroundMs)
    }

    @Test
    fun `readRecentSnapshots uses 2h lookback constant, single pass date list, and trims leading pruned days`() {
        assertEquals(TimeUnit.HOURS.toMillis(2), UsageStatsReader.LOOKBACK_WINDOW_MS)

        val zone = ZoneId.of("UTC")
        val nowMs = Instant.parse("2026-11-30T14:00:00Z").toEpochMilli()
        val today = LocalDate.of(2026, 11, 30)

        assertEquals(
            (6 downTo 0).map { today.minusDays(it.toLong()) },
            UsageStatsReader.buildRecentDates(maxDays = 7, zoneId = zone, nowMs = nowMs)
        )
        assertEquals(
            (6 downTo 0).map { today.minusDays(it.toLong()) },
            UsageStatsReader.buildRecentDates(maxDays = 14, zoneId = zone, nowMs = nowMs)
        )
        assertTrue(UsageStatsReader.buildRecentDates(maxDays = 0, zoneId = zone, nowMs = nowMs).isEmpty())

        var readCalls = 0
        var requestedDates: List<LocalDate> = emptyList()
        val dataSource = object : UsageDataSource {
            override fun probeEarliestRetainedDate(nowMs: Long, zoneId: ZoneId) =
                RetentionProbeResult.Success(null)

            override fun readSnapshotsForDates(
                dates: List<LocalDate>,
                zoneId: ZoneId,
                nowMs: Long,
                earliestEventDate: LocalDate?
            ): UsageReadResult {
                readCalls++
                requestedDates = dates
                return UsageReadResult.Success(
                    dates.map { date ->
                        val start = date.atStartOfDay(zoneId).toInstant().toEpochMilli()
                        val end = minOf(date.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli(), nowMs)
                        val isFinal = date.isBefore(today)
                        // Simulate 4-day OEM retention: D-6..D-4 pruned (hadObservedData = false)
                        val observed = !date.isBefore(today.minusDays(3))
                        DailyUsageSnapshot(
                            date = date.toString(),
                            timezone = zoneId.id,
                            windowStartMs = start,
                            windowEndMs = end,
                            isFinal = isFinal,
                            totalScreenOnMs = if (observed) 10_000L else 0L,
                            totalAppForegroundMs = if (observed) 5_000L else 0L,
                            screenOnCount = if (observed) 1 else 0,
                            unlockCount = if (observed) 1 else 0,
                            hadObservedData = observed,
                            apps = emptyList()
                        )
                    }
                )
            }

            override fun readTodayTotalMs(zoneId: ZoneId, nowMs: Long): Long? = 5_000L
            override fun readRawEventsForDebugExport(nowMs: Long) = RawEventsExportResult.Error("unused")
        }

        val result = dataSource.readRecentSnapshots(maxDays = 7, zoneId = zone, nowMs = nowMs)
        assertTrue(result is UsageReadResult.Success)
        assertEquals(1, readCalls)
        assertEquals(7, requestedDates.size)
        val returnedDates = (result as UsageReadResult.Success).snapshots.map { it.date }
        assertEquals(
            listOf("2026-11-27", "2026-11-28", "2026-11-29", "2026-11-30"),
            returnedDates
        )
    }
}
