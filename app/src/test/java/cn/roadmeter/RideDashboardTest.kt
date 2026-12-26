package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class RideDashboardTest {
    private val paused=Live(state="paused",rideId=7,startMs=1000)

    @Test fun flatRoadDoesNotShowNegativeZeroOrHideRealDescents() {
        assertEquals("0.0",decimal(-0.0))
        assertEquals("0.0",gradeText(-0.049))
        assertEquals("-0.1",gradeText(-0.05))
        assertEquals("+0.1",gradeText(0.05))
        assertEquals("-0.01",decimal(-0.009,2))
        assertEquals("0",decimal(-0.4,0))
        assertEquals("—",gradeText(null))
        assertEquals("—",decimal(Double.NaN))
    }

    @Test fun timerAndIndoorReadingsDoNotCreateAFalseZeroDistance() {
        assertNull(paused.recordedDistanceKm)
        assertNull(paused.copy(hr=120,rideAvgHr=122.0,power=0,rideAvgPower=0.0).recordedDistanceKm)
        assertNull(paused.copy(speedKmh=20.0).recordedDistanceKm) // Current reading alone is not recorded.
        assertEquals(0.0,paused.copy(speedMax=0.0).recordedDistanceKm!!,0.0)
        assertEquals(2.5,paused.copy(distanceM=2500.0).recordedDistanceKm!!,0.0)
    }

    @Test fun autoPauseCanSaveOnlyUntilRidingResumes() {
        val automatic=paused.copy(state="autoPaused")
        assertTrue(RideEndAction.Save.canCommit(automatic,automatic.copy(elapsedSec=30)))
        assertFalse(RideEndAction.Save.canCommit(automatic,automatic.copy(state="recording")))
        assertFalse(RideEndAction.Save.canCommit(automatic,paused))
        assertFalse(RideEndAction.Discard.canCommit(automatic,automatic))
        assertFalse(RideEndAction.Restart.canCommit(automatic,automatic))
    }

    @Test fun notificationResumeAndRideReplacementInvalidateAllOldConfirmations() {
        val running=paused.copy(state="recording")
        for(action in RideEndAction.entries) {
            assertTrue(action.canCommit(paused,paused))
            assertFalse(action.canCommit(paused,running))
            assertFalse(action.canCommit(running,running))
            assertFalse(action.canCommit(paused,paused.copy(rideId=8)))
            assertFalse(action.canCommit(paused,paused.copy(startMs=2000)))
            val absent=paused.copy(rideId=null)
            assertFalse(action.canCommit(absent,absent))
        }
    }

    @Test fun recoveryNeedsItsOwnConfirmationAndCannotRestart() {
        val recovery=paused.copy(state="recovery")
        assertFalse(RideEndAction.Save.canCommit(paused,recovery))
        assertTrue(RideEndAction.Save.canCommit(recovery,recovery))
        assertTrue(RideEndAction.Discard.canCommit(recovery,recovery))
        assertFalse(RideEndAction.Restart.canCommit(recovery,recovery))
    }

    @Test fun confirmationReadsTheCurrentRideAtDispatchAndRunsOnlyTheSelectedAction() {
        val calls = mutableListOf<RideEndAction>()
        var current = paused
        val actions = RecordingActions(
            pause = { fail() }, resume = { fail() }, lap = { fail() },
            restart = { calls.add(RideEndAction.Restart) },
            finish = { calls.add(RideEndAction.Save) },
            discard = { calls.add(RideEndAction.Discard) },
            latestLive = { current }
        )
        for (action in RideEndAction.entries) {
            current = paused.copy(operationPending = true)
            actions.confirm(action, paused)
            assertFalse(action.canCommit(current, paused))
            current = paused.copy(state = "recording")
            actions.confirm(action, paused)
            current = paused.copy(rideId = 8)
            actions.confirm(action, paused)
            assertTrue(calls.isEmpty())
            current = paused
            actions.confirm(action, paused)
            assertEquals(listOf(action), calls)
            calls.clear()
        }
    }
}
