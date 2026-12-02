package me.azraftaohid.usagehook.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.await
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.azraftaohid.usagehook.data.AppSettings
import me.azraftaohid.usagehook.data.DailySyncTime
import me.azraftaohid.usagehook.data.SyncScheduleConfig
import me.azraftaohid.usagehook.data.SyncScheduleMode
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit

data class ScheduleWorkSnapshot(
    val periodicWorkInfo: WorkInfo? = null,
    val dailyWorkInfo: WorkInfo? = null
)

interface SyncScheduleController {
    suspend fun syncSchedule(
        enabled: Boolean,
        scheduleConfig: SyncScheduleConfig,
        wifiOnly: Boolean
    )

    suspend fun chainNextDailySlotIfNeeded(settings: AppSettings)

    suspend fun reconcileOnStartup(settings: AppSettings)

    suspend fun rescheduleOnTimeChange(settings: AppSettings)

    fun observeScheduleWork(): Flow<ScheduleWorkSnapshot>
}

sealed interface ScheduleAction {
    data object CancelAll : ScheduleAction

    data class EnqueuePeriodic(
        val intervalMinutes: Long,
        val wifiOnly: Boolean
    ) : ScheduleAction

    data class EnqueueDailyOneTime(
        val initialDelayMs: Long,
        val targetInstant: Instant,
        val wifiOnly: Boolean
    ) : ScheduleAction
}

internal data class WorkCandidate<T>(
    val payload: T,
    val state: WorkInfo.State,
    val nextScheduleTimeMillis: Long
)

internal fun computeScheduleAction(
    enabled: Boolean,
    scheduleConfig: SyncScheduleConfig,
    wifiOnly: Boolean,
    now: Instant = Instant.now(),
    zoneId: ZoneId = ZoneId.systemDefault()
): ScheduleAction {
    if (!enabled) {
        return ScheduleAction.CancelAll
    }

    return when (scheduleConfig.mode) {
        SyncScheduleMode.INTERVAL -> {
            val intervalMinutes = scheduleConfig.intervalMinutes.coerceIn(
                SyncScheduleConfig.MIN_INTERVAL_MINUTES,
                SyncScheduleConfig.MAX_INTERVAL_MINUTES
            )
            ScheduleAction.EnqueuePeriodic(
                intervalMinutes = intervalMinutes,
                wifiOnly = wifiOnly
            )
        }

        SyncScheduleMode.DAILY_TIMES -> {
            val nextInstant = ScheduleCalculator.nextScheduledInstant(
                now = now,
                zoneId = zoneId,
                times = scheduleConfig.scheduledTimes
            )
            if (nextInstant == null) {
                ScheduleAction.CancelAll
            } else {
                val delayMs = Duration.between(now, nextInstant).toMillis().coerceAtLeast(0L)
                ScheduleAction.EnqueueDailyOneTime(
                    initialDelayMs = delayMs,
                    targetInstant = nextInstant,
                    wifiOnly = wifiOnly
                )
            }
        }
    }
}

internal fun <T> selectActiveCandidate(candidates: List<WorkCandidate<T>>): T? {
    val bestValidEnqueued = candidates
        .asSequence()
        .filter {
            it.state == WorkInfo.State.ENQUEUED &&
                it.nextScheduleTimeMillis > 0L &&
                it.nextScheduleTimeMillis != Long.MAX_VALUE
        }
        .minByOrNull { it.nextScheduleTimeMillis }
    if (bestValidEnqueued != null) {
        return bestValidEnqueued.payload
    }
    return candidates.firstOrNull { it.state == WorkInfo.State.RUNNING }?.payload
}

internal fun extractNextScheduledTimeMs(
    settings: AppSettings,
    workSnapshot: ScheduleWorkSnapshot
): Long? {
    if (!settings.autoSyncEnabled || settings.scheduleConfig.hasNoScheduledTimes) {
        return null
    }
    val activeWork = when (settings.scheduleConfig.mode) {
        SyncScheduleMode.INTERVAL -> workSnapshot.periodicWorkInfo
        SyncScheduleMode.DAILY_TIMES -> workSnapshot.dailyWorkInfo
    } ?: return null

    return if (
        activeWork.state == WorkInfo.State.ENQUEUED &&
        activeWork.nextScheduleTimeMillis > 0L &&
        activeWork.nextScheduleTimeMillis != Long.MAX_VALUE
    ) {
        activeWork.nextScheduleTimeMillis
    } else {
        null
    }
}

class SyncScheduler(
    context: Context,
    private val nowProvider: () -> Instant = Instant::now,
    private val zoneProvider: () -> ZoneId = ZoneId::systemDefault
) : SyncScheduleController {

    private val workManager: WorkManager = WorkManager.getInstance(context.applicationContext)
    private val scheduleMutex = Mutex()

    override suspend fun syncSchedule(
        enabled: Boolean,
        scheduleConfig: SyncScheduleConfig,
        wifiOnly: Boolean
    ) {
        scheduleMutex.withLock {
            applyScheduleLocked(
                enabled = enabled,
                scheduleConfig = scheduleConfig,
                wifiOnly = wifiOnly
            )
        }
    }

    override suspend fun chainNextDailySlotIfNeeded(settings: AppSettings) {
        scheduleMutex.withLock {
            if (!settings.autoSyncEnabled ||
                settings.scheduleConfig.mode != SyncScheduleMode.DAILY_TIMES ||
                settings.scheduleConfig.scheduledTimes.isEmpty()
            ) {
                return@withLock
            }

            // Prevent stacking a duplicate chain if UI or SyncTimeChangeReceiver already enqueued
            // a replacement job while this worker was finishing.
            val existing = workManager
                .getWorkInfosForUniqueWorkFlow(UNIQUE_SCHEDULED_WORK_NAME)
                .first()
            if (existing.any { it.state == WorkInfo.State.ENQUEUED }) {
                return@withLock
            }

            enqueueNextDailyOneTimeLocked(
                scheduledTimes = settings.scheduleConfig.scheduledTimes,
                wifiOnly = settings.wifiOnly,
                policy = ExistingWorkPolicy.APPEND_OR_REPLACE
            )
        }
    }

    override suspend fun reconcileOnStartup(settings: AppSettings) {
        scheduleMutex.withLock {
            if (!settings.autoSyncEnabled) {
                cancelAllLocked()
                return@withLock
            }

            when (settings.scheduleConfig.mode) {
                SyncScheduleMode.INTERVAL -> {
                    workManager.cancelUniqueWork(UNIQUE_SCHEDULED_WORK_NAME).await()
                    val existing = workManager
                        .getWorkInfosForUniqueWorkFlow(UNIQUE_PERIODIC_WORK_NAME)
                        .first()
                    val hasActive = existing.any {
                        it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING
                    }
                    if (!hasActive) {
                        enqueuePeriodicLocked(
                            intervalMinutes = settings.scheduleConfig.intervalMinutes,
                            wifiOnly = settings.wifiOnly
                        )
                    }
                }

                SyncScheduleMode.DAILY_TIMES -> {
                    workManager.cancelUniqueWork(UNIQUE_PERIODIC_WORK_NAME).await()
                    if (settings.scheduleConfig.scheduledTimes.isEmpty()) {
                        workManager.cancelUniqueWork(UNIQUE_SCHEDULED_WORK_NAME).await()
                        return@withLock
                    }

                    val existing = workManager
                        .getWorkInfosForUniqueWorkFlow(UNIQUE_SCHEDULED_WORK_NAME)
                        .first()
                    val hasActive = existing.any {
                        it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING
                    }
                    if (!hasActive) {
                        enqueueNextDailyOneTimeLocked(
                            scheduledTimes = settings.scheduleConfig.scheduledTimes,
                            wifiOnly = settings.wifiOnly,
                            policy = ExistingWorkPolicy.REPLACE
                        )
                    }
                }
            }
        }
    }

    override suspend fun rescheduleOnTimeChange(settings: AppSettings) {
        scheduleMutex.withLock {
            if (!settings.autoSyncEnabled ||
                settings.scheduleConfig.mode != SyncScheduleMode.DAILY_TIMES ||
                settings.scheduleConfig.scheduledTimes.isEmpty()
            ) {
                return@withLock
            }

            val existing = workManager
                .getWorkInfosForUniqueWorkFlow(UNIQUE_SCHEDULED_WORK_NAME)
                .first()
            if (existing.any { it.state == WorkInfo.State.RUNNING }) {
                return@withLock
            }

            enqueueNextDailyOneTimeLocked(
                scheduledTimes = settings.scheduleConfig.scheduledTimes,
                wifiOnly = settings.wifiOnly,
                policy = ExistingWorkPolicy.REPLACE
            )
        }
    }

    override fun observeScheduleWork(): Flow<ScheduleWorkSnapshot> {
        return combine(
            workManager.getWorkInfosForUniqueWorkFlow(UNIQUE_PERIODIC_WORK_NAME),
            workManager.getWorkInfosForUniqueWorkFlow(UNIQUE_SCHEDULED_WORK_NAME)
        ) { periodicInfos, dailyInfos ->
            ScheduleWorkSnapshot(
                periodicWorkInfo = selectActiveWorkInfo(periodicInfos),
                dailyWorkInfo = selectActiveWorkInfo(dailyInfos)
            )
        }
    }

    private fun selectActiveWorkInfo(infos: List<WorkInfo>): WorkInfo? {
        return selectActiveCandidate(
            infos.map { info ->
                WorkCandidate(
                    payload = info,
                    state = info.state,
                    nextScheduleTimeMillis = info.nextScheduleTimeMillis
                )
            }
        )
    }

    private suspend fun applyScheduleLocked(
        enabled: Boolean,
        scheduleConfig: SyncScheduleConfig,
        wifiOnly: Boolean
    ) {
        when (
            val action = computeScheduleAction(
                enabled = enabled,
                scheduleConfig = scheduleConfig,
                wifiOnly = wifiOnly,
                now = nowProvider(),
                zoneId = zoneProvider()
            )
        ) {
            ScheduleAction.CancelAll -> cancelAllLocked()

            is ScheduleAction.EnqueuePeriodic -> {
                workManager.cancelUniqueWork(UNIQUE_SCHEDULED_WORK_NAME).await()
                enqueuePeriodicLocked(
                    intervalMinutes = action.intervalMinutes,
                    wifiOnly = action.wifiOnly
                )
            }

            is ScheduleAction.EnqueueDailyOneTime -> {
                workManager.cancelUniqueWork(UNIQUE_PERIODIC_WORK_NAME).await()
                enqueueNextDailyOneTimeLocked(
                    scheduledTimes = scheduleConfig.scheduledTimes,
                    wifiOnly = action.wifiOnly,
                    policy = ExistingWorkPolicy.REPLACE
                )
            }
        }
    }

    private suspend fun enqueuePeriodicLocked(
        intervalMinutes: Long,
        wifiOnly: Boolean
    ) {
        val coercedMinutes = intervalMinutes.coerceIn(
            SyncScheduleConfig.MIN_INTERVAL_MINUTES,
            SyncScheduleConfig.MAX_INTERVAL_MINUTES
        )
        workManager.enqueueUniquePeriodicWork(
            UNIQUE_PERIODIC_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            buildPeriodicRequest(
                intervalMinutes = coercedMinutes,
                wifiOnly = wifiOnly
            )
        ).await()
    }

    private suspend fun enqueueNextDailyOneTimeLocked(
        scheduledTimes: List<DailySyncTime>,
        wifiOnly: Boolean,
        policy: ExistingWorkPolicy
    ) {
        val now = nowProvider()
        val nextInstant = ScheduleCalculator.nextScheduledInstant(
            now = now,
            zoneId = zoneProvider(),
            times = scheduledTimes
        ) ?: return
        val delayMs = Duration.between(now, nextInstant).toMillis().coerceAtLeast(0L)
        workManager.enqueueUniqueWork(
            UNIQUE_SCHEDULED_WORK_NAME,
            policy,
            buildDailyOneTimeRequest(delayMs = delayMs, wifiOnly = wifiOnly)
        ).await()
    }

    private suspend fun cancelAllLocked() {
        workManager.cancelUniqueWork(UNIQUE_PERIODIC_WORK_NAME).await()
        workManager.cancelUniqueWork(UNIQUE_SCHEDULED_WORK_NAME).await()
    }

    private fun buildConstraints(wifiOnly: Boolean): Constraints {
        return Constraints.Builder()
            .setRequiredNetworkType(
                if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
            )
            .build()
    }

    private fun buildPeriodicRequest(
        intervalMinutes: Long,
        wifiOnly: Boolean
    ): PeriodicWorkRequest {
        return PeriodicWorkRequestBuilder<UsageSyncWorker>(
            repeatInterval = intervalMinutes,
            repeatIntervalTimeUnit = TimeUnit.MINUTES
        )
            .addTag(TAG_AUTO_SYNC)
            .addTag(TAG_MODE_INTERVAL)
            .setConstraints(buildConstraints(wifiOnly))
            .setBackoffCriteria(
                BackoffPolicy.EXPONENTIAL,
                BACKOFF_DELAY_MINUTES,
                TimeUnit.MINUTES
            )
            .build()
    }

    private fun buildDailyOneTimeRequest(
        delayMs: Long,
        wifiOnly: Boolean
    ): OneTimeWorkRequest {
        return OneTimeWorkRequestBuilder<UsageSyncWorker>()
            .addTag(TAG_AUTO_SYNC)
            .addTag(TAG_MODE_DAILY_TIMES)
            .setInitialDelay(delayMs.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
            .setConstraints(buildConstraints(wifiOnly))
            .setBackoffCriteria(
                BackoffPolicy.EXPONENTIAL,
                BACKOFF_DELAY_MINUTES,
                TimeUnit.MINUTES
            )
            .build()
    }

    companion object {
        const val UNIQUE_PERIODIC_WORK_NAME = "usage_hook_periodic_sync"
        const val UNIQUE_SCHEDULED_WORK_NAME = "usage_hook_scheduled_sync"
        const val TAG_AUTO_SYNC = "usage_hook_auto_sync"
        const val TAG_MODE_INTERVAL = "usage_hook_mode_interval"
        const val TAG_MODE_DAILY_TIMES = "usage_hook_mode_daily_times"
        private const val BACKOFF_DELAY_MINUTES = 15L
    }
}
