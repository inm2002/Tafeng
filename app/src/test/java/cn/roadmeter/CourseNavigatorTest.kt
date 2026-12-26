package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class CourseNavigatorTest {
    @Test fun briefDriftThenActualParallelDetourRejoiningAtTurnKeepsVisualAndSpokenOrder() {
        val geometry=course(point(0),point(400),point(400,-200)).copy(cues=listOf(CourseCue(point(400),"右转")))
        val nav=CourseNavigator(geometry)
        val speech=CourseAnnouncements()
        val words=mutableListOf<String>()
        fun at(x:Int,y:Int,t:Int):CourseProgress {
            val progress=nav.fix(x,y,t)
            speech.next("trip",progress,18.0,true,true)?.let(words::add)
            return progress
        }
        at(100,0,1);at(110,0,2)
        at(120,55,3);at(130,0,4)
        assertTrue(words.none {"偏离" in it})
        for(t in 5..14)at(130+(t-4)*10,60,t)
        assertEquals(CourseState.OFF_ROUTE,nav.progress.state)
        for(t in 15..28)at(230+(t-14)*10,50,t)
        assertEquals(1,words.count {"偏离" in it})
        at(385,0,29);at(390,0,30);at(395,0,31);at(398,0,32)
        assertEquals(CourseState.ON_ROUTE,nav.progress.state)
        assertEquals(1,words.count {it=="右转。"})
        assertFalse(words.contains("已回到原路线。"))
    }
    // Local coordinates in meters on the equator. All examples have known course distances.
    private fun point(east:Int,north:Int=0)=RoutePoint(Math.toDegrees(north/6_371_000.0),Math.toDegrees(east/6_371_000.0))
    private fun course(vararg points:RoutePoint)=BikeCourse("周末路线",listOf(points.toList()))
    private fun CourseNavigator.fix(east:Int,north:Int=0,second:Int,accuracy:Double=4.0):CourseProgress {
        val p=point(east,north)
        return update(p.lat,p.lon,accuracy,second*1000L)
    }

    @Test fun joinsMidcourseAndPreservesDistinctCueIdsForRepeatedNames() {
        val geometry=course(point(0),point(2000)).copy(cues=listOf(CourseCue(point(800),"补水"),CourseCue(point(1000),"补水")))
        val nav=CourseNavigator(geometry)
        val first=nav.fix(750,second=0)
        assertEquals(CourseState.ON_ROUTE,first.state)
        assertEquals(1250.0,first.remainingM!!,.1)
        assertEquals(50.0,first.nextCueM!!,.1)
        val second=nav.fix(820,second=4)
        assertEquals("补水",second.nextCueName)
        assertEquals(180.0,second.nextCueM!!,.1)
        assertNotEquals(first.nextCueId,second.nextCueId)
    }

    @Test fun homeAndPerpendicularApproachStayQuietUntilRidingAlongTheCourse() {
        val nav=CourseNavigator(course(point(0),point(1000)))
        val speech=CourseAnnouncements()
        fun approaching(x:Int,y:Int,t:Int) {
            val progress=nav.fix(x,y,t)
            assertEquals(CourseState.JOINING,progress.state)
            assertNull(progress.deviationNotice(true,false,t*1000L))
            assertNull(speech.next("one",progress,16.0,true,true))
        }
        approaching(0,120,0)
        approaching(0,120,3)
        // Cross the route and continue along another street.
        approaching(500,50,60)
        approaching(500,14,63)
        approaching(500,-13,65)
        approaching(500,-50,69)
        approaching(500,-68,72)
        // Later turn onto the course, at an arbitrary mid-route junction.
        approaching(600,6,110)
        assertEquals(CourseState.ON_ROUTE,nav.fix(620,2,112).state)
        assertEquals(CourseState.ON_ROUTE,nav.fix(630,60,114).state)
        assertEquals(CourseState.OFF_ROUTE,nav.fix(630,60,117).state)
    }

    @Test fun midRouteEntryOnTheReturnLegUsesDirectionInsteadOfTheFirstOverlappingEdge() {
        val nav=CourseNavigator(course(point(0),point(500),point(0)))
        assertEquals(CourseState.JOINING,nav.fix(250,second=0).state)
        assertEquals(CourseState.JOINING,nav.fix(248,second=1).state)
        for((i,x) in (200 downTo 0 step 50).withIndex()) {
            val result=nav.fix(x,second=4+i*4)
            assertEquals(CourseState.ON_ROUTE,result.state)
            assertEquals(x.toDouble(),result.remainingM!!,.1)
        }
        assertEquals(CourseState.ARRIVED,nav.fix(0,second=23).state)
        nav.reset()
        nav.fix(250,second=0)
        assertEquals(700.0,nav.fix(300,second=4).remainingM!!,.1)
    }

    @Test fun signalLossResetsUnconfirmedDirectionButPreservesAConfirmedCourse() {
        val nav=CourseNavigator(course(point(0),point(500),point(0)))
        nav.fix(250,second=0)
        assertEquals(CourseState.JOINING,nav.fix(200,second=15).state)
        assertEquals(175.0,nav.fix(175,second=17).remainingM!!,.1)
        nav.resume()
        nav.fix(175,70,30)
        assertEquals(CourseState.OFF_ROUTE,nav.fix(175,70,33).state)
    }

    @Test fun shortCoursesAndDatelineCrossingsUseGroundMetresForHeading() {
        val short=CourseNavigator(course(point(0),point(60),point(0)))
        short.fix(30,second=1)
        assertEquals(16.0,short.fix(16,second=3).remainingM!!,.1)
        val data=BikeCourse("换日线折返",listOf(listOf(RoutePoint(0.0,179.998),RoutePoint(0.0,-179.998),RoutePoint(0.0,179.998))))
        val nav=CourseNavigator(data)
        assertEquals(CourseState.JOINING,nav.update(0.0,-179.99995,5.0,1000L).state)
        val back=nav.update(0.0,179.99985,5.0,4000L)
        assertEquals(CourseState.ON_ROUTE,back.state)
        assertEquals(205.7,back.remainingM!!,.5)
    }

    @Test fun outsideTheCorridorDoesNotMeanContinueStraightWhileCheckingForDeviation() {
        val nav=CourseNavigator(course(point(0),point(200),point(200,-150))
            .copy(cues=listOf(CourseCue(point(200),"右转"))))
        val before=nav.fix(140,second=0)
        assertEquals(CourseTurn.RIGHT,before.maneuver?.turn)
        val uncertain=nav.fix(145,28,1)
        assertEquals(CourseState.ON_ROUTE,uncertain.state)
        assertTrue(uncertain.matchPending)
        assertNull(uncertain.nextCueId)
        assertNull(uncertain.maneuver)
        assertNull(uncertain.cuePoint)
        assertNull(uncertain.deviationNotice(true,false,1000L))
        val restored=nav.fix(151,2,2)
        assertFalse(restored.matchPending)
        assertEquals(before.nextCueId,restored.nextCueId)
        assertEquals(CourseTurn.RIGHT,restored.maneuver?.turn)
    }

    @Test fun deviationReturnSignalLossAndResumeNeedReliableFixes() {
        val nav=CourseNavigator(course(point(0),point(600)))
        nav.fix(60,second=0)
        val firstDeviation=nav.fix(64,65,1)
        assertEquals(CourseState.ON_ROUTE,firstDeviation.state)
        assertTrue(firstDeviation.matchPending)
        assertNull(firstDeviation.rejoinPoint)
        assertEquals(CourseState.ON_ROUTE,nav.fix(65,75,2,90.0).state)
        assertTrue(nav.progress.matchPending)
        nav.fix(66,70,3)
        assertEquals(CourseState.ON_ROUTE,nav.fix(66,70,5).state)
        val off=nav.fix(66,70,6)
        assertEquals(CourseState.OFF_ROUTE,off.state)
        assertFalse(off.matchPending)
        assertEquals(70.0,off.offRouteM!!,.1)
        val target=checkNotNull(off.rejoinPoint)
        assertEquals(point(66).lat,target.lat,.000001)
        assertEquals(point(66).lon,target.lon,.000001)
        assertEquals(CourseState.OFF_ROUTE,nav.fix(70,second=7).state)
        val backOn=nav.fix(75,second=9)
        assertEquals(CourseState.ON_ROUTE,backOn.state)
        assertFalse(backOn.matchPending)
        assertNull(backOn.rejoinPoint)
        val previous=nav.progress
        assertEquals(previous,nav.fix(580,second=8))
        val drift=nav.fix(80,30,10)
        assertTrue(drift.matchPending)
        assertEquals(0L,drift.rejoinedUntilMs)
        assertNull(drift.deviationNotice(true,false,10_000L))
        assertEquals(CourseState.WAITING,nav.fix(80,second=25,accuracy=200.0).state)
        assertFalse(nav.progress.matchPending)
        nav.resume()
        assertEquals(CourseState.ON_ROUTE,nav.fix(280,second=26).state)
        nav.reset()
        assertEquals(CourseProgress(),nav.progress)
    }

    @Test fun reportedAccuracyWidensTheDeviationThreshold() {
        val nav=CourseNavigator(course(point(0),point(600)))
        nav.fix(60,second=0)
        for(t in 1..5) assertEquals(CourseState.ON_ROUTE,nav.fix(60,46,t,25.0).state)
        for(t in 6..8) assertEquals(CourseState.ON_ROUTE,nav.fix(60,54,t,25.0).state)
        assertEquals(CourseState.OFF_ROUTE,nav.fix(60,54,9,25.0).state)
    }
    @Test fun anOutAndBackStartsAtTheStartAndRequiresConfirmedArrival() {
        val nav=CourseNavigator(course(point(0),point(200),point(0)))
        for(t in 0..5) assertEquals(400.0,nav.fix(0,second=t).remainingM!!,.1)
        assertEquals(220.0,nav.fix(180,second=18).remainingM!!,.1)
        assertEquals(200.0,nav.fix(200,second=20).remainingM!!,.1)
        assertEquals(180.0,nav.fix(180,second=22).remainingM!!,.1)
        assertEquals(CourseState.ON_ROUTE,nav.fix(5,second=40).state)
        assertEquals(CourseState.ARRIVED,nav.fix(0,second=42).state)
        assertEquals(CourseState.ARRIVED,nav.fix(100,second=46).state)
    }

    @Test fun passingTheDestinationAtSpeedConfirmsArrivalWithoutWaitingOrReportingADetour() {
        val nav = CourseNavigator(course(point(0), point(600)))
        val speech = CourseAnnouncements()
        val announcements = mutableListOf<String>()
        for ((second, east) in (535..675 step 10).withIndex()) {
            val status = nav.fix(east, second = second)
            assertEquals("east=$east", if (east < 615) CourseState.ON_ROUTE else CourseState.ARRIVED, status.state)
            speech.next("one", status, 36.0, true, true)?.let(announcements::add)
        }
        assertEquals(0.0, nav.progress.remainingM!!, .01)
        assertEquals(1, announcements.count { it == "已到达终点。" })
        assertFalse(announcements.any { "偏离" in it })
    }

    @Test fun ridingThroughAClosedLoopFinishDoesNotRelocateToTheStart() {
        val loop = course(point(0), point(500), point(500, 500), point(-500, 500), point(-500), point(0))
        val nav = CourseNavigator(loop)
        for ((second, east) in (-65..65 step 10).withIndex()) {
            val status = nav.fix(east, second = second)
            assertEquals("east=$east", if (east < 15) CourseState.ON_ROUTE else CourseState.ARRIVED, status.state)
        }
        nav.reset()
        for ((second, east) in (0..70 step 10).withIndex()) {
            val status = nav.fix(east, second = second)
            assertEquals(CourseState.ON_ROUTE, status.state)
            assertTrue(status.remainingM!! > 2_800)
        }
        nav.reset()
        for ((second, east) in (-65..5 step 10).withIndex()) nav.fix(east, second = second)
        assertNotEquals(CourseState.ARRIVED, nav.fix(15, 14, second = 8).state)
    }

    @Test fun sparseFixesNeedOnlyOnePositionInTheArrivalWindowOnTheFinalLeg() {
        val nav = CourseNavigator(course(point(0), point(100), point(100, 600)))
        for ((i, north) in listOf(525, 549, 573, 597, 621, 645).withIndex()) {
            val state = nav.fix(100, north, i * 2)
            assertEquals("north=$north", if (north < 645) CourseState.ON_ROUTE else CourseState.ARRIVED, state.state)
        }
    }

    @Test fun finishPassNeedsSeveralPreciseContinuousFixesAlongTheLastLeg() {
        fun approach() = CourseNavigator(course(point(0), point(600))).also { nav ->
            for ((second, east) in (535..595 step 10).withIndex()) nav.fix(east, second = second)
        }
        val spike = approach()
        assertEquals(CourseState.ON_ROUTE, spike.fix(608, second = 7).state)
        assertNotEquals(CourseState.ARRIVED, spike.fix(585, second = 8).state)
        val across = approach()
        across.fix(600, 7, 7)
        assertNotEquals(CourseState.ARRIVED, across.fix(600, 17, 8).state)
        val weak = approach()
        weak.fix(605, second = 7, accuracy = 21.0)
        assertNotEquals(CourseState.ARRIVED, weak.fix(615, second = 8).state)
        val gap = approach()
        gap.fix(605, second = 7)
        assertNotEquals(CourseState.ARRIVED, gap.fix(615, second = 14).state)
        val resumed = approach()
        resumed.fix(605, second = 7)
        resumed.resume()
        assertNotEquals(CourseState.ARRIVED, resumed.fix(615, second = 8).state)
        val unarmed = CourseNavigator(course(point(0), point(600)))
        unarmed.fix(585, second = 0)
        unarmed.fix(605, second = 1)
        assertNotEquals(CourseState.ARRIVED, unarmed.fix(615, second = 2).state)
    }

    @Test fun deviationCardPersistsThroughUpdatesThenReturnsForOneFixedWindow() {
        val nav=CourseNavigator(course(point(0),point(600)))
        nav.fix(80,second=0)
        nav.fix(90,70,1)
        for(second in 4..70) {
            val off=nav.fix(90,70,second)
            assertEquals(DeviationPhase.OFF_ROUTE,off.deviationNotice(true,false,second*1000L))
            assertEquals(DeviationPhase.OFF_ROUTE,off.deviationNotice(true,true,second*1000L))
            assertNull(off.deviationNotice(false,false,second*1000L))
        }
        assertEquals(CourseState.OFF_ROUTE,nav.fix(100,second=71).state)
        val on=nav.fix(110,second=73)
        assertEquals(DeviationPhase.REJOINED,on.deviationNotice(true,false,73_000))
        assertNull(on.deviationNotice(true,true,73_000))
        val next=nav.fix(120,second=74)
        assertEquals(DeviationPhase.REJOINED,next.deviationNotice(true,false,75_599))
        assertNull(next.deviationNotice(true,false,75_600))
        assertNull(next.deviationNotice(false,false,74_000))
        nav.resume()
        assertNull(nav.fix(130,second=75).deviationNotice(true,false,75_000))
    }

    @Test fun rejoinConfirmationUsesTheSameDistanceHysteresisAsTheNavigator() {
        val nav=CourseNavigator(course(point(0),point(600)))
        nav.fix(60,second=0)
        nav.fix(60,70,1)
        assertEquals(DeviationPhase.OFF_ROUTE,nav.fix(60,70,4).deviationNotice(true,false,4000))
        assertEquals(DeviationPhase.CONFIRMING,nav.fix(60,second=5).deviationNotice(true,false,5000))
        assertEquals(DeviationPhase.OFF_ROUTE,nav.fix(60,70,6).deviationNotice(true,false,6000))
        nav.fix(60,second=7)
        assertEquals(DeviationPhase.CONFIRMING,nav.fix(60,second=9).deviationNotice(true,false,9000))
        assertEquals(DeviationPhase.REJOINED,nav.fix(70,second=10).deviationNotice(true,false,10_000))
    }

    @Test fun staleOrInaccurateFixesCannotProduceARejoinConfirmation() {
        for(poorFixes in listOf(true,false)) {
            val nav=CourseNavigator(course(point(0),point(600)))
            nav.fix(60,second=0)
            nav.fix(60,70,1)
            assertEquals(CourseState.OFF_ROUTE,nav.fix(60,70,4).state)
            if(poorFixes) assertEquals(CourseState.WAITING,nav.fix(65,70,10,95.0).state)
            val restored=nav.fix(70,second=11)
            assertEquals(CourseState.OFF_ROUTE,restored.state)
            assertEquals(DeviationPhase.CONFIRMING,restored.deviationNotice(true,false,11_000))
            assertEquals(DeviationPhase.REJOINED,nav.fix(80,second=13).deviationNotice(true,false,13_000))
        }
    }

    @Test fun isolatedOnCourseSpikeCannotSkipToAnUnrelatedTurnOrFinish() {
        val nav=CourseNavigator(course(point(0),point(1200)))
        nav.fix(50,second=0)
        assertEquals(1150.0,nav.fix(1199,second=1).remainingM!!,.1)
        assertTrue(nav.progress.matchPending)
        assertEquals(1130.0,nav.fix(70,second=2).remainingM!!,.1)
        assertFalse(nav.progress.matchPending)
    }

    @Test fun sharpTurnsKeepLandmarksOnTheDirectionCard() {
        val shape=course(point(0),point(100),point(100,100),point(200,100))
        val nav=CourseNavigator(shape)
        assertEquals("路线向左弯",nav.fix(20,second=0).nextCueName)
        assertEquals("路线向右弯",nav.fix(100,20,10).nextCueName)
        val named=CourseNavigator(shape.copy(cues=listOf(CourseCue(point(99,2),"过桥"))))
        val first=named.fix(0,second=0)
        assertEquals("路线向左弯",first.nextCueName)
        assertEquals("过桥",TurnPromptTracker().next(named.fix(5,second=1),18.0,1000)?.detail)
        assertEquals("路线向右弯",named.fix(100,20,10).nextCueName)
        val explicit=CourseNavigator(shape.copy(cues=listOf(CourseCue(point(99),"Keep left at the fork"))))
        assertEquals(CourseTurn.FORK_LEFT,explicit.fix(10,second=0).maneuver?.turn)
        val before=CourseNavigator(shape.copy(cues=listOf(CourseCue(point(72),"补给站"))))
        assertEquals(CourseTurn.LEFT_BEND,before.fix(12,second=0).maneuver?.turn)
    }

    @Test fun persistentPreciseParallelTravelCanConfirmDeviationWhileStationaryPoorAndCloseFixesCannot() {
        fun trace(offset:Int,accuracy:Double,step:Int,witnessDeparture:Boolean=true):CourseNavigator {
            val nav=CourseNavigator(course(point(0),point(600)))
            for(t in 0..4)nav.fix(20+t*7,second=t)
            if(witnessDeparture) {
                nav.fix(50,12,5,accuracy);nav.fix(56,22,6,accuracy)
            }
            for(t in 7..20)nav.fix(56+(t-6)*step,offset,t,accuracy)
            return nav
        }
        assertEquals(CourseState.ON_ROUTE,trace(32,4.0,0).progress.state)
        assertEquals(CourseState.ON_ROUTE,trace(32,9.0,6).progress.state)
        assertEquals(CourseState.ON_ROUTE,trace(23,4.0,6).progress.state)
        assertEquals(CourseState.ON_ROUTE,trace(32,4.0,6,witnessDeparture=false).progress.state)
        val parallel=trace(32,4.0,6)
        assertEquals(CourseState.OFF_ROUTE,parallel.progress.state)
        assertEquals(20_000L,parallel.progress.deviationFixMs)
        val speech=CourseAnnouncements()
        assertEquals("已偏离路线。",speech.next("trip",parallel.progress,18.0,true,true))
        assertNull(speech.next("trip",parallel.progress,18.0,true,true))
        for(t in 21..25)assertEquals(CourseState.OFF_ROUTE,parallel.fix(140+(t-20)*6,32,t,30.0).state)
        val near=parallel.fix(175,1,26)
        assertTrue(near.confirmingRejoin)
        val weak=parallel.fix(180,1,27,85.0)
        assertFalse(weak.confirmingRejoin)
        assertNull(weak.rejoinPoint)
        assertEquals(CourseState.OFF_ROUTE,parallel.fix(185,1,28).state)
        assertEquals(CourseState.ON_ROUTE,parallel.fix(195,1,30).state)
    }

    @Test fun smoothCurvesNoiseAndGapsDoNotGenerateTurnInstructions() {
        val arc=(0..90 step 3).map { deg ->
            val rad=Math.toRadians(deg.toDouble())
            point((100*sin(rad)).roundToInt(),(100*(1-cos(rad))).roundToInt())
        }
        assertNull(CourseNavigator(BikeCourse("弧线",listOf(arc))).fix(0,second=0).nextCueName)
        val noisy=(0..150 step 3).map { x->point(x,if(x%2==0)0 else 1) }
        assertNull(CourseNavigator(BikeCourse("直线",listOf(noisy))).fix(0,second=0).nextCueName)
        val separated=CourseNavigator(BikeCourse("分段",listOf(listOf(point(0),point(100)),
            listOf(point(500,500),point(500,600))),listOf(CourseCue(point(500,580),"停留"))))
        val first=separated.fix(40,second=0)
        assertEquals(160.0,first.remainingM!!,.1)
        assertNull(first.nextCueName)
        separated.fix(300,250,1)
        assertEquals(CourseState.OFF_ROUTE,separated.fix(300,250,4).state)
        separated.fix(500,520,20)
        assertEquals("停留",separated.fix(500,525,22).nextCueName)
    }

    @Test fun datelineAndSinglePointTracksDoNotCreatePhantomSegments() {
        val nav=CourseNavigator(BikeCourse("换日线",listOf(listOf(point(0)),listOf(RoutePoint(0.0,179.99),RoutePoint(0.0,-179.99)))))
        val middle=nav.update(0.0,180.0,5.0,1000)
        assertEquals(CourseState.ON_ROUTE,middle.state)
        assertEquals(1111.95,middle.remainingM!!,.3)
        assertEquals(CourseProgress(),CourseNavigator(course(point(1),point(1))).fix(1,second=0))
    }

    @Test fun namedJunctionCanBeVisitedTwiceAndUsesTheCorrectPromptOnReturn() {
        val junction=point(100)
        val nav=CourseNavigator(course(point(0),junction,point(200),junction,point(0)).copy(cues=
            listOf(CourseCue(junction,"去程检查点"),CourseCue(junction,"返程检查点"))))
        nav.fix(0,second=0)
        assertEquals("去程检查点",nav.fix(30,second=3).nextCueName)
        nav.fix(190,second=10)
        nav.fix(200,second=12)
        val returning=nav.fix(180,second=15)
        assertEquals("返程检查点",returning.nextCueName)
        assertEquals(80.0,returning.nextCueM!!,.1)
    }

    @Test fun importedPointLimitSupportsMidcourseEntryAndRepeatedLocalUpdates() {
        val points=List(100_000) { point(it) }
        val nav=CourseNavigator(BikeCourse("长路书",listOf(points)))
        var current=nav.fix(58_000,second=0)
        assertEquals(41_999.0,current.remainingM!!,.2)
        for(t in 1..180) current=nav.fix(58_000+t*5,second=t)
        assertEquals(CourseState.ON_ROUTE,current.state)
        assertEquals(41_099.0,current.remainingM!!,.2)
        assertNull(current.nextCueName)
    }
}
