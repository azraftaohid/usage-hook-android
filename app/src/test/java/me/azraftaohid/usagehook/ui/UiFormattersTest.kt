package me.azraftaohid.usagehook.ui

import me.azraftaohid.usagehook.data.DailySyncTime
import me.azraftaohid.usagehook.data.SyncScheduleConfig
import me.azraftaohid.usagehook.data.SyncScheduleMode
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

class UiFormattersTest {

    @Test
    fun `formatIntervalMinutes formats minutes, whole hours, and mixed hours cleanly`() {
        assertEquals("15m", formatIntervalMinutes(15L))
        assertEquals("40m", formatIntervalMinutes(40L))
        assertEquals("1h", formatIntervalMinutes(60L))
        assertEquals("1h 30m", formatIntervalMinutes(90L))
        assertEquals("4h 40m", formatIntervalMinutes(280L))
        assertEquals("24h", formatIntervalMinutes(1440L))
    }

    @Test
    fun `formatDailySyncTime respects 12-hour and 24-hour preferences`() {
        assertEquals("00:05", formatDailySyncTime(DailySyncTime(0, 5), is24Hour = true, locale = Locale.US))
        assertEquals("12:05 AM", formatDailySyncTime(DailySyncTime(0, 5), is24Hour = false, locale = Locale.US))

        assertEquals("10:00", formatDailySyncTime(DailySyncTime(10, 0), is24Hour = true, locale = Locale.US))
        assertEquals("10:00 AM", formatDailySyncTime(DailySyncTime(10, 0), is24Hour = false, locale = Locale.US))

        assertEquals("16:30", formatDailySyncTime(DailySyncTime(16, 30), is24Hour = true, locale = Locale.US))
        assertEquals("4:30 PM", formatDailySyncTime(DailySyncTime(16, 30), is24Hour = false, locale = Locale.US))
    }

    @Test
    fun `formatNextScheduleTime formats 12h and 24h for future dates`() {
        val futureMs = Instant.parse("2099-05-14T16:30:00Z").toEpochMilli()
        val utc = ZoneId.of("UTC")

        assertEquals(
            "May 14, 16:30",
            formatNextScheduleTime(futureMs, is24Hour = true, zone = utc, locale = Locale.US)
        )
        assertEquals(
            "May 14, 4:30 PM",
            formatNextScheduleTime(futureMs, is24Hour = false, zone = utc, locale = Locale.US)
        )
    }

    @Test
    fun `home schedule badge and primary text format paused, interval, and 0-1-2-4 daily times`() {
        val intervalConfig = SyncScheduleConfig(
            mode = SyncScheduleMode.INTERVAL,
            intervalMinutes = 280L
        )
        assertEquals(
            "Paused",
            formatHomeScheduleBadgeText(autoSyncEnabled = false, config = intervalConfig, is24Hour = true, locale = Locale.US)
        )
        assertEquals(
            "Auto-sync paused",
            formatHomeSchedulePrimaryText(
                autoSyncEnabled = false,
                config = intervalConfig,
                networkLabel = "Any network",
                is24Hour = true,
                locale = Locale.US
            )
        )

        assertEquals(
            "Auto · 4h 40m",
            formatHomeScheduleBadgeText(autoSyncEnabled = true, config = intervalConfig, is24Hour = true, locale = Locale.US)
        )
        assertEquals(
            "Every 4h 40m · Wi-Fi only",
            formatHomeSchedulePrimaryText(
                autoSyncEnabled = true,
                config = intervalConfig,
                networkLabel = "Wi-Fi only",
                is24Hour = true,
                locale = Locale.US
            )
        )

        // 0 daily times
        val zeroDaily = SyncScheduleConfig(mode = SyncScheduleMode.DAILY_TIMES, scheduledTimes = emptyList())
        assertEquals(
            "Setup needed",
            formatHomeScheduleBadgeText(autoSyncEnabled = true, config = zeroDaily, is24Hour = true, locale = Locale.US)
        )
        assertEquals(
            "No sync times set",
            formatHomeSchedulePrimaryText(
                autoSyncEnabled = true,
                config = zeroDaily,
                networkLabel = "Any network",
                is24Hour = true,
                locale = Locale.US
            )
        )

        // 1 daily time (24h & 12h)
        val oneDaily = SyncScheduleConfig(
            mode = SyncScheduleMode.DAILY_TIMES,
            scheduledTimes = listOf(DailySyncTime(10, 0))
        )
        assertEquals(
            "Auto · 10:00",
            formatHomeScheduleBadgeText(autoSyncEnabled = true, config = oneDaily, is24Hour = true, locale = Locale.US)
        )
        assertEquals(
            "Auto · 10:00 AM",
            formatHomeScheduleBadgeText(autoSyncEnabled = true, config = oneDaily, is24Hour = false, locale = Locale.US)
        )
        assertEquals(
            "Daily at 10:00 · Any network",
            formatHomeSchedulePrimaryText(
                autoSyncEnabled = true,
                config = oneDaily,
                networkLabel = "Any network",
                is24Hour = true,
                locale = Locale.US
            )
        )

        // 2 daily times (24h & 12h)
        val twoDaily = SyncScheduleConfig(
            mode = SyncScheduleMode.DAILY_TIMES,
            scheduledTimes = listOf(DailySyncTime(10, 0), DailySyncTime(16, 0))
        )
        assertEquals(
            "Auto · 2×/day",
            formatHomeScheduleBadgeText(autoSyncEnabled = true, config = twoDaily, is24Hour = true, locale = Locale.US)
        )
        assertEquals(
            "Daily at 10:00, 16:00 · Wi-Fi only",
            formatHomeSchedulePrimaryText(
                autoSyncEnabled = true,
                config = twoDaily,
                networkLabel = "Wi-Fi only",
                is24Hour = true,
                locale = Locale.US
            )
        )
        assertEquals(
            "Daily at 10:00 AM, 4:00 PM · Wi-Fi only",
            formatHomeSchedulePrimaryText(
                autoSyncEnabled = true,
                config = twoDaily,
                networkLabel = "Wi-Fi only",
                is24Hour = false,
                locale = Locale.US
            )
        )

        // 4 daily times
        val fourDaily = SyncScheduleConfig(
            mode = SyncScheduleMode.DAILY_TIMES,
            scheduledTimes = listOf(
                DailySyncTime(8, 0),
                DailySyncTime(12, 0),
                DailySyncTime(16, 0),
                DailySyncTime(22, 0)
            )
        )
        assertEquals(
            "Auto · 4×/day",
            formatHomeScheduleBadgeText(autoSyncEnabled = true, config = fourDaily, is24Hour = true, locale = Locale.US)
        )
        assertEquals(
            "Daily (4 times) · Any network",
            formatHomeSchedulePrimaryText(
                autoSyncEnabled = true,
                config = fourDaily,
                networkLabel = "Any network",
                is24Hour = true,
                locale = Locale.US
            )
        )
    }

    @Test
    fun `formatSettingsSchedulePrimaryText formats intervals and daily times in 12h and 24h`() {
        // Interval mode: 30m, 1h, 3h, 1h 30m, 24h
        assertEquals(
            "Every 30 minutes",
            formatSettingsSchedulePrimaryText(
                config = SyncScheduleConfig(mode = SyncScheduleMode.INTERVAL, intervalMinutes = 30L),
                is24Hour = true,
                locale = Locale.US
            )
        )
        assertEquals(
            "Every hour",
            formatSettingsSchedulePrimaryText(
                config = SyncScheduleConfig(mode = SyncScheduleMode.INTERVAL, intervalMinutes = 60L),
                is24Hour = true,
                locale = Locale.US
            )
        )
        assertEquals(
            "Every 3 hours",
            formatSettingsSchedulePrimaryText(
                config = SyncScheduleConfig(mode = SyncScheduleMode.INTERVAL, intervalMinutes = 180L),
                is24Hour = true,
                locale = Locale.US
            )
        )
        assertEquals(
            "Every 1h 30m",
            formatSettingsSchedulePrimaryText(
                config = SyncScheduleConfig(mode = SyncScheduleMode.INTERVAL, intervalMinutes = 90L),
                is24Hour = true,
                locale = Locale.US
            )
        )
        assertEquals(
            "Every 24 hours",
            formatSettingsSchedulePrimaryText(
                config = SyncScheduleConfig(mode = SyncScheduleMode.INTERVAL, intervalMinutes = 1440L),
                is24Hour = true,
                locale = Locale.US
            )
        )

        // Daily Times mode: 0 times
        assertEquals(
            "No daily times set",
            formatSettingsSchedulePrimaryText(
                config = SyncScheduleConfig(mode = SyncScheduleMode.DAILY_TIMES, scheduledTimes = emptyList()),
                is24Hour = true,
                locale = Locale.US
            )
        )

        // Daily Times mode: 1 time (24h & 12h)
        val oneTime = SyncScheduleConfig(
            mode = SyncScheduleMode.DAILY_TIMES,
            scheduledTimes = listOf(DailySyncTime(8, 0))
        )
        assertEquals(
            "Daily at 08:00",
            formatSettingsSchedulePrimaryText(oneTime, is24Hour = true, locale = Locale.US)
        )
        assertEquals(
            "Daily at 8:00 AM",
            formatSettingsSchedulePrimaryText(oneTime, is24Hour = false, locale = Locale.US)
        )

        // Daily Times mode: 2 times (24h & 12h)
        val twoTimes = SyncScheduleConfig(
            mode = SyncScheduleMode.DAILY_TIMES,
            scheduledTimes = listOf(DailySyncTime(8, 0), DailySyncTime(20, 30))
        )
        assertEquals(
            "Daily at 08:00, 20:30",
            formatSettingsSchedulePrimaryText(twoTimes, is24Hour = true, locale = Locale.US)
        )
        assertEquals(
            "Daily at 8:00 AM, 8:30 PM",
            formatSettingsSchedulePrimaryText(twoTimes, is24Hour = false, locale = Locale.US)
        )

        // Daily Times mode: many times (24h & 12h)
        val manyTimes = SyncScheduleConfig(
            mode = SyncScheduleMode.DAILY_TIMES,
            scheduledTimes = listOf(
                DailySyncTime(8, 0),
                DailySyncTime(14, 0),
                DailySyncTime(22, 0)
            )
        )
        assertEquals(
            "Daily at 08:00, 14:00, 22:00",
            formatSettingsSchedulePrimaryText(manyTimes, is24Hour = true, locale = Locale.US)
        )
        assertEquals(
            "Daily at 8:00 AM, 2:00 PM, 10:00 PM",
            formatSettingsSchedulePrimaryText(manyTimes, is24Hour = false, locale = Locale.US)
        )
    }
}
