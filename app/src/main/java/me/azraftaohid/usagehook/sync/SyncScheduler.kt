package me.azraftaohid.usagehook.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import me.azraftaohid.usagehook.data.SyncInterval
import java.util.concurrent.TimeUnit

interface SyncScheduleController {
    fun syncSchedule(
        enabled: Boolean,
        interval: SyncInterval,
        wifiOnly: Boolean
    )

    fun observeWorkInfo(): Flow<WorkInfo?>
}

class SyncScheduler(context: Context) : SyncScheduleController {

    private val workManager: WorkManager = WorkManager.getInstance(context.applicationContext)

    override fun syncSchedule(
        enabled: Boolean,
        interval: SyncInterval,
        wifiOnly: Boolean
    ) {
        if (!enabled) {
            workManager.cancelUniqueWork(UNIQUE_WORK_NAME)
            return
        }

        val constraints = Constraints.Builder()
            .setRequiredNetworkType(
                if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
            )
            .build()

        val request = PeriodicWorkRequestBuilder<UsageSyncWorker>(
            repeatInterval = interval.hours,
            repeatIntervalTimeUnit = TimeUnit.HOURS
        )
            .setConstraints(constraints)
            .setBackoffCriteria(
                BackoffPolicy.EXPONENTIAL,
                15L,
                TimeUnit.MINUTES
            )
            .build()

        workManager.enqueueUniquePeriodicWork(
            UNIQUE_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
    }

    override fun observeWorkInfo(): Flow<WorkInfo?> {
        return workManager.getWorkInfosForUniqueWorkFlow(UNIQUE_WORK_NAME)
            .map { infos -> infos.firstOrNull() }
    }

    companion object {
        const val UNIQUE_WORK_NAME = "usage_hook_periodic_sync"
    }
}
