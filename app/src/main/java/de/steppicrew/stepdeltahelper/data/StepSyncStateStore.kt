package de.steppicrew.stepdeltahelper.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException
import java.time.Instant
import java.time.LocalDate

private val Context.stepSyncDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "step_sync_state",
)

data class StepSyncState(
    val lastDate: LocalDate? = null,
    val lastTotal: Long = 0L,
    val lastTime: Instant? = null,
    val lastSyncTime: Instant? = null,
    val lastWrittenDelta: Long = 0L,
    val lastChunksWritten: Int = 0,
    val lastError: String? = null,
    val workerEnabled: Boolean = true,
)

interface StepSyncStateRepository {
    val stateFlow: Flow<StepSyncState>

    suspend fun readState(): StepSyncState

    suspend fun updateBaseline(
        lastDate: LocalDate,
        lastTotal: Long,
        lastTime: Instant,
    )

    suspend fun recordSyncSuccess(
        lastDate: LocalDate,
        lastTotal: Long,
        lastTime: Instant,
        syncTime: Instant,
        writtenDelta: Long,
        chunksWritten: Int,
    )

    suspend fun recordSyncError(
        syncTime: Instant,
        errorMessage: String,
    )

    suspend fun setWorkerEnabled(enabled: Boolean)

    suspend fun resetTodayBaseline(
        today: LocalDate,
        currentTotal: Long,
        now: Instant,
    )
}

class DataStoreStepSyncStateStore(
    context: Context,
) : StepSyncStateRepository {

    private val appContext: Context = context.applicationContext

    override val stateFlow: Flow<StepSyncState> = appContext.stepSyncDataStore.data
        .catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map(::mapPreferences)

    override suspend fun readState(): StepSyncState = stateFlow.first()

    override suspend fun updateBaseline(
        lastDate: LocalDate,
        lastTotal: Long,
        lastTime: Instant,
    ) {
        appContext.stepSyncDataStore.edit { prefs ->
            prefs[KEY_LAST_DATE] = lastDate.toString()
            prefs[KEY_LAST_TOTAL] = lastTotal.coerceAtLeast(0L)
            prefs[KEY_LAST_TIME] = lastTime.toString()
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
        appContext.stepSyncDataStore.edit { prefs ->
            prefs[KEY_LAST_DATE] = lastDate.toString()
            prefs[KEY_LAST_TOTAL] = lastTotal.coerceAtLeast(0L)
            prefs[KEY_LAST_TIME] = lastTime.toString()
            prefs[KEY_LAST_SYNC_TIME] = syncTime.toString()
            prefs[KEY_LAST_WRITTEN_DELTA] = writtenDelta.coerceAtLeast(0L)
            prefs[KEY_LAST_CHUNKS_WRITTEN] = chunksWritten.coerceAtLeast(0)
            prefs.remove(KEY_LAST_ERROR)
        }
    }

    override suspend fun recordSyncError(
        syncTime: Instant,
        errorMessage: String,
    ) {
        appContext.stepSyncDataStore.edit { prefs ->
            prefs[KEY_LAST_SYNC_TIME] = syncTime.toString()
            prefs[KEY_LAST_ERROR] = errorMessage
        }
    }

    override suspend fun setWorkerEnabled(enabled: Boolean) {
        appContext.stepSyncDataStore.edit { prefs ->
            prefs[KEY_WORKER_ENABLED] = enabled
        }
    }

    override suspend fun resetTodayBaseline(
        today: LocalDate,
        currentTotal: Long,
        now: Instant,
    ) {
        appContext.stepSyncDataStore.edit { prefs ->
            prefs[KEY_LAST_DATE] = today.toString()
            prefs[KEY_LAST_TOTAL] = currentTotal.coerceAtLeast(0L)
            prefs[KEY_LAST_TIME] = now.toString()
            prefs[KEY_LAST_SYNC_TIME] = now.toString()
            prefs[KEY_LAST_WRITTEN_DELTA] = 0L
            prefs[KEY_LAST_CHUNKS_WRITTEN] = 0
            prefs.remove(KEY_LAST_ERROR)
        }
    }

    private fun mapPreferences(prefs: Preferences): StepSyncState = StepSyncState(
        lastDate = prefs[KEY_LAST_DATE]?.let { raw -> runCatching { LocalDate.parse(raw) }.getOrNull() },
        lastTotal = (prefs[KEY_LAST_TOTAL] ?: 0L).coerceAtLeast(0L),
        lastTime = prefs[KEY_LAST_TIME]?.let { raw -> runCatching { Instant.parse(raw) }.getOrNull() },
        lastSyncTime = prefs[KEY_LAST_SYNC_TIME]?.let { raw -> runCatching { Instant.parse(raw) }.getOrNull() },
        lastWrittenDelta = (prefs[KEY_LAST_WRITTEN_DELTA] ?: 0L).coerceAtLeast(0L),
        lastChunksWritten = (prefs[KEY_LAST_CHUNKS_WRITTEN] ?: 0).coerceAtLeast(0),
        lastError = prefs[KEY_LAST_ERROR],
        workerEnabled = prefs[KEY_WORKER_ENABLED] ?: true,
    )

    private companion object {
        val KEY_LAST_DATE = stringPreferencesKey("last_date")
        val KEY_LAST_TOTAL = longPreferencesKey("last_total")
        val KEY_LAST_TIME = stringPreferencesKey("last_time")
        val KEY_LAST_SYNC_TIME = stringPreferencesKey("last_sync_time")
        val KEY_LAST_WRITTEN_DELTA = longPreferencesKey("last_written_delta")
        val KEY_LAST_CHUNKS_WRITTEN = intPreferencesKey("last_chunks_written")
        val KEY_LAST_ERROR = stringPreferencesKey("last_error")
        val KEY_WORKER_ENABLED = booleanPreferencesKey("worker_enabled")
    }
}
