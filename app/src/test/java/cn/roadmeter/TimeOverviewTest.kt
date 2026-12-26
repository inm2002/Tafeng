package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class TimeOverviewTest {
    private fun sample(sec: Long, speed: Double? = null, watts: Int? = null, segment: Int = 1) =
        Sample(sec * 1000, sec, 0.0, speed, null, null, watts, null, null, null, null, segment)

    @Test fun threeHourRideUsesElapsedTimeAndKeepsShortPeaks() {
        val rows = (1L..10_800L).map { second -> sample(second, if (second == 8_701L) 42.0 else 18.0) }
        val overview = timeOverview(rows, 0L..10_800L)!!
        assertEquals(TrainingMetric.SPEED, overview.metric)
        assertEquals(0L, overview.secondAt(-1f, 300))
        assertEquals(9_000L, overview.secondAt(250f, 300))
        assertEquals(10_800L, overview.secondAt(360f, 300))
        assertTrue(overview.trace.points.size <= 240 * 4)
        assertTrue(overview.trace.points.any { it.sec == 8_701L && it.value == 42.0 })
    }

    @Test fun standbyMissingReadingsAndSegmentChangesNeverBridge() {
        val rows = listOf(sample(31, 0.0), sample(32, 1.0), sample(33), sample(34, 2.0),
            sample(35, 3.0, segment = 2), sample(60, 4.0, segment = 2), sample(61, 5.0, segment = 2))
        val overview = timeOverview(rows, 30L..120L)!!
        assertEquals(75L, overview.secondAt(50f, 100))
        assertEquals(listOf(31L, 32L, 34L, 35L, 60L, 61L), overview.trace.points.map { it.sec })
        assertEquals(listOf(1, 1, 2, 3, 4, 4), overview.trace.points.map { it.run })
    }

    @Test fun ftpUsesOnlyMeasuredPowerAndNoReadingsProduceNoChart() {
        val axis = 0L..50L
        val speed = listOf(sample(1, 6.0), sample(2, 7.0))
        assertNull(timeOverview(speed, axis, powerOnly = true))
        val estimate = speed.map { it.copy(speedKmh = null, estimatedPowerW = 240.0, cyclingEstimateW = 210.0) }
        assertNull(timeOverview(estimate, axis))
        assertNull(timeOverview(emptyList(), axis))
        val measured = listOf(sample(10, watts = 0), sample(11, watts = 215))
        assertEquals(TrainingMetric.POWER, timeOverview(measured, axis)!!.metric)
        val mixed = speed + measured
        assertEquals(TrainingMetric.SPEED, timeOverview(mixed, axis)!!.metric)
        val ftp = timeOverview(mixed, axis, powerOnly = true)!!
        assertEquals(TrainingMetric.POWER, ftp.metric)
        assertEquals(listOf(0.0, 215.0), ftp.trace.points.map { it.value })
    }
}
