package cn.roadmeter

import android.content.pm.ActivityInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DashboardOrientationTest {
    private val system = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    private val landscape = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    private val portrait = ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
    private val locked = ActivityInfo.SCREEN_ORIENTATION_LOCKED

    @Test fun previewIsTemporaryAndSurvivesWindowUpdates() {
        val preview = DashboardOrientation()
        assertNull(preview.wide)
        assertEquals(system, preview.requestedOrientation(false))
        assertEquals(landscape, preview.select(true, system))
        assertEquals(landscape, preview.requestedOrientation(false))
        assertEquals(portrait, preview.select(false, landscape))
        assertEquals(portrait, preview.requestedOrientation(false))
        assertEquals(system, preview.leave(portrait, system))
        assertNull(preview.wide)
        assertEquals(system, preview.requestedOrientation(false))
    }

    @Test fun leavingRestoresOriginalRequestOnlyOnce() {
        val preview = DashboardOrientation()
        val previous = ActivityInfo.SCREEN_ORIENTATION_USER
        preview.select(true, previous)
        assertEquals(previous, preview.leave(landscape, previous))
        assertEquals(system, preview.leave(system, previous))
    }

    @Test fun returnToEntryBeforeReleasingToSystem() {
        val preview = DashboardOrientation()
        preview.select(true, system)
        assertEquals(portrait, preview.leave(landscape, system, entryWide = false))
        assertNull(preview.wide)
        assertEquals(portrait, preview.requestedOrientation(false))
        assertEquals(locked, preview.requestedOrientation(true))
        assertEquals(system, preview.releaseReturn(portrait))
        assertEquals(system, preview.requestedOrientation(false))
        preview.select(false, system)
        assertEquals(landscape, preview.leave(portrait, system, entryWide = true))
        assertEquals(locked, preview.releaseReturn(locked))
    }

    @Test fun delayedReleaseCannotCancelANewPreview() {
        val preview = DashboardOrientation()
        preview.select(true, system)
        preview.leave(landscape, system, entryWide = false)
        preview.select(false, portrait)
        assertEquals(portrait, preview.releaseReturn(portrait))
        assertEquals(portrait, preview.requestedOrientation(false))
    }

    @Test fun previewCannotOverrideOrReleaseARideLock() {
        val preview = DashboardOrientation()
        assertEquals(locked, preview.select(true, locked))
        assertNull(preview.wide)
        preview.select(true, system)
        assertEquals(locked, preview.requestedOrientation(true))
        assertEquals(locked, preview.leave(locked, system))
        assertEquals(locked, preview.requestedOrientation(true))
        assertEquals(system, preview.requestedOrientation(false))
    }
}
