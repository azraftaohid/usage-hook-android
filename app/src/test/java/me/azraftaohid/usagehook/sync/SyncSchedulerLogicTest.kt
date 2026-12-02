package me.azraftaohid.usagehook.sync

import androidx.work.WorkInfo
import me.azraftaohid.usagehook.data.AppSettings
import me.azraftaohid.usagehook.data.DailySyncTime
import me.azraftaohid.usagehook.data.DeliveryLogEntry
import me.azraftaohid.usagehook.data.DeliveryOutcome
import me.azraftaohid.usagehook.data.SyncScheduleConfig
import me.azraftaohid.usagehook.data.SyncScheduleMode
import me.azraftaohid.usagehook.data.SyncTrigger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

class SyncSchedulerLogicTest {

    @Test
    fun `computeScheduleAction plans disabled, INTERVAL, and empty or populated DAILY_TIMES`() {
        val now = Instant.parse("2026-11-29T10:00:00Z")
        val utc = ZoneId.of("UTC")

        // Disabled cancels everything regardless of mode
        assertEquals(
            ScheduleAction.CancelAll,
            computeScheduleAction(
                enabled = false,
                scheduleConfig = SyncScheduleConfig(
                    mode = SyncScheduleMode.INTERVAL,
                    intervalMinutes = 40L
                ),
                wifiOnly = true,
                now = now,
                zoneId = utc
            )
        )

        // INTERVAL mode enqueues periodic with clamped minutes and wifiOnly constraint
        assertEquals(
            ScheduleAction.EnqueuePeriodic(intervalMinutes = 40L, wifiOnly = true),
            computeScheduleAction(
                enabled = true,
                scheduleConfig = SyncScheduleConfig(
                    mode = SyncScheduleMode.INTERVAL,
                    intervalMinutes = 40L
                ),
                wifiOnly = true,
                now = now,
                zoneId = utc
            )
        )
        assertEquals(
            ScheduleAction.EnqueuePeriodic(intervalMinutes = 15L, wifiOnly = false),
            computeScheduleAction(
                enabled = true,
                scheduleConfig = SyncScheduleConfig(
                    mode = SyncScheduleMode.INTERVAL,
                    intervalMinutes = 5L
                ),
                wifiOnly = false,
                now = now,
                zoneId = utc
            )
        )

        // DAILY_TIMES with empty times cancels all work
        assertEquals(
            ScheduleAction.CancelAll,
            computeScheduleAction(
                enabled = true,
                scheduleConfig = SyncScheduleConfig(
                    mode = SyncScheduleMode.DAILY_TIMES,
                    scheduledTimes = emptyList()
                ),
                wifiOnly = false,
                now = now,
                zoneId = utc
            )
        )

        // DAILY_TIMES with populated times computes exact initial delay to next slot
        val dailyAction = computeScheduleAction(
            enabled = true,
            scheduleConfig = SyncScheduleConfig(
                mode = SyncScheduleMode.DAILY_TIMES,
                scheduledTimes = listOf(DailySyncTime(14, 30), DailySyncTime(21, 0))
            ),
            wifiOnly = true,
            now = now,
            zoneId = utc
        )
        assertEquals(
            ScheduleAction.EnqueueDailyOneTime(
                initialDelayMs = (4L * 60L + 30L) * 60_000L,
                targetInstant = Instant.parse("2026-11-29T14:30:00Z"),
                wifiOnly = true
            ),
            dailyAction
        )
    }

    @Test
    fun `selectActiveCandidate ignores terminal states, prefers earliest valid ENQUEUED, and falls back to RUNNING`() {
        // Terminal states only -> null
        assertNull(
            selectActiveCandidate(
                listOf(
                    WorkCandidate("succeeded", WorkInfo.State.SUCCEEDED, 1_000L),
                    WorkCandidate("cancelled", WorkInfo.State.CANCELLED, 2_000L),
                    WorkCandidate("failed", WorkInfo.State.FAILED, 3_000L)
                )
            )
        )

        // Picks earliest valid ENQUEUED even when RUNNING and SUCCEEDED exist
        val picked = selectActiveCandidate(
            listOf(
                WorkCandidate("stale-succeeded", WorkInfo.State.SUCCEEDED, 100L),
                WorkCandidate("invalid-zero", WorkInfo.State.ENQUEUED, 0L),
                WorkCandidate("invalid-max", WorkInfo.State.ENQUEUED, Long.MAX_VALUE),
                WorkCandidate("later-enqueued", WorkInfo.State.ENQUEUED, 5_000L),
                WorkCandidate("running-now", WorkInfo.State.RUNNING, 1_000L),
                WorkCandidate("earliest-enqueued", WorkInfo.State.ENQUEUED, 3_000L)
            )
        )
        assertEquals("earliest-enqueued", picked)

        // Falls back to RUNNING when no ENQUEUED has a valid schedule timestamp
        val runningFallback = selectActiveCandidate(
            listOf(
                WorkCandidate("stale-succeeded", WorkInfo.State.SUCCEEDED, 500L),
                WorkCandidate("enqueued-unset", WorkInfo.State.ENQUEUED, Long.MAX_VALUE),
                WorkCandidate("running-now", WorkInfo.State.RUNNING, Long.MAX_VALUE)
            )
        )
        assertEquals("running-now", runningFallback)

        // Returns null when ENQUEUED has only invalid timestamps and nothing is RUNNING
        assertNull(
            selectActiveCandidate(
                listOf(
                    WorkCandidate("enqueued-zero", WorkInfo.State.ENQUEUED, 0L),
                    WorkCandidate("enqueued-max", WorkInfo.State.ENQUEUED, Long.MAX_VALUE)
                )
            )
        )
    }

    @Test
    fun `extractNextScheduledTimeMs isolates active mode WorkInfo and ignores stale other-mode work`() {
        val periodicMs = 1_750_000_111_000L
        val dailyMs = 1_750_000_222_000L

        val periodicInfo = WorkInfo(
            id = UUID.randomUUID(),
            state = WorkInfo.State.ENQUEUED,
            tags = setOf(SyncScheduler.TAG_AUTO_SYNC, SyncScheduler.TAG_MODE_INTERVAL),
            nextScheduleTimeMillis = periodicMs
        )
        val dailyInfo = WorkInfo(
            id = UUID.randomUUID(),
            state = WorkInfo.State.ENQUEUED,
            tags = setOf(SyncScheduler.TAG_AUTO_SYNC, SyncScheduler.TAG_MODE_DAILY_TIMES),
            nextScheduleTimeMillis = dailyMs
        )
        val bothSnapshot = ScheduleWorkSnapshot(
            periodicWorkInfo = periodicInfo,
            dailyWorkInfo = dailyInfo
        )

        val intervalSettings = AppSettings(
            autoSyncEnabled = true,
            scheduleConfig = SyncScheduleConfig(
                mode = SyncScheduleMode.INTERVAL,
                intervalMinutes = 60L
            )
        )
        val dailySettings = AppSettings(
            autoSyncEnabled = true,
            scheduleConfig = SyncScheduleConfig(
                mode = SyncScheduleMode.DAILY_TIMES,
                scheduledTimes = listOf(DailySyncTime(9, 0))
            )
        )

        // INTERVAL mode reads only periodicWorkInfo, ignoring dailyWorkInfo
        assertEquals(periodicMs, extractNextScheduledTimeMs(intervalSettings, bothSnapshot))
        assertNull(
            extractNextScheduledTimeMs(
                intervalSettings,
                ScheduleWorkSnapshot(periodicWorkInfo = null, dailyWorkInfo = dailyInfo)
            )
        )

        // DAILY_TIMES mode reads only dailyWorkInfo, ignoring stale periodicWorkInfo
        assertEquals(dailyMs, extractNextScheduledTimeMs(dailySettings, bothSnapshot))
        assertNull(
            extractNextScheduledTimeMs(
                dailySettings,
                ScheduleWorkSnapshot(periodicWorkInfo = periodicInfo, dailyWorkInfo = null)
            )
        )

        // Empty daily times or paused auto-sync always return null
        assertNull(
            extractNextScheduledTimeMs(
                dailySettings.copy(
                    scheduleConfig = dailySettings.scheduleConfig.copy(scheduledTimes = emptyList())
                ),
                bothSnapshot
            )
        )
        assertNull(
            extractNextScheduledTimeMs(
                intervalSettings.copy(autoSyncEnabled = false),
                bothSnapshot
            )
        )
    }

    @Test
    fun `UsageSyncWorker shouldChainNextSlot handles retry, mode, tags, isStopped, failure, and toggle matrix`() {
        val dailyTags = setOf(SyncScheduler.TAG_AUTO_SYNC, SyncScheduler.TAG_MODE_DAILY_TIMES)
        val intervalTags = setOf(SyncScheduler.TAG_AUTO_SYNC, SyncScheduler.TAG_MODE_INTERVAL)

        val dailySettings = AppSettings(
            autoSyncEnabled = true,
            scheduleConfig = SyncScheduleConfig(
                mode = SyncScheduleMode.DAILY_TIMES,
                scheduledTimes = listOf(DailySyncTime(9, 0), DailySyncTime(21, 0))
            )
        )
        val intervalSettings = AppSettings(
            autoSyncEnabled = true,
            scheduleConfig = SyncScheduleConfig(
                mode = SyncScheduleMode.INTERVAL,
                intervalMinutes = 60L,
                scheduledTimes = listOf(DailySyncTime(9, 0))
            )
        )
        val disabledSettings = dailySettings.copy(autoSyncEnabled = false)
        val emptyTimesSettings = dailySettings.copy(
            scheduleConfig = dailySettings.scheduleConfig.copy(scheduledTimes = emptyList())
        )

        val successOutcome = MultiSyncOutcome(
            trigger = SyncTrigger.AUTO,
            shouldRetry = false
        )
        val retryableOutcome = MultiSyncOutcome(
            trigger = SyncTrigger.AUTO,
            shouldRetry = true
        )
        val permanentFailureOutcome = MultiSyncOutcome(
            trigger = SyncTrigger.AUTO,
            results = listOf(
                WebhookSyncResult(
                    webhookId = "wh-1",
                    webhookName = "Hook",
                    outcome = DeliveryOutcome.PERMANENT_FAILURE,
                    entry = DeliveryLogEntry(
                        id = "log-1",
                        timestampMs = 1_000L,
                        webhookId = "wh-1",
                        webhookName = "Hook",
                        trigger = SyncTrigger.AUTO,
                        outcome = DeliveryOutcome.PERMANENT_FAILURE
                    ),
                    shouldRetry = false
                )
            ),
            shouldRetry = false
        )

        // 1) Retryable under max attempts -> false (WorkManager will retry current slot)
        assertFalse(
            UsageSyncWorker.shouldChainNextSlot(
                outcome = retryableOutcome,
                runAttemptCount = 0,
                settings = dailySettings,
                workerTags = dailyTags,
                isStopped = false
            )
        )
        assertFalse(
            UsageSyncWorker.shouldChainNextSlot(
                outcome = retryableOutcome,
                runAttemptCount = UsageSyncWorker.MAX_RETRY_ATTEMPTS - 1,
                settings = dailySettings,
                workerTags = dailyTags,
                isStopped = false
            )
        )

        // 2) Retryable at max attempts -> true (must chain next slot instead of stopping chain)
        assertTrue(
            UsageSyncWorker.shouldChainNextSlot(
                outcome = retryableOutcome,
                runAttemptCount = UsageSyncWorker.MAX_RETRY_ATTEMPTS,
                settings = dailySettings,
                workerTags = dailyTags,
                isStopped = false
            )
        )

        // 3) Success in DAILY_TIMES with daily tag -> true
        assertTrue(
            UsageSyncWorker.shouldChainNextSlot(
                outcome = successOutcome,
                runAttemptCount = 0,
                settings = dailySettings,
                workerTags = dailyTags,
                isStopped = false
            )
        )

        // 4) Success in INTERVAL -> false
        assertFalse(
            UsageSyncWorker.shouldChainNextSlot(
                outcome = successOutcome,
                runAttemptCount = 0,
                settings = intervalSettings,
                workerTags = dailyTags,
                isStopped = false
            )
        )

        // 5) Permanent failure in DAILY_TIMES -> true
        assertTrue(
            UsageSyncWorker.shouldChainNextSlot(
                outcome = permanentFailureOutcome,
                runAttemptCount = 0,
                settings = dailySettings,
                workerTags = dailyTags,
                isStopped = false
            )
        )

        // 6) AutoSync disabled mid-run -> false
        assertFalse(
            UsageSyncWorker.shouldChainNextSlot(
                outcome = successOutcome,
                runAttemptCount = 0,
                settings = disabledSettings,
                workerTags = dailyTags,
                isStopped = false
            )
        )

        // 7) Empty scheduled times -> false
        assertFalse(
            UsageSyncWorker.shouldChainNextSlot(
                outcome = successOutcome,
                runAttemptCount = 0,
                settings = emptyTimesSettings,
                workerTags = dailyTags,
                isStopped = false
            )
        )

        // 8) In-flight INTERVAL worker finishing after user switched to DAILY_TIMES -> false (lacks TAG_MODE_DAILY_TIMES)
        assertFalse(
            UsageSyncWorker.shouldChainNextSlot(
                outcome = successOutcome,
                runAttemptCount = 0,
                settings = dailySettings,
                workerTags = intervalTags,
                isStopped = false
            )
        )

        // 9) Stopped worker -> false (cancelled/replaced by WorkManager)
        assertFalse(
            UsageSyncWorker.shouldChainNextSlot(
                outcome = successOutcome,
                runAttemptCount = 0,
                settings = dailySettings,
                workerTags = dailyTags,
                isStopped = true
            )
        )
    }
}
