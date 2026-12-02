package me.azraftaohid.usagehook.sync

import me.azraftaohid.usagehook.data.DailySyncTime
import me.azraftaohid.usagehook.data.SyncScheduleConfig
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.abs

sealed interface IntervalValidationResult {
    data class Valid(val minutes: Long) : IntervalValidationResult
    data object TooShort : IntervalValidationResult
    data object TooLong : IntervalValidationResult
}

sealed interface DailyTimeValidationResult {
    data object Valid : DailyTimeValidationResult
    data object Duplicate : DailyTimeValidationResult
    data object MaxSlotsReached : DailyTimeValidationResult
    data class TooClose(
        val conflictingTime: DailySyncTime,
        val gapMinutes: Int
    ) : DailyTimeValidationResult
}

object ScheduleCalculator {

    private const val MINUTES_PER_DAY = 24 * 60

    fun validateIntervalMinutes(minutes: Long): IntervalValidationResult {
        return when {
            minutes < SyncScheduleConfig.MIN_INTERVAL_MINUTES -> IntervalValidationResult.TooShort
            minutes > SyncScheduleConfig.MAX_INTERVAL_MINUTES -> IntervalValidationResult.TooLong
            else -> IntervalValidationResult.Valid(minutes)
        }
    }

    fun circularMinuteGap(a: DailySyncTime, b: DailySyncTime): Int {
        val diff = abs(a.minutesOfDay - b.minutesOfDay)
        return minOf(diff, MINUTES_PER_DAY - diff)
    }

    fun validateDailyTimeCandidate(
        candidate: DailySyncTime,
        existing: List<DailySyncTime>,
        editingTarget: DailySyncTime? = null
    ): DailyTimeValidationResult {
        val normalizedExisting = normalizeDailyTimes(existing)
        val others = if (editingTarget != null) {
            normalizedExisting.filterNot { it == editingTarget }
        } else {
            normalizedExisting
        }

        if (others.any { it == candidate }) {
            return DailyTimeValidationResult.Duplicate
        }

        if (editingTarget == null && normalizedExisting.size >= SyncScheduleConfig.MAX_DAILY_SYNC_TIMES) {
            return DailyTimeValidationResult.MaxSlotsReached
        }

        val conflicting = others.firstOrNull { other ->
            circularMinuteGap(candidate, other) < SyncScheduleConfig.MIN_DAILY_TIME_GAP_MINUTES
        }
        if (conflicting != null) {
            return DailyTimeValidationResult.TooClose(
                conflictingTime = conflicting,
                gapMinutes = circularMinuteGap(candidate, conflicting)
            )
        }

        return DailyTimeValidationResult.Valid
    }

    fun normalizeDailyTimes(times: List<DailySyncTime>): List<DailySyncTime> {
        return SyncScheduleConfig.normalizeDailyTimes(times)
    }

    fun suggestDefaultDailyTime(existing: List<DailySyncTime>): DailySyncTime {
        val normalized = normalizeDailyTimes(existing)
        val start = normalized.lastOrNull()?.let { DailySyncTime((it.hour + 1) % 24, 0) }
            ?: DailySyncTime(9, 0)
        if (normalized.size >= SyncScheduleConfig.MAX_DAILY_SYNC_TIMES) {
            return start
        }

        // Prefer clean whole-hour candidates first.
        for (hourOffset in 0 until 24) {
            val candidate = DailySyncTime((start.hour + hourOffset) % 24, 0)
            if (validateDailyTimeCandidate(candidate, normalized) == DailyTimeValidationResult.Valid) {
                return candidate
            }
        }

        // Fall back to 15-minute increments if all whole hours are blocked by nearby slots.
        for (step in 0 until (MINUTES_PER_DAY / SyncScheduleConfig.MIN_DAILY_TIME_GAP_MINUTES)) {
            val minutesOfDay = (start.minutesOfDay + step * SyncScheduleConfig.MIN_DAILY_TIME_GAP_MINUTES) % MINUTES_PER_DAY
            val candidate = DailySyncTime(minutesOfDay / 60, minutesOfDay % 60)
            if (validateDailyTimeCandidate(candidate, normalized) == DailyTimeValidationResult.Valid) {
                return candidate
            }
        }

        return start
    }

    fun nextScheduledInstant(
        now: Instant,
        zoneId: ZoneId,
        times: List<DailySyncTime>,
        minLeadSeconds: Long = 60L
    ): Instant? {
        return nextScheduledCandidate(now, zoneId, times, minLeadSeconds)?.first
    }

    fun nextScheduledSlot(
        now: Instant,
        zoneId: ZoneId,
        times: List<DailySyncTime>,
        minLeadSeconds: Long = 60L
    ): DailySyncTime? {
        return nextScheduledCandidate(now, zoneId, times, minLeadSeconds)?.second
    }

    private fun nextScheduledCandidate(
        now: Instant,
        zoneId: ZoneId,
        times: List<DailySyncTime>,
        minLeadSeconds: Long
    ): Pair<Instant, DailySyncTime>? {
        if (times.isEmpty()) return null
        val normalized = normalizeDailyTimes(times)
        val cutoff = now.plusSeconds(minLeadSeconds.coerceAtLeast(0L))
        val today = now.atZone(zoneId).toLocalDate()

        var earliest: Pair<Instant, DailySyncTime>? = null
        for (dayOffset in 0L..2L) {
            val date = today.plusDays(dayOffset)
            for (time in normalized) {
                val candidateInstant = ZonedDateTime.of(
                    date,
                    LocalTime.of(time.hour, time.minute),
                    zoneId
                ).toInstant()
                if (candidateInstant.isAfter(cutoff)) {
                    if (earliest == null || candidateInstant.isBefore(earliest.first)) {
                        earliest = candidateInstant to time
                    }
                }
            }
        }
        return earliest
    }
}
