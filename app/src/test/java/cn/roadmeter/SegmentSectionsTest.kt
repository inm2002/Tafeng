package cn.roadmeter

import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test

class SegmentSectionsTest {
    @Test fun editorStartsOnFirstUsableContinuousSection() {
        val short=BikeCourse("short",listOf(listOf(p(0),p(20))))
        val long=BikeCourse("long",listOf(listOf(p(0),p(100))))
        val joined=BikeCourse("joined",listOf(listOf(p(0),p(35)),listOf(p(40),p(75))),pauseJoins=mapOf(1 to 1000L))
        assertEquals(1,initialSegmentSection(listOf(short,long,long)))
        assertEquals(0,initialSegmentSection(listOf(joined,long)))
        assertEquals(0,initialSegmentSection(listOf(short)))
    }
    private fun p(m:Int)=RoutePoint(0.0,Math.toDegrees(m/6371000.0))
    private fun sample(ms:Long,block:Int,m:Int)=Sample(ms,ms/1000,0.0,0.0,null,null,null,null,null,p(m).lat,p(m).lon,block)
    private val pauses=listOf(ReplayPause(3200,22200,"auto"))
    private val rows=listOf(sample(1000,1,0),sample(2000,1,60),sample(3000,1,60),
        sample(23000,2,84),sample(24000,2,144))
    private fun course(samples:List<Sample> = rows,stops:List<ReplayPause> = pauses)=recordedSegmentCourse("测试",samples,stops)
    private fun xml(c:BikeCourse)=ByteArrayOutputStream().also {CourseGpx.write(c,it)}.toString("UTF-8")
    private fun load(x:String)=CourseGpx.read(x.byteInputStream(),"测试")

    @Test fun markedStopPreservesGeometryAndClipUsesOnlyRecordedMetres() {
        val saved=course()
        assertEquals(routeSegments(rows),saved.segments)
        val group=saved.segmentSections().single()
        assertEquals(mapOf(1 to 19000L),group.pauseJoins)
        assertEquals(120.0,group.distanceM,.2)
        val trim=SegmentSelection(group)
        val clip=trim.selected("半段",trim.slice.position(.25f),trim.slice.position(.75f,true))
        assertEquals(60.0,clip.distanceM,.2)
        assertEquals(2,clip.segments.size)
        assertEquals(group.pauseJoins,clip.pauseJoins)
        assertEquals(clip,load(xml(clip)))
        assertEquals(1,trim.selected("起点附近",0.0,.75).segments.size)
        assertTrue(trim.selected("终点附近",2.0,3.0).pauseJoins.isEmpty())
    }

    @Test fun incompleteStaleMovingOrUnexplainedStopsRemainIndependent() {
        val variants=listOf(
            course(stops=emptyList()),course(stops=listOf(pauses.single().copy(reason=null))),
            course(stops=listOf(ReplayPause(3200,null,"auto"))),course(stops=listOf(ReplayPause(3200,15000,"auto"))),
            course(stops=listOf(ReplayPause(10100,22200,"auto"))),
            course(rows.mapIndexed {i,s->if(i>2)s.copy(timeMs=s.timeMs+240000) else s},listOf(ReplayPause(3200,262200,"auto"))),
            course(rows.mapIndexed {i,s->if(i==3)s.copy(lon=p(89).lon) else s}),
            course(rows.mapIndexed {i,s->if(i==2)s.copy(speedKmh=20.0) else s}),
            course(rows.take(3)+sample(13000,1,61).copy(lat=99.0)+rows.drop(3)),
            course(stops=listOf(ReplayPause(3200,20000,"auto"),ReplayPause(21000,22200,null))),
            course(rows.map { it.copy(segment=1) })
        )
        variants.forEach { assertEquals(2,it.segmentSections().size);assertTrue(it.pauseJoins.isEmpty()) }
        assertTrue(course(rows.drop(3)).pauseJoins.isEmpty())
        val clipped=course(rows.drop(1))
        assertTrue(clipped.pauseJoins.isEmpty())
    }

    @Test fun manualTakeoverPreservesStopTimeAndDisablesAutomaticJoin() {
        val ride=Ride(1,0,30000,30,11,120.0,0.0,null,null,null,null,null,"saved")
        for(reason in listOf("manual","interrupted")) {
            val changes=listOf(RideEvent(3200,false,"auto"),RideEvent(18000,false,reason),RideEvent(22200,true))
            val stops=replayPauses(ride,changes)
            assertEquals(listOf(ReplayPause(3200,22200,reason)),stops)
            assertEquals(2,course(stops=stops).segmentSections().size)
        }
    }

    @Test fun externalGpxBreaksStaySeparateAndExtensionCannotOverrideGeometryOrTrackBoundaries() {
        val raw=xml(course())
        assertEquals(1,load(raw).segmentSections().size)
        for(x in listOf(raw.replace("urn:tafeng:course:1","urn:another-app"),
            raw.replace("19000","300000"),raw.replace("</trkseg>\n<trkseg>","</trkseg></trk><trk><trkseg>"))) {
            assertEquals(2,load(x).segmentSections().size)
        }
        val plain=BikeCourse("导入",listOf(listOf(p(0),p(60)),listOf(p(120),p(144))))
        val injected=xml(plain).replace("</trkseg>\n</trk>","<extensions><tf:autoPause xmlns:tf=\"urn:tafeng:course:1\" durationMs=\"10000\"/></extensions></trkseg>\n</trk>")
        assertEquals(2,load(injected).segmentSections().size)
    }

    @Test fun futurePassMayRideThroughTheStopWithoutFabricatingARecordedEdge() {
        val route=load(xml(course()))
        fun follow(c:BikeCourse):List<SegmentResult> {
            val matcher=SegmentMatcher(CourseEntry("a",c.name,c.distanceM),c)
            return (-6..150 step 6).mapIndexedNotNull {i,m -> matcher.update(p(m),1000L+i*1000,5.0)}
        }
        assertEquals(1,follow(route).size)
        assertTrue(follow(route.copy(pauseJoins=emptyMap())).isEmpty())
    }
}
