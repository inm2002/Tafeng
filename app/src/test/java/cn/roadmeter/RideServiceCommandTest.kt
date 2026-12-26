package cn.roadmeter

import android.content.pm.ServiceInfo
import org.junit.Assert.*
import org.junit.Test

class RideServiceCommandTest {
    private val ride = Live(state="recording", rideId=12L, startMs=1_789_000_000_000L)
    private val token = RideNotificationCommand.target(ride)
    private val pause = RideNotificationCommand.PAUSE
    private val resume = RideNotificationCommand.RESUME

    @Test fun rebuildingDuringRecordingPreservesTheExactChronometerBase() {
        val active = 3_661_725L
        val now = ride.startMs + active
        val live = ride.copy(distanceM=12700.0, movingSec=3661L)
        val first = rideNotificationContent(live, active, now)
        assertEquals(RideNotificationContent("12.7 公里", ride.startMs), first)
        val rebuilt = rideNotificationContent(live.copy(movingSec=3676L), active+15_041, now+15_041)
        assertEquals(first, rebuilt)
    }

    @Test fun bothPauseModesFreezeNotificationAndResumeOmitsTheTimeStopped() {
        val active = 3_661_725L
        val now = ride.startMs + active
        for (state in listOf("paused", "autoPaused")) {
            val paused = ride.copy(state=state)
            val frozen = rideNotificationContent(paused, active, now)
            assertEquals(RideNotificationContent("距离未记录 · 1:01:01", null), frozen)
            assertEquals(frozen, rideNotificationContent(paused, active, now+60_000))
            val resumed = rideNotificationContent(ride, active+3_005, now+63_005)
            assertEquals(RideNotificationContent("距离未记录", ride.startMs+60_000), resumed)
        }
    }

    @Test fun mutedApproachRefreshesAfterTwoSecondsAndFiveMetersButFarCuesStaySlow() {
        val refresh = RideNotificationRefresh()
        val progress = CourseProgress(CourseState.ON_ROUTE, nextCueName="右转", nextCueId="turn")
        val posts = mutableListOf<Long>()
        fun tick(now:Long, meters:Double) {
            refresh.update(now, now==0L, progress.copy(nextCueM=meters), false) { posts.add(now) }
        }
        tick(0, 400.0)
        tick(5_000, 300.0)
        tick(10_000, 250.0)
        tick(11_999, 240.0)
        tick(12_000, 235.0)
        tick(14_000, 232.0)
        tick(15_000, 230.0)
        assertEquals(listOf(0L,10_000L,12_000L,15_000L), posts)
    }

    @Test fun hiddenCueDistancesDoNotTriggerExtraUpdates() {
        for (progress in listOf(CourseProgress(CourseState.ON_ROUTE),
            CourseProgress(CourseState.ON_ROUTE, nextCueName="右转", matchPending=true),
            CourseProgress(CourseState.OFF_ROUTE, nextCueName="右转"))) {
            val refresh = RideNotificationRefresh()
            val posts = mutableListOf<Long>()
            for (now in listOf(0L, 3_000L, 14_999L, 15_000L)) {
                refresh.update(now, now==0L, progress.copy(nextCueM=200-now/100.0), false) { posts.add(now) }
            }
            assertEquals(listOf(0L, 15_000L), posts)
        }
    }

    @Test fun rejectedPauseRefreshWaitsForShortRetryAndResumeBypassesBackoff() {
        val refresh = RideNotificationRefresh()
        val denied = SecurityException("denied")
        val posts = mutableListOf<Long>()
        fun tick(now:Long, changed:Boolean=false, reject:Boolean=false) =
            refresh.update(now, changed, null, false) {
                posts.add(now)
                if(reject) throw denied
            }
        assertSame(denied, tick(0, changed=true, reject=true))
        tick(1_999)
        assertNull(tick(2_000))
        tick(15_000)
        assertSame(denied, tick(17_000, reject=true))
        tick(17_100, changed=true)
        tick(19_000)
        assertEquals(listOf(0L, 2_000L, 17_000L, 17_100L), posts)
    }

    @Test fun notificationControlsDoNotRecheckForegroundEligibilityWhenGpsIsOff() {
        assertFalse(RideNotificationCommand.needsPromotion(true, pause))
        assertFalse(RideNotificationCommand.needsPromotion(true, resume))
        assertEquals(RidePauseAction.Pause, RideNotificationCommand.resolve(pause, token, ride))
        assertEquals(RidePauseAction.KeepPaused,
            RideNotificationCommand.resolve(pause, token, ride.copy(state="autoPaused")))
        assertEquals(RidePauseAction.Resume,
            RideNotificationCommand.resolve(resume, token, ride.copy(state="paused")))
    }

    @Test fun coldServiceAndExplicitTypeRefreshStillRequireForegroundPromotion() {
        for (action in listOf(null, pause, resume, RideService.REFRESH_TYPES))
            assertTrue(RideNotificationCommand.needsPromotion(false, action))
        assertTrue(RideNotificationCommand.needsPromotion(true, null))
        assertTrue(RideNotificationCommand.needsPromotion(true, RideService.REFRESH_TYPES))
    }

    @Test fun oldNotificationCannotControlAnotherRideEvenIfTheDatabaseReusesAnId() {
        assertNotNull(token)
        assertNull(RideNotificationCommand.target(Live()))
        assertNull(RideNotificationCommand.resolve(pause, null, ride))
        for (next in listOf(ride.copy(rideId=13), ride.copy(startMs=ride.startMs+1))) {
            assertNotEquals(token, RideNotificationCommand.target(next))
            assertNull(RideNotificationCommand.resolve(pause, token, next))
            assertNull(RideNotificationCommand.resolve(resume, token, next.copy(state="paused")))
        }
    }

    @Test fun staleResumeDoesNotOverrideAnAutomaticStopOrRecovery() {
        for (state in listOf("recording", "autoPaused", "idle", "recovery"))
            assertNull(RideNotificationCommand.resolve(resume, token, ride.copy(state=state)))
        for (state in listOf("paused", "idle", "recovery"))
            assertNull(RideNotificationCommand.resolve(pause, token, ride.copy(state=state)))
    }

    @Test fun locationUpgradeOnlyRunsOnVisibleActiveRidesMissingTheLocationType() {
        val device=ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        val location=ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        assertTrue(needsRideLocationType(true,true,device))
        assertFalse(needsRideLocationType(true,false,device))
        assertFalse(needsRideLocationType(false,true,device))
        assertFalse(needsRideLocationType(true,true,location))
        assertFalse(needsRideLocationType(true,true,location or device))
    }
}
