package de.steppicrew.stepdeltahelper

import android.app.Application
import de.steppicrew.stepdeltahelper.data.DataStoreStepSyncStateStore
import de.steppicrew.stepdeltahelper.sync.StepSyncScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class StepDeltaApp : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        val stateStore = DataStoreStepSyncStateStore(this)
        appScope.launch {
            val state = stateStore.readState()
            if (state.workerEnabled) {
                StepSyncScheduler.ensurePeriodicScheduled(this@StepDeltaApp)
            }
        }
    }
}
