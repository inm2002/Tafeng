package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class CourseAnnouncementsTest {
    @Test fun visualTurnSettingsFilterStagesIndependentlyOfTheSpokenSchedule() {
        assertEquals(TurnStage.entries.toList(), TurnStage.entries.filter(TurnPopup.STAGED::shows))
        assertEquals(listOf(TurnStage.APPROACH, TurnStage.IMMINENT), TurnStage.entries.filter(TurnPopup.NEAR::shows))
        assertTrue(TurnStage.entries.none(TurnPopup.OFF::shows))
    }

    private val speech=CourseAnnouncements()
    private fun cue(meters:Double,id:String="a")=CourseProgress(CourseState.ON_ROUTE,1200.0,0.0,"路口右转",meters,id)
    private fun next(p:CourseProgress,speed:Double=18.0,ride:Boolean=true,enabled:Boolean=true,id:String="trip")=
        speech.next(id,p,speed,ride,enabled)

    @Test fun uncertainFixCannotAnnounceEntryOrTurn() {
        val pending=cue(8.0).copy(matchPending=true)
        assertFalse(pending.hasTurnGuidance)
        assertNull(next(pending))
        assertEquals("已进入路线。",next(cue(130.0)))
        assertNull(next(pending))
        assertEquals("右转。",next(cue(8.0)))
    }

    @Test fun threeStagesSkipCrossedDistancesAndDoNotRepeatAfterJitter() {
        assertEquals("已进入路线。",next(cue(110.0)))
        assertEquals("前方100米，右转。",next(cue(98.0)))
        assertNull(next(cue(75.0)))
        assertEquals("前方50米，右转。",next(cue(48.0)))
        assertNull(next(cue(53.0)))
        assertNull(next(cue(47.0)))
        assertEquals("右转。",next(cue(10.0)))
        assertEquals("右转。",next(cue(8.0,"anotherRight")))
        assertNull(next(cue(9.0)))
        assertNull(next(cue(7.0,"anotherRight")))
    }
    @Test fun lateFixFastApproachAndExpiry() {
        val tracker=TurnPromptTracker()
        val near=tracker.next(cue(18.0),36.0,1000)!!
        assertEquals(TurnStage.IMMINENT,near.stage)
        assertTrue(near.isCurrent(cue(12.0),4499))
        assertFalse(near.isCurrent(cue(12.0),4500))
        assertFalse(near.isCurrent(cue(12.0,"next"),1500))
        assertFalse(near.isCurrent(CourseProgress(CourseState.OFF_ROUTE),1500))
        assertNull(tracker.next(cue(49.0),36.0,7000))
        tracker.reset()
        assertEquals(TurnStage.APPROACH,tracker.next(cue(49.0),36.0,7000)?.stage)
        assertNull(next(cue(40.0),60.0))
        assertEquals("右转。",next(cue(23.0),60.0))
    }
    @Test fun ridingDirectionsSeparateIntersectionsFromBendsAndPreserveWaypointNames() {
        assertEquals("前方70米，右转。",next(cue(70.0)))
        assertEquals("右转。",next(cue(11.0)))
        assertEquals("沿路向右转弯。",next(cue(12.0,"bend-1").copy(nextCueName="路线向右弯")))
        assertEquals("右转进入人民路。",next(cue(12.0,"point-2").copy(nextCueName="右转进入人民路")))
        assertEquals("前方，左岸公园。",next(cue(12.0,"point-3").copy(nextCueName="左岸公园")))
        assertNull(CourseManeuver.parse("左岸公园"))
        assertEquals(CourseTurn.STRAIGHT,CourseManeuver.parse("直行")?.turn)
    }

    @Test fun everyPlannedJunctionSharesTheThreeStageVisualAndSpokenSchedule() {
        val junctions=listOf(
            Triple(bicycleManeuver("turn","sharp left",""),CourseTurn.SHARP_LEFT,"向左急转"),
            Triple(bicycleManeuver("turn","sharp right",""),CourseTurn.SHARP_RIGHT,"向右急转"),
            Triple(bicycleManeuver("turn","uturn",""),CourseTurn.UTURN,"掉头"),
            Triple(bicycleManeuver("fork","left",""),CourseTurn.FORK_LEFT,"岔路靠左"),
            Triple(bicycleManeuver("fork","right",""),CourseTurn.FORK_RIGHT,"岔路靠右"),
            Triple(bicycleManeuver("roundabout","","",3),CourseTurn.ROUNDABOUT,"第3个出口"),
            Triple(bicycleManeuver("exit rotary","",""),CourseTurn.EXIT_ROUNDABOUT,"驶出环岛"))
        for((name,type,label) in junctions) {
            val visual=TurnPromptTracker()
            for((distance,stage) in listOf(98.0 to TurnStage.ADVANCE,48.0 to TurnStage.APPROACH,8.0 to TurnStage.IMMINENT)) {
                val fix=cue(distance,type.name).copy(nextCueName=name)
                val prompt=visual.next(fix,18.0,1000)!!
                assertEquals(type,prompt.turn);assertEquals(label,prompt.label);assertEquals(stage,prompt.stage)
                assertNull(visual.next(fix,18.0,2000))
                val prefix=when(stage){TurnStage.ADVANCE->"前方100米，";TurnStage.APPROACH->"前方50米，";else->""}
                assertEquals(prefix+name+"。",next(fix));assertNull(next(fix))
            }
        }
    }

    @Test fun importedNamesKeepDirectionsAndRoadDetailsDistinct() {
        assertEquals("右转进入Market Street",CourseManeuver.parse("Turn right onto Market Street")?.spoken)
        assertEquals("Market Street",CourseManeuver.parse("Turn right onto Market Street")?.detail)
        assertEquals(CourseTurn.UTURN,CourseManeuver.parse("Make a U-turn")?.turn)
        assertEquals("第2个出口",CourseManeuver.parse("At the roundabout, take the 2nd exit")?.label)
        assertEquals(CourseTurn.LEFT,CourseManeuver.parse("向左转")?.turn)
        assertNull(CourseManeuver.parse("Left Bank Café"))
        assertNull(CourseManeuver.parse("环岛公园"))
        assertEquals("向左急转进入Market Street",CourseManeuver.parse("Turn sharply left onto Market Street")?.spoken)
        assertNull(CourseManeuver.parse("Sharp Left Café"))
        assertEquals(CourseTurn.FORK_RIGHT,CourseManeuver.parse("在岔路口靠右行驶")?.turn)
    }

    @Test fun explicitStraightIsCompactAndSpeaksOnlyOnceEvenWhenACueFluctuates() {
        val straight=cue(70.0).copy(nextCueName="Continue straight")
        assertNull(TurnPromptTracker().next(straight,18.0,5000))
        assertEquals("前方70米，直行。",next(straight))
        assertNull(next(straight.copy(nextCueM=43.0)))
        assertEquals("右转。",next(cue(6.0,"other")))
        assertNull(next(straight.copy(nextCueM=5.0)))
        assertEquals("直行。",next(straight.copy(nextCueM=6.0,nextCueId="another")))
    }

    @Test fun enteringFromOutsideIsAnnouncedOnceAndAYieldedTurnWins() {
        val joining=CourseProgress(CourseState.JOINING)
        val on=CourseProgress(CourseState.ON_ROUTE)
        assertNull(next(joining))
        assertNull(next(CourseProgress()))
        assertEquals("已进入路线。",next(on))
        assertNull(next(on))
        assertNull(next(on,ride=false))
        assertNull(next(joining))
        assertNull(next(on))
        assertNull(next(joining,id="another"))
        assertEquals("右转。",next(cue(7.0),id="another"))
        assertNull(next(on,id="another"))
        assertEquals("已进入路线。",next(on,id="startOnRoute"))
    }

    @Test fun pausedAndMutedRidersGetNoDirectionsAndEventsTakePriority() {
        assertNull(next(cue(11.0),ride=false))
        assertNull(next(cue(11.0),enabled=false))
        assertNotNull(next(cue(11.0)))
        assertNotNull(next(CourseProgress(CourseState.OFF_ROUTE)))
        assertNull(next(CourseProgress(CourseState.WAITING)))
        assertNull(next(CourseProgress(CourseState.OFF_ROUTE)))
        assertEquals("已回到原路线。",next(cue(11.0).copy(rejoinedUntilMs=2500)))
        assertEquals("已到达终点。",next(CourseProgress(CourseState.ARRIVED)))
        assertNull(next(CourseProgress(CourseState.ARRIVED)))
        assertNull(speech.next(null,CourseProgress(),null,true,true))
        assertNotNull(next(cue(8.0),id="nextTrip"))
    }

    @Test fun deviationSpeechIsIndependentOfRefreshesAndStopsAcrossPausedOrMissingFixes() {
        val off=CourseProgress(CourseState.OFF_ROUTE,offRouteM=60.0)
        val on=CourseProgress(CourseState.ON_ROUTE)
        assertEquals("已偏离路线。",next(off))
        assertNull(next(off.copy(offRouteM=155.0)))
        val spike=off.copy(offRouteM=170.0,deviationFixMs=1000)
        assertNull(next(spike))
        assertNull(next(spike))
        assertNull(next(off.copy(offRouteM=80.0,deviationFixMs=2000)))
        assertNull(next(spike.copy(deviationFixMs=3000)))
        assertEquals("请返回原路线。",next(spike.copy(deviationFixMs=5000)))
        assertNull(next(off.copy(offRouteM=350.0)))
        assertNull(next(CourseProgress()))
        assertNull(next(on))
        assertEquals("已偏离路线。",next(off))
        assertNull(next(off,ride=false))
        assertEquals("已回到原路线。",next(on.copy(rejoinedUntilMs=2600)))
        assertEquals("已偏离路线。",next(off))
        assertEquals("已进入路线。",next(on,id="new"))
    }

    @Test fun immediateTurnOnRejoinIsSpokenOnlyOnce() {
        next(CourseProgress(CourseState.OFF_ROUTE))
        val atTurn=cue(9.0).copy(rejoinedUntilMs=2600)
        assertEquals("右转。",next(atTurn))
        assertNull(next(atTurn))
    }

    @Test fun rejoinTurnSharesCardAndSpeechOnceAndLeavesTheNextJunctionIntact() {
        val visual=TurnPromptTracker()
        val off=CourseProgress(CourseState.OFF_ROUTE,offRouteM=63.0)
        val approach=off.copy(nextCueId="rejoin-point-0-left",nextCueName="左转",nextCueM=18.0,rejoinApproach=true)
        assertEquals("已偏离路线。",next(off))
        val popup=visual.next(approach,17.0,1000)!!
        assertEquals(CourseTurn.LEFT,popup.turn)
        assertEquals(TurnStage.IMMINENT,popup.stage)
        assertTrue(popup.isCurrent(approach,1200))
        assertNull(approach.deviationNotice(true,true,1200))
        assertEquals("左转。",next(approach))
        val closer=approach.copy(nextCueM=8.0)
        assertNull(visual.next(closer,17.0,1700))
        assertNull(next(closer))
        val confirmed=cue(66.0,"point-1").copy(rejoinedUntilMs=4_000)
        assertFalse(popup.isCurrent(confirmed,2000))
        assertEquals("已回到原路线。",next(confirmed))
        assertEquals(CourseTurn.RIGHT,visual.next(confirmed,17.0,2100)?.turn)
        assertEquals("前方70米，右转。",next(confirmed))
        assertEquals("已偏离路线。",next(off))
        assertEquals("左转。",next(approach))
        assertNotNull(visual.next(approach,17.0,5000))
    }

    @Test fun directStartWaitsForOpeningVoiceAndConfirmsOncePerSelection() {
        val waiting=CourseProgress()
        val on=CourseProgress(CourseState.ON_ROUTE)
        val queue=RideEventQueue()
        queue.offer(RideVoiceEvent.Start,0)
        assertTrue(queue.hasPendingStart(0))
        assertNull(speech.next("home",waiting,12.0,true,true,16,false))
        assertNull(speech.next("home",on,12.0,true,true,16,!queue.hasPendingStart(1)))
        assertEquals(RideVoiceEvent.Start,queue.next(1,{true},{_,_->false}))
        assertFalse(queue.hasPendingStart(1))
        // The recorded ON_ROUTE transition arrived while the opening audio was still playing.
        assertNull(speech.next("home",on,12.0,true,true,16,false))
        assertEquals("已进入路线。",speech.next("home",on,12.0,true,true,16,true))
        assertNull(speech.next("home",on,12.0,false,true,16))
        assertNull(speech.next("home",on,12.0,true,true,16))
        assertEquals("已进入路线。",speech.next("other",on,12.0,true,true,16))
    }

    @Test fun aStopDuringDeviationDoesNotRepeatTheSameWarning() {
        val off=CourseProgress(CourseState.OFF_ROUTE,offRouteM=54.0)
        assertEquals("已偏离路线。", next(off))
        assertNull(next(off,ride=false))
        assertNull(next(CourseProgress()))
        assertNull(next(off))
        assertEquals("已回到原路线。",next(CourseProgress(CourseState.ON_ROUTE,rejoinedUntilMs=3_000)))
        assertEquals("已偏离路线。",next(off))
    }

    @Test fun returnConfirmationWaitsForSideTurnAndCanYieldToAnImmediateNextTurn() {
        fun speak(p:CourseProgress,free:Boolean)=speech.next("route",p,18.0,true,true,16,free)
        val off=CourseProgress(CourseState.OFF_ROUTE,offRouteM=50.0)
        val confirmed=cue(65.0).copy(rejoinedUntilMs=4000)
        speak(off,true)
        assertNull(speak(confirmed,false))
        assertEquals("已回到原路线。",speak(confirmed,true))
        assertNull(speak(confirmed,false))
        assertEquals("右转。",speak(confirmed.copy(nextCueM=8.0),false))
        assertNull(speak(confirmed.copy(nextCueM=8.0),true))
    }

    @Test fun diagnosticsDescribeWhatWasSpokenWithoutRoadNames() {
        assertEquals("joined",VoicePackComposer.navigationAction("已进入路线。"))
        assertEquals("rejoin",VoicePackComposer.navigationAction("已回到原路线。"))
        assertEquals("right",VoicePackComposer.navigationAction("前方50米，右转进入测试路。"))
        assertEquals("waypoint",VoicePackComposer.navigationAction("前方，测试地标。"))
    }
    @Test fun destinationIsAnnouncedOnceAcrossTheRecordedStopsOnTheRideHome() {
        val arrived=CourseProgress(CourseState.ARRIVED)
        val seconds=listOf(698 to true,708 to false,718 to true,809 to false,821 to true,912 to false)
        val heard=seconds.mapNotNull { (t,recording)->
            speech.next("tea",arrived,12.0,recording,true,rideId=47L)?.let { t to it }
        }
        assertEquals(listOf(698 to "已到达终点。"),heard)
    }
    @Test fun muteBeforeArrivalAndMuteAtTheDestinationDoNotQueueAnOldAnnouncement() {
        val on=CourseProgress(CourseState.ON_ROUTE)
        val arrived=CourseProgress(CourseState.ARRIVED)
        assertNull(next(on,ride=false,enabled=false))
        assertEquals("已到达终点。",next(arrived,enabled=true))
        assertNull(next(arrived,enabled=false))
        assertNull(next(arrived))
        assertNull(next(on,enabled=false,id="other"))
        assertNull(next(arrived,enabled=false,id="other"))
        assertNull(next(arrived,enabled=true,id="other"))
    }
    @Test fun nextRideOrNewCourseCanAnnounceItsOwnDestination() {
        val arrived=CourseProgress(CourseState.ARRIVED)
        fun observe(id:Long,course:String?)=speech.next(course,arrived,0.0,true,true,rideId=id)
        assertEquals("已到达终点。",observe(41,"tea"))
        assertNull(observe(41,"tea"))
        assertEquals("已到达终点。",observe(42,"tea"))
        assertEquals("已到达终点。",observe(42,"lake"))
        assertNull(observe(42,null))
        assertEquals("已到达终点。",observe(42,"lake"))
    }
}
