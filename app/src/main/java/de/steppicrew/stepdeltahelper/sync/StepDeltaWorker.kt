package de.steppicrew.stepdeltahelper.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

class StepDeltaWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return when (
            val outcome = StepDeltaSyncRunner.runSync(
                context = applicationContext,
                isBackground = true,
            )
        ) {
            is StepSyncOutcome.Success -> Result.success()
            is StepSyncOutcome.SkippedMissingPermissions -> Result.success()
            is StepSyncOutcome.Failed -> {
                if (outcome.isTransient && runAttemptCount < MAX_TRANSIENT_RETRIES) {
                    Result.retry()
                } else {
                    Result.success()
                }
            }
        }
    }

    private companion object {
        const val MAX_TRANSIENT_RETRIES = 3
    }
}
