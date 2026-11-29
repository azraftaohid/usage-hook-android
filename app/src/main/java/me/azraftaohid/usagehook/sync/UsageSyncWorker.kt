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
        return when (val outcome = app.container.syncCoordinator.runSync(SyncTrigger.SCHEDULED)) {
            is SyncOutcome.Success -> Result.success()
            is SyncOutcome.Failure -> if (outcome.shouldRetry && runAttemptCount < 3) Result.retry() else Result.failure()
            is SyncOutcome.Skipped -> if (outcome.shouldRetry && runAttemptCount < 3) Result.retry() else Result.success()
        }
    }
}
