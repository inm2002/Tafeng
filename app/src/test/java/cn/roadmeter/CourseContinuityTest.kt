package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class CourseContinuityTest {
    private fun p(east: Int, north: Int = 0) =
        RoutePoint(Math.toDegrees(north / 6_371_000.0), Math.toDegrees(east / 6_371_000.0))

    private fun CourseNavigator.fix(x: Int, y: Int, sec: Int): CourseProgress {
        val point = p(x, y)
        return update(point.lat, point.lon, 5.0, sec * 1000L)
    }

    private val narrow = BikeCourse("折返", listOf(listOf(p(0), p(200), p(200, 4), p(0, 4))))

    @Test fun parallelReturnLegCannotStealTheApproachOrTheExit() {
        val nav = CourseNavigator(narrow)
        for (sec in 0..40) {
            val x = sec * 5
            val fix = nav.fix(x, if (x in 175..185) 3 else 0, sec)
            assertEquals("outbound x=$x", 404.0 - x, fix.remainingM!!, .1)
        }
        nav.fix(200, 4, 41)
        for (sec in 42..81) {
            val x = (81 - sec) * 5
            val fix = nav.fix(x, if (x in 175..185) 1 else 4, sec)
            if (x > 12) assertEquals("inbound x=$x", x.toDouble(), fix.remainingM!!, .1)
        }
        assertEquals(CourseState.ARRIVED, nav.fix(0, 4, 84).state)
    }

    @Test fun aSingleStraightRoadStillTracksActualReverseMovement() {
        val nav = CourseNavigator(BikeCourse("直路", listOf((0..500 step 2).map { p(it) })))
        for (sec in 0..12) nav.fix(sec * 10, 0, sec)
        for (sec in 13..20) {
            val east = 120 - (sec - 12) * 9
            assertEquals(500.0 - east, nav.fix(east, 2, sec).remainingM!!, .1)
        }
    }

    @Test fun aLateralExcursionAcrossTheReturnLegCannotAdvanceKilometres() {
        val nav = CourseNavigator(BikeCourse("往返", listOf(listOf(p(0), p(3000), p(3000, 12), p(0, 12)))))
        for (sec in 0..52) nav.fix(sec * 5, 0, sec)
        for (n in 1..16) {
            val fix = nav.fix(260, 5 * n, 52 + n)
            assertEquals("offset=${5 * n}", 5752.0, fix.remainingM!!, .1)
        }
        assertEquals(CourseState.OFF_ROUTE, nav.progress.state)
        for (n in 1..16) nav.fix(260, 80 - 5 * n, 68 + n)
        for (n in 1..6) nav.fix(260 + n * 5, 0, 84 + n)
        assertEquals(CourseState.ON_ROUTE, nav.progress.state)
        assertEquals(5722.0, nav.progress.remainingM!!, .1)
    }

    @Test fun repeatedDistantSpikesDoNotSurviveResetOrBlockARealRelocation() {
        val nav = CourseNavigator(BikeCourse("长直路", listOf(listOf(p(0), p(2000)))))
        for (sec in 0..8) nav.fix(sec * 15, 0, sec)
        for (sec in 9..11) assertTrue(nav.fix(1750 + sec, 0, sec).matchPending)
        assertEquals(1870.0, nav.fix(130, 0, 12).remainingM!!, .1)
        nav.reset()
        assertEquals(1950.0, nav.fix(50, 0, 0).remainingM!!, .1)
        for (sec in 1..3) assertTrue(nav.fix(1700 + 5 * sec, 0, sec).matchPending)
        assertEquals(280.0, nav.fix(1720, 0, 4).remainingM!!, .1)
        nav.resume()
        assertEquals(200.0, nav.fix(1800, 0, 35).remainingM!!, .1)
    }
}
