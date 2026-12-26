package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class RideDirectionsTest {
    private val live=Live(state="recording",gps=gnssFixSignal(3f),movingSec=120,distanceM=600.0,
        speedKmh=18.0,rideAvgSpeedKmh=18.0)
    private val route=CourseProgress(CourseState.ON_ROUTE,remainingM=7800.0,
        nextCueName="路线向右弯",nextCueM=750.0,nextCueId="bend-2")

    @Test fun longApproachShowsForwardFirstAndDoesNotInventAnIntersection() {
        val card=rideDirection(live,route)
        assertEquals(RoadIcon.Straight,card.icon)
        assertEquals("沿路线前行",card.action)
        assertEquals("750 米后沿路右弯",card.detail)
        val close=rideDirection(live,route.copy(nextCueM=58.4))
        assertEquals(RoadIcon.BendRight,close.icon)
        assertEquals("60 米后",close.distance)
        assertEquals("沿路右弯",close.action)
        assertNull(close.detail)
    }

    @Test fun routePreviewKeepsTheStreetTogetherWhenSpaceRunsOut() {
        val cue="2.8 公里后右转 · 龙井西路"
        assertEquals(cue,fitManeuverPreview(cue,false){ true })
        assertEquals("2.8公里后右转·龙井西路",fitManeuverPreview(cue,false){ it.length<cue.length })
        assertEquals("2.8 公里后右转\n龙井西路",fitManeuverPreview(cue,false){ false })
        assertEquals("2.8 公里后右转",fitManeuverPreview(cue,true){ false })
    }

    @Test fun compactTurnPreservesTheEntireStreetBeforeDroppingAnyNameCharacters() {
        val street="滨江东路自行车专用道"
        val near=route.copy(nextCueName="左转进入$street",nextCueM=60.0)
        val detail=rideDirection(live,near).detail!!
        assertEquals("进入$street",detail)
        assertEquals(street,fitTurnRoad(detail,near.maneuver,true){ false })
        assertEquals(detail,fitTurnRoad(detail,near.maneuver,true){ true })
        assertEquals(detail,fitTurnRoad(detail,near.maneuver,false){ false })
    }

    @Test fun onlyTheGeneratedVerbCanBeRemovedFromCompactTurnHints() {
        val street="进入园区路"
        val turn=CourseManeuver.parse("右转进入$street")
        assertEquals(street,fitTurnRoad("进入$street",turn,true){ false })
        assertEquals(street,fitTurnRoad(street,turn,true){ false })
        assertEquals("进入景区",fitTurnRoad("进入景区",CourseManeuver.parse("右转"),true){ false })
        val ring=CourseManeuver.parse("进入环岛，从第2个出口驶出")
        assertEquals("进入环岛",fitTurnRoad("进入环岛",ring,true){ false })
        assertEquals("接回原路线",fitTurnRoad("接回原路线",turn,true){ false })
    }

    @Test fun turnDoesNotLingerAfterPassingACorner() {
        val old=TurnHint(TurnPrompt("bend-2",CourseTurn.RIGHT_BEND,"沿路右弯",TurnStage.IMMINENT,3000),8)
        assertEquals("现在",rideDirection(live,route.copy(nextCueM=8.0),old).distance)
        val next=route.copy(nextCueId="point-5",nextCueName="左转",nextCueM=300.0)
        val forward=rideDirection(live,next,old)
        assertEquals("沿路线前行",forward.action)
        assertEquals("300 米后左转",forward.detail)
        val noCue=rideDirection(live,route.copy(nextCueId=null,nextCueM=null,nextCueName=null),old)
        assertEquals(RoadIcon.Route,noCue.icon)
        assertNull(noCue.distance)
        assertEquals("沿路线前行",noCue.action)
    }

    @Test fun explicitDirectionsRetainStreetNamesAndLandmarksStayDistinct() {
        val near=route.copy(nextCueName="左转进入滨湖路",nextCueM=32.0)
        assertEquals("进入滨湖路",rideDirection(live,near).detail)
        assertEquals(RoadIcon.TurnLeft,rideDirection(live,near).icon)
        assertEquals("直行",rideDirection(live,near.copy(nextCueName="直行")).action)
        assertEquals(RoadIcon.Flag,rideDirection(live,near.copy(nextCueName="补水点")).icon)
    }

    @Test fun pauseRejoinAndLossOfPositionOverrideOldDirections() {
        assertEquals(RoadIcon.Pause,rideDirection(live.copy(state="paused"),route).icon)
        val lost=rideDirection(live.copy(gps=GpsSignal.Interrupted),CourseProgress())
        assertTrue(lost.gps)
        assertTrue(lost.detail!!.contains("开阔处"))
        assertEquals("正在匹配路线",rideDirection(live,CourseProgress()).action)
        val off=route.copy(state=CourseState.OFF_ROUTE,offRouteM=112.0)
        assertEquals("已偏离路线",rideDirection(live,off).action)
        assertEquals("正在确认路线",rideDirection(live,off.copy(confirmingRejoin=true)).action)
        assertEquals("已回到路线",rideDirection(live,route,deviation=DeviationPhase.REJOINED).action)
        assertEquals("已到达终点",rideDirection(live,route.copy(state=CourseState.ARRIVED)).action)
    }

    @Test fun zeroLateralDistanceDoesNotAnnounceAnImpossibleDeviationOrAConfirmedReturn() {
        val off=route.copy(state=CourseState.OFF_ROUTE,offRouteM=0.0)
        val card=rideDirection(live,off,deviation=DeviationPhase.OFF_ROUTE)
        assertEquals("请核对方向",card.action)
        assertEquals(card.action,courseStatusText(off))
        assertTrue(card.warning)
        assertNull(rideDestination(live,off))
        assertEquals("正在确认路线",rideDirection(live,off.copy(confirmingRejoin=true)).action)
        assertEquals("已偏离路线",rideDirection(live,off.copy(offRouteM=22.0)).action)
        val turn=off.copy(rejoinApproach=true,nextCueM=0.0,nextCueName="左转")
        assertEquals("左转",rideDirection(live,turn).action)
    }

    @Test fun finalMetersDoNotRoundUpToAnExtraMinuteOrClaimArrivalEarly() {
        val last=rideDestination(live,route.copy(remainingM=3.0))!!
        assertNull(last.etaMinutes)
        assertEquals("剩余 3 米",remainingLabel(last,true))
        assertEquals("终点附近",remainingLabel(last.copy(remainingM=0.0),true))
    }

    @Test fun unconfirmedProgressOrWeakFixCannotClaimTheLastDirection() {
        val pending=route.copy(matchPending=true)
        assertEquals("正在确认路线",rideDirection(live,pending).action)
        assertEquals("正在确认路线",courseStatusText(pending))
        assertNull(rideDestination(live,pending))
        for(status in listOf(GpsSignal.Inaccurate,GpsSignal.Outlier,GpsSignal.Disabled,GpsSignal.Interrupted,
            GpsSignal.Searching,GpsSignal.PermissionRequired,GpsSignal.PermissionRevoked)) {
            val weak=live.copy(gps=status)
            assertTrue(rideDirection(weak,route).gps)
            assertNull(rideDestination(weak,route))
        }
    }

    @Test fun rejoinTurnTakesPriorityUntilTheOutgoingRoadIsConfirmed() {
        val approach=route.copy(state=CourseState.OFF_ROUTE,confirmingRejoin=true,rejoinApproach=true,
            nextCueId="rejoin-2",nextCueName="右转",nextCueM=12.0)
        val card=rideDirection(live,approach,deviation=DeviationPhase.CONFIRMING)
        assertEquals(RoadIcon.TurnRight,card.icon)
        assertEquals("12 米后",card.distance)
        assertEquals("接回原路线",card.detail)
        assertNull(rideDestination(live,approach))
    }

    @Test fun arrivalAfterMidnightShowsTomorrowAndDistinguishesMultiDayRides() {
        val now=java.time.ZonedDateTime.parse("2026-12-24T23:50:00+08:00")
        val trip=RideDestination(7800.0,26)
        assertEquals("预计明天 00:16 到达",arrivalLabel(trip,now))
        assertEquals("预计 23:16 到达",arrivalLabel(trip,now.minusHours(1)))
        assertNull(arrivalLabel(trip.copy(etaMinutes=null),now))
        val multiDay=trip.copy(etaMinutes=1560)
        assertNull(arrivalLabel(multiDay,now))
        assertEquals("7.8 公里  ·  26 小时",remainingLabel(multiDay,true))
    }

    @Test fun navigationSummaryKeepsDistanceAndDurationTogetherOnlyWhenRiding() {
        val trip=RideDestination(7800.0,26)
        assertEquals("7.8 公里  ·  26 分钟",remainingLabel(trip,true))
        assertEquals("剩余 7.8 公里",remainingLabel(trip,false))
        assertEquals("剩余 80 米",remainingLabel(RideDestination(80.0,null),true))
        assertEquals("100.5 公里  ·  4 小时 5 分",remainingLabel(RideDestination(100500.0,245),true))
    }

    @Test fun remainingTimeRequiresReliableProgressAndAnEstablishedAverage() {
        val trip=rideDestination(live,route)!!
        assertEquals("7.8 公里",trip.distanceLabel)
        assertEquals("26 分钟",trip.timeLabel)
        assertNull(rideDestination(live.copy(movingSec=3),route)!!.etaMinutes)
        assertNull(rideDestination(live.copy(distanceM=10.0),route)!!.etaMinutes)
        assertNull(rideDestination(live.copy(rideAvgSpeedKmh=Double.NaN),route)!!.etaMinutes)
        assertNull(rideDestination(live,route.copy(state=CourseState.OFF_ROUTE)))
        assertNull(rideDestination(live,route.copy(remainingM=Double.NaN)))
        assertNull(rideDestination(live,null))
    }
}
