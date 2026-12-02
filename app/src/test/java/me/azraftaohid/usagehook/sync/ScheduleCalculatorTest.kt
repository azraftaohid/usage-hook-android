package me.azraftaohid.usagehook.sync

import me.azraftaohid.usagehook.data.DailySyncTime
import me.azraftaohid.usagehook.data.SyncScheduleConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

class ScheduleCalculatorTest {

    @Test
    fun `validateIntervalMinutes enforces 15 to 1440 minute boundaries`() {
        assertEquals(IntervalValidationResult.TooShort, ScheduleCalculator.validateIntervalMinutes(0L))
        assertEquals(IntervalValidationResult.TooShort, ScheduleCalculator.validateIntervalMinutes(14L))
        assertEquals(IntervalValidationResult.Valid(15L), ScheduleCalculator.validateIntervalMinutes(15L))
        assertEquals(IntervalValidationResult.Valid(40L), ScheduleCalculator.validateIntervalMinutes(40L))
        assertEquals(IntervalValidationResult.Valid(280L), ScheduleCalculator.validateIntervalMinutes(280L))
        assertEquals(IntervalValidationResult.Valid(1440L), ScheduleCalculator.validateIntervalMinutes(1440L))
        assertEquals(IntervalValidationResult.TooLong, ScheduleCalculator.validateIntervalMinutes(1441L))
    }

    @Test
    fun `DailySyncTime validates ranges and compares chronologically`() {
        assertThrows(IllegalArgumentException::class.java) { DailySyncTime(-1, 0) }
        assertThrows(IllegalArgumentException::class.java) { DailySyncTime(24, 0) }
        assertThrows(IllegalArgumentException::class.java) { DailySyncTime(12, -1) }
        assertThrows(IllegalArgumentException::class.java) { DailySyncTime(12, 60) }

        val early = DailySyncTime(0, 5)
        val late = DailySyncTime(23, 55)
        assertEquals(5, early.minutesOfDay)
        assertEquals(1435, late.minutesOfDay)
        assertTrue(early < late)
        assertEquals(
            listOf(early, DailySyncTime(9, 0), late),
            ScheduleCalculator.normalizeDailyTimes(listOf(late, early, DailySyncTime(9, 0), early))
        )
    }

    @Test
    fun `validateDailyTimeCandidate rejects duplicates, enforces 12-slot cap, and allows editing in place`() {
        val existing = listOf(DailySyncTime(8, 0), DailySyncTime(14, 30), DailySyncTime(21, 0))

        // Duplicate rejection when adding
        assertEquals(
            DailyTimeValidationResult.Duplicate,
            ScheduleCalculator.validateDailyTimeCandidate(DailySyncTime(14, 30), existing)
        )

        // Editing an existing slot in place ignores editingTarget (same time or shifted within 15m of itself)
        assertEquals(
            DailyTimeValidationResult.Valid,
            ScheduleCalculator.validateDailyTimeCandidate(
                candidate = DailySyncTime(14, 30),
                existing = existing,
                editingTarget = DailySyncTime(14, 30)
            )
        )
        assertEquals(
            DailyTimeValidationResult.Valid,
            ScheduleCalculator.validateDailyTimeCandidate(
                candidate = DailySyncTime(14, 35),
                existing = existing,
                editingTarget = DailySyncTime(14, 30)
            )
        )

        // Editing an existing slot into a duplicate of a DIFFERENT slot is still rejected
        assertEquals(
            DailyTimeValidationResult.Duplicate,
            ScheduleCalculator.validateDailyTimeCandidate(
                candidate = DailySyncTime(21, 0),
                existing = existing,
                editingTarget = DailySyncTime(14, 30)
            )
        )

        // Max 12 slots cap when adding
        val twelveSlots = (0 until SyncScheduleConfig.MAX_DAILY_SYNC_TIMES).map { idx ->
            DailySyncTime(idx * 2, 0)
        }
        assertEquals(
            DailyTimeValidationResult.MaxSlotsReached,
            ScheduleCalculator.validateDailyTimeCandidate(DailySyncTime(1, 0), twelveSlots)
        )
        // Editing one of the 12 slots in place is still permitted
        assertEquals(
            DailyTimeValidationResult.Valid,
            ScheduleCalculator.validateDailyTimeCandidate(
                candidate = DailySyncTime(1, 0),
                existing = twelveSlots,
                editingTarget = DailySyncTime(0, 0)
            )
        )
    }

    @Test
    fun `validateDailyTimeCandidate enforces 15-minute circular gap including midnight wrap-around`() {
        assertEquals(10, ScheduleCalculator.circularMinuteGap(DailySyncTime(23, 55), DailySyncTime(0, 5)))
        assertEquals(15, ScheduleCalculator.circularMinuteGap(DailySyncTime(23, 50), DailySyncTime(0, 5)))

        val lateNight = listOf(DailySyncTime(23, 55))
        val rejectedWrap = ScheduleCalculator.validateDailyTimeCandidate(DailySyncTime(0, 5), lateNight)
        assertTrue(rejectedWrap is DailyTimeValidationResult.TooClose)
        rejectedWrap as DailyTimeValidationResult.TooClose
        assertEquals(DailySyncTime(23, 55), rejectedWrap.conflictingTime)
        assertEquals(10, rejectedWrap.gapMinutes)

        // Symmetric check in reverse direction
        val earlyMorning = listOf(DailySyncTime(0, 5))
        val rejectedReverse = ScheduleCalculator.validateDailyTimeCandidate(DailySyncTime(23, 55), earlyMorning)
        assertTrue(rejectedReverse is DailyTimeValidationResult.TooClose)

        // Exactly 15 minutes across midnight is accepted
        assertEquals(
            DailyTimeValidationResult.Valid,
            ScheduleCalculator.validateDailyTimeCandidate(
                candidate = DailySyncTime(0, 5),
                existing = listOf(DailySyncTime(23, 50))
            )
        )

        // Within same day: 14 minutes apart rejected, 15 minutes apart accepted
        assertTrue(
            ScheduleCalculator.validateDailyTimeCandidate(
                candidate = DailySyncTime(9, 14),
                existing = listOf(DailySyncTime(9, 0))
            ) is DailyTimeValidationResult.TooClose
        )
        assertEquals(
            DailyTimeValidationResult.Valid,
            ScheduleCalculator.validateDailyTimeCandidate(
                candidate = DailySyncTime(9, 15),
                existing = listOf(DailySyncTime(9, 0))
            )
        )
    }

    @Test
    fun `nextScheduledInstant handles multiple slots, rollover, 60s grace window, and empty list`() {
        val utc = ZoneId.of("UTC")
        val slots = listOf(DailySyncTime(21, 0), DailySyncTime(9, 0), DailySyncTime(14, 30))

        // Empty list returns null
        assertNull(
            ScheduleCalculator.nextScheduledInstant(
                now = Instant.parse("2026-11-29T10:00:00Z"),
                zoneId = utc,
                times = emptyList()
            )
        )

        // Multiple slots same day: picks earliest future slot (14:30)
        assertEquals(
            Instant.parse("2026-11-29T14:30:00Z"),
            ScheduleCalculator.nextScheduledInstant(
                now = Instant.parse("2026-11-29T10:00:00Z"),
                zoneId = utc,
                times = slots
            )
        )

        // Within 60s grace window (14:29:15 -> 14:30 is only 45s away) skips to 21:00
        assertEquals(
            Instant.parse("2026-11-29T21:00:00Z"),
            ScheduleCalculator.nextScheduledInstant(
                now = Instant.parse("2026-11-29T14:29:15Z"),
                zoneId = utc,
                times = slots
            )
        )

        // Exactly at 60s boundary (14:29:00 -> cutoff is 14:30:00, requires strictly greater) skips to 21:00
        assertEquals(
            Instant.parse("2026-11-29T21:00:00Z"),
            ScheduleCalculator.nextScheduledInstant(
                now = Instant.parse("2026-11-29T14:29:00Z"),
                zoneId = utc,
                times = slots
            )
        )

        // Just outside 60s boundary (14:28:59 -> cutoff is 14:29:59) picks 14:30:00
        assertEquals(
            Instant.parse("2026-11-29T14:30:00Z"),
            ScheduleCalculator.nextScheduledInstant(
                now = Instant.parse("2026-11-29T14:28:59Z"),
                zoneId = utc,
                times = slots
            )
        )

        // After last slot of day rolls to tomorrow's earliest slot (09:00)
        assertEquals(
            Instant.parse("2026-11-30T09:00:00Z"),
            ScheduleCalculator.nextScheduledInstant(
                now = Instant.parse("2026-11-29T22:00:00Z"),
                zoneId = utc,
                times = slots
            )
        )

        // Midnight rollover within 60s grace window with single 00:00 slot skips to day+2
        assertEquals(
            Instant.parse("2026-12-01T00:00:00Z"),
            ScheduleCalculator.nextScheduledInstant(
                now = Instant.parse("2026-11-29T23:59:30Z"),
                zoneId = utc,
                times = listOf(DailySyncTime(0, 0))
            )
        )
    }

    @Test
    fun `nextScheduledInstant handles DST spring-forward gap cleanly`() {
        // America/New_York springs forward on 2026-03-08 at 02:00 EST -> 03:00 EDT.
        // Local time 02:30 does not exist; ZonedDateTime resolves it to 03:30-04:00 (07:30Z).
        val ny = ZoneId.of("America/New_York")
        val slots = listOf(DailySyncTime(2, 30))

        val beforeGap = ZonedDateTime.parse("2026-03-08T01:45:00-05:00[America/New_York]").toInstant()
        val expectedSpringForward = ZonedDateTime.parse("2026-03-08T03:30:00-04:00[America/New_York]").toInstant()
        assertEquals(
            expectedSpringForward,
            ScheduleCalculator.nextScheduledInstant(beforeGap, ny, slots)
        )

        // After the adjusted 03:30 EDT slot has passed, next run is 2026-03-09 02:30 EDT
        val afterGap = ZonedDateTime.parse("2026-03-08T03:31:00-04:00[America/New_York]").toInstant()
        val expectedNextDay = ZonedDateTime.parse("2026-03-09T02:30:00-04:00[America/New_York]").toInstant()
        assertEquals(
            expectedNextDay,
            ScheduleCalculator.nextScheduledInstant(afterGap, ny, slots)
        )
    }

    @Test
    fun `nextScheduledInstant handles DST fall-back overlap without double-firing`() {
        // America/New_York falls back on 2026-11-01 at 02:00 EDT -> 01:00 EST.
        // Local time 01:30 occurs twice; ZonedDateTime chooses the earlier offset (-04:00 = 05:30Z).
        val ny = ZoneId.of("America/New_York")
        val slots = listOf(DailySyncTime(1, 30))

        // Before first 01:30 EDT -> schedules at 01:30-04:00 (05:30Z)
        val beforeFirst = ZonedDateTime.parse("2026-11-01T01:00:00-04:00[America/New_York]").toInstant()
        val firstOccurrence = ZonedDateTime.parse("2026-11-01T01:30:00-04:00[America/New_York]").toInstant()
        assertEquals(
            firstOccurrence,
            ScheduleCalculator.nextScheduledInstant(beforeFirst, ny, slots)
        )

        // During the repeated 01:15 EST hour (06:15Z, after 05:30Z already ran) -> rolls to tomorrow 01:30 EST
        val duringSecondHour = ZonedDateTime.parse("2026-11-01T01:15:00-05:00[America/New_York]").toInstant()
        val tomorrowSlot = ZonedDateTime.parse("2026-11-02T01:30:00-05:00[America/New_York]").toInstant()
        assertEquals(
            tomorrowSlot,
            ScheduleCalculator.nextScheduledInstant(duringSecondHour, ny, slots)
        )
    }

    @Test
    fun `nextScheduledInstant adapts accurately to timezone changes`() {
        val now = Instant.parse("2026-11-29T12:00:00Z")
        val slots = listOf(DailySyncTime(9, 0), DailySyncTime(21, 0))

        // In UTC (12:00), next slot is 21:00Z
        assertEquals(
            Instant.parse("2026-11-29T21:00:00Z"),
            ScheduleCalculator.nextScheduledInstant(now, ZoneId.of("UTC"), slots)
        )

        // In America/New_York (07:00-05:00), next slot is 09:00-05:00 = 14:00Z
        assertEquals(
            Instant.parse("2026-11-29T14:00:00Z"),
            ScheduleCalculator.nextScheduledInstant(now, ZoneId.of("America/New_York"), slots)
        )

        // In Asia/Tokyo (21:00+09:00, inside 60s grace window of 21:00), next slot is tomorrow 09:00+09:00 = 00:00Z
        assertEquals(
            Instant.parse("2026-11-30T00:00:00Z"),
            ScheduleCalculator.nextScheduledInstant(now, ZoneId.of("Asia/Tokyo"), slots)
        )
    }

    @Test
    fun `suggestDefaultDailyTime avoids conflicting slots across midnight and consecutive hours`() {
        // Empty list defaults to 09:00
        assertEquals(
            DailySyncTime(9, 0),
            ScheduleCalculator.suggestDefaultDailyTime(emptyList())
        )

        // When [00:00, 23:00] exist, naive (23+1)%24=00:00 conflicts -> must suggest 01:00
        val wrapExisting = listOf(DailySyncTime(0, 0), DailySyncTime(23, 0))
        val wrapSuggested = ScheduleCalculator.suggestDefaultDailyTime(wrapExisting)
        assertEquals(DailySyncTime(1, 0), wrapSuggested)
        assertEquals(
            DailyTimeValidationResult.Valid,
            ScheduleCalculator.validateDailyTimeCandidate(wrapSuggested, wrapExisting)
        )

        // When multiple consecutive hours are occupied (08:00, 09:00, 10:00, 11:00), advances past all of them
        val consecutive = listOf(
            DailySyncTime(8, 0),
            DailySyncTime(9, 0),
            DailySyncTime(10, 0),
            DailySyncTime(11, 0)
        )
        val nextFree = ScheduleCalculator.suggestDefaultDailyTime(consecutive)
        assertEquals(DailySyncTime(12, 0), nextFree)
        assertEquals(
            DailyTimeValidationResult.Valid,
            ScheduleCalculator.validateDailyTimeCandidate(nextFree, consecutive)
        )

        // When wrap-around consecutive hours are occupied ([00:00, 01:00, 02:00, 23:00]), advances to 03:00
        val wrapConsecutive = listOf(
            DailySyncTime(0, 0),
            DailySyncTime(1, 0),
            DailySyncTime(2, 0),
            DailySyncTime(23, 0)
        )
        val wrapNextFree = ScheduleCalculator.suggestDefaultDailyTime(wrapConsecutive)
        assertEquals(DailySyncTime(3, 0), wrapNextFree)
        assertEquals(
            DailyTimeValidationResult.Valid,
            ScheduleCalculator.validateDailyTimeCandidate(wrapNextFree, wrapConsecutive)
        )
    }

    @Test
    fun `nextScheduledSlot returns upcoming slot across same-day, wrap-to-tomorrow, cutoff, empty, and DST`() {
        val utc = ZoneId.of("UTC")
        val slots = listOf(DailySyncTime(21, 0), DailySyncTime(9, 0), DailySyncTime(14, 30))

        // Empty list returns null
        assertNull(
            ScheduleCalculator.nextScheduledSlot(
                now = Instant.parse("2026-11-29T10:00:00Z"),
                zoneId = utc,
                times = emptyList()
            )
        )

        // Same-day upcoming slot
        assertEquals(
            DailySyncTime(14, 30),
            ScheduleCalculator.nextScheduledSlot(
                now = Instant.parse("2026-11-29T10:00:00Z"),
                zoneId = utc,
                times = slots
            )
        )

        // Within minLeadSeconds cutoff (14:29:15 -> 14:30 is 45s away) skips to 21:00
        assertEquals(
            DailySyncTime(21, 0),
            ScheduleCalculator.nextScheduledSlot(
                now = Instant.parse("2026-11-29T14:29:15Z"),
                zoneId = utc,
                times = slots,
                minLeadSeconds = 60L
            )
        )

        // Wrap to tomorrow's earliest slot after last slot of day
        assertEquals(
            DailySyncTime(9, 0),
            ScheduleCalculator.nextScheduledSlot(
                now = Instant.parse("2026-11-29T22:00:00Z"),
                zoneId = utc,
                times = slots
            )
        )

        // DST spring-forward boundary: returns configured DailySyncTime(2, 30) even though wall clock resolves to 03:30 EDT
        val ny = ZoneId.of("America/New_York")
        val springSlots = listOf(DailySyncTime(2, 30), DailySyncTime(18, 0))
        val beforeGap = ZonedDateTime.parse("2026-03-08T01:45:00-05:00[America/New_York]").toInstant()
        assertEquals(
            DailySyncTime(2, 30),
            ScheduleCalculator.nextScheduledSlot(beforeGap, ny, springSlots)
        )

        // DST fall-back overlap: during repeated 01:15 EST hour after 01:30 EDT already passed, picks next slot (18:00)
        val fallSlots = listOf(DailySyncTime(1, 30), DailySyncTime(18, 0))
        val duringSecondHour = ZonedDateTime.parse("2026-11-01T01:15:00-05:00[America/New_York]").toInstant()
        assertEquals(
            DailySyncTime(18, 0),
            ScheduleCalculator.nextScheduledSlot(duringSecondHour, ny, fallSlots)
        )
    }
}
