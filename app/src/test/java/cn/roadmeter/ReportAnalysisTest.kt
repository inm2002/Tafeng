package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class ReportAnalysisTest {
    @Test fun workAndEnergyUseMeasuredTimeAndRejectTimestampDiscontinuities() {
        val rows=listOf(sample(0,200).copy(timeMs=10000),sample(1,200).copy(timeMs=10600),
            sample(2,200).copy(timeMs=14600),sample(3,200).copy(timeMs=15800))
        val signed=recordedWork(rows)!!
        val energy=energyFromPower(rows)!!
        assertEquals(.36,signed.kilojoules,0.000001)
        assertEquals(signed.kilojoules,energy.positiveWorkKj,0.000001)
        assertEquals(1800L,energy.coverageMillis)
    }

    @Test fun chartBoundsKeepFlatAltitudeStableAndUnsignedReadingsAboveZero() {
        val altitude = chartBounds(TrainingMetric.ALTITUDE, 26.0, 26.2)
        assertTrue(altitude.ceiling - altitude.floor >= 10.0)
        assertTrue(altitude.floor < 26.0)
        assertTrue(altitude.ceiling > 26.2)
        val zeroPower = chartBounds(TrainingMetric.POWER, 0.0, 0.0)
        assertEquals(0.0, zeroPower.floor, 0.0)
        assertTrue(zeroPower.ceiling >= 50.0)
        val grade = chartBounds(TrainingMetric.GRADE, -12.0, 18.0)
        assertTrue(grade.floor < -12.0)
        assertTrue(grade.ceiling > 18.0)
        val signedPower = chartBounds(TrainingMetric.POWER, -100.0, 200.0)
        assertTrue(signedPower.floor < -100.0)
        assertTrue(signedPower.ceiling > 200.0)
    }
    @Test fun powerCurveTapsResolveToCalculatedDurationsOnLogAxis() {
        val efforts = listOf(5, 10, 20, 40).map { PowerEffort(it, 150.0, 100L) }
        val positions = durationPositions(efforts)
        assertEquals(0f, positions.first(), 0f)
        assertEquals(1f / 3, positions[1], .00001f)
        assertEquals(1f, positions.last(), 0f)
        assertEquals(2, nearestDurationIndex(positions, .57f))
        assertEquals(0, nearestDurationIndex(positions, -.1f))
        assertEquals(3, nearestDurationIndex(positions, 1.1f))
        assertEquals(0, nearestDurationIndex(durationPositions(efforts.take(1)), .9f))
        assertEquals("1 分 1 秒", effortTitle(61))
    }

    private fun sample(second: Long, watts: Int?, heart: Int? = null, segment: Int = 1) =
        Sample(second * 1000, second, 0.0, null, null, null, watts, null, heart, null, null, segment)

    @Test fun workIntegratesConsecutiveMeasurementsAndSkipsBreaksAndMissingPower() {
        val work = recordedWork(listOf(sample(0, 100), sample(1, 300), sample(2, null), sample(3, 500),
            sample(6, 500), sample(7, 0, segment = 2), sample(8, 0, segment = 2)))!!
        assertEquals(.2, work.kilojoules, .000001)
        assertEquals(2L, work.coveredSeconds)
        assertNull(recordedWork(listOf(sample(0, 100), sample(1, null))))
    }

    @Test fun duplicateSecondsUseLastObservationInWorkAndHeartDistribution() {
        val rows = listOf(sample(0, 900, 180), sample(0, 100, 139), sample(1, 300, 140), sample(2, 0, 0))
        assertEquals(.35, recordedWork(rows)!!.kilojoules, .000001)
        assertEquals(listOf(HeartBand(120, 139, 1), HeartBand(140, 159, 1)), heartDistribution(rows))
    }

    @Test fun signedPowerIsRetainedInNetWorkAndMissingSecondsDoNotCountAsRecording() {
        val rows = listOf(sample(0, 900), sample(0, -100), sample(1, -300), sample(100, 0, segment = 2))
        val work = recordedWork(rows)!!
        assertEquals(-.2, work.kilojoules, .000001)
        assertEquals(1L, work.coveredSeconds)
        assertEquals(3, recordedSecondCount(rows, 0, 100))
        assertEquals(1, recordedSecondCount(rows, 1, 99))
        assertEquals(0, recordedSecondCount(emptyList(), 0, 0))
        assertNull(recordedWork(listOf(sample(0, 200))))
    }
}
