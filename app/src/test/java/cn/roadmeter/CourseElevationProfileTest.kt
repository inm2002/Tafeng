package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class CourseElevationProfileTest {
    private fun line(meters: List<Double?>, step: Int = 60) = ElevatedLine(
        meters.indices.map { RoutePoint(0.0, it * step / 111195.0) }, meters
    )

    @Test fun aNoisyPassHasOneSummitWithDecreasingRemainingAscent() {
        val heights = (0..60).map { 700.0 + it * 5 + if (it == 20) 36 else 0 }
        val route = BikeCourse("山路", listOf(line(heights)))
        val profile = courseElevationProfile(route)!!
        assertTrue(profile.fromGpx)
        assertEquals(1.0, profile.coverage, .00001)
        assertEquals(300.0, profile.totalAscentM!!, 1.0)
        assertEquals(1, profile.climbs.size)
        assertEquals(150.0, profile.remainingAscentM(route.distanceM / 2, route.distanceM)!!, 1.0)
        assertEquals(0.0, courseElevationProfile(BikeCourse("下坡", listOf(line(heights.reversed()))))!!.totalAscentM!!, .1)
    }

    @Test fun shortRollingClimbsSurviveWithoutCountingSmallRipples() {
        val waves = listOf(0,2,4,6,4,2,0,2,4,6,4,2,0)
        fun gain(scale: Double): Double {
            val route = BikeCourse("短坡", listOf(line(waves.map { 15.0 + it * scale })))
            return courseElevationProfile(route)!!.totalAscentM!!
        }
        assertTrue(gain(1.0) in 8.5..12.0)
        assertEquals(0.0, gain(.25), .01)
    }

    @Test fun neitherHolesNorSegmentJumpsBecomeClimbs() {
        val heights = List(45) { if (it == 22) null else 140.0 }
        val course = BikeCourse("分段", listOf(line(heights), line(List(20) { 870.0 })))
        val profile = courseElevationProfile(course)!!
        assertEquals(0.0, profile.totalAscentM!!, .01)
        assertTrue(profile.coverage in 0.90..0.999)
        assertNull(profile.readingAt(1320.0)?.elevationM)
        assertNull(profile.remainingAscentM(0.0, course.distanceM))
        assertTrue(profile.climbs.isEmpty())
    }

    @Test fun rejectStrayHeightsLongEdgesAndAllZeroPlaceholders() {
        assertNull(courseElevationProfile(BikeCourse("海岛", listOf(line(List(100) { 0.0 })))))
        assertNull(courseElevationProfile(BikeCourse("稀疏", listOf(line(listOf(20.0, 200.0), 1000)))))
        assertNull(courseElevationProfile(BikeCourse("断点", listOf(line(listOf(24.0, 25.0, null, 25.0, 26.0))))))
        assertNull(courseElevationProfile(BikeCourse("跳变", listOf(line(listOf(30.0, 700.0, 30.0))))))
    }

    @Test fun completeLocalTerrainWinsButPartialTerrainIsNeverSplicedToGpx() {
        val route = BikeCourse("山路", listOf(line(List(51) { 30.0 + it * 6 })))
        val raw = (0..100).map { TerrainSample(it * 30.0, 20.0, 0) }
        val local = analyzeTerrain(raw)
        assertSame(local, courseElevationProfile(route, local))
        val missing = analyzeTerrain(raw.map { if (it.distanceM < 1000) it else it.copy(elevationM = null) })
        val full = courseElevationProfile(route, missing)!!
        assertTrue(full.fromGpx)
        assertEquals(300.0, full.totalAscentM!!, .1)
    }
}
