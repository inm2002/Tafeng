package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class HairpinTest {
    private fun p(east: Int, north: Int=0) =
        RoutePoint(Math.toDegrees(north/6_371_000.0), Math.toDegrees(east/6_371_000.0))

    private fun first(points: List<RoutePoint>, cues:List<CourseCue> = emptyList()): CourseProgress {
        val nav = CourseNavigator(BikeCourse("山道",listOf(points),cues))
        return nav.update(points.first().lat,points.first().lon,4.0,10_000)
    }

    @Test fun twoModerateVerticesTurnIntoOneSwitchbackAtTheEntrance() {
        val track = listOf(p(0),p(180),p(184,-25),p(4,-32))
        val right = first(track)
        assertEquals(CourseTurn.SHARP_RIGHT, right.maneuver?.turn)
        assertEquals(180.0,right.nextCueM!!,.5)
        assertEquals(CourseTurn.SHARP_LEFT,first(track.reversed()).maneuver?.turn)
        val nav=CourseNavigator(BikeCourse("蛇形坡",listOf(track)))
        val calls=mutableSetOf<String>()
        for (i in 0..120) {
            val x=when {
                i<60 -> p(i*3)
                i<68 -> p(180+(i-60)/2,-3*(i-60))
                else -> p(184-(i-68)*3,-25-(i-68)/8)
            }
            nav.update(x.lat,x.lon,3.0,1000L*i).nextCueId?.let(calls::add)
        }
        assertEquals(1,calls.size)
    }

    @Test fun denseCurveAndSparseApexCanBothWarn() {
        val arc=(0..180 step 10).map { angle ->
            val a=Math.toRadians(angle.toDouble())
            p(150+(12*sin(a)).roundToInt(),(12*(1-cos(a))).roundToInt())
        }
        assertEquals(CourseTurn.SHARP_LEFT,first(listOf(p(0))+arc+p(0,24)).maneuver?.turn)
        assertEquals(CourseTurn.SHARP_LEFT,first(listOf(p(0),p(160),p(15,47))).maneuver?.turn)
    }

    @Test fun equallyTightApexGetsTheSameUrgencyRegardlessOfSampling() {
        assertEquals(CourseTurn.SHARP_RIGHT, first(listOf(p(0),p(180),p(50,-100))).maneuver?.turn)
        assertEquals("路线向右弯", first(listOf(p(0),p(180),p(180,-180))).nextCueName)
    }

    @Test fun uTurnRequiresReturningDownTheSameRoad() {
        assertEquals(CourseTurn.UTURN, first(listOf(p(0),p(180),p(0))).maneuver?.turn)
        assertNull(first(listOf(p(0),p(180),p(166),p(240))).maneuver)
        assertNull(first(listOf(p(0),p(180),p(160,1),p(310,1))).maneuver)
    }

    @Test fun explicitCueWinsAndNeitherChicaneNorGentleArcCreatesAnExtraTurn() {
        val track=listOf(p(0),p(180),p(184,-25),p(4,-32))
        assertEquals(CourseTurn.FORK_LEFT,first(track,listOf(CourseCue(p(180),"在岔路口靠左行驶"))).maneuver?.turn)
        assertNull(first(listOf(p(0),p(160),p(164,14),p(320,14))).maneuver)
        val wide=(0..180 step 5).map { deg ->
            val a=Math.toRadians(deg.toDouble())
            p((100*sin(a)).roundToInt(),(100*(1-cos(a))).roundToInt())
        }
        assertNull(first(wide).maneuver)
    }
}
