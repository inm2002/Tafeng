package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class RiderNoticesTest {
    private val moving = ManualPauseMotion()

    private fun fix(s: Int, secondsMoved: Int = s, speed: Double = 18.0, accuracy: Double = 4.0,
                    delay: Long = 0, drift: Double = 5.0) {
        val t = 100_000L+s*1000L
        moving.accept(t+delay,t,speed,accuracy,30.0 + secondsMoved * drift / 111_200,120.0)
    }

    @Test fun oneMotionReminderUntilManualResume() {
        for (i in 0..8) fix(i)
        assertFalse(moving.visible(108_000))
        fix(9)
        assertTrue(moving.visible(109_000))
        for(i in 10..35)fix(i)
        assertFalse(moving.visible(135_000))
        moving.reset()
        for(i in 36..45)fix(i)
        assertTrue(moving.visible(145_000))
    }

    @Test fun repeatedOrUnreliableFixesAndWalkingNeverQualify() {
        for(i in 0..30) {
            fix(0)
            fix(i, i%3)
            assertFalse(moving.visible(100_000L+i*1_000))
        }
        for(i in 31..75) {
            fix(i,speed=5.2)
            assertFalse(moving.visible(100_000L+i*1_000))
        }
        for(i in 80..130)fix(i,accuracy=20.0)
        for(i in 131..161)fix(i,delay=4000)
        for(i in 162..175)fix(i,drift=30.0)
        assertFalse(moving.visible(275_000))
        for(i in 180..190)fix(i)
        assertTrue(moving.visible(290_000))
    }

    @Test fun dropoutRestartsWindow() {
        for(i in 0..7)fix(i)
        for(i in 12..18)fix(i)
        assertFalse(moving.visible(118_000))
        fix(19);fix(20);fix(21)
        assertTrue(moving.visible(121_000))
    }

    private val notices=RiderNotices()
    private val live=Live("recording",12, movingSec=1800,distanceM=10_000.0,rideAvgSpeedKmh=20.0,
        gps=GpsSignal.Fix(5),endurance=PhoneEndurance(60,false))
    private val course=CourseProgress(CourseState.ON_ROUTE,remainingM=35_000.0)
    private fun update(l:Live=live,p:CourseProgress=course,time:Long=0L,stop:NextStopNotice?=null,busy:Boolean=false) =
        notices.update(l,"entry",p,stop,time,busy)

    @Test fun pauseAndVoiceAreExplicitAndOncePerPause() {
        val paused=live.copy(state="paused")
        assertEquals("骑行已暂停",rideDirection(paused,course).action)
        assertEquals("骑行已暂停",rideNotificationTitle(paused,course))
        assertNull(update(paused))
        val moved=paused.copy(pausedMotion=true)
        assertEquals("仍在暂停",rideDirection(moved,course).action)
        val alert=update(moved)
        assertEquals(RiderNoticeType.Paused,alert?.type)
        assertNull(notices.takeVoice(alert,12,false,true){error("stop")})
        assertNotNull(notices.takeVoice(alert,12,true,false){error("stop")})
        assertNull(notices.takeVoice(alert,12,true,true){error("repeated")})
        assertNull(update(moved.copy(state="autoPaused")))
        assertNull(update(moved.copy(recordingError="failed")))
        update(live)
        assertNotNull(notices.takeVoice(update(moved),12,true,true){error("stop")})
    }

    @Test fun aStopGetsItsOwnLineWithoutLosingNotificationContext() {
        val stop = NextStop("ring", 1500.0, 1300.0, 0, "Pier")
        val notice = requireNotNull(update(stop = stop.alert(290.0, 0L)))
        assertEquals("前方 290 米", notice.direction.action)
        assertEquals("Pier", notice.direction.detail)
        assertEquals("前方 290 米 · Pier", notice.notificationTitle)
        val shop = stop.copy(name = "滨江驿站", offsetM = 42.0)
        assertEquals("滨江驿站 · 距路线约 42 米", update(stop = shop.alert(300.0, 0L))?.detail)
    }

    @Test fun stopYieldsToTurnsAndWeakFixesAndExpires() {
        val point=NextStopNotice("前方 300 米","驿站","距路线约 60 米","前方三百米",5000L)
        assertEquals(RiderNoticeType.Stop,update(stop=point)?.type)
        assertNull(update(live.copy(gps=GpsSignal.Interrupted),stop=point))
        assertNull(update(p=course.copy(nextCueM=50.0),stop=point))
        assertNull(update(p=course.copy(state=CourseState.OFF_ROUTE),stop=point))
        assertNull(update(p=course.copy(matchPending=true),stop=point))
        assertNull(update(stop=point,busy=true))
        assertNull(update(time=5_000,stop=point))
        assertNull(notices.takeVoice(update(stop=point),12,true,false){error("muted")})
    }

    @Test fun arrivalRiskMustPersistAndWaitForTurn() {
        assertNull(update())
        assertNull(update(time=59_999))
        assertNull(update(time=60_000,busy=true))
        assertNull(update(p=course.copy(nextCueM=80.0),time=67_000))
        val warn=update(time=70_000)
        assertEquals(RiderNoticeType.Battery,warn?.type)
        assertNull(update(time=80_000))
        assertNull(update(time=350_000))
    }

    @Test fun noRiskWarningForHistoryOrUncertainArrival() {
        for(l in listOf(live.copy(endurance=PhoneEndurance(15,true)),live.copy(endurance=null),
            live.copy(state="paused"),live.copy(movingSec=20),live.copy(gps=GpsSignal.Interrupted))) {
            assertNull(update(l))
            assertNull(update(l,time=61_000))
        }
    }
    @Test fun remindersAtRoadSpeedsNeedContinuousFreshFixes() {
        for (speed in listOf(0.0,4.8,7.5,9.0,12.0,22.0,40.0,70.0)) {
            for (interval in listOf(1,2,3,4)) {
                moving.reset()
                var visible=false
                for (second in 0..20 step interval) {
                    fix(second,speed=speed,drift=speed/3.6)
                    visible=visible || moving.visible(100_000L+second*1_000)
                }
                assertEquals("speed=$speed interval=$interval",speed in 8.0..65.0 && interval<=3,visible)
            }
        }
    }
}
