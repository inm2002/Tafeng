package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream

class PauseCourseGeometryTest {
    private fun p(x: Int, y: Int = 0) = RoutePoint(y / 111195.0, x / 111195.0)
    private fun row(sec: Int, part: Int, point: RoutePoint, accuracy: Double?) =
        Sample(sec*1000L, sec.toLong(), 0.0, 0.0, null, null, null, null, null,
            point.lat, point.lon, part, horizontalAccuracyM = accuracy)
    private val stop = ReplayPause(3200, 20000, "auto")
    private fun rows(left: List<RoutePoint>, right: List<RoutePoint>, accuracy: Double? = null) =
        left.mapIndexed { i, pt -> row(i+1, 1, pt, accuracy) } +
            right.mapIndexed { i, pt -> row(i+21, 2, pt, accuracy) }
    private val left = listOf(p(-30), p(-12), p(0))
    private val right = listOf(p(15), p(27), p(45))

    @Test fun verifiedPauseBecomesTraversableInCourseSliceAndPlainGpx() {
        val samples = rows(left,right)
        val geometry = deriveRecordedGeometry("午骑", samples, listOf(stop))
        assertEquals(listOf(left + right), geometry.segments)
        assertEquals(75.0, geometry.distanceM, .1)
        assertTrue(geometry.pauseJoins.isEmpty())
        assertEquals(2, routeSegments(samples).size)
        val selection = SegmentSelection(geometry.segmentSections().single())
        val clipped = selection.selected("路口", selection.slice.position(.3f), selection.slice.position(.7f,true))
        assertEquals(30.0, clipped.distanceM, .1)
        val out = ByteArrayOutputStream().also { CourseGpx.write(clipped,it) }
        assertEquals(clipped, CourseGpx.read(out.toByteArray().inputStream(), "路口"))
    }

    @Test fun cornerFollowsObservedRaysAndParallelShiftStaysOpen() {
        val turning = listOf(p(8,12), p(8,22), p(8,42))
        val geometry = deriveRecordedGeometry("转弯", rows(left,turning), listOf(stop))
        val turn = geometry.segments.single()[left.size]
        assertTrue(pauseDistance(turn,p(8)) < .15)
        val parallel = listOf(p(8,12),p(19,12),p(40,12))
        assertEquals(2, deriveRecordedGeometry("平行路",rows(left,parallel),listOf(stop)).segments.size)
        val backwards = listOf(p(16,4),p(3,4),p(-20,4))
        assertEquals(2, deriveRecordedGeometry("折返",rows(left,backwards),listOf(stop)).segments.size)
    }

    @Test fun matchedBendAllowsSharedGpsOffsetWithoutASidewaysSpur() {
        val right = listOf(p(64,15),p(78,15),p(90,15))
        val course = deriveRecordedGeometry("弯路",rows(left,right,8.0),listOf(stop)) { _,_,_ ->
            PauseRoadMatch.Found(listOf(p(0,-7),p(16,-7),p(48,8),p(64,8)))
        }
        val line = course.segments.single()
        assertEquals(left.size + right.size + 2, line.size)
        assertTrue(pauseDistance(line[3],p(16)) < .1)
        assertTrue(pauseDistance(line[4],p(48,15)) < .1)
    }

    @Test fun shortGapCanLeadIntoAGentleBendWithoutCrossingParallelTracks() {
        val bend = listOf(p(14), p(25,4), p(37,9))
        assertEquals(1, deriveRecordedGeometry("缓弯", rows(left,bend), listOf(stop)).segments.size)
        val shifted = listOf(p(14,5), p(26,5), p(40,5))
        assertEquals(2, deriveRecordedGeometry("错位", rows(left,shifted), listOf(stop)).segments.size)
    }

    @Test fun uncertainEvidenceLeavesARealBoundary() {
        fun sections(samples:List<Sample>, events:List<ReplayPause>, response: PauseRoadMatch = PauseRoadMatch.Unavailable) =
            deriveRecordedGeometry("测试",samples,events) { _,_,_ -> response }.segmentSections().size
        val samples = rows(left,right)
        assertEquals(2,sections(samples,emptyList()))
        assertEquals(2,sections(samples,listOf(stop.copy(reason=null))))
        assertEquals(2,sections(samples,listOf(stop.copy(resumeMs=null))))
        assertEquals(2,sections(samples,listOf(stop.copy(resumeMs=10000))))
        assertEquals(2,sections(rows(left,right,50.0),listOf(stop)))
        assertEquals(2,sections(samples.mapIndexed { i,s -> if(i==3)s.copy(fixObservedMs=3000) else s },listOf(stop)))
        assertEquals(2,sections(samples,listOf(stop),PauseRoadMatch.Conflict))
        assertEquals(2,sections(samples,listOf(stop),PauseRoadMatch.Found(listOf(p(0),p(5,90),p(15)))))
    }

    @Test fun anIndependentContinuousPassCanSupplyTheMissingBend() {
        val other = listOf(p(-25),p(-12),p(0),p(10,3),p(25,12),p(42,20),p(60,20),p(78,20))
        val right = listOf(p(42,20),p(55,20),p(73,20))
        val first = other.mapIndexed { i, point -> row(i - 20,0,point,null) }
        val course = deriveRecordedGeometry("再次经过",first + rows(left,right),listOf(stop))
        assertEquals(2,course.segments.size)
        assertTrue(course.segments.last().any { pauseDistance(it,p(25,12)) < 1 })
    }

    @Test fun aRoadCannotOverrideAnImpossibleJumpOrEvidenceOfTransport() {
        val samples = rows(left, right)
        fun parts(rows:List<Sample>, pause:ReplayPause = stop) = deriveRecordedGeometry("中途停留",rows,listOf(pause)) { a,b,_ ->
            PauseRoadMatch.Found(listOf(a.last(),b.first()))
        }.segments.size
        val jumped = rows(left,listOf(p(100),p(120),p(142))).mapIndexed { i,s ->
            if (i >= 3) s.copy(timeMs=s.timeMs-16500) else s }
        assertEquals(2, parts(jumped,stop.copy(resumeMs=4100)))
        assertEquals(2, parts(samples.mapIndexed { i,s -> if(i>=3)s.copy(distanceM=110.0) else s }))
        assertEquals(2, parts(samples.mapIndexed { i,s -> if(i<3)s.copy(distanceM=100.0) else s }))
        assertEquals(2, parts(samples.mapIndexed { i,s -> s.copy(pressureHpa=if(i<3)1010.0 else 1007.0) }))
        assertEquals(1, parts(samples.mapIndexed { i,s -> s.copy(pressureHpa=if(i<3)1010.0 else 1009.8) }))
        val movedDuringBreak=rows(left,listOf(p(52),p(68),p(81))).mapIndexed { i,s ->
            if(i>=3)s.copy(timeMs=s.timeMs+660000) else s }
        assertEquals(2,parts(movedDuringBreak,stop.copy(resumeMs=680000)))
        assertEquals(2,parts(samples.map {it.copy(horizontalAccuracyM=Double.NaN)}))
    }

    @Test fun noDirectionalGuessBetweenApparentlyDisconnectedRoads() {
        val course=deriveRecordedGeometry("隔离带",rows(left,right),listOf(stop)) { _,_,_ -> PauseRoadMatch.NeedsRecordedPass }
        assertEquals(2,course.segments.size)
        assertEquals(2,course.segmentSections().size)
        val out=ByteArrayOutputStream().also { CourseGpx.write(course,it) }
        assertEquals(2,CourseGpx.read(out.toByteArray().inputStream(),"隔离带").segments.size)
    }

    @Test fun obstacleCheckSeesTheInsertedCornerAsWellAsTheGpsEndpoints() {
        var inspected:List<RoutePoint> = emptyList()
        val roads = object : Function3<List<RoutePoint>,List<RoutePoint>,Double,PauseRoadMatch>, PauseBridgeValidator {
            override fun invoke(a:List<RoutePoint>,b:List<RoutePoint>,radius:Double) = PauseRoadMatch.Unavailable
            override fun permitsBridge(path:List<RoutePoint>,recordedPass:Boolean):Boolean {
                inspected=path
                return false
            }
        }
        val right=listOf(p(8,12),p(8,23),p(8,42))
        assertEquals(2,deriveRecordedGeometry("弯道围墙",rows(left,right),listOf(stop),roads).segments.size)
        assertEquals(3,inspected.size)
        assertTrue(pauseDistance(inspected[1],p(8)) < .15)
    }

    @Test fun stopStartChatterAtALightIsOneContinuousRouteOnlyWhenAllStopsAreConfirmed() {
        val recorded = left.mapIndexed { i,pt -> row(i+1,1,pt,5.0) } +
            row(11,2,p(1),5.0) + row(18,3,p(0,1),5.0) +
            listOf(p(2),p(15),p(31)).mapIndexed {i,pt -> row(26+i,4,pt,5.0)}
        val stops = listOf(ReplayPause(3200,10000,"auto"),ReplayPause(11200,17000,"auto"),ReplayPause(18200,25000,"auto"))
        val result=deriveRecordedGeometry("路口",recorded,stops)
        assertEquals(1,result.segments.size)
        assertEquals(recorded.size,result.segments.single().size)
        assertTrue(deriveRecordedGeometry("缺事件",recorded,stops.drop(1)).segments.size>1)
        assertTrue(deriveRecordedGeometry("漂移",recorded.mapIndexed { i,s -> if(i==4)s.copy(lon=p(12).lon) else s },stops).segments.size>1)
        assertTrue(deriveRecordedGeometry("错层",recorded,stops){_,_,_->PauseRoadMatch.Conflict}.segments.size>1)
    }

    @Test fun aValidJoinDoesNotHealTheNextUnrecordedTunnelOrTheFinalStop() {
        val side = listOf(p(57),p(70),p(83)).mapIndexed { i,pt -> row(60+i,3,pt,null) }
        val input = rows(left,right) + side
        val result = deriveRecordedGeometry("隧道",input,listOf(stop,ReplayPause(64000,null,null)))
        assertEquals(listOf(left+right,side.map { RoutePoint(it.lat!!,it.lon!!) }),result.segments)
        assertTrue(result.pauseJoins.isEmpty())
    }

    @Test fun aShortPauseAtTheDateLineRemainsLocal() {
        fun wrap(point:RoutePoint) = point.copy(lon=((179.99998+point.lon+540)%360)-180)
        val result = deriveRecordedGeometry("跨日界线",rows(left.map(::wrap),right.map(::wrap)),listOf(stop))
        assertEquals(1,result.segments.size)
        assertEquals(75.0,result.distanceM,.1)
        val xml=ByteArrayOutputStream().also {CourseGpx.write(result,it)}
        assertEquals(result.distanceM,CourseGpx.read(xml.toByteArray().inputStream(),"跨日界线").distanceM,.01)
    }
}
