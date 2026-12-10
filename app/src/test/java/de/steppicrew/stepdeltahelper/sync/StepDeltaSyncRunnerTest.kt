package de.steppicrew.stepdeltahelper.sync

import android.os.RemoteException
import de.steppicrew.stepdeltahelper.data.StepSyncState
import de.steppicrew.stepdeltahelper.data.StepSyncStateRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class StepDeltaSyncRunnerTest {

    private val zone: ZoneId = ZoneId.of("Europe/Berlin")
    private val today: LocalDate = LocalDate.of(2026, 12, 10)
    private val yesterday: LocalDate = today.minusDays(1)

    private fun instantOn(date: LocalDate, hour: Int, minute: Int, second: Int = 0): Instant =
        ZonedDateTime.of(date.year, date.monthValue, date.dayOfMonth, hour, minute, second, 0, zone)
            .toInstant()

    @Test
    fun `midnight rollover flushes yesterday final window and today initial window in one sync`() =
        runBlocking {
            val stateStore = InMemoryStepSyncStateStore(
                StepSyncState(
                    lastDate = yesterday,
                    lastTotal = 9_800L,
                    lastTime = instantOn(yesterday, 23, 50),
                ),
            )
            val gateway = FakeHealthConnectStepGateway(
                stepsByDate = mutableMapOf(
                    yesterday to 9_950L,
                    today to 75L,
                ),
            )
            val syncTime = instantOn(today, 0, 5)
            val todayStart = today.atStartOfDay(zone).toInstant()

            val outcome = StepDeltaSyncRunner.runSync(
                gateway = gateway,
                stateStore = stateStore,
                isBackground = true,
                now = syncTime,
                zone = zone,
            )

            assertTrue(outcome is StepSyncOutcome.Success)
            val success = outcome as StepSyncOutcome.Success
            assertEquals(150L, success.yesterdayFlushedDelta)
            assertEquals(1, success.yesterdayFlushedChunks)
            assertEquals(75L, success.todayTotal)
            assertEquals(225L, success.writtenDelta)
            assertEquals(2, success.chunksWritten)

            assertEquals(listOf(yesterday, today), gateway.readDates)
            assertEquals(2, gateway.writtenBatches.size)

            val yesterdayInterval = gateway.writtenBatches[0].single()
            assertEquals(instantOn(yesterday, 23, 50), yesterdayInterval.startTime)
            assertEquals(todayStart, yesterdayInterval.endTime)
            assertEquals(150L, yesterdayInterval.count)

            val todayInterval = gateway.writtenBatches[1].single()
            assertEquals(todayStart, todayInterval.startTime)
            assertEquals(syncTime, todayInterval.endTime)
            assertEquals(75L, todayInterval.count)

            val saved = stateStore.readState()
            assertEquals(today, saved.lastDate)
            assertEquals(75L, saved.lastTotal)
            assertEquals(syncTime, saved.lastTime)
            assertEquals(syncTime, saved.lastSyncTime)
            assertEquals(225L, saved.lastWrittenDelta)
            assertEquals(2, saved.lastChunksWritten)
            assertNull(saved.lastError)
        }

    @Test
    fun `midnight rollover persists yesterday flush even if today read fails transiently`() =
        runBlocking {
            val stateStore = InMemoryStepSyncStateStore(
                StepSyncState(
                    lastDate = yesterday,
                    lastTotal = 9_800L,
                    lastTime = instantOn(yesterday, 23, 50),
                ),
            )
            var failTodayOnce = true
            val gateway = FakeHealthConnectStepGateway(
                stepsByDate = mutableMapOf(
                    yesterday to 9_950L,
                    today to 75L,
                ),
                onReadDate = { date ->
                    if (date == today && failTodayOnce) {
                        failTodayOnce = false
                        throw IOException("Transient Health Connect IPC timeout")
                    }
                },
            )
            val syncTime = instantOn(today, 0, 5)
            val todayStart = today.atStartOfDay(zone).toInstant()

            val firstOutcome = StepDeltaSyncRunner.runSync(
                gateway = gateway,
                stateStore = stateStore,
                isBackground = true,
                now = syncTime,
                zone = zone,
            )

            assertTrue(firstOutcome is StepSyncOutcome.Failed)
            val failed = firstOutcome as StepSyncOutcome.Failed
            assertTrue(failed.isTransient)
            assertEquals(1, gateway.writtenBatches.size)
            assertEquals(150L, gateway.writtenBatches.single().single().count)

            val afterFailure = stateStore.readState()
            assertEquals(yesterday, afterFailure.lastDate)
            assertEquals(9_950L, afterFailure.lastTotal)
            assertEquals(todayStart, afterFailure.lastTime)
            assertNotNull(afterFailure.lastError)

            // Retry 30 seconds later: yesterday must not be re-read or double-written.
            val retryTime = instantOn(today, 0, 5, 30)
            val retryOutcome = StepDeltaSyncRunner.runSync(
                gateway = gateway,
                stateStore = stateStore,
                isBackground = true,
                now = retryTime,
                zone = zone,
            )

            assertTrue(retryOutcome is StepSyncOutcome.Success)
            assertEquals(listOf(yesterday, today, today), gateway.readDates)
            assertEquals(2, gateway.writtenBatches.size)
            assertEquals(75L, gateway.writtenBatches[1].single().count)
            assertNull(stateStore.readState().lastError)
        }

    @Test
    fun `multi-day offline gap skips yesterday flush and catches up today only`() = runBlocking {
        val threeDaysAgo = today.minusDays(3)
        val stateStore = InMemoryStepSyncStateStore(
            StepSyncState(
                lastDate = threeDaysAgo,
                lastTotal = 11_200L,
                lastTime = instantOn(threeDaysAgo, 21, 0),
            ),
        )
        val gateway = FakeHealthConnectStepGateway(
            stepsByDate = mutableMapOf(
                yesterday to 8_400L,
                today to 1_250L,
            ),
        )
        val syncTime = instantOn(today, 10, 0)

        val outcome = StepDeltaSyncRunner.runSync(
            gateway = gateway,
            stateStore = stateStore,
            isBackground = true,
            now = syncTime,
            zone = zone,
        )

        assertTrue(outcome is StepSyncOutcome.Success)
        assertEquals(listOf(today), gateway.readDates)
        assertEquals(1, gateway.writtenBatches.size)
        assertEquals(1_250L, gateway.writtenBatches.single().single().count)
    }

    @Test
    fun `transient zero read preserves high-water mark without duplicate rewrite on next tick`() =
        runBlocking {
            val stateStore = InMemoryStepSyncStateStore(
                StepSyncState(
                    lastDate = today,
                    lastTotal = 4_200L,
                    lastTime = instantOn(today, 11, 0),
                ),
            )
            val gateway = FakeHealthConnectStepGateway(
                stepsByDate = mutableMapOf(today to 0L),
            )

            // Tick 1 at 11:15: Samsung Health transiently returns 0 steps.
            val emptyReadOutcome = StepDeltaSyncRunner.runSync(
                gateway = gateway,
                stateStore = stateStore,
                isBackground = true,
                now = instantOn(today, 11, 15),
                zone = zone,
            )
            assertTrue(emptyReadOutcome is StepSyncOutcome.Success)
            assertTrue(gateway.writtenBatches.isEmpty())
            assertEquals(4_200L, stateStore.readState().lastTotal)
            assertEquals(instantOn(today, 11, 15), stateStore.readState().lastTime)

            // Tick 2 at 11:30: Samsung Health returns 4,200 again -> still 0 delta, no duplicate write.
            gateway.stepsByDate[today] = 4_200L
            val sameTotalOutcome = StepDeltaSyncRunner.runSync(
                gateway = gateway,
                stateStore = stateStore,
                isBackground = true,
                now = instantOn(today, 11, 30),
                zone = zone,
            )
            assertTrue(sameTotalOutcome is StepSyncOutcome.Success)
            assertTrue(gateway.writtenBatches.isEmpty())
            assertEquals(4_200L, stateStore.readState().lastTotal)

            // Tick 3 at 11:45: Samsung Health rises to 4,360 -> only the 160 new steps are written.
            gateway.stepsByDate[today] = 4_360L
            val recoveryOutcome = StepDeltaSyncRunner.runSync(
                gateway = gateway,
                stateStore = stateStore,
                isBackground = true,
                now = instantOn(today, 11, 45),
                zone = zone,
            )
            assertTrue(recoveryOutcome is StepSyncOutcome.Success)
            assertEquals(1, gateway.writtenBatches.size)
            val written = gateway.writtenBatches.single().single()
            assertEquals(160L, written.count)
            assertEquals(instantOn(today, 11, 30), written.startTime)
            assertEquals(instantOn(today, 11, 45), written.endTime)
            assertEquals(4_360L, stateStore.readState().lastTotal)
        }

    @Test
    fun `background run without background permission skips cleanly while foreground run succeeds`() =
        runBlocking {
            val stateStore = InMemoryStepSyncStateStore(
                StepSyncState(
                    lastDate = today,
                    lastTotal = 1_000L,
                    lastTime = instantOn(today, 13, 0),
                ),
            )
            val gateway = FakeHealthConnectStepGateway(
                permissions = StepPermissionStatus(
                    sdkAvailable = true,
                    hasReadSteps = true,
                    hasWriteSteps = true,
                    hasBackgroundRead = false,
                ),
                stepsByDate = mutableMapOf(today to 1_240L),
            )
            val syncTime = instantOn(today, 13, 15)

            val backgroundOutcome = StepDeltaSyncRunner.runSync(
                gateway = gateway,
                stateStore = stateStore,
                isBackground = true,
                now = syncTime,
                zone = zone,
            )

            assertTrue(backgroundOutcome is StepSyncOutcome.SkippedMissingPermissions)
            assertTrue(gateway.readDates.isEmpty())
            assertTrue(gateway.writtenBatches.isEmpty())
            assertNotNull(stateStore.readState().lastError)
            assertEquals(1_000L, stateStore.readState().lastTotal)

            val foregroundOutcome = StepDeltaSyncRunner.runSync(
                gateway = gateway,
                stateStore = stateStore,
                isBackground = false,
                now = syncTime,
                zone = zone,
            )

            assertTrue(foregroundOutcome is StepSyncOutcome.Success)
            assertEquals(1, gateway.writtenBatches.size)
            assertEquals(240L, gateway.writtenBatches.single().single().count)
            assertNull(stateStore.readState().lastError)
            assertEquals(1_240L, stateStore.readState().lastTotal)
        }

    @Test
    fun `concurrent runSync calls serialize via Mutex without writing duplicate intervals`() =
        runBlocking {
            val stateStore = InMemoryStepSyncStateStore(
                StepSyncState(
                    lastDate = today,
                    lastTotal = 2_000L,
                    lastTime = instantOn(today, 15, 0),
                ),
            )
            val firstReadEntered = CompletableDeferred<Unit>()
            val releaseFirstRead = CompletableDeferred<Unit>()
            var hookArmed = true

            val gateway = FakeHealthConnectStepGateway(
                stepsByDate = mutableMapOf(today to 2_450L),
                onReadDate = {
                    if (hookArmed) {
                        hookArmed = false
                        firstReadEntered.complete(Unit)
                        releaseFirstRead.await()
                    }
                },
            )
            val syncTime = instantOn(today, 15, 15)

            val firstCall = async(Dispatchers.Default) {
                StepDeltaSyncRunner.runSync(
                    gateway = gateway,
                    stateStore = stateStore,
                    isBackground = true,
                    now = syncTime,
                    zone = zone,
                )
            }

            firstReadEntered.await()

            val secondCall = async(Dispatchers.Default) {
                StepDeltaSyncRunner.runSync(
                    gateway = gateway,
                    stateStore = stateStore,
                    isBackground = false,
                    now = syncTime,
                    zone = zone,
                )
            }

            // Allow secondCall to reach syncMutex suspension before releasing firstCall.
            delay(30)
            releaseFirstRead.complete(Unit)

            val outcome1 = firstCall.await()
            val outcome2 = secondCall.await()

            assertTrue(outcome1 is StepSyncOutcome.Success)
            assertTrue(outcome2 is StepSyncOutcome.Success)

            val allWrittenIntervals = gateway.writtenBatches.flatten()
            assertEquals(1, allWrittenIntervals.size)
            assertEquals(450L, allWrittenIntervals.single().count)
            assertEquals(2_450L, stateStore.readState().lastTotal)
        }

    @Test
    fun `resetTodayBaseline updates baseline to current Samsung Health count without writing`() =
        runBlocking {
            val stateStore = InMemoryStepSyncStateStore()
            val gateway = FakeHealthConnectStepGateway(
                stepsByDate = mutableMapOf(today to 6_400L),
            )
            val resetTime = instantOn(today, 14, 0)

            val resetOutcome = StepDeltaSyncRunner.resetTodayBaseline(
                gateway = gateway,
                stateStore = stateStore,
                now = resetTime,
                zone = zone,
            )

            assertTrue(resetOutcome is StepSyncOutcome.Success)
            assertTrue(gateway.writtenBatches.isEmpty())
            assertEquals(6_400L, stateStore.readState().lastTotal)
            assertEquals(resetTime, stateStore.readState().lastTime)

            gateway.stepsByDate[today] = 6_520L
            val nextOutcome = StepDeltaSyncRunner.runSync(
                gateway = gateway,
                stateStore = stateStore,
                isBackground = false,
                now = instantOn(today, 14, 15),
                zone = zone,
            )

            assertTrue(nextOutcome is StepSyncOutcome.Success)
            assertEquals(1, gateway.writtenBatches.size)
            assertEquals(120L, gateway.writtenBatches.single().single().count)
        }

    @Test
    fun `nextPageToken handles Android 13 empty string Android 14 null and stuck cursors`() {
        assertNull(nextPageToken(previous = null, returned = null))
        assertNull(nextPageToken(previous = null, returned = ""))
        assertNull(nextPageToken(previous = "cursor_1", returned = ""))
        assertNull(nextPageToken(previous = "cursor_1", returned = "cursor_1"))
        assertEquals("cursor_2", nextPageToken(previous = "cursor_1", returned = "cursor_2"))
    }

    @Test
    fun `transient exception classification and permission constants match Health Connect contract`() {
        assertTrue(StepDeltaSyncRunner.isTransientException(IOException("disk busy")))
        assertTrue(StepDeltaSyncRunner.isTransientException(RemoteException("binder died")))
        assertTrue(
            StepDeltaSyncRunner.isTransientException(
                RuntimeException("wrapped", IOException("ipc interrupted")),
            ),
        )
        assertFalse(StepDeltaSyncRunner.isTransientException(SecurityException("revoked")))
        assertFalse(StepDeltaSyncRunner.isTransientException(IllegalStateException("unavailable")))

        assertEquals(
            setOf(
                "android.permission.health.READ_STEPS",
                "android.permission.health.WRITE_STEPS",
                "android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND",
            ),
            RealHealthConnectStepGateway.REQUIRED_PERMISSIONS,
        )
    }

    private class InMemoryStepSyncStateStore(
        initial: StepSyncState = StepSyncState(),
    ) : StepSyncStateRepository {

        private val state = MutableStateFlow(initial)

        override val stateFlow: Flow<StepSyncState> = state

        override suspend fun readState(): StepSyncState = state.value

        override suspend fun updateBaseline(
            lastDate: LocalDate,
            lastTotal: Long,
            lastTime: Instant,
        ) {
            state.update { current ->
                current.copy(
                    lastDate = lastDate,
                    lastTotal = lastTotal.coerceAtLeast(0L),
                    lastTime = lastTime,
                )
            }
        }

        override suspend fun recordSyncSuccess(
            lastDate: LocalDate,
            lastTotal: Long,
            lastTime: Instant,
            syncTime: Instant,
            writtenDelta: Long,
            chunksWritten: Int,
        ) {
            state.update { current ->
                current.copy(
                    lastDate = lastDate,
                    lastTotal = lastTotal.coerceAtLeast(0L),
                    lastTime = lastTime,
                    lastSyncTime = syncTime,
                    lastWrittenDelta = writtenDelta.coerceAtLeast(0L),
                    lastChunksWritten = chunksWritten.coerceAtLeast(0),
                    lastError = null,
                )
            }
        }

        override suspend fun recordSyncError(
            syncTime: Instant,
            errorMessage: String,
        ) {
            state.update { current ->
                current.copy(
                    lastSyncTime = syncTime,
                    lastError = errorMessage,
                )
            }
        }

        override suspend fun setWorkerEnabled(enabled: Boolean) {
            state.update { current -> current.copy(workerEnabled = enabled) }
        }

        override suspend fun resetTodayBaseline(
            today: LocalDate,
            currentTotal: Long,
            now: Instant,
        ) {
            state.update { current ->
                current.copy(
                    lastDate = today,
                    lastTotal = currentTotal.coerceAtLeast(0L),
                    lastTime = now,
                    lastSyncTime = now,
                    lastWrittenDelta = 0L,
                    lastChunksWritten = 0,
                    lastError = null,
                )
            }
        }
    }

    private class FakeHealthConnectStepGateway(
        var permissions: StepPermissionStatus = StepPermissionStatus(
            sdkAvailable = true,
            hasReadSteps = true,
            hasWriteSteps = true,
            hasBackgroundRead = true,
        ),
        val stepsByDate: MutableMap<LocalDate, Long> = mutableMapOf(),
        private val onReadDate: (suspend (LocalDate) -> Unit)? = null,
    ) : HealthConnectStepGateway {

        val readDates = mutableListOf<LocalDate>()
        val writtenBatches = mutableListOf<List<PlannedStepInterval>>()

        override suspend fun checkPermissions(): StepPermissionStatus = permissions

        override suspend fun readSamsungStepsForDate(date: LocalDate, zone: ZoneId): Long {
            readDates.add(date)
            onReadDate?.invoke(date)
            return stepsByDate[date] ?: 0L
        }

        override suspend fun writeStepIntervals(
            intervals: List<PlannedStepInterval>,
            zone: ZoneId,
        ) {
            writtenBatches.add(intervals.toList())
        }
    }
}
