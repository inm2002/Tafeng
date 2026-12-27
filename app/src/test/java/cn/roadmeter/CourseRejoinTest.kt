package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class CourseRejoinTest {
    private fun p(x:Double,y:Double)=RoutePoint(Math.toDegrees(y/6371000),Math.toDegrees(x/6371000))
    private fun route(vararg points:RoutePoint)=BikeCourse("路口",listOf(points.toList()))
    private fun CourseNavigator.at(point:RoutePoint,t:Int)=update(point.lat,point.lon,3.79,t*1000L)
    // These measured offsets in local metres are replayed against two synthetic junctions.
    private val ride=listOf(-60.0 to 52.8,-56.1 to 49.3,-52.3 to 46.2,-47.7 to 42.4,-44.8 to 40.2,
        -41.9 to 37.2,-37.9 to 33.8,-33.8 to 30.5,-29.4 to 26.9,-24.7 to 23.2,-20.2 to 19.7,
        -16.1 to 15.9,-12.3 to 11.7,-8.0 to 7.7,-3.9 to 4.0,0.0 to 0.0,3.7 to -3.5,
        7.6 to -6.3,13.4 to -9.9,16.8 to -12.8,19.3 to -15.5,22.4 to -18.9,25.7 to -22.4)
    private fun road(forward:Double,right:Double)=p(.755*forward-.656*right,-.656*forward-.755*right)
    private fun off(nav:CourseNavigator) {
        assertEquals(CourseState.ON_ROUTE,nav.at(road(0.0,-65.0),12).state)
        nav.at(road(-85.0,0.0),15)
        assertEquals(CourseState.OFF_ROUTE,nav.at(road(-80.0,0.0),18).state)
    }

    @Test fun recordedStraightMovementCrossingTheCourseDoesNotRejoinOrIssueATurn() {
        val nav=CourseNavigator(route(road(0.0,-120.0),road(0.0,120.0)))
        off(nav)
        ride.forEachIndexed {i, (x,y) ->
            val status=nav.at(p(x,y),19+i)
            assertEquals("fix ${i+19}",CourseState.OFF_ROUTE,status.state)
            assertEquals(0L,status.rejoinedUntilMs)
            assertNull(status.nextCueId)
        }
    }

    @Test fun enteringTheExitStraightSkipsOnlyThisTurnForBothCardAndVoice() {
        val junction=road(0.0,0.0)
        val next=road(65.0,0.0)
        val nav=CourseNavigator(route(road(0.0,-120.0),junction,next,road(65.0,110.0))
            .copy(cues=listOf(CourseCue(junction,"左转"),CourseCue(next,"右转"))))
        off(nav)
        val speech=CourseAnnouncements()
        speech.next("route",nav.progress,18.0,true,true)
        val card=TurnPromptTracker()
        val words=mutableListOf<String>()
        val turns=mutableListOf<CourseTurn>()
        fun check(point:RoutePoint,t:Int) {
            val state=nav.at(point,t)
            if(state.state==CourseState.ON_ROUTE) {
                assertEquals("fix $t","point-1",state.nextCueId)
                assertEquals(CourseTurn.RIGHT,state.maneuver?.turn)
            }
            card.next(state,18.0,t*1000L)?.let {turns+=it.turn}
            speech.next("route",state,18.0,true,true)?.let(words::add)
        }
        ride.forEachIndexed {i,(x,y)->check(p(x,y),19+i)}
        assertEquals(CourseState.ON_ROUTE,nav.progress.state)
        check(road(59.0,0.0),45)
        assertTrue(turns.isNotEmpty() && turns.all {it==CourseTurn.RIGHT})
        assertTrue(words.any {"右转" in it})
        assertFalse(words.any {"左转" in it})
    }

    @Test fun pauseAndSignalLossDoNotTurnStationaryOrReverseTravelIntoARejoin() {
        val nav=CourseNavigator(route(p(0.0,0.0),p(800.0,0.0)))
        nav.at(p(150.0,0.0),0)
        nav.at(p(160.0,65.0),1)
        assertEquals(CourseState.OFF_ROUTE,nav.at(p(160.0,65.0),4).state)
        nav.at(p(170.0,0.0),5)
        nav.resume()
        assertEquals(CourseState.WAITING,nav.progress.state)
        for(t in 20..25)assertEquals(CourseState.OFF_ROUTE,nav.at(p(170.0,1.0),t).state)
        for(t in 26..33)assertEquals(CourseState.OFF_ROUTE,nav.at(p(170.0-(t-25)*5,1.0),t).state)
        assertFalse(nav.progress.confirmingRejoin)
        val resumed=nav.at(p(135.0,1.0),45)
        assertEquals(CourseState.OFF_ROUTE,resumed.state)
        val forward=nav.at(p(145.0,1.0),47)
        assertEquals(CourseState.ON_ROUTE,forward.state)
        assertEquals(49_600L,forward.rejoinedUntilMs)
        nav.reset()
        assertEquals(CourseState.ON_ROUTE,nav.at(p(145.0,1.0),50).state)
        assertEquals(0L,nav.progress.rejoinedUntilMs)
    }

    @Test fun alternateApproachNeedsALeftTurnWhereTheOriginalRiderWouldTurnRight() {
        val junction=p(150.0,0.0)
        val next=p(215.0,0.0)
        val nav=CourseNavigator(route(p(150.0,-120.0),junction,next,p(215.0,-110.0))
            .copy(cues=listOf(CourseCue(junction,"右转"),CourseCue(next,"右转"))))
        val speech=CourseAnnouncements()
        val card=TurnPromptTracker()
        val words=mutableListOf<String>()
        val previews=mutableListOf<CourseTurn>()
        fun fix(x:Double,y:Double,t:Int):CourseProgress {
            val s=nav.at(p(x,y),t)
            if(s.state==CourseState.OFF_ROUTE) {
                speech.next("route",s,18.0,true,true)?.let(words::add)
                card.next(s,18.0,t*1000L)?.let {previews+=it.turn}
                if(s.rejoinApproach) {
                    assertEquals("rejoin-point-0-left",s.nextCueId)
                    assertEquals(CourseTurn.LEFT,s.maneuver?.turn)
                    assertNull(s.deviationNotice(true,true,t*1000L))
                }
            }
            return s
        }
        fix(150.0,-60.0,0)
        fix(150.0,65.0,3)
        assertEquals(CourseState.OFF_ROUTE,fix(150.0,60.0,6).state)
        for(t in 7..16)fix(150.0,60.0-(t-6)*5,t)
        assertTrue(nav.progress.rejoinApproach)
        assertTrue(words.any {"左转" in it})
        assertFalse(words.any {"右转" in it})
        assertTrue(previews.isNotEmpty() && previews.all {it==CourseTurn.LEFT})
        fix(150.0,5.0,17)
        fix(150.0,0.0,18)
        val departures=(19..23).map {t->fix(150.0+(t-18)*4,0.0,t)}
        assertEquals(CourseState.ON_ROUTE,nav.progress.state)
        assertEquals("point-1",nav.progress.nextCueId)
        assertTrue(departures.any {it.rejoinedUntilMs>0})
    }

    @Test fun overlappingOutboundAndReturnEdgesChooseTheObservedDirectionOnRejoin() {
        val nav=CourseNavigator(route(p(0.0,0.0),p(500.0,0.0),p(0.0,0.0)))
        nav.at(p(0.0,0.0),0)
        nav.at(p(50.0,0.0),5)
        nav.at(p(80.0,65.0),8)
        assertEquals(CourseState.OFF_ROUTE,nav.at(p(90.0,65.0),11).state)
        for(t in 12..22)nav.at(p(160.0-(t-12)*4,0.0),t)
        assertEquals(CourseState.ON_ROUTE,nav.progress.state)
        assertEquals(120.0,nav.progress.remainingM!!,.2)
    }

    private fun rejoinedOnExit(): CourseNavigator {
        val junction=p(150.0,0.0)
        val route=route(p(150.0,-130.0),junction,p(300.0,0.0))
            .copy(cues=listOf(CourseCue(junction,"右转")))
        val nav=CourseNavigator(route)
        nav.at(p(150.0,-60.0),0)
        nav.at(p(83.0,0.0),3)
        assertEquals(CourseState.OFF_ROUTE,nav.at(p(90.0,0.0),6).state)
        for(t in 7..22)nav.at(p(90.0+(t-6)*5,0.0),t)
        assertEquals(CourseState.ON_ROUTE,nav.progress.state)
        assertNull(nav.progress.nextCueId)
        return nav
    }

    @Test fun resumingBeforeTheSameTurnRestoresItUntilTheJunction() {
        val nav = rejoinedOnExit()
        nav.resume()
        for (t in 50..64) {
            val fix = nav.at(p(150.0, -60.0 + (t - 50) * 4), t)
            assertEquals(CourseState.ON_ROUTE, fix.state)
            assertEquals("fix $t", CourseTurn.RIGHT, fix.maneuver?.turn)
        }
    }

    @Test fun ridingBackToTheApproachRestoresTheTurnWithoutPausing() {
        val nav = rejoinedOnExit()
        for (t in 23..27) nav.at(p(170.0 - (t - 22) * 4, 0.0), t)
        for (t in 28..42) nav.at(p(150.0, -(t - 27) * 4.0), t)
        for (t in 43..56) {
            val fix = nav.at(p(150.0, -60.0 + (t - 42) * 4), t)
            assertEquals("fix $t", CourseTurn.RIGHT, fix.maneuver?.turn)
        }
    }

    @Test fun resumingWithOnlyJunctionJitterStillSuppressesThePassedTurn() {
        val nav = rejoinedOnExit()
        nav.resume()
        for (t in 50..55) {
            val fix = nav.at(p(150.0, if (t % 2 == 0) -4.0 else -1.0), t)
            assertEquals(CourseState.ON_ROUTE, fix.state)
            assertNull(fix.nextCueId)
        }
    }

    @Test fun anotherDetourOntoTheOriginalApproachRestoresItsUpcomingTurn() {
        val nav = rejoinedOnExit()
        nav.at(p(210.0,-70.0),30)
        assertEquals(CourseState.OFF_ROUTE,nav.at(p(212.0,-70.0),34).state)
        for(t in 50..57)nav.at(p(150.0,-75.0+(t-50)*4),t)
        assertEquals(CourseState.ON_ROUTE,nav.progress.state)
        assertEquals("point-0",nav.progress.nextCueId)
        assertEquals(CourseTurn.RIGHT,nav.progress.maneuver?.turn)
    }

    @Test fun approachingAJunctionWithTwoPossibleExitsDoesNotGuessASide() {
        val junction=p(150.0,0.0)
        val nav=CourseNavigator(BikeCourse("两次通过路口",listOf(
            listOf(p(150.0,-120.0),junction,p(280.0,0.0)),
            listOf(p(260.0,0.0),junction,p(45.0,0.0))),listOf(CourseCue(junction,"右转"))))
        nav.at(p(150.0,-60.0),0)
        nav.at(p(150.0,65.0),3)
        assertEquals(CourseState.OFF_ROUTE,nav.at(p(150.0,60.0),6).state)
        for(t in 7..18) {
            val s=nav.at(p(150.0,60.0-(t-6)*5),t)
            assertEquals(CourseState.OFF_ROUTE,s.state)
            assertFalse(s.rejoinApproach)
            assertNull(s.nextCueName)
        }
    }

    @Test fun aShortGpsKinkInACrossingTrackCannotProveTheRiderIsFollowingThatRoad() {
        val nav=CourseNavigator(route(p(-100.0,0.0),p(0.0,0.0),p(0.0,2.0),
            p(3.0,1.5),p(9.0,0.0),p(200.0,0.0)))
        nav.at(p(-60.0,0.0),0)
        nav.at(p(0.0,-65.0),3)
        assertEquals(CourseState.OFF_ROUTE,nav.at(p(0.0,-64.0),6).state)
        for(t in 7..22) {
            val s=nav.at(p(0.0,-59.0+(t-7)*5),t)
            assertEquals(CourseState.OFF_ROUTE,s.state)
            assertEquals(0L,s.rejoinedUntilMs)
        }
    }
}
