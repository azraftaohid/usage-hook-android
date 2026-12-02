package me.azraftaohid.usagehook.ui

import me.azraftaohid.usagehook.data.DailySyncTime
import me.azraftaohid.usagehook.data.SyncScheduleConfig
import me.azraftaohid.usagehook.data.SyncScheduleMode
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import java.util.concurrent.TimeUnit

internal fun formatRelativeTime(
    timestampMs: Long,
    nowMs: Long = System.currentTimeMillis()
): String {
    val diffMs = (nowMs - timestampMs).coerceAtLeast(0L)
    val minutes = TimeUnit.MILLISECONDS.toMinutes(diffMs)
    return when {
        minutes < 1L -> "just now"
        minutes < 60L -> "${minutes}m ago"
        minutes < 24L * 60L -> "${minutes / 60L}h ago"
        else -> {
            val formatter = DateTimeFormatter.ofPattern("MMM d, HH:mm", Locale.getDefault())
            Instant.ofEpochMilli(timestampMs)
                .atZone(ZoneId.systemDefault())
                .format(formatter)
        }
    }
}

internal fun formatExactTimestamp(
    timestampMs: Long,
    zone: ZoneId = ZoneId.systemDefault()
): String {
    val formatter = DateTimeFormatter.ofPattern("MMM d, HH:mm:ss", Locale.getDefault())
    return Instant.ofEpochMilli(timestampMs)
        .atZone(zone)
        .format(formatter)
}

internal fun formatNextScheduleTime(
    nextScheduledAtMs: Long,
    is24Hour: Boolean = true,
    zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault()
): String {
    val scheduled = Instant.ofEpochMilli(nextScheduledAtMs).atZone(zone)
    val today = LocalDate.now(zone)
    val pattern = if (scheduled.toLocalDate() == today) {
        if (is24Hour) "HH:mm" else "h:mm a"
    } else {
        if (is24Hour) "MMM d, HH:mm" else "MMM d, h:mm a"
    }
    return scheduled.format(DateTimeFormatter.ofPattern(pattern, locale))
}

internal fun formatDuration(durationMs: Long): String {
    val safeMs = durationMs.coerceAtLeast(0L)
    val totalSeconds = safeMs / 1_000L
    if (totalSeconds == 0L) return "0m"
    if (totalSeconds < 60L) return "${totalSeconds}s"

    val totalMinutes = totalSeconds / 60L
    val hours = totalMinutes / 60L
    val minutes = totalMinutes % 60L
    return when {
        hours == 0L -> "${minutes}m"
        minutes == 0L -> "${hours}h"
        else -> "${hours}h ${minutes}m"
    }
}

internal fun formatShortDayOfWeek(
    isoDate: String,
    locale: Locale = Locale.getDefault()
): String {
    return runCatching {
        LocalDate.parse(isoDate).dayOfWeek.getDisplayName(TextStyle.SHORT, locale)
    }.getOrDefault(isoDate.takeLast(2))
}

internal fun formatChartDateLabel(
    isoDate: String,
    isToday: Boolean,
    locale: Locale = Locale.getDefault()
): String {
    val formatted = runCatching {
        val date = LocalDate.parse(isoDate)
        val formatter = DateTimeFormatter.ofPattern("EEE, MMM d", locale)
        date.format(formatter)
    }.getOrDefault(isoDate)
    return if (isToday) "Today · $formatted" else formatted
}

internal fun formatTargetDatesSummary(targetDates: List<String>): String? {
    if (targetDates.isEmpty()) return null
    val sorted = targetDates.distinct().sorted()
    return if (sorted.size == 1) {
        sorted.first()
    } else {
        "${sorted.first()} → ${sorted.last()}"
    }
}

internal fun formatShortIsoDate(
    isoDate: String,
    locale: Locale = Locale.getDefault(),
    referenceYear: Int = LocalDate.now().year
): String {
    return runCatching {
        val date = LocalDate.parse(isoDate)
        val pattern = if (date.year != referenceYear) "MMM d, yyyy" else "MMM d"
        date.format(DateTimeFormatter.ofPattern(pattern, locale))
    }.getOrDefault(isoDate)
}

internal fun formatDateRange(
    start: LocalDate,
    end: LocalDate,
    locale: Locale = Locale.getDefault(),
    referenceYear: Int = LocalDate.now().year
): String {
    val includeYear = start.year != end.year || end.year != referenceYear
    val pattern = if (includeYear) "MMM d, yyyy" else "MMM d"
    val formatter = DateTimeFormatter.ofPattern(pattern, locale)
    return if (start == end) {
        start.format(formatter)
    } else {
        "${start.format(formatter)} – ${end.format(formatter)}"
    }
}

internal fun formatByteSize(
    bytes: Int,
    locale: Locale = Locale.getDefault()
): String {
    val safeBytes = bytes.coerceAtLeast(0)
    return when {
        safeBytes < 1024 -> "$safeBytes B"
        safeBytes < 1024 * 1024 -> String.format(locale, "%.1f KB", safeBytes / 1024.0)
        else -> String.format(locale, "%.1f MB", safeBytes / (1024.0 * 1024.0))
    }
}

internal fun formatIntervalMinutes(minutes: Long): String {
    val safeMinutes = minutes.coerceAtLeast(1L)
    val hours = safeMinutes / 60L
    val remMinutes = safeMinutes % 60L
    return when {
        hours == 0L -> "${remMinutes}m"
        remMinutes == 0L -> "${hours}h"
        else -> "${hours}h ${remMinutes}m"
    }
}

internal fun formatDailySyncTime(
    time: DailySyncTime,
    is24Hour: Boolean,
    locale: Locale = Locale.getDefault()
): String {
    val pattern = if (is24Hour) "HH:mm" else "h:mm a"
    return LocalTime.of(time.hour, time.minute)
        .format(DateTimeFormatter.ofPattern(pattern, locale))
}

internal fun formatHomeScheduleBadgeText(
    autoSyncEnabled: Boolean,
    config: SyncScheduleConfig,
    is24Hour: Boolean,
    locale: Locale = Locale.getDefault()
): String {
    if (!autoSyncEnabled) return "Paused"
    return when (config.mode) {
        SyncScheduleMode.INTERVAL -> "Auto · ${formatIntervalMinutes(config.intervalMinutes)}"
        SyncScheduleMode.DAILY_TIMES -> when (config.scheduledTimes.size) {
            0 -> "Setup needed"
            1 -> "Auto · ${formatDailySyncTime(config.scheduledTimes.first(), is24Hour, locale)}"
            else -> "Auto · ${config.scheduledTimes.size}×/day"
        }
    }
}

internal fun formatSettingsSchedulePrimaryText(
    config: SyncScheduleConfig,
    is24Hour: Boolean,
    locale: Locale = Locale.getDefault()
): String {
    return when (config.mode) {
        SyncScheduleMode.INTERVAL -> {
            val safeMinutes = config.intervalMinutes.coerceAtLeast(1L)
            val hours = safeMinutes / 60L
            val remMinutes = safeMinutes % 60L
            when {
                hours == 0L -> if (remMinutes == 1L) "Every minute" else "Every $remMinutes minutes"
                remMinutes == 0L -> if (hours == 1L) "Every hour" else "Every $hours hours"
                else -> "Every ${formatIntervalMinutes(safeMinutes)}"
            }
        }

        SyncScheduleMode.DAILY_TIMES -> {
            if (config.scheduledTimes.isEmpty()) {
                "No daily times set"
            } else {
                val formatted = config.scheduledTimes.joinToString(", ") { time ->
                    formatDailySyncTime(time, is24Hour, locale)
                }
                "Daily at $formatted"
            }
        }
    }
}

internal fun formatHomeSchedulePrimaryText(
    autoSyncEnabled: Boolean,
    config: SyncScheduleConfig,
    networkLabel: String,
    is24Hour: Boolean,
    locale: Locale = Locale.getDefault()
): String {
    if (!autoSyncEnabled) return "Auto-sync paused"
    return when (config.mode) {
        SyncScheduleMode.INTERVAL ->
            "Every ${formatIntervalMinutes(config.intervalMinutes)} · $networkLabel"

        SyncScheduleMode.DAILY_TIMES -> when (config.scheduledTimes.size) {
            0 -> "No sync times set"
            1, 2 -> {
                val formatted = config.scheduledTimes.joinToString(", ") { time ->
                    formatDailySyncTime(time, is24Hour, locale)
                }
                "Daily at $formatted · $networkLabel"
            }
            else -> "Daily (${config.scheduledTimes.size} times) · $networkLabel"
        }
    }
}
