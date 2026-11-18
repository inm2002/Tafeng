package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class RideFocusSessionTest {
    @Test fun freshProcessClearsStaleConditionOnlyOnce() {
        val session = RideFocusSession()
        assertTrue(session.beginReconcile())
        assertFalse(session.beginReconcile())
        assertFalse(session.wantsFocus(true, true, true))
    }

    @Test fun activityRecreationAndProviderRebindingCannotEndActiveRide() {
        val session = RideFocusSession()
        session.setRiding(true)
        session.setMeterVisible(true)
        assertFalse(session.beginReconcile())
        assertTrue(session.wantsFocus(true, true, true))
        assertFalse(session.beginReconcile())
    }

    @Test fun failedIdleCleanupCanRetryWithoutInterruptingAnActiveSession() {
        val session = RideFocusSession()
        assertTrue(session.beginReconcile())
        session.retryReconcile()
        assertTrue(session.beginReconcile())
        session.setRiding(true)
        session.setMeterVisible(true)
        session.retryReconcile()
        assertFalse(session.beginReconcile())
        assertTrue(session.wantsFocus(true, true, true))
    }

    @Test fun repeatedRecorderTicksAndPauseResumeDoNotRequestSystemWrites() {
        val session = RideFocusSession()
        assertTrue(session.setRiding(isFocusRideState("recording")))
        repeat(1000) { assertFalse(session.setRiding(isFocusRideState("recording"))) }
        assertFalse(session.setRiding(isFocusRideState("paused")))
        assertFalse(session.setRiding(isFocusRideState("autoPaused")))
        assertTrue(session.setRiding(isFocusRideState("idle")))
        assertFalse(session.wantsFocus(true, true, true))
    }

    @Test fun userOverrideSurvivesPauseAndEndsAtNextRide() {
        val session = RideFocusSession()
        session.setRiding(true)
        session.setMeterVisible(true)
        session.respectSystemOverride()
        assertFalse(session.wantsFocus(true, true, true))
        session.setRiding(true)
        assertFalse(session.wantsFocus(true, true, true))
        session.setRiding(false)
        session.setRiding(true)
        assertTrue(session.wantsFocus(true, true, true))
    }

    @Test fun preferencePermissionAndSdkAreAllRequired() {
        val session = RideFocusSession()
        session.setRiding(true)
        session.setMeterVisible(true)
        assertFalse(session.wantsFocus(false, true, true))
        assertFalse(session.wantsFocus(true, false, true))
        assertFalse(session.wantsFocus(true, true, false))
        assertTrue(session.wantsFocus(true, true, true))
    }

    @Test fun backgroundRideNeverRequestsDndAndReturningRestoresIt() {
        val session=RideFocusSession()
        session.setRiding(true)
        assertFalse(session.wantsFocus(true,true,true))
        assertTrue(session.setMeterVisible(true))
        assertTrue(session.wantsFocus(true,true,true))
        assertFalse(session.setMeterVisible(true))
        session.setMeterVisible(false)
        assertFalse(session.wantsFocus(true,true,true))
        session.setMeterVisible(true)
        assertTrue(session.wantsFocus(true,true,true))
        session.setRiding(false)
        assertFalse(session.wantsFocus(true,true,true))
    }

    @Test fun leavingMeterDoesNotClearManualOverride() {
        val session=RideFocusSession()
        session.setRiding(true);session.setMeterVisible(true)
        session.respectSystemOverride()
        session.setMeterVisible(false);session.setMeterVisible(true)
        assertFalse(session.wantsFocus(true,true,true))
    }
}
