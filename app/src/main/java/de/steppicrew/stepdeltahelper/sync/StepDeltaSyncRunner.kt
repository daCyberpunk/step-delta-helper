package de.steppicrew.stepdeltahelper.sync

import android.content.Context
import android.os.RemoteException
import de.steppicrew.stepdeltahelper.data.DataStoreStepSyncStateStore
import de.steppicrew.stepdeltahelper.data.StepSyncStateRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.time.Instant
import java.time.ZoneId

sealed interface StepSyncOutcome {
    data class Success(
        val todayTotal: Long,
        val writtenDelta: Long,
        val chunksWritten: Int,
        val yesterdayFlushedDelta: Long,
        val yesterdayFlushedChunks: Int,
    ) : StepSyncOutcome

    data class SkippedMissingPermissions(
        val permissionStatus: StepPermissionStatus,
        val message: String,
    ) : StepSyncOutcome

    data class Failed(
        val error: Throwable,
        val isTransient: Boolean,
        val message: String,
    ) : StepSyncOutcome
}

object StepDeltaSyncRunner {

    private val syncMutex = Mutex()

    suspend fun runSync(
        context: Context,
        isBackground: Boolean,
        now: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): StepSyncOutcome {
        val appContext = context.applicationContext
        return runSync(
            gateway = RealHealthConnectStepGateway(appContext),
            stateStore = DataStoreStepSyncStateStore(appContext),
            isBackground = isBackground,
            now = now,
            zone = zone,
        )
    }

    suspend fun runSync(
        gateway: HealthConnectStepGateway,
        stateStore: StepSyncStateRepository,
        isBackground: Boolean,
        now: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): StepSyncOutcome = syncMutex.withLock {
        try {
            val permissions = gateway.checkPermissions()
            val permitted = if (isBackground) {
                permissions.canSyncInBackground
            } else {
                permissions.canSyncInForeground
            }
            if (!permitted) {
                val message = buildMissingPermissionMessage(permissions, isBackground)
                stateStore.recordSyncError(syncTime = now, errorMessage = message)
                return@withLock StepSyncOutcome.SkippedMissingPermissions(
                    permissionStatus = permissions,
                    message = message,
                )
            }

            val today = now.atZone(zone).toLocalDate()
            val todayStart = today.atStartOfDay(zone).toInstant()
            val yesterday = today.minusDays(1)
            var state = stateStore.readState()

            var yesterdayFlushedDelta = 0L
            var yesterdayFlushedChunks = 0
            val lastTime = state.lastTime
            if (state.lastDate == yesterday && lastTime != null && lastTime.isBefore(todayStart)) {
                val yesterdaySamsungTotal = gateway.readSamsungStepsForDate(yesterday, zone)
                val yesterdayCalc = StepDeltaCalculator.calculate(
                    lastDate = state.lastDate,
                    lastTotal = state.lastTotal,
                    lastTime = lastTime,
                    targetDate = yesterday,
                    currentTotal = yesterdaySamsungTotal,
                    endTime = todayStart,
                    zone = zone,
                )
                if (yesterdayCalc.intervalsToWrite.isNotEmpty()) {
                    gateway.writeStepIntervals(yesterdayCalc.intervalsToWrite, zone)
                }
                // Persist yesterday's completed flush immediately so a transient error while
                // reading/writing today's steps cannot re-flush yesterday on retry.
                stateStore.updateBaseline(
                    lastDate = yesterdayCalc.newLastDate,
                    lastTotal = yesterdayCalc.newLastTotal,
                    lastTime = yesterdayCalc.newLastTime,
                )
                state = state.copy(
                    lastDate = yesterdayCalc.newLastDate,
                    lastTotal = yesterdayCalc.newLastTotal,
                    lastTime = yesterdayCalc.newLastTime,
                )
                yesterdayFlushedDelta = yesterdayCalc.delta
                yesterdayFlushedChunks = yesterdayCalc.intervalsToWrite.size
            }

            val todaySamsungTotal = gateway.readSamsungStepsForDate(today, zone)
            val todayCalc = StepDeltaCalculator.calculate(
                lastDate = state.lastDate,
                lastTotal = state.lastTotal,
                lastTime = state.lastTime,
                targetDate = today,
                currentTotal = todaySamsungTotal,
                endTime = now,
                zone = zone,
            )
            if (todayCalc.intervalsToWrite.isNotEmpty()) {
                gateway.writeStepIntervals(todayCalc.intervalsToWrite, zone)
            }

            val totalWrittenDelta = yesterdayFlushedDelta + todayCalc.delta
            val totalChunksWritten = yesterdayFlushedChunks + todayCalc.intervalsToWrite.size
            stateStore.recordSyncSuccess(
                lastDate = todayCalc.newLastDate,
                lastTotal = todayCalc.newLastTotal,
                lastTime = todayCalc.newLastTime,
                syncTime = now,
                writtenDelta = totalWrittenDelta,
                chunksWritten = totalChunksWritten,
            )

            StepSyncOutcome.Success(
                todayTotal = todayCalc.newLastTotal,
                writtenDelta = totalWrittenDelta,
                chunksWritten = totalChunksWritten,
                yesterdayFlushedDelta = yesterdayFlushedDelta,
                yesterdayFlushedChunks = yesterdayFlushedChunks,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val message = formatErrorMessage(e)
            tryRecordSyncError(stateStore, now, message)
            StepSyncOutcome.Failed(
                error = e,
                isTransient = isTransientException(e),
                message = message,
            )
        }
    }

    suspend fun resetTodayBaseline(
        context: Context,
        now: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): StepSyncOutcome {
        val appContext = context.applicationContext
        return resetTodayBaseline(
            gateway = RealHealthConnectStepGateway(appContext),
            stateStore = DataStoreStepSyncStateStore(appContext),
            now = now,
            zone = zone,
        )
    }

    suspend fun resetTodayBaseline(
        gateway: HealthConnectStepGateway,
        stateStore: StepSyncStateRepository,
        now: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): StepSyncOutcome = syncMutex.withLock {
        try {
            val permissions = gateway.checkPermissions()
            if (!permissions.canSyncInForeground) {
                val message = buildMissingPermissionMessage(permissions, isBackground = false)
                stateStore.recordSyncError(syncTime = now, errorMessage = message)
                return@withLock StepSyncOutcome.SkippedMissingPermissions(
                    permissionStatus = permissions,
                    message = message,
                )
            }
            val today = now.atZone(zone).toLocalDate()
            val todaySamsungTotal = gateway.readSamsungStepsForDate(today, zone)
            stateStore.resetTodayBaseline(
                today = today,
                currentTotal = todaySamsungTotal,
                now = now,
            )
            StepSyncOutcome.Success(
                todayTotal = todaySamsungTotal.coerceAtLeast(0L),
                writtenDelta = 0L,
                chunksWritten = 0,
                yesterdayFlushedDelta = 0L,
                yesterdayFlushedChunks = 0,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val message = formatErrorMessage(e)
            tryRecordSyncError(stateStore, now, message)
            StepSyncOutcome.Failed(
                error = e,
                isTransient = isTransientException(e),
                message = message,
            )
        }
    }

    private fun buildMissingPermissionMessage(
        permissions: StepPermissionStatus,
        isBackground: Boolean,
    ): String = when {
        !permissions.sdkAvailable -> "Health Connect is not available on this device."
        !permissions.hasReadSteps && !permissions.hasWriteSteps ->
            "Missing Health Connect Read steps and Write steps permissions."
        !permissions.hasReadSteps -> "Missing Health Connect Read steps permission."
        !permissions.hasWriteSteps -> "Missing Health Connect Write steps permission."
        isBackground && !permissions.hasBackgroundRead ->
            "Missing Health Connect background read permission."
        else -> "Missing required Health Connect permissions."
    }

    internal fun isTransientException(error: Throwable): Boolean =
        generateSequence(error) { it.cause }.any { cause ->
            cause is IOException || cause is RemoteException
        }

    private suspend fun tryRecordSyncError(
        stateStore: StepSyncStateRepository,
        syncTime: Instant,
        message: String,
    ) {
        try {
            stateStore.recordSyncError(syncTime = syncTime, errorMessage = message)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Preserve the original sync failure if persisting diagnostic state also fails.
        }
    }

    private fun formatErrorMessage(error: Exception): String {
        val typeName = error.javaClass.simpleName.ifEmpty { "Exception" }
        val detail = error.message?.trim().orEmpty()
        return if (detail.isEmpty()) typeName else "$typeName: $detail"
    }
}
