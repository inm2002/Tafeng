package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class CourseFinishCueTest {
    private fun point(east:Int,north:Int=0)=RoutePoint(Math.toDegrees(north/6_371_000.0),Math.toDegrees(east/6_371_000.0))
    private val gate=point(250)
    private fun loop(vararg cues:CourseCue, finish:RoutePoint=gate) = BikeCourse(
        "内外环",listOf(listOf(point(0),gate,point(500),point(500,500),point(0,500),point(0),finish)),cues.toList()
    )

    @Test fun explicitFinishIsOnLastVisitAndNotTheEarlierShortcut() {
        for (name in listOf("FINISH"," Finish Line ","终点","终点线","Finish!"," Finish Line. ","终点！","终点线。")) {
            val route=loop(CourseCue(gate,name))
            val placed=placedCourseCues(route).single()
            assertEquals(route.distanceM,placed.distanceM,.1)
            assertEquals(name,placed.cue.name)
            val nav=CourseNavigator(route)
            var progress=CourseProgress()
            for(i in 0..24) {
                val fix=point(i*10)
                progress=nav.update(fix.lat,fix.lon,5.0,1000L+i*1000L)
            }
            assertEquals(CourseState.ON_ROUTE,progress.state)
            assertNotEquals(name,progress.nextCueName)
            assertTrue(progress.remainingM!!>1900)
        }
    }

    @Test fun punctuationIsIgnoredOnlyForWholeFinishLabelsAtTheEndpoint() {
        for ((source, expected) in listOf("Finish!" to "终点", " Finish Line. " to "终点线",
            "终点！" to "终点", "终点线。" to "终点线")) {
            assertEquals(expected, CourseManeuver.navigationName(source, true))
            assertEquals(source, CourseManeuver.navigationName(source, false))
        }
        for (name in listOf("Finish Café!", "终点咖啡店。", "Finish line ahead", "Finish?", "终点站")) {
            assertEquals(name, CourseManeuver.navigationName(name, true))
            assertEquals(250.0, placedCourseCues(loop(CourseCue(gate, name))).single().distanceM, .1)
        }
    }

    @Test fun onlyNearTiesAtTheRealFinishAreReassigned() {
        val cue=CourseCue(gate,"Finish")
        val rounded=loop(cue,finish=point(250,1))
        assertEquals(rounded.distanceM,placedCourseCues(rounded).single().distanceM,.1)
        for(offset in listOf(4,60,500)) {
            val other=loop(cue,finish=point(250,offset))
            assertEquals(250.0,placedCourseCues(other).single().distanceM,.1)
        }
    }

    @Test fun namedLandmarksAndStageFinishesRetainTheirVisitOrder() {
        for(name in listOf("终点咖啡店","Finish Café","Gate","START","终点")) {
            val cue=CourseCue(gate,name)
            val route=loop(cue,cue)
            val visits=placedCourseCues(route)
            assertEquals(250.0,visits.first().distanceM,.1)
            assertEquals(route.distanceM,visits.last().distanceM,.1)
        }
        assertEquals(250.0,placedCourseCues(loop(CourseCue(gate,"Finish Café"))).single().distanceM,.1)
        val stages = loop(CourseCue(gate, "Finish"), CourseCue(gate, "终点！"))
        val visits = placedCourseCues(stages)
        assertEquals(250.0, visits.first().distanceM, .1)
        assertEquals(stages.distanceM, visits.last().distanceM, .1)
    }

    @Test fun oldEndpointDoesNotMoveToAnUnrelatedDestinationWhenReversed() {
        val out=loop(CourseCue(gate,"FINISH"),CourseCue(point(500,500),"饮水点"))
        val reversed=out.copy(segments=out.segments.map { it.reversed() })
        assertEquals(0.0,placedCourseCues(reversed).first().distanceM,.1)
        assertEquals(listOf("饮水点"),out.reversedRoute("返程").cues.map { it.name })
    }
}
