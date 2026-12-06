package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class PlannedClimbTest {
    private fun progress(remaining: Double, state: CourseState = CourseState.ON_ROUTE) =
        CourseProgress(state = state, remainingM = remaining)

    private val hill = analyzeTerrain((0..40).map { i ->
        val elevation = when {
            i < 10 -> 100.0
            i < 30 -> 100.0 + 2.0 * (i - 10)
            else -> 140.0 - 2.0 * (i - 30)
        }
        TerrainSample(i * 30.0, elevation, 0)
    })

    @Test fun usesTheSameSummitAndGainAsPlanningAcrossAllPhases() {
        val climb = hill.climbs.single()
        val before = plannedClimb(hill, progress(1150.0))!!
        assertTrue(before.title.startsWith("距坡段 1"))
        assertEquals(climb.endM, before.endM, 0.0)
        val inside = plannedClimb(hill, progress(600.0))!!
        assertEquals(climb.startM, inside.startM, 0.0)
        assertEquals(climb.endM, inside.endM, 0.0)
        assertEquals(600.0, inside.currentM, 0.0)
        assertTrue(inside.title.startsWith("坡段 1 · 距坡顶"))
        assertTrue(plannedClimb(hill, progress(60.0))!!.title.startsWith("路书剩余"))
    }

    @Test fun suppressesProgressWhenOffCourseOrCrossingMissingTerrain() {
        for (state in listOf(CourseState.WAITING, CourseState.JOINING, CourseState.OFF_ROUTE, CourseState.ARRIVED))
            assertNull(plannedClimb(hill, progress(600.0, state)))
        assertNull(plannedClimb(hill, progress(Double.NaN)))
        val gap = analyzeTerrain(listOf(TerrainSample(0.0, 10.0, 0), TerrainSample(50.0, null, 0),
            TerrainSample(100.0, 10.0, 0), TerrainSample(150.0, 10.0, 0)))
        assertNull(plannedClimb(gap, progress(140.0)))
    }

    @Test fun riderAndColourBoundaryTravelOnThePlottedSlopeBetweenSamples() {
        val left = hill.samples[20]
        val right = hill.samples[21]
        for (step in 0..4) {
            val f = step / 4.0
            val at = left.distanceM + (right.distanceM - left.distanceM) * f
            val shown = plannedClimb(hill, progress(1200 - at))!!
            val rider = hill.riderAt(shown.currentM, shown.startM, shown.endM)!!
            assertEquals((at - shown.startM) / (shown.endM - shown.startM), rider.fraction.toDouble(), .00001)
            assertEquals(left.elevationM!! * (1 - f) + right.elevationM!! * f, rider.elevationM, .00001)
        }
    }

    @Test fun riderDoesNotBridgeMissingHeightsOrSeparateGpxTracks() {
        val profile = analyzeTerrain(listOf(
            TerrainSample(0.0, 21.0, 0), TerrainSample(20.0, 24.0, 0),
            TerrainSample(40.0, null, 0), TerrainSample(60.0, 31.0, 0),
            TerrainSample(80.0, 66.0, 1), TerrainSample(100.0, 69.0, 1)))
        for (at in listOf(-1.0, 30.0, 40.0, 50.0, 70.0, 101.0, Double.NaN)) {
            assertNull(profile.riderAt(at, 0.0, 100.0))
        }
        assertEquals(0f, profile.riderAt(0.0, 0.0, 100.0)!!.fraction, 0f)
        assertEquals(1f, profile.riderAt(100.0, 0.0, 100.0)!!.fraction, 0f)
    }

    @Test fun overlappingReturnUsesTheNavigatorsMatchedLegForChartProgress() {
        fun point(x: Int) = RoutePoint(0.0, Math.toDegrees(x / 6_371_000.0))
        val nav = CourseNavigator(BikeCourse("折返", listOf(listOf(point(0), point(500), point(0)))))
        val profile = analyzeTerrain((0..10).map { TerrainSample(it * 100.0, 40.0, 0) })
        fun fix(x: Int, time: Long) = plannedClimb(profile, nav.update(0.0, point(x).lon, 4.0, time))
        assertNull(fix(250, 0))
        val returning = fix(200, 4_000)!!
        assertEquals(.8f, profile.riderAt(returning.currentM, 0.0, 1000.0)!!.fraction, .0001f)
        nav.reset()
        assertNull(fix(150, 0))
        val outbound = fix(200, 4_000)!!
        assertEquals(.2f, profile.riderAt(outbound.currentM, 0.0, 1000.0)!!.fraction, .0001f)
    }
}
