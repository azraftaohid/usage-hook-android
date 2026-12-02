package me.azraftaohid.usagehook.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import me.azraftaohid.usagehook.UsageHookApp
import me.azraftaohid.usagehook.data.AppSettings
import me.azraftaohid.usagehook.data.SyncScheduleMode
import me.azraftaohid.usagehook.data.SyncTrigger

class UsageSyncWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? UsageHookApp ?: return Result.failure()
        val outcome = app.container.syncCoordinator.runSyncAll(SyncTrigger.AUTO)
        val result = mapOutcomeToWorkResult(outcome, runAttemptCount)
        if (result == Result.retry()) {
            return result
        }
        val latestSettings = app.container.settingsRepository.getCurrentSettings()
        if (
            shouldChainNextSlot(
                outcome = outcome,
                runAttemptCount = runAttemptCount,
                settings = latestSettings,
                workerTags = tags,
                isStopped = isStopped
            )
        ) {
            app.container.syncScheduler.chainNextDailySlotIfNeeded(latestSettings)
        }
        return result
    }

    companion object {
        const val MAX_RETRY_ATTEMPTS = 3

        internal fun mapOutcomeToWorkResult(
            outcome: MultiSyncOutcome,
            runAttemptCount: Int
        ): Result {
            return if (outcome.shouldRetry && runAttemptCount < MAX_RETRY_ATTEMPTS) {
                Result.retry()
            } else {
                Result.success()
            }
        }

        internal fun shouldChainNextSlot(
            outcome: MultiSyncOutcome,
            runAttemptCount: Int,
            settings: AppSettings,
            workerTags: Set<String>,
            isStopped: Boolean
        ): Boolean {
            if (isStopped || !workerTags.contains(SyncScheduler.TAG_MODE_DAILY_TIMES)) {
                return false
            }
            if (outcome.shouldRetry && runAttemptCount < MAX_RETRY_ATTEMPTS) {
                return false
            }
            return settings.autoSyncEnabled &&
                settings.scheduleConfig.mode == SyncScheduleMode.DAILY_TIMES &&
                settings.scheduleConfig.scheduledTimes.isNotEmpty()
        }
    }
}
