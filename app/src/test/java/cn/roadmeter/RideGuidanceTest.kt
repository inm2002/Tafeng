package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class RideGuidanceTest {
    private val live=Live(state="recording",gps=gnssFixSignal(4f),speedKmh=18.0)
    private fun point(east:Int,north:Int=0)=RoutePoint(Math.toDegrees(north/6_371_000.0),Math.toDegrees(east/6_371_000.0))
    private val route=BikeCourse("连续路口",
        listOf(listOf(point(0),point(80),point(80,-30),point(300,-30))),
        cues=listOf(CourseCue(point(80),"右转"),CourseCue(point(80,-30),"左转")))

    private fun start(course:BikeCourse=route,accuracy:Double=4.0)=CourseNavigator(course).update(0.0,0.0,accuracy,1000L)

    @Test fun nextTurnIsSecondaryAndMeasuredFromTheFirstJunction() {
        val progress=start()
        assertEquals(30.0,progress.upcomingTurn(18.0)!!.gapM,.01)
        val card=rideDirection(live,progress)
        assertEquals("80 米后",card.distance)
        assertEquals("右转",card.action)
        assertEquals("随后 30 米左转",card.detail)
        assertEquals(card.detail,TurnPromptTracker().next(progress,18.0,1000)?.detail)
        val approaching=rideDirection(live,progress.copy(nextCueM=8.0))
        assertEquals("现在",approaching.distance)
        assertEquals(card.detail,approaching.detail)
        assertNull(progress.upcomingTurn(9.0))
        assertNull(progress.upcomingTurn(null))
        assertNull(progress.upcomingTurn(Double.NaN))
        assertNull(progress.copy(nextCueM=102.0).upcomingTurn(18.0))
    }

    @Test fun ambiguousMatchesAndRejoiningNeverOfferTheSecondTurn() {
        val progress=start()
        assertNull(start(accuracy=20.0).followingTurn)
        assertNull(progress.copy(matchPending=true).upcomingTurn(18.0))
        assertNull(progress.copy(rejoinedUntilMs=3200).upcomingTurn(18.0))
        val rejoining=progress.copy(state=CourseState.OFF_ROUTE,rejoinApproach=true)
        assertNull(rejoining.upcomingTurn(18.0))
        assertEquals("接回原路线",rideDirection(live,rejoining).detail)
        assertFalse(rideDirection(live.copy(gps=GpsSignal.Interrupted),progress).linked)
    }

    @Test fun noBridgingTrackBreaksOrSkippingAnInterveningDirection() {
        val sections=listOf(listOf(point(0),point(80),point(80,-10)),
            listOf(point(80,-20),point(80,-30),point(300,-30)))
        assertNull(start(BikeCourse("分段",sections,cues=route.cues)).followingTurn)
        for(cue in listOf(CourseCue(point(80,-16),"直行"),CourseCue(point(80,-20),"进入环岛"),
            CourseCue(point(80,-9),"右转"),CourseCue(point(80,-30),"向右转"))) {
            assertNull(start(route.copy(cues=route.cues+cue)).followingTurn)
        }
    }

    @Test fun voiceCombinesOnlyOnceWithoutConsumingEitherImmediateAction() {
        val progress=start()
        val voice=CourseAnnouncements()
        fun say(p:CourseProgress)=voice.next("test",p,18.0,true,true)
        val first=say(progress)!!
        assertEquals("前方80米，右转，随后30米左转。",first)
        assertEquals("right",VoicePackComposer.navigationAction(first))
        assertNull(say(progress))
        assertEquals("前方50米，右转。",say(progress.copy(nextCueM=49.0)))
        assertEquals("右转。",say(progress.copy(nextCueM=9.0)))
        val next=progress.copy(nextCueName="左转",nextCueM=10.0,nextCueId="point-1",followingTurn=null)
        assertEquals("左转。",say(next))
        assertNull(say(next))
    }

    @Test fun shortLeadTimeAndRecordedPacksKeepOnlyThePrimaryInstruction() {
        val progress=start()
        assertEquals("前方80米，右转。",CourseAnnouncements().next("test",progress,36.0,true,true))
        assertEquals("前方80米，右转。",CourseAnnouncements().next("test",progress,18.0,true,true,allowLinkedTurn=false))
        assertEquals("右转。",CourseAnnouncements().next("test",progress.copy(nextCueM=5.0),18.0,true,true))
    }

    @Test fun pauseHintsUseTheActualSpeedThresholdAndPrioritizeLostGpsOverStaleMotion() {
        val paused=live.copy(state="autoPaused")
        val progress=start()
        for((reading,hint) in listOf(
            paused.copy(recordedSpeedKmh=4.0) to "起步后继续",
            paused.copy(speedKmh=0.0,recordedSpeedKmh=4.1) to "检测到移动",
            paused.copy(gps=GpsSignal.Interrupted) to "等待定位",
            paused.copy(gps=GpsSignal.Inaccurate) to "等待定位",
            paused.copy(gps=GpsSignal.Disabled) to "定位已关闭",
            paused.copy(gps=GpsSignal.PermissionRevoked) to "需定位权限",
            paused.copy(gps=GpsSignal.Unavailable) to "定位不可用"
        )) {
            assertEquals(hint,reading.autoPauseHint)
            assertEquals(hint,rideDirection(reading,progress).detail)
            assertEquals(!reading.navigationFixReady,rideDirection(reading,progress).gps)
            assertEquals("自动暂停 · $hint",rideNotificationTitle(reading,progress))
        }
        val manual=paused.copy(state="paused")
        assertNull(manual.autoPauseHint)
        assertNull(rideDirection(manual,progress).detail)
        assertEquals("骑行已暂停",rideNotificationTitle(manual,progress))
        assertNull(live.autoPauseHint)
    }
}
