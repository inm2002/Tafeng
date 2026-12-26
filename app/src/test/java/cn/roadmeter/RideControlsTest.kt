package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class RideControlsTest {
    @Test fun missedActionKeepsBarOpenUntilNextBackgroundTapOrNewTimeout() {
        val controls=RideControls("recording",false,false)
        controls.press()
        controls.release(true)
        val firstTimer=controls.interaction
        controls.press()
        controls.markBarPress()
        controls.release(true)
        controls.expire(firstTimer,false)
        assertTrue(controls.shown)
        controls.press()
        controls.release(true)
        assertFalse(controls.shown)

        controls.mapTap(settled=true,modalOpen=false)
        controls.press()
        controls.markBarPress()
        controls.release(true)
        assertTrue(controls.shown)
        controls.expire(controls.interaction,false)
        assertFalse(controls.shown)
    }

    @Test fun backgroundTapsToggleAndSwipesDoNot() {
        val controls=RideControls("recording",false,false)
        assertFalse(controls.shown)
        controls.press()
        controls.release(false)
        assertFalse(controls.shown)
        controls.press()
        assertFalse(controls.shown)
        controls.release(true)
        assertTrue(controls.shown)
        controls.press()
        controls.release(true)
        assertFalse(controls.shown)
    }

    @Test fun timerCannotInterruptNewPressOrCloseMenu() {
        val controls=RideControls("recording",false,false)
        controls.press()
        controls.release(true)
        val previous=controls.interaction
        controls.press()
        controls.expire(controls.interaction,false)
        assertTrue(controls.shown)
        controls.release(false)
        controls.expire(previous,false)
        assertTrue(controls.shown)
        controls.expire(controls.interaction,true)
        assertTrue(controls.shown)
        controls.expire(controls.interaction,false)
        assertFalse(controls.shown)
    }

    @Test fun mapTapOnlyTogglesOnceAfterAConsumedTouchAndRefreshesTimer() {
        val controls=RideControls("recording",false,false)
        controls.press()
        controls.release(false)
        assertFalse(controls.shown)
        controls.mapTap(settled=true,modalOpen=false)
        assertTrue(controls.shown)
        val previous=controls.interaction
        controls.mapTap(settled=false,modalOpen=false)
        controls.mapTap(settled=true,modalOpen=true)
        assertTrue(controls.shown)
        controls.mapTap(settled=true,modalOpen=false)
        assertFalse(controls.shown)
        controls.mapTap(settled=true,modalOpen=false)
        controls.expire(previous,false)
        assertTrue(controls.shown)
        controls.expire(controls.interaction,false)
        assertFalse(controls.shown)
    }

    @Test fun pausedLockedAndTouchExplorationAlwaysKeepActionsAvailable() {
        for(controls in listOf(RideControls("paused",false,false),RideControls("autoPaused",false,false),
            RideControls("recovery",false,false),RideControls("recording",true,false),RideControls("recording",false,true))) {
            assertTrue(controls.shown)
            controls.press()
            controls.release(true)
            controls.mapTap(settled=true,modalOpen=false)
            controls.expire(controls.interaction,false)
            assertTrue(controls.shown)
        }
    }
}
