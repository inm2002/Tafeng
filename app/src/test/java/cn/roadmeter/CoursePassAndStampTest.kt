package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class CoursePassAndStampTest {
    @Test fun thumbnailPreservesTracksEndpointsAndUsesAdjacentWorldCopies(){
        val roundTrip=(0..450).map { RoutePoint(30.0+it*.00001,179.99+it*.00005) }
        val second=listOf(RoutePoint(30.02,-179.95),RoutePoint(30.03,-179.96))
        val result=courseStampGeometry(listOf(roundTrip,second))
        assertEquals(2,result.size)
        assertEquals(roundTrip.first().lat,result[0].first().lat,1e-8)
        assertEquals(roundTrip.last().lat,result[0].last().lat,1e-8)
        assertTrue(result.flatten().let {points->points.maxOf {it.lon}-points.minOf {it.lon}<.1})
        assertTrue(result[0].size<roundTrip.size)
        assertEquals(2,result[1].size)
    }

    @Test fun passesOnTheSameRideGetStableChronologicalNumbersEvenWithOtherRidesBetween(){
        fun row(ride:Long,start:Long,reason:String?=null)=CoursePass(ride,"骑行",SegmentResult("a","赛段",start,start+2000,1900,reason))
        val result=numberCoursePasses(listOf(row(1,8000,"偏离赛段"),row(1,7000),row(2,6000),row(1,2000)))
        assertEquals(listOf(null,2,null,1),result.map {it.number})
        assertFalse(result.first().result.eligible)
        assertEquals(3,result.count {it.result.eligible})
    }

    @Test fun unfinishedTargetCannotCreateACompletedPhase() {
        val ride=Ride(1,0,10000,10,10,80.0,0.0,null,null,null,null,null,"saved")
        val gap=SegmentResult("a","赛段",2000,8000,6000,"定位中断")
        assertTrue(ridePhaseTimeline(ride,listOf(gap),"a",null).isEmpty())
        val manual=ridePhaseTimeline(ride,listOf(gap),"a",3000)
        assertEquals(listOf(HistoryPhaseKind.WARMUP,HistoryPhaseKind.OUTSIDE),manual.map {it.kind})
    }
}
