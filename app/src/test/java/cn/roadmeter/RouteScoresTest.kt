package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class RouteScoresTest {
    private fun pass(start:Long,seconds:Int=42) =
        CoursePass(start,"通勤",SegmentResult("a","河畔",start,start+seconds*1000L,seconds*1000L))

    @Test fun excludesSimulatedAndUnfinishedAndChoosesPreviousRecordWhenLatestWins() {
        val latest = pass(500_000,40)
        val old = pass(100_000)
        val early = pass(0,48)
        val fake = pass(900_000,10).copy(simulated=true)
        val short = old.copy(result=old.result.copy(interruption="定位中断"))
        val standings = CourseStandings(listOf(early,fake,old,short,latest))
        assertEquals(latest,standings.best)
        assertEquals(latest,standings.latest)
        assertEquals(old,standings.reference)
        assertEquals(listOf(latest,old,early),standings.ranked)
        assertNull(CourseStandings(listOf(latest,fake,short)).reference)
    }

    @Test fun standingsUseElapsedNotActiveTimeAndPreserveSubsecondDirection() {
        val old = pass(100_000)
        val slow = pass(200_000,53)
        val stop = slow.copy(result=slow.result.copy(ridingMs=35_000))
        val standings = CourseStandings(listOf(stop,old))
        assertEquals(old,standings.best)
        assertEquals(old,standings.reference)
        assertEquals("快了 不到 1 秒",passDifference(10_000,10_260))
        assertEquals("用时相同",passDifference(100,100))
        assertEquals("慢了 01:06",passDifference(166_300,100_000))
        assertEquals("02:23",scoreTime(142_857))
        assertEquals("快了 57 秒",passDifference(142_857,200_000))
    }

    private fun point(m:Int)=RoutePoint(0.0,Math.toDegrees(m/6371000.0))
    private val course=BikeCourse("沿河",listOf(listOf(point(0),point(150))))
    @Test fun unsupportedTracksHaveNoMisleadingLeaderboard() {
        assertTrue(course.supportsScores())
        assertFalse(BikeCourse("短",listOf(listOf(point(0),point(40)))).supportsScores())
        assertFalse(course.copy(segments=course.segments+listOf(listOf(point(280),point(350)))).supportsScores())
    }

    @Test fun verifiedStopsCanJoinOnlyForRoutesAndNeverHideTheStopTime() {
        fun replay(allow:Boolean,resume:Int):List<SegmentResult> {
            val matcher=SegmentMatcher(CourseEntry("a",course.name,course.distanceM),course)
            val events=listOf(RideEvent(7200,false,"manual"),RideEvent(27_200,true))
            val review=RecordedSegmentReplay(listOf(matcher),events,allowStopCheck=allow)
            fun sample(t:Long,x:Int,segment:Int)=review.sample(Sample(t,t/1000,x.toDouble(),
                if(x==60)0.0 else 30.0,null,null,null,null,null,point(x).lat,point(x).lon,segment))
            for(x in 0..60 step 10) sample(1000L+x*100,x,1)
            sample(27_500,resume,2)
            for(x in 70..150 step 10) if(x>resume)sample(28_000L+(x-70)*100,x,2)
            return review.finish().single().filter {it.eligible}
        }
        val route=replay(true,60).single()
        assertEquals(20_000L,route.end-route.start-route.ridingMs)
        assertTrue(replay(false,60).isEmpty())
        assertTrue(replay(true,130).isEmpty())
    }

    @Test fun adaptiveScaleDependsOnRoadAheadWithoutChasingAnUncertainFix() {
        val p=CourseProgress(CourseState.ON_ROUTE,remainingM=1700.0,nextCueName="左转",nextCueM=85.0)
        assertEquals(18.0,rideCameraZoom(p,22.0,false))
        assertEquals(17.5,rideCameraZoom(p,22.0,true))
        val pair=p.copy(followingTurn=FollowingTurn(CourseTurn.RIGHT,42.0))
        assertEquals(17.5,rideCameraZoom(pair,22.0,false))
        assertEquals(17.0,rideCameraZoom(pair,22.0,true))
        assertEquals(16.5,rideCameraZoom(p.copy(nextCueM=820.0),18.0,false))
        assertEquals(16.5,rideCameraZoom(p.copy(nextCueM=380.0),37.0,false))
        assertNull(rideCameraZoom(p,2.0,false))
        assertNull(rideCameraZoom(p.copy(matchPending=true),28.0,false))
        assertEquals(17.5,rideCameraZoom(null,32.0,true))
    }
}
