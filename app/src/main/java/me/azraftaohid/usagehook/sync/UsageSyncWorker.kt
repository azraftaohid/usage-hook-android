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
        val outcome = app.container.syncCoordinator.runSync(SyncTrigger.SCHEDULED)
        return mapOutcomeToWorkResult(outcome, runAttemptCount)
    }

    companion object {
        const val MAX_RETRY_ATTEMPTS = 3

        internal fun mapOutcomeToWorkResult(
            outcome: SyncOutcome,
            runAttemptCount: Int
        ): Result {
            return when (outcome) {
                is SyncOutcome.Success -> Result.success()
                is SyncOutcome.Failure -> {
                    if (outcome.shouldRetry && runAttemptCount < MAX_RETRY_ATTEMPTS) {
                        Result.retry()
                    } else {
                        Result.failure()
                    }
                }
                is SyncOutcome.Skipped -> {
                    if (outcome.shouldRetry && runAttemptCount < MAX_RETRY_ATTEMPTS) {
                        Result.retry()
                    } else {
                        Result.success()
                    }
                }
            }
        }
    }
}
