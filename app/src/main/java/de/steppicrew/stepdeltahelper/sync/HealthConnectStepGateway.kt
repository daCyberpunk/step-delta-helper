package de.steppicrew.stepdeltahelper.sync

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.metadata.DataOrigin
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId

data class StepPermissionStatus(
    val sdkAvailable: Boolean,
    val hasReadSteps: Boolean,
    val hasWriteSteps: Boolean,
    val hasBackgroundRead: Boolean,
) {
    val canSyncInForeground: Boolean
        get() = sdkAvailable && hasReadSteps && hasWriteSteps

    val canSyncInBackground: Boolean
        get() = canSyncInForeground && hasBackgroundRead
}

interface HealthConnectStepGateway {
    suspend fun checkPermissions(): StepPermissionStatus

    suspend fun readSamsungStepsForDate(date: LocalDate, zone: ZoneId): Long

    suspend fun writeStepIntervals(intervals: List<PlannedStepInterval>, zone: ZoneId)
}

class RealHealthConnectStepGateway(
    context: Context,
) : HealthConnectStepGateway {

    private val appContext: Context = context.applicationContext

    override suspend fun checkPermissions(): StepPermissionStatus = withContext(Dispatchers.IO) {
        val sdkAvailable =
            HealthConnectClient.getSdkStatus(appContext) == HealthConnectClient.SDK_AVAILABLE
        if (!sdkAvailable) {
            return@withContext StepPermissionStatus(
                sdkAvailable = false,
                hasReadSteps = false,
                hasWriteSteps = false,
                hasBackgroundRead = false,
            )
        }
        val client = HealthConnectClient.getOrCreate(appContext)
        val granted = client.permissionController.getGrantedPermissions()
        StepPermissionStatus(
            sdkAvailable = true,
            hasReadSteps = READ_STEPS_PERMISSION in granted,
            hasWriteSteps = WRITE_STEPS_PERMISSION in granted,
            hasBackgroundRead = BACKGROUND_READ_PERMISSION in granted,
        )
    }

    /**
     * Reads Samsung Health's step count for [date] by paging [HealthConnectClient.readRecords]
     * and summing records whose `startTime` falls in `[startOfDay, nextDayStart)`.
     *
     * Never uses `aggregate(StepsRecord.COUNT_TOTAL)`: Samsung Health writes one whole-day
     * `00:00:00.000`–`23:59:59.999` `StepsRecord` whose count grows in-place through the day,
     * which `aggregate()` up to `now` apportions by `elapsed / 24h`.
     */
    override suspend fun readSamsungStepsForDate(
        date: LocalDate,
        zone: ZoneId,
    ): Long = withContext(Dispatchers.IO) {
        val client = requireAvailableClient()
        val start = date.atStartOfDay(zone).toInstant()
        val end = date.plusDays(1).atStartOfDay(zone).toInstant()
        val range = TimeRangeFilter.between(start, end)

        var total = 0L
        var pageToken: String? = null
        do {
            val response = client.readRecords(
                ReadRecordsRequest(
                    recordType = StepsRecord::class,
                    timeRangeFilter = range,
                    dataOriginFilter = SAMSUNG_ORIGIN_FILTER,
                    ascendingOrder = true,
                    pageSize = PAGE_SIZE,
                    pageToken = pageToken,
                ),
            )
            for (record in response.records) {
                if (!record.startTime.isBefore(start) && record.startTime.isBefore(end)) {
                    total += record.count
                }
            }
            pageToken = nextPageToken(pageToken, response.pageToken)
        } while (pageToken != null)

        total
    }

    override suspend fun writeStepIntervals(
        intervals: List<PlannedStepInterval>,
        zone: ZoneId,
    ): Unit = withContext(Dispatchers.IO) {
        if (intervals.isEmpty()) return@withContext
        val client = requireAvailableClient()
        val phoneDevice = Device(type = Device.TYPE_PHONE)
        val records = intervals.mapNotNull { interval ->
            if (interval.count <= 0L || !interval.endTime.isAfter(interval.startTime)) {
                null
            } else {
                StepsRecord(
                    startTime = interval.startTime,
                    startZoneOffset = zone.rules.getOffset(interval.startTime),
                    endTime = interval.endTime,
                    endZoneOffset = zone.rules.getOffset(interval.endTime),
                    count = interval.count.coerceAtMost(MAX_STEPS_PER_RECORD),
                    metadata = Metadata.autoRecorded(
                        device = phoneDevice,
                        clientRecordId = interval.clientRecordId,
                    ),
                )
            }
        }
        if (records.isNotEmpty()) {
            client.insertRecords(records)
        }
    }

    private fun requireAvailableClient(): HealthConnectClient {
        check(HealthConnectClient.getSdkStatus(appContext) == HealthConnectClient.SDK_AVAILABLE) {
            "Health Connect SDK is not available"
        }
        return HealthConnectClient.getOrCreate(appContext)
    }

    companion object {
        const val SAMSUNG_HEALTH_PACKAGE: String = "com.sec.android.app.shealth"
        private const val PAGE_SIZE: Int = 1_000
        private const val MAX_STEPS_PER_RECORD: Long = 1_000_000L

        private val SAMSUNG_ORIGIN_FILTER: Set<DataOrigin> = setOf(
            DataOrigin(SAMSUNG_HEALTH_PACKAGE),
        )

        val READ_STEPS_PERMISSION: String =
            HealthPermission.getReadPermission(StepsRecord::class)
        val WRITE_STEPS_PERMISSION: String =
            HealthPermission.getWritePermission(StepsRecord::class)
        const val BACKGROUND_READ_PERMISSION: String =
            HealthPermission.PERMISSION_READ_HEALTH_DATA_IN_BACKGROUND

        val REQUIRED_PERMISSIONS: Set<String> = setOf(
            READ_STEPS_PERMISSION,
            WRITE_STEPS_PERMISSION,
            BACKGROUND_READ_PERMISSION,
        )
    }
}

/**
 * Normalizes `ReadRecordsResponse.pageToken` for the next page request.
 *
 * Android 14+ maps end-of-stream `-1L` to `null`, whereas Android 13 and older pass through
 * Protobuf's `""` unset string default. Also guards against a stuck repeated cursor.
 */
internal fun nextPageToken(previous: String?, returned: String?): String? =
    returned?.takeIf { it.isNotEmpty() && it != previous }
