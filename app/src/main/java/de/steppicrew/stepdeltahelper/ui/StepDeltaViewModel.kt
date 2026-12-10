package de.steppicrew.stepdeltahelper.ui

import android.app.Application
import android.os.PowerManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.steppicrew.stepdeltahelper.data.DataStoreStepSyncStateStore
import de.steppicrew.stepdeltahelper.data.StepSyncState
import de.steppicrew.stepdeltahelper.sync.RealHealthConnectStepGateway
import de.steppicrew.stepdeltahelper.sync.StepDeltaSyncRunner
import de.steppicrew.stepdeltahelper.sync.StepPermissionStatus
import de.steppicrew.stepdeltahelper.sync.StepSyncScheduler
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class StepDeltaUiState(
    val syncState: StepSyncState = StepSyncState(),
    val permissionStatus: StepPermissionStatus = StepPermissionStatus(
        sdkAvailable = false,
        hasReadSteps = false,
        hasWriteSteps = false,
        hasBackgroundRead = false,
    ),
    val isBatteryUnrestricted: Boolean = false,
    val isSyncing: Boolean = false,
)

class StepDeltaViewModel(application: Application) : AndroidViewModel(application) {

    private val stateStore = DataStoreStepSyncStateStore(application)
    private val gateway = RealHealthConnectStepGateway(application)
    private val powerManager: PowerManager? = application.getSystemService(PowerManager::class.java)

    private val permissionStatusFlow = MutableStateFlow(
        StepPermissionStatus(
            sdkAvailable = false,
            hasReadSteps = false,
            hasWriteSteps = false,
            hasBackgroundRead = false,
        ),
    )
    private val batteryUnrestrictedFlow = MutableStateFlow(readBatteryUnrestricted())
    private val isSyncingFlow = MutableStateFlow(false)

    val uiState: StateFlow<StepDeltaUiState> = combine(
        stateStore.stateFlow,
        permissionStatusFlow,
        batteryUnrestrictedFlow,
        isSyncingFlow,
    ) { syncState, permissionStatus, isBatteryUnrestricted, isSyncing ->
        StepDeltaUiState(
            syncState = syncState,
            permissionStatus = permissionStatus,
            isBatteryUnrestricted = isBatteryUnrestricted,
            isSyncing = isSyncing,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = StepDeltaUiState(
            isBatteryUnrestricted = batteryUnrestrictedFlow.value,
        ),
    )

    init {
        refreshEnvironmentStatus()
    }

    fun refreshEnvironmentStatus() {
        batteryUnrestrictedFlow.value = readBatteryUnrestricted()
        viewModelScope.launch {
            permissionStatusFlow.value = runCatching {
                gateway.checkPermissions()
            }.getOrElse {
                StepPermissionStatus(
                    sdkAvailable = false,
                    hasReadSteps = false,
                    hasWriteSteps = false,
                    hasBackgroundRead = false,
                )
            }
        }
    }

    fun runNow() {
        if (isSyncingFlow.value) return
        viewModelScope.launch {
            isSyncingFlow.value = true
            try {
                StepDeltaSyncRunner.runSync(
                    context = getApplication(),
                    isBackground = false,
                )
                refreshEnvironmentStatus()
            } finally {
                isSyncingFlow.value = false
            }
        }
    }

    fun setPeriodicEnabled(enabled: Boolean) {
        viewModelScope.launch {
            stateStore.setWorkerEnabled(enabled)
            StepSyncScheduler.setPeriodicEnabled(getApplication(), enabled)
        }
    }

    fun resetTodayBaseline() {
        if (isSyncingFlow.value) return
        viewModelScope.launch {
            isSyncingFlow.value = true
            try {
                StepDeltaSyncRunner.resetTodayBaseline(getApplication())
                refreshEnvironmentStatus()
            } finally {
                isSyncingFlow.value = false
            }
        }
    }

    private fun readBatteryUnrestricted(): Boolean {
        val packageName = getApplication<Application>().packageName
        return powerManager?.isIgnoringBatteryOptimizations(packageName) == true
    }
}
