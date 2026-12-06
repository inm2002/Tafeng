package cn.roadmeter

import java.io.File
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RouteDiagnosticsTest {
    @get:Rule val temporary=TemporaryFolder()
    private val ref="01234567-89ab-cdef-0123-456789abcdef"
    private fun p(x:Int,y:Int=0)=RoutePoint(Math.toDegrees(y/6371000.0),Math.toDegrees(x/6371000.0))
    private fun matcher(course:BikeCourse)=SegmentMatcher(CourseEntry(ref,course.name,course.distanceM),course)

    @Test fun loggingProducesIdenticalPassesAndOneSummaryPerCrossingInsteadOfPerFix() {
        val course=BikeCourse("个人名称",listOf(listOf(p(0),p(100),p(0))))
        val lap=(1..100).map {p(it)}+(99 downTo 0).map {p(it)}
        val path=listOf(p(0))+lap+lap
        val baseline=matcher(course)
        val observed=matcher(course)
        val events=mutableListOf<Pair<String,Map<String,Any?>>>()
        observed.diagnosticEvent={action,fields->events.add(action to fields)}
        val expected=path.mapIndexedNotNull {i,point->baseline.update(point,i*300L,6.0)}
        val actual=path.mapIndexedNotNull {i,point->observed.update(point,i*300L,6.0)}
        assertEquals(2,expected.size)
        assertEquals(expected,actual)
        assertEquals(2,events.count {it.first=="attempt_started"})
        val completed=events.filter {it.first=="attempt_complete"}.map {it.second}
        assertEquals(actual.map {it.start},completed.map {it["attemptStartMs"]})
        assertEquals(actual.map {it.end},completed.map {it["endMs"]})
        assertTrue("401 fixes must not produce a per-fix trace",events.size<12)
        assertFalse(events.toString().contains(course.name))
    }

    @Test fun aNearMissReportsLateralDistanceAndReferenceCorridorWithoutChangingTheResult() {
        val m=matcher(BikeCourse("赛段",listOf(listOf(p(0),p(180)))))
        val events=mutableListOf<Pair<String,Map<String,Any?>>>()
        m.diagnosticEvent={a,f->events.add(a to f)}
        val points=(0..190 step 5).map {x->p(x,if(x>=165)15 else 0)}
        assertTrue(points.mapIndexedNotNull {i,pt->m.update(pt,i*1000L,12.0,false)}.isEmpty())
        val missed=events.first {it.first=="finish_gate_missed"}.second
        assertEquals(12.0,missed["gateToleranceM"])
        assertEquals(15.0,missed["gateDistanceM"] as Double,.05)
        assertTrue(events.any {it.first=="corridor_pending"})
        assertFalse(events.any {it.first=="attempt_complete"})
    }

    @Test fun aRelocatedRestartRecordsItsActualDecisionTimeAndGap() {
        val m=matcher(BikeCourse("赛段",listOf(listOf(p(0),p(180)))))
        val events=mutableListOf<Pair<String,Map<String,Any?>>>()
        m.diagnosticEvent={a,f->events.add(a to f)}
        (0..60 step 10).forEachIndexed {i,pt->m.update(p(pt),1000L+i*1000,6.0)}
        m.pause(7200,true);m.resume(27_200)
        m.update(p(90),27_500,6.0)
        assertTrue(events.any {it.first=="pause_anchored"})
        assertTrue(events.any {it.first=="resume_pending"})
        val rejection=events.single {it.first=="resume_rejected"}.second
        assertEquals("restart_displaced",rejection["reason"])
        assertEquals(27_500L,rejection["decisionMs"])
        assertEquals(30.0,rejection["anchorGapM"] as Double,.05)
        assertEquals(20_000L,rejection["stopDurationMs"])
    }

    @Test fun capturedGeometryRoundTripsWithoutNamesIsScopedToTheOriginalRideAndCanBeCleared() {
        val dir=temporary.newFolder()
        val course=BikeCourse("私有路线名称",listOf(listOf(p(0),p(40)),listOf(p(46),p(100))),
            listOf(CourseCue(p(40),"左转进入测试私有街名"),CourseCue(p(60),"进入环岛，从第3个出口驶出"),
                CourseCue(p(62),"私有地名")),mapOf(1 to 12000L))
        val errors=mutableListOf<String>()
        RouteDiagnosticGeometry.capture(dir,5,1000,"segment",ref,"2:-18",course,errors::add)
        RouteDiagnosticGeometry.capture(dir,5,1000,"segment",ref,"2:-18",course,errors::add)
        RouteDiagnosticGeometry.capture(dir,5,2000,"route",ref,"2",course,errors::add)
        val copy=File(dir,"export")
        val item=RouteDiagnosticGeometry.list(dir,5,1000,copy).single()
        assertTrue(errors.isEmpty())
        assertEquals(ref,item.reference);assertEquals("2:-18",item.revision);assertEquals("segment",item.role)
        val gpx=item.file.readText()
        assertFalse(gpx.contains("私有"))
        val restored=item.file.inputStream().use { CourseGpx.read(it,"调试") }
        assertTrue(abs(course.distanceM-restored.distanceM)<.001)
        assertEquals(course.segments,restored.segments)
        assertEquals(course.pauseJoins,restored.pauseJoins)
        assertEquals(CourseTurn.LEFT,CourseManeuver.parse(restored.cues.first().name)?.turn)
        assertEquals(listOf(null,"roundabout_3",null),restored.cues.map { CourseManeuver.parse(it.name)?.clip })
        assertTrue(RouteDiagnosticGeometry.list(dir,6,1000).isEmpty())
        assertEquals("route",RouteDiagnosticGeometry.list(dir,5,2000).single().role)
        RouteDiagnosticGeometry.removeRide(dir,5,1000)
        assertTrue(RouteDiagnosticGeometry.list(dir,5,1000).isEmpty())
        assertEquals(1,RouteDiagnosticGeometry.list(dir,5,2000).size)
        RouteDiagnosticGeometry.clear(dir)
        assertTrue(RouteDiagnosticGeometry.list(dir,5,1000).isEmpty())
        assertTrue(item.file.isFile)
    }
}
