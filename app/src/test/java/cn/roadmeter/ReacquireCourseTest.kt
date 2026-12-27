package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class ReacquireCourseTest {
    private fun point(m: Int, side: Int = 0) =
        RoutePoint(Math.toDegrees(side / 6_371_000.0), Math.toDegrees(m / 6_371_000.0))

    private val repeat = BikeCourse("多次折返", listOf((0..7).map { point(if(it%2==0) 0 else 1600) }))

    private fun CourseNavigator.fix(m: Int, sec: Int, side: Int = 0): CourseProgress {
        val p = point(m, side)
        return update(p.lat, p.lon, 5.0, sec * 1000L)
    }

    private fun x(sec: Int) = 1600 - kotlin.math.abs((sec * 5) % 3200 - 1600)

    // A three-second sample interval can span a tight turn and put both
    // fixes on almost the same spot, with the nearer leg now behind the rider.
    private fun approachFold(): CourseNavigator {
        val road = BikeCourse("紧邻折返", listOf(listOf(point(0), point(194), point(194, 4), point(40, 4))))
        return CourseNavigator(road).also { nav ->
            for (i in 0..5) nav.fix(i * 35, i * 3)
            assertEquals(177.0, nav.progress.remainingM!!, .1)
        }
    }

    @Test fun sparseFixOnReturnLegCanBeCloserToTheOutboundLeg() {
        val p = point(176, 1)
        for (speed in listOf(42.0, 7.0, null)) {
            val nav = approachFold()
            val returning = nav.update(p.lat, p.lon, 5.0, 18_000L, speed)
            assertEquals(136.0, returning.remainingM!!, .1)
            assertEquals(101.0, nav.fix(141, 21, 4).remainingM!!, .1)
        }
    }

    @Test fun stoppedRiderBeforeTheFoldMustNotJumpToTheReturnLeg() {
        val nav = approachFold()
        val p = point(176, 1)
        assertEquals(176.0, nav.update(p.lat, p.lon, 5.0, 18_000L, 0.0).remainingM!!, .1)
        val stationary = approachFold()
        for (i in 6..15) assertEquals(177.0, stationary.fix(175, i * 3).remainingM!!, .1)
    }

    @Test fun staleSpeedAtAStopDoesNotChangeVisitsOnAnExactRetrace() {
        for (line in listOf(listOf(0, 118, 0), (0..118).toList() + (117 downTo 0).toList())) {
            val nav = CourseNavigator(BikeCourse("原路返回", listOf(line.map { point(it) })))
            for (i in 0..4) nav.fix(i * 25, i * 3)
            for ((i, offset) in listOf(0.5, 1.8, .25, .0, .4, .9, .2).withIndex()) {
                val lon = Math.toDegrees((100.0 + offset) / 6_371_000.0)
                val fix = nav.update(0.0, lon, 5.0, 15_000L + i * 3_000L, 30.0)
                assertEquals(136.0 - offset, fix.remainingM!!, .1)
            }
        }
    }

    @Test fun nearbyEarlierPassDoesNotStealTheSecondFixAtTheFinish() {
        val line = listOf(point(0, 4), point(157, 4), point(157), point(100))
        val nav = CourseNavigator(BikeCourse("终点旁的去程", listOf(line)))
        fun fix(x: Int, y: Int, second: Int): CourseProgress {
            val p = point(x, y)
            return nav.update(p.lat, p.lon, 3.0, second * 1000L)
        }
        fix(0, 4, 0)
        for (i in 1..5) fix(30 * i, 4, 3 * i)
        fix(135, 0, 18)
        assertEquals(CourseState.ON_ROUTE, fix(100, 0, 21).state)
        assertEquals(CourseState.ARRIVED, fix(100, 4, 24).state)
    }

    @Test fun losingSignalBeforeTheThirdTurnDoesNotDiscardTheFirstRoundTrip() {
        val nav = CourseNavigator(repeat)
        for (s in 0..920) nav.fix(x(s), s)
        nav.resume()
        for (s in 965..983) nav.fix(x(s), s)
        assertEquals(CourseState.ON_ROUTE, nav.progress.state)
        assertEquals(11200.0 - 983 * 5, nav.progress.remainingM!!, .1)
        for (s in 984..2240) nav.fix(x(s), s)
        assertEquals(CourseState.ARRIVED, nav.progress.state)
    }

    @Test fun losingSignalMidLegReacquiresTheCurrentVisitInEitherDirection() {
        for (t in listOf(745, 1040, 1430, 1810)) {
            val nav = CourseNavigator(repeat)
            for (s in 0..t) nav.fix(x(s), s)
            nav.resume()
            for (s in (t + 45)..(t + 50)) nav.fix(x(s), s)
            assertEquals("start=$t",11200.0 - (t + 50) * 5, nav.progress.remainingM!!, .1)
        }
    }

    @Test fun aRealReversalOnASingleRoadMustStillIncreaseTheRemainingDistance() {
        val nav = CourseNavigator(BikeCourse("单程", listOf(listOf(point(0), point(3000)))))
        nav.fix(1000, 0)
        nav.fix(1030, 5)
        nav.resume()
        val back = nav.fix(800, 50)
        assertEquals(2200.0, back.remainingM!!, .1)
        assertEquals(2220.0, nav.fix(780, 54).remainingM!!, .1)
    }

    @Test fun aWrongWayRejoinAfterSignalLossStillRequiresCorrectDirection() {
        val nav = CourseNavigator(BikeCourse("单程", listOf(listOf(point(0),point(3000)))))
        nav.fix(200, 0)
        nav.fix(220, 3, 80)
        assertEquals(CourseState.OFF_ROUTE, nav.fix(240, 7, 80).state)
        nav.resume()
        nav.fix(510, 65)
        assertEquals(CourseState.OFF_ROUTE, nav.fix(494, 68).state)
        assertEquals(CourseState.ON_ROUTE, nav.fix(513, 71).state)
    }

    @Test fun signalGapAcrossTurnWithSmallNetDisplacementWaitsForTheExitDirection() {
        val nav = CourseNavigator(repeat)
        for (s in 0..296) nav.fix(x(s), s)
        nav.resume()
        assertNull(nav.fix(x(342), 342).remainingM)
        for (s in 343..355) nav.fix(x(s), s)
        assertEquals(11200.0 - 355 * 5, nav.progress.remainingM!!, .1)
    }

    @Test fun aLongGapBetweenFixesAlsoReacquiresWithoutAnExplicitResume() {
        val nav = CourseNavigator(repeat)
        for (s in 0..296) nav.fix(x(s), s)
        assertNull(nav.fix(x(342), 342).remainingM)
        for (s in 343..355) nav.fix(x(s), s)
        assertEquals(11200.0 - 355 * 5, nav.progress.remainingM!!, .1)
    }

    @Test fun aLongStationaryPauseDoesNotAdvanceAndResetStartsAnIndependentRide() {
        val nav = CourseNavigator(repeat)
        for (s in 0..804) nav.fix(x(s), s)
        val before = nav.progress.remainingM!!
        nav.resume()
        for (s in 7200..7208) {
            val same = nav.fix(x(804), s)
            assertTrue(same.remainingM?.let { kotlin.math.abs(it - before) < 1.0 } ?: true)
        }
        for (s in 805..812) nav.fix(x(s), s+6404)
        assertEquals(before-40.0, nav.progress.remainingM!!, .1)
        nav.reset()
        assertEquals(11200.0, nav.fix(0, 0).remainingM!!, .1)
        assertEquals(CourseState.JOINING, CourseNavigator(repeat).fix(x(804), 0).state)
    }
}
