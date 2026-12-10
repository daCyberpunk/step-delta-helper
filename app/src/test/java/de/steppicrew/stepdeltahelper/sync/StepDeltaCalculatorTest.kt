package de.steppicrew.stepdeltahelper.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class StepDeltaCalculatorTest {

    private val zone: ZoneId = ZoneId.of("Europe/Berlin")
    private val today: LocalDate = LocalDate.of(2026, 12, 10)

    private fun at(hour: Int, minute: Int, second: Int = 0, nano: Int = 0) =
        ZonedDateTime.of(today.year, today.monthValue, today.dayOfMonth, hour, minute, second, nano, zone)
            .toInstant()

    @Test
    fun `normal 15-minute window writes a single interval`() {
        val lastTime = at(9, 0)
        val now = at(9, 15)

        val result = StepDeltaCalculator.calculate(
            lastDate = today,
            lastTotal = 1_200L,
            lastTime = lastTime,
            targetDate = today,
            currentTotal = 1_540L,
            endTime = now,
            zone = zone,
        )

        assertEquals(340L, result.delta)
        assertEquals(today, result.newLastDate)
        assertEquals(1_540L, result.newLastTotal)
        assertEquals(now, result.newLastTime)
        assertEquals(1, result.intervalsToWrite.size)

        val interval = result.intervalsToWrite.single()
        assertEquals(lastTime, interval.startTime)
        assertEquals(now, interval.endTime)
        assertEquals(340L, interval.count)
        assertEquals("delta_${lastTime.epochSecond}_0", interval.clientRecordId)
        assertTrue(Duration.between(interval.startTime, interval.endTime) <= Duration.ofMinutes(15))
    }

    @Test
    fun `15m04s WorkManager jitter splits into two equal intervals at or under 15 minutes`() {
        val lastTime = at(10, 0, 0)
        val now = at(10, 15, 4)

        val result = StepDeltaCalculator.calculate(
            lastDate = today,
            lastTotal = 2_000L,
            lastTime = lastTime,
            targetDate = today,
            currentTotal = 2_101L,
            endTime = now,
            zone = zone,
        )

        assertEquals(101L, result.delta)
        assertEquals(2, result.intervalsToWrite.size)
        assertEquals(101L, result.intervalsToWrite.sumOf { it.count })

        val first = result.intervalsToWrite[0]
        val second = result.intervalsToWrite[1]

        assertEquals(51L, first.count)
        assertEquals(50L, second.count)
        assertEquals(lastTime, first.startTime)
        assertEquals(first.endTime, second.startTime)
        assertEquals(now, second.endTime)
        assertEquals(Duration.ofSeconds(452), Duration.between(first.startTime, first.endTime))
        assertEquals(Duration.ofSeconds(452), Duration.between(second.startTime, second.endTime))
        result.intervalsToWrite.forEach {
            assertTrue(Duration.between(it.startTime, it.endTime) <= Duration.ofMinutes(15))
        }
    }

    @Test
    fun `sub-second nanosecond overflow past 15m still splits so no chunk exceeds 15m`() {
        val lastTime = at(10, 0, 0, 900_000)
        val now = at(10, 15, 0, 1_100_000) // 15m + 200 microseconds

        val result = StepDeltaCalculator.calculate(
            lastDate = today,
            lastTotal = 100L,
            lastTime = lastTime,
            targetDate = today,
            currentTotal = 120L,
            endTime = now,
            zone = zone,
        )

        assertEquals(2, result.intervalsToWrite.size)
        assertEquals(20L, result.intervalsToWrite.sumOf { it.count })
        result.intervalsToWrite.forEach {
            assertTrue(Duration.between(it.startTime, it.endTime) <= Duration.ofMinutes(15))
            assertTrue(it.endTime.toEpochMilli() - it.startTime.toEpochMilli() <= StepDeltaCalculator.MAX_CHUNK_MILLIS)
        }
    }

    @Test
    fun `44-minute Doze delay splits into 3 chunks with exact remainder sum and omits zero-step chunks`() {
        val lastTime = at(14, 0)
        val now = at(14, 44)

        val twoSteps = StepDeltaCalculator.calculate(
            lastDate = today,
            lastTotal = 5_000L,
            lastTime = lastTime,
            targetDate = today,
            currentTotal = 5_002L,
            endTime = now,
            zone = zone,
        )
        // 44m -> 3 chunks (~14m40s each), but only 2 steps occurred so chunk index 2 (0 steps) is omitted.
        assertEquals(2, twoSteps.intervalsToWrite.size)
        assertEquals(listOf(1L, 1L), twoSteps.intervalsToWrite.map { it.count })
        twoSteps.intervalsToWrite.forEach {
            assertTrue(Duration.between(it.startTime, it.endTime) <= Duration.ofMinutes(15))
        }

        val hundredSteps = StepDeltaCalculator.calculate(
            lastDate = today,
            lastTotal = 5_000L,
            lastTime = lastTime,
            targetDate = today,
            currentTotal = 5_100L,
            endTime = now,
            zone = zone,
        )
        assertEquals(3, hundredSteps.intervalsToWrite.size)
        assertEquals(listOf(34L, 33L, 33L), hundredSteps.intervalsToWrite.map { it.count })
        assertEquals(100L, hundredSteps.intervalsToWrite.sumOf { it.count })
        hundredSteps.intervalsToWrite.forEach {
            assertTrue(Duration.between(it.startTime, it.endTime) <= Duration.ofMinutes(15))
        }
    }

    @Test
    fun `multi-hour gap over 60m writes single catch-up record instead of synthetic 15m chunks`() {
        // First app install at 18:30 with 12,000 existing Samsung Health steps today.
        val now = at(18, 30)
        val startOfDay = today.atStartOfDay(zone).toInstant()

        val result = StepDeltaCalculator.calculate(
            lastDate = null,
            lastTotal = 0L,
            lastTime = null,
            targetDate = today,
            currentTotal = 12_000L,
            endTime = now,
            zone = zone,
        )

        assertEquals(12_000L, result.delta)
        assertEquals(1, result.intervalsToWrite.size)
        val catchUp = result.intervalsToWrite.single()
        assertEquals(startOfDay, catchUp.startTime)
        assertEquals(now, catchUp.endTime)
        assertEquals(12_000L, catchUp.count)
    }

    @Test
    fun `gap of 22h or longer splits into two intervals below 95 percent summary threshold`() {
        val now = at(23, 0)
        val startOfDay = today.atStartOfDay(zone).toInstant()
        val summaryThreshold95PercentOfDay = Duration.ofMinutes((24 * 60 * 0.95).toLong()) // 22h48m

        val result = StepDeltaCalculator.calculate(
            lastDate = null,
            lastTotal = 0L,
            lastTime = null,
            targetDate = today,
            currentTotal = 9_501L,
            endTime = now,
            zone = zone,
        )

        assertEquals(2, result.intervalsToWrite.size)
        assertEquals(9_501L, result.intervalsToWrite.sumOf { it.count })
        assertEquals(startOfDay, result.intervalsToWrite.first().startTime)
        assertEquals(now, result.intervalsToWrite.last().endTime)
        result.intervalsToWrite.forEach {
            val duration = Duration.between(it.startTime, it.endTime)
            assertTrue(duration < summaryThreshold95PercentOfDay)
            assertEquals(Duration.ofHours(11).plusMinutes(30), duration)
        }
    }

    @Test
    fun `zero delta writes nothing and advances lastTime`() {
        val lastTime = at(11, 0)
        val now = at(11, 15)

        val result = StepDeltaCalculator.calculate(
            lastDate = today,
            lastTotal = 3_400L,
            lastTime = lastTime,
            targetDate = today,
            currentTotal = 3_400L,
            endTime = now,
            zone = zone,
        )

        assertTrue(result.intervalsToWrite.isEmpty())
        assertEquals(0L, result.delta)
        assertEquals(3_400L, result.newLastTotal)
        assertEquals(now, result.newLastTime)
    }

    @Test
    fun `negative delta preserves high-water mark lastTotal and writes nothing`() {
        val lastTime = at(12, 0)
        val now = at(12, 15)

        val result = StepDeltaCalculator.calculate(
            lastDate = today,
            lastTotal = 4_800L,
            lastTime = lastTime,
            targetDate = today,
            currentTotal = 0L, // Transient empty read while Samsung Health syncs
            endTime = now,
            zone = zone,
        )

        assertTrue(result.intervalsToWrite.isEmpty())
        assertEquals(0L, result.delta)
        assertEquals(4_800L, result.newLastTotal)
        assertEquals(now, result.newLastTime)
    }

    @Test
    fun `day rollover resets baseline to startOfDay and zero steps`() {
        val yesterday = today.minusDays(1)
        val yesterdayNight = ZonedDateTime.of(yesterday.year, yesterday.monthValue, yesterday.dayOfMonth, 23, 50, 0, 0, zone)
            .toInstant()
        val now = at(0, 10)
        val startOfToday = today.atStartOfDay(zone).toInstant()

        val result = StepDeltaCalculator.calculate(
            lastDate = yesterday,
            lastTotal = 14_200L,
            lastTime = yesterdayNight,
            targetDate = today,
            currentTotal = 65L,
            endTime = now,
            zone = zone,
        )

        assertEquals(65L, result.delta)
        assertEquals(today, result.newLastDate)
        assertEquals(65L, result.newLastTotal)
        assertEquals(now, result.newLastTime)
        assertEquals(1, result.intervalsToWrite.size)

        val interval = result.intervalsToWrite.single()
        assertEquals(startOfToday, interval.startTime)
        assertEquals(now, interval.endTime)
        assertEquals(65L, interval.count)
    }

    @Test
    fun `non-advancing clock defers delta without swallowing steps`() {
        val lastTime = at(15, 30, 10)
        val skewedEarlier = at(15, 30, 8)

        val result = StepDeltaCalculator.calculate(
            lastDate = today,
            lastTotal = 6_000L,
            lastTime = lastTime,
            targetDate = today,
            currentTotal = 6_150L,
            endTime = skewedEarlier,
            zone = zone,
        )

        assertTrue(result.intervalsToWrite.isEmpty())
        assertEquals(0L, result.delta)
        assertEquals(6_000L, result.newLastTotal)
        assertEquals(lastTime, result.newLastTime)
    }

    @Test
    fun `retries with identical baseline produce deterministic clientRecordIds`() {
        val lastTime = at(16, 0)
        val retryTime1 = at(16, 20)
        val retryTime2 = at(16, 22)

        val firstAttempt = StepDeltaCalculator.calculate(
            lastDate = today,
            lastTotal = 7_000L,
            lastTime = lastTime,
            targetDate = today,
            currentTotal = 7_200L,
            endTime = retryTime1,
            zone = zone,
        )
        val secondAttempt = StepDeltaCalculator.calculate(
            lastDate = today,
            lastTotal = 7_000L,
            lastTime = lastTime,
            targetDate = today,
            currentTotal = 7_210L,
            endTime = retryTime2,
            zone = zone,
        )

        assertEquals(
            listOf("delta_${lastTime.epochSecond}_0", "delta_${lastTime.epochSecond}_1"),
            firstAttempt.intervalsToWrite.map { it.clientRecordId },
        )
        assertEquals(
            firstAttempt.intervalsToWrite.map { it.clientRecordId },
            secondAttempt.intervalsToWrite.map { it.clientRecordId },
        )
    }
}
