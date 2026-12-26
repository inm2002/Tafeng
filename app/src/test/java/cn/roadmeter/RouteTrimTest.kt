package cn.roadmeter

import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test

class RouteTrimTest {
    @Test fun inputAcceptsOnlyTheDisplayedRoundedBoundaryOutsideAnExactSection() {
        val trim = RouteTrim(45.04, 156.56)
        assertEquals(trim, trim.input(true, "156.6", 156.56))
        assertEquals(RouteTrim(156.56, 156.56), trim.input(false, "156.6", 156.56))
        assertEquals(RouteTrim(45.04, 45.04), trim.input(true, "45.0", 156.56))
        assertNull(trim.input(true, "156.61", 156.56))
        assertNull(trim.input(true, "44.99", 156.56))
    }

    private fun p(east: Int, north: Int = 0) = RoutePoint(
        Math.toDegrees(north / 6_371_000.0), Math.toDegrees(east / 6_371_000.0)
    )

    @Test fun decimalInputAndTenMetreStepsKeepTheOtherGateFixed() {
        val length = 240_500.75
        val full = RouteTrim.full(length)
        val start = full.input(false, " 240430.75 ", length)!!
        assertEquals(70.0, start.distanceM, 0.0)
        val minimum = start.step(true, false, length)
        assertEquals(RouteTrim(240_430.75, 240_490.75), minimum)
        assertTrue(minimum.canSave)
        assertFalse(minimum.step(false, true, length).canSave)
        assertEquals(start, minimum.step(true, true, length))
        assertEquals(start, start.step(true, true, length))
        assertEquals(full, start.move(false, -5.0, length))
        assertEquals(RouteTrim(0.0, length), RouteTrim.full(length))
    }

    @Test fun gatesCanMeetButCannotCrossAndBadInputNeverMovesThem() {
        val trim = RouteTrim(45.0, 50.0)
        assertEquals(RouteTrim(50.0, 50.0), trim.step(false, true, 100.0))
        assertEquals(RouteTrim(45.0, 45.0), trim.step(true, false, 100.0))
        assertEquals(trim, trim.move(true, Double.NaN, 100.0))
        for (text in listOf("", "-1", "1.2.3", "NaN", "Infinity", "101")) {
            assertNull(trim.input(true, text, 100.0))
        }
        assertNull(trim.input(false, "51", 100.0))
        assertNull(trim.input(true, "44", 100.0))
        assertFalse(RouteTrim.full(0.0).canSave)
        assertFalse(RouteTrim.full(59.99).canSave)
    }

    @Test fun sparseLongRouteRetainsMetrePrecisionInBothDirections() {
        val slice = SegmentSlice(listOf(p(0), p(50), p(240_501)))
        val start = slice.positionAt(240_430.75)
        val end = slice.positionAt(240_490.75, end = true)
        assertEquals(240_430.75, slice.metersAt(start), 1e-7)
        assertEquals(240_490.75, slice.metersAt(end), 1e-7)
        assertEquals(60.0, BikeCourse("选段", listOf(slice.section(start, end))).distanceM, 1e-6)
        assertEquals(slice.length, slice.metersAt(5.0), 0.0)
        assertEquals(0.0, slice.positionAt(-1.0), 0.0)
        assertEquals(0.0, SegmentSlice(emptyList()).metersAt(1.0), 0.0)
    }

    @Test fun anExactlySixtyMetreSelectionSurvivesGeographicRounding() {
        val selection = SegmentSelection(BikeCourse("直线", listOf(listOf(p(0), p(100)))))
        val from = selection.slice.positionAt(20.0)
        val to = selection.slice.positionAt(80.0, end = true)
        val clip = selection.selected("赛段", from, to)
        assertTrue(reachesMinimumSegmentDistance(clip.distanceM))
        assertTrue(reachesSegmentMinimum(clip.segments))
        assertFalse(reachesMinimumSegmentDistance(59.999))
    }

    @Test fun eachSideOfAPauseUsesItsOwnCueAndKeepsTheGapOutOfDistance() {
        val before = CourseCue(p(100), "桥头")
        val after = CourseCue(p(110), "驿站")
        val source = BikeCourse("两段", listOf(listOf(p(0), p(100)), listOf(p(110), p(210))),
            listOf(before, after), pauseJoins = mapOf(1 to 5_000L))
        val selection = SegmentSelection(source.trimSections().single())
        val slice = selection.slice
        assertEquals(100.0, slice.metersAt(1.5), 1e-7)
        assertEquals(1.0, slice.positionAt(100.0, end = true), 0.0)
        assertEquals(2.0, slice.positionAt(100.0), 0.0)
        assertEquals(listOf(before), selection.selectedCourse("前", 0.0, 1.0).cues)
        assertEquals(listOf(after), selection.selectedCourse("后", 2.0, 3.0).cues)
        val short = selection.selectedCourse("补水", slice.positionAt(90.0), slice.positionAt(110.0, true))
        assertEquals(20.0, short.distanceM, 1e-6)
        assertEquals(2, short.segments.size)
        assertEquals(source.pauseJoins, short.pauseJoins)
        assertEquals(source.cues, short.cues)
        val gpx = ByteArrayOutputStream().also { CourseGpx.write(short, it) }
        assertEquals(short, CourseGpx.read(gpx.toByteArray().inputStream(), "补水"))
        assertTrue(selection.selected("成绩", 0.0, 3.0).cues.isEmpty())
    }

    @Test fun adjacentDisconnectedTracksDoNotStealEachOthersWaypoints() {
        val a = CourseCue(p(60), "上层")
        val b = CourseCue(p(60, 10), "下层")
        val course = BikeCourse("并行", listOf(listOf(p(0), p(100)), listOf(p(2)),
            listOf(p(0, 10), p(100, 10))), listOf(a, b))
        val groups = course.trimSections()
        assertEquals(listOf(listOf(a), listOf(b)), groups.map { it.cues })
        assertTrue(course.segmentSections().all { it.cues.isEmpty() })
        val clipped = SegmentSelection(course).selectedCourse("两段", 0.0, 4.0)
        assertEquals(2, clipped.segments.size)
        assertTrue(clipped.pauseJoins.isEmpty())
    }

    @Test fun cueFilteringUsesTheOriginalVisitAndIncludesBothEndpoints() {
        val cues = listOf(CourseCue(p(50), "去程"), CourseCue(p(50), "返程"),
            CourseCue(p(40), "终点"), CourseCue(p(65), "区间外"))
        val source = BikeCourse("折返", listOf(listOf(p(0), p(100), p(0))), cues)
        val selection = SegmentSelection(source)
        val result = selection.selectedCourse("返程", 1.45, 1.55)
        assertEquals(listOf(cues[1]), result.cues)
        val first = selection.selectedCourse("去程", .4, .5)
        assertEquals(listOf(cues[0], cues[2]), first.cues)
        assertEquals(10.0, first.distanceM, 1e-6)
    }

    @Test fun historyWithoutWaypointsPreservesSeparateLinesAndPartialEndPoints() {
        val course = BikeCourse("历史", listOf(listOf(p(0), p(100)), listOf(p(500), p(600))))
        val selection = SegmentSelection(course)
        val result = selection.selectedCourse("自定义", .5, 2.25)
        assertEquals(selection.selected("自定义", .5, 2.25), result)
        assertEquals(75.0, result.distanceM, 1e-6)
        assertEquals(2, result.segments.size)
    }
}
