package me.azraftaohid.usagehook.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import me.azraftaohid.usagehook.UsageHookApp
import me.azraftaohid.usagehook.data.SyncTrigger

class UsageSyncWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? UsageHookApp ?: return Result.failure()
        val outcome = app.container.syncCoordinator.runSyncAll(SyncTrigger.AUTO)
        return mapOutcomeToWorkResult(outcome, runAttemptCount)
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
    }
}
