package de.steppicrew.stepdeltahelper.sync

import android.content.Context
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

object StepSyncScheduler {
    const val UNIQUE_PERIODIC_WORK: String = "step_delta_periodic"
    const val UNIQUE_ONE_TIME_WORK: String = "step_delta_one_time"

    private const val REPEAT_INTERVAL_MINUTES: Long = 15L

    fun ensurePeriodicScheduled(context: Context) {
        val request = PeriodicWorkRequestBuilder<StepDeltaWorker>(
            REPEAT_INTERVAL_MINUTES,
            TimeUnit.MINUTES,
        ).build()
        WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
            UNIQUE_PERIODIC_WORK,
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }

    fun setPeriodicEnabled(context: Context, enabled: Boolean) {
        val workManager = WorkManager.getInstance(context.applicationContext)
        if (enabled) {
            val request = PeriodicWorkRequestBuilder<StepDeltaWorker>(
                REPEAT_INTERVAL_MINUTES,
                TimeUnit.MINUTES,
            ).build()
            workManager.enqueueUniquePeriodicWork(
                UNIQUE_PERIODIC_WORK,
                ExistingPeriodicWorkPolicy.UPDATE,
                request,
            )
        } else {
            workManager.cancelUniqueWork(UNIQUE_PERIODIC_WORK)
        }
    }

    fun enqueueOneTimeNow(context: Context) {
        val request = OneTimeWorkRequestBuilder<StepDeltaWorker>().build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            UNIQUE_ONE_TIME_WORK,
            ExistingWorkPolicy.KEEP,
            request,
        )
    }
}
