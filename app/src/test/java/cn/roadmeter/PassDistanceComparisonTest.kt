package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class PassDistanceComparisonTest {
    private fun point(t: Long, meters: Double, segment: Int = 1) =
        Sample(t, t / 1000, meters, 27.0, null, null, null, null, null, 32.0, 120 + meters / 100000, segment)

    private fun runOf(steps: Int = 10, millis: Long = 1000, startMs: Long = 0L) =
        (0..steps).map { point(startMs + millis * it, it * 10.0) }

    private fun window(points: List<Sample>, pauses: List<ReplayPause> = emptyList()) : PassWindow {
        val start = points.first().timeMs
        val end = points.last().timeMs
        val seconds = (end - start) / 1000
        val ride = Ride(1, start, end, seconds, seconds, points.last().distanceM, 0.0,
            null, null, null, null, null, "saved")
        return PassWindow(ride, points, pauses)
    }

    @Test fun comparesAtTheSameMetresOnIndependentClocksWithoutStretchingTheLongerRide() {
        val a = window(runOf(12, 800, 100_000))
        val b = window(runOf(10, 1200, 700_000))
        val curve = PassDistanceComparison.of(a, b)!!
        assertEquals(100.0, curve.distanceM, 0.0)
        assertEquals(PassSplit(0, 0), curve.splits.first())
        assertEquals(PassSplit(2560, 3840), curve.splits[32])
        assertEquals(PassSplit(8000, 12000), curve.splits.last())
        assertEquals(5000L, curve.maxGapMs)
        assertEquals(0, curve.index(-.1f))
        assertEquals(curve.steps, curve.index(1.01f))
    }

    @Test fun savedRideClocksMatchHistoryAndTimingGatesStillRound() {
        val first = CoursePass(1,"环线", SegmentResult("matched","环线",0L,2_183_701L), wholeRideSeconds = 2183)
        val other = CoursePass(2,"环线", SegmentResult("matched","环线",0L,2_224_379L), wholeRideSeconds = 2224)
        assertEquals("36:23", clockText(first.displaySeconds))
        assertEquals("36:24", clockText(first.copy(wholeRideSeconds = null).displaySeconds))
        assertEquals("快了 41 秒", passDifference(first.durationMs, other.durationMs, first.displaySeconds, other.displaySeconds))
        assertEquals("相差不到 1 秒", passDifference(10_050, 10_780))
        assertEquals("相差不到 1 秒", passDifference(10_900, 11_030, 10, 11))
    }

    @Test fun fractionalStartAndFinishAreScopedToThePass() {
        val points = runOf()
        val source = window(points).ride
        val interval = SegmentResult("segment", "河堤", 1250, 8750)
        val pass = passWindow(source, points, emptyList(), interval)
        val curve = PassDistanceComparison.of(pass, window(runOf()))!!
        assertEquals(75.0, curve.distanceM, .001)
        assertEquals(PassSplit(100, 100), curve.splits[1])
        assertEquals(PassSplit(7500, 7500), curve.splits.last())
    }

    @Test fun noElapsedTimeIsInventedBetweenRecordingBoundariesAndTheFirstOrLastFix() {
        val points = runOf().mapIndexed { i, s -> if (i < 2) s.copy(lat = null, lon = null) else s }
        val incomplete = window(points).let { it.copy(ride = it.ride.copy(endMs = 11_000, distanceM = 110.0)) }
        val curve = PassDistanceComparison.of(incomplete, window(runOf(11)))!!
        assertNull(curve.splits[10])
        assertNotNull(curve.splits[50])
        assertNull(curve.splits[105])
        val gate = passWindow(incomplete.ride, points, emptyList(), SegmentResult("x", "x", 1500, 9500))
        assertNull(PassDistanceComparison.of(gate, window(runOf()))!!.splits[1])
    }

    @Test fun stopAtAPointDoesNotSpendTheEntireDelayBeforeArriving() {
        val waiting = runOf(5) + point(6000, 50.0) + point(7000, 50.0) + point(8000, 60.0)
        val curve = PassDistanceComparison.of(window(waiting), window(runOf()))!!
        assertEquals(5000L, curve.splits[50]!!.leftMs)
        assertEquals(-2000L, curve.splits[60]!!.leadMs)
    }

    @Test fun segmentBreakOrPauseAtZeroDistanceStaysVisibleBetweenGridLines() {
        val before = runOf(14)
        val after = (14..1000).map { point(20500L + it * 1000, it * 10.0, 2) }
        val interrupted = window(before + after)
        val reference = window(runOf(1000))
        val curve = PassDistanceComparison.of(interrupted, reference)!!
        assertEquals(600, curve.steps)
        assertNull(curve.splits[8])
        assertEquals(-20_500L, curve.splits[9]!!.leadMs)
    }

    @Test fun aPauseWithAnUnchangedSegmentBreaksTheChartWithoutRemovingItsElapsedTime() {
        val points = runOf(5) + point(7000, 50.0) + point(8000, 60.0)
        val pass = window(points, listOf(ReplayPause(5300, 6900, "manual")))
        val curve = PassDistanceComparison.of(window(runOf()), pass)!!
        assertNull(curve.splits[50])
        assertEquals(2000L, curve.splits[55]!!.leadMs)
    }

    @Test fun absentPositionsDoNotCreateAnImaginaryStraightLine() {
        val dropped = runOf().mapIndexed { i, s -> if (i in 3..5) s.copy(lat = null, lon = null) else s }
        val curve = PassDistanceComparison.of(window(dropped), window(runOf()))!!
        assertNull(curve.splits[45])
        assertNotNull(curve.splits[70])
        val empty = window(runOf().map { it.copy(lat = null, lon = null) })
        assertNull(PassDistanceComparison.of(empty, window(runOf())))
    }

    @Test fun isolatedEmptyRecorderSlotStillHasTwoReliableFixesAroundIt() {
        val single = runOf().mapIndexed { i, s -> if (i == 3) s.copy(lat = null, lon = null) else s }
        val curve = PassDistanceComparison.of(window(single), window(runOf()))!!
        assertEquals(PassSplit(3000, 3000), curve.splits[30])
    }

    @Test fun badFixesAndImpossibleSpeedAreNotInterpolated() {
        val reference = window(runOf())
        for (bad in listOf(point(3000, 30.0).copy(horizontalAccuracyM = 120.0),
                point(3000, 30.0).copy(fixObservedMs = -8000), point(3000, 30.0).copy(lon = Double.NaN))) {
            val data = window(runOf().toMutableList().apply { set(3, bad) })
            assertNull(PassDistanceComparison.of(data, reference)!!.splits[30])
        }
        val jump = window(runOf(2) + point(2100, 80.0) + point(3100, 90.0))
        assertNull(PassDistanceComparison.of(jump, reference)!!.splits[45])
    }

    @Test fun historyDefaultsToTheOpenRideAndTheFastestOtherAttempt() {
        fun pass(id: Long, ms: Long) = CoursePass(id, "骑行",
            SegmentResult("matched", "常骑路线", 1000 * id, 1000 * id + ms))
        val initial = pass(1, 23000)
        val best = pass(2, 12000)
        val latest = pass(3, 20000)
        val all = CourseStandings(listOf(initial, best, latest))
        assertEquals(initial to best, all.comparison(1))
        assertEquals(best to latest, all.comparison(2))
        assertEquals(latest to best, all.comparison(null))
        assertNull(all.comparison(42))
        assertNull(CourseStandings(listOf(initial)).comparison(1))
    }
}
