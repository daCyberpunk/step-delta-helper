package de.steppicrew.stepdeltahelper.sync

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

data class PlannedStepInterval(
    val startTime: Instant,
    val endTime: Instant,
    val count: Long,
    val clientRecordId: String,
)

data class StepCalculationResult(
    val intervalsToWrite: List<PlannedStepInterval>,
    val newLastDate: LocalDate,
    val newLastTotal: Long,
    val newLastTime: Instant,
    val delta: Long,
)

object StepDeltaCalculator {
    const val MAX_CHUNK_MILLIS: Long = 15 * 60_000L
    const val MAX_CHUNKED_GAP_MILLIS: Long = 60 * 60_000L
    const val MAX_SUMMARY_SAFE_MILLIS: Long = 22 * 3_600_000L

    private const val NANOS_PER_MILLI: Long = 1_000_000L
    private const val MAX_CHUNK_NANOS: Long = MAX_CHUNK_MILLIS * NANOS_PER_MILLI
    private const val MAX_CHUNKED_GAP_NANOS: Long = MAX_CHUNKED_GAP_MILLIS * NANOS_PER_MILLI
    private const val MAX_SUMMARY_SAFE_NANOS: Long = MAX_SUMMARY_SAFE_MILLIS * NANOS_PER_MILLI

    /**
     * Computes step delta intervals to write for [targetDate] up to [endTime].
     *
     * Rules:
     * 1. Day rollover: when [lastDate] != [targetDate] or [lastTime] == null, reset baseline
     *    to `[targetDate.atStartOfDay(zone), 0L]`.
     * 2. Monotonic daily high-water mark: within the same [targetDate], [StepCalculationResult.newLastTotal]
     *    never drops below the effective baseline even if Samsung Health transiently reports fewer steps.
     * 3. Gap chunking:
     *    - `gap <= 60m`: split into `ceil(gap / 15m)` equal-duration intervals (each `<= 15m`) so
     *      `health-connect-view`'s `ActiveMinutes` (`LONGEST_MOVEMENT = 15m`) counts movement despite
     *      WorkManager scheduling jitter.
     *    - `60m < gap < 22h`: write a single catch-up interval so `TileChartLoader` preserves the
     *      daily step total without fabricating `<= 15m` sleep/offline movement records.
     *    - `gap >= 22h`: split into `ceil(gap / 22h)` (`>= 2`) equal intervals so every record stays
     *      strictly below `TileChartLoader`'s `95%`-of-day (`22h48m`) whole-day summary filter.
     */
    fun calculate(
        lastDate: LocalDate?,
        lastTotal: Long,
        lastTime: Instant?,
        targetDate: LocalDate,
        currentTotal: Long,
        endTime: Instant,
        zone: ZoneId,
    ): StepCalculationResult {
        val startOfTargetDay = targetDate.atStartOfDay(zone).toInstant()
        val isSameDay = lastDate == targetDate && lastTime != null

        val effectiveLastTime = if (isSameDay) {
            maxOf(lastTime, startOfTargetDay)
        } else {
            startOfTargetDay
        }
        val effectiveLastTotal = if (isSameDay) {
            lastTotal.coerceAtLeast(0L)
        } else {
            0L
        }

        // Health Connect timestamps serialize at millisecond precision and require startTime < endTime.
        // If endTime has not advanced by at least 1 epoch millisecond, defer without advancing state.
        if (endTime.toEpochMilli() <= effectiveLastTime.toEpochMilli()) {
            return StepCalculationResult(
                intervalsToWrite = emptyList(),
                newLastDate = targetDate,
                newLastTotal = effectiveLastTotal,
                newLastTime = effectiveLastTime,
                delta = 0L,
            )
        }

        val safeCurrentTotal = currentTotal.coerceAtLeast(0L)
        val newLastTotal = maxOf(effectiveLastTotal, safeCurrentTotal)
        val rawDelta = newLastTotal - effectiveLastTotal

        if (rawDelta <= 0L) {
            return StepCalculationResult(
                intervalsToWrite = emptyList(),
                newLastDate = targetDate,
                newLastTotal = newLastTotal,
                newLastTime = endTime,
                delta = 0L,
            )
        }

        val gapNanos = Duration.between(effectiveLastTime, endTime).toNanos()
        val chunkCount = when {
            gapNanos <= MAX_CHUNKED_GAP_NANOS -> ceilDiv(gapNanos, MAX_CHUNK_NANOS).toInt()
            gapNanos < MAX_SUMMARY_SAFE_NANOS -> 1
            else -> ceilDiv(gapNanos, MAX_SUMMARY_SAFE_NANOS).toInt().coerceAtLeast(2)
        }

        val baseSteps = rawDelta / chunkCount
        val remainderSteps = (rawDelta % chunkCount).toInt()
        val baseIdPrefix = "delta_${effectiveLastTime.epochSecond}_"

        val quotientNanos = gapNanos / chunkCount
        val remainderNanos = gapNanos % chunkCount

        val intervals = ArrayList<PlannedStepInterval>(chunkCount)
        for (index in 0 until chunkCount) {
            val chunkSteps = baseSteps + if (index < remainderSteps) 1L else 0L
            if (chunkSteps <= 0L) continue

            val startOffsetNanos = quotientNanos * index + (remainderNanos * index) / chunkCount
            val chunkStart = if (index == 0) {
                effectiveLastTime
            } else {
                effectiveLastTime.plusNanos(startOffsetNanos)
            }
            val chunkEnd = if (index == chunkCount - 1) {
                endTime
            } else {
                val endOffsetNanos =
                    quotientNanos * (index + 1) + (remainderNanos * (index + 1)) / chunkCount
                effectiveLastTime.plusNanos(endOffsetNanos)
            }

            if (chunkEnd.toEpochMilli() > chunkStart.toEpochMilli()) {
                intervals.add(
                    PlannedStepInterval(
                        startTime = chunkStart,
                        endTime = chunkEnd,
                        count = chunkSteps,
                        clientRecordId = "$baseIdPrefix$index",
                    ),
                )
            }
        }

        return StepCalculationResult(
            intervalsToWrite = intervals,
            newLastDate = targetDate,
            newLastTotal = newLastTotal,
            newLastTime = endTime,
            delta = rawDelta,
        )
    }

    private fun ceilDiv(numerator: Long, denominator: Long): Long =
        (numerator + denominator - 1L) / denominator
}
