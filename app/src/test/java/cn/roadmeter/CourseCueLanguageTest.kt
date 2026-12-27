package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class CourseCueLanguageTest {
    private fun display(s: String) = CourseManeuver.navigationName(s, false)

    @Test fun shorthandOrdinalsAreDirectionsWithoutInventingARoundabout() {
        for (name in listOf("1st exit", "2nd exit", "3rd Exit", "11th exit", "12th exit", "23rd EXIT.")) {
            val label = display(name)
            assertEquals("第" + name.takeWhile { it.isDigit() } + "个出口", label)
            assertNull(CourseManeuver.parse(label))
        }
        for (name in listOf("Exit", "2nd exit café", "Exit 2", "12nd exit", "0th exit", "31st exit")) {
            assertEquals(name, display(name))
        }
        val ring = CourseManeuver.parse("At the roundabout, take the 2nd exit")
        assertEquals(CourseTurn.ROUNDABOUT, ring?.turn)
    }

    @Test fun trailingOntoDoesNotBecomeAnEnglishLandmark() {
        assertEquals(CourseTurn.LEFT, CourseManeuver.parse(display("Left onto  "))?.turn)
        assertEquals(CourseTurn.RIGHT, CourseManeuver.parse(display("Right onto"))?.turn)
        assertEquals("Dark Hill", CourseManeuver.parse("Left onto Dark Hill")?.detail)
        assertNull(CourseManeuver.parse("The Left Bank"))
        assertEquals("FINISH", display("FINISH"))
        assertEquals("终点", CourseManeuver.navigationName("FINISH", true))
        assertEquals("Finish Café", CourseManeuver.navigationName("Finish Café", true))
    }

    @Test fun onlyTheLiveNavigationCopyIsLocalized() {
        val a = RoutePoint(0.0, 0.0)
        val b = RoutePoint(0.0, .003)
        val x = CourseCue(RoutePoint(0.0, .001), "2nd exit")
        val y = CourseCue(b, "FINISH")
        val route = BikeCourse("Park", listOf(listOf(a,b)), listOf(x,y))
        val nav = CourseNavigator(route)
        val first = nav.update(a.lat,a.lon,4.0,1000L)
        assertEquals("第2个出口", first.nextCueName)
        assertNull(first.maneuver)
        assertEquals(listOf(x,y), placedCourseCues(route).map { it.cue })
        assertEquals("2nd exit", route.cues.first().name)
    }
}
