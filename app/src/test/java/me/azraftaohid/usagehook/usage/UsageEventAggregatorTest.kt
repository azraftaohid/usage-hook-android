package me.azraftaohid.usagehook.usage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageEventAggregatorTest {

    @Test
    fun `tracks per-activity sets so trailing ActivityA STOPPED never closes ActivityB`() {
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
        assertEquals(10_000L, snapshot.totalAppForegroundMs)
        assertTrue(snapshot.hadObservedData)
    }

    @Test
    fun `flushes other open packages on ACTIVITY_RESUMED and handles OEM dropped pauses`() {
        val windowStart = 0L
        val windowEnd = 60_000L

        val events = listOf(
            RawUsageEvent("com.app.a", 1_000L, UsageEventType.ACTIVITY_RESUMED, "Main"),
            // OEM dropped ACTIVITY_PAUSED for com.app.a; switching to com.app.b flushes a at 6_000L
            RawUsageEvent("com.app.b", 6_000L, UsageEventType.ACTIVITY_RESUMED, "Feed"),
            // Switching to excluded launcher flushes com.app.b at 16_000L
            RawUsageEvent("com.launcher.home", 16_000L, UsageEventType.ACTIVITY_RESUMED, "Home"),
            // Noise event < 1000ms for com.app.tiny should be filtered out
            RawUsageEvent("com.app.tiny", 20_000L, UsageEventType.ACTIVITY_RESUMED, "Splash"),
            RawUsageEvent("com.app.tiny", 20_500L, UsageEventType.ACTIVITY_PAUSED, "Splash")
        )

        val snapshot = UsageEventAggregator.aggregate(
            events = events,
            date = "2026-11-29",
            timezone = "UTC",
            windowStartMs = windowStart,
            windowEndMs = windowEnd,
            isFinal = true,
            defaultHomeLauncherPackage = "com.launcher.home"
        )

        assertEquals(2, snapshot.apps.size)
        assertEquals("com.app.b", snapshot.apps[0].packageName)
        assertEquals(10_000L, snapshot.apps[0].foregroundMs)
        assertEquals("com.app.a", snapshot.apps[1].packageName)
        assertEquals(5_000L, snapshot.apps[1].foregroundMs)
        assertEquals(15_000L, snapshot.totalAppForegroundMs)
    }

    @Test
    fun `handles DEVICE_STARTUP without crediting time and counts screen-on and unlocks`() {
        val windowStart = 100_000L
        val windowEnd = 200_000L

        val events = listOf(
            RawUsageEvent("android", 105_000L, UsageEventType.SCREEN_INTERACTIVE),
            RawUsageEvent("android", 106_000L, UsageEventType.KEYGUARD_HIDDEN),
            RawUsageEvent("com.app.a", 107_000L, UsageEventType.ACTIVITY_RESUMED, "Main"),
            // Hard crash without DEVICE_SHUTDOWN -> DEVICE_STARTUP clears sessions without crediting
            RawUsageEvent("android", 150_000L, UsageEventType.DEVICE_STARTUP),
            RawUsageEvent("android", 160_000L, UsageEventType.SCREEN_INTERACTIVE),
            RawUsageEvent("android", 161_000L, UsageEventType.KEYGUARD_HIDDEN),
            RawUsageEvent("com.app.b", 162_000L, UsageEventType.ACTIVITY_RESUMED, "Main"),
            RawUsageEvent("android", 172_000L, UsageEventType.SCREEN_NON_INTERACTIVE)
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
        assertEquals("com.app.b", snapshot.apps[0].packageName)
        assertEquals(10_000L, snapshot.apps[0].foregroundMs)
        assertEquals(10_000L, snapshot.totalAppForegroundMs)
        assertEquals(12_000L, snapshot.totalScreenOnMs)
        assertEquals(2, snapshot.screenOnCount)
        assertEquals(2, snapshot.unlockCount)
    }

    @Test
    fun `carries cross-midnight session and marks hadObservedData false when day has no events or carry`() {
        val windowStart = 100_000L
        val windowEnd = 200_000L

        // Case 1: Session opened before midnight and stays open through windowEnd
        val carrySnapshot = UsageEventAggregator.aggregate(
            events = listOf(
                RawUsageEvent("android", 90_000L, UsageEventType.SCREEN_INTERACTIVE),
                RawUsageEvent("com.app.reader", 95_000L, UsageEventType.ACTIVITY_RESUMED, "Book")
            ),
            date = "2026-11-29",
            timezone = "UTC",
            windowStartMs = windowStart,
            windowEndMs = windowEnd,
            isFinal = false
        )

        assertTrue(carrySnapshot.hadObservedData)
        assertEquals(100_000L, carrySnapshot.totalAppForegroundMs)
        assertEquals(100_000L, carrySnapshot.totalScreenOnMs)
        assertEquals(0, carrySnapshot.apps[0].launchCount)

        // Case 2: Session opened and closed strictly before windowStart -> no observed data in window
        val emptySnapshot = UsageEventAggregator.aggregate(
            events = listOf(
                RawUsageEvent("com.app.reader", 50_000L, UsageEventType.ACTIVITY_RESUMED, "Book"),
                RawUsageEvent("com.app.reader", 80_000L, UsageEventType.ACTIVITY_PAUSED, "Book")
            ),
            date = "2026-11-29",
            timezone = "UTC",
            windowStartMs = windowStart,
            windowEndMs = windowEnd,
            isFinal = true
        )

        assertFalse(emptySnapshot.hadObservedData)
        assertEquals(0L, emptySnapshot.totalAppForegroundMs)
        assertTrue(emptySnapshot.apps.isEmpty())
    }
}
