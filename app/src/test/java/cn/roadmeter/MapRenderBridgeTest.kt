package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class MapRenderBridgeTest {
    private val commands = mutableListOf<String>()
    private fun renderer(initial: MapRenderState = MapRenderState()) =
        MapRenderBridge(initial) { commands.add(it) }

    private fun calls(name: String) = commands.filter { it.contains("window.$name(") }

    @Test fun loadingUsesOnlyLatestFrameAndChangesDuringLoadAreNotLost() {
        val map = renderer(MapRenderState(catalogRevision = 5, terrainRevision = 2))
        map.pageStarted()
        map.update(MapRenderState(catalogRevision = 6, terrainRevision = 3, replayArgs = "1"))
        val last = MapRenderState(catalogRevision = 7, terrainRevision = 3, replayArgs = "2")
        map.update(last)
        assertTrue(commands.isEmpty())
        map.pageFinished()
        assertEquals(1, calls("refreshMapCatalog").size)
        assertEquals(1, calls("refreshTerrainData").size)
        assertTrue(calls("setReplay").single().endsWith("(2)"))
        commands.clear()
        map.pageFinished()
        map.update(last)
        assertTrue(commands.isEmpty())
    }

    @Test fun backgroundDoesNotSendStaleCameraOrReplayUpdates() {
        val map = renderer()
        map.pageFinished()
        assertTrue(calls("refreshMapCatalog").isEmpty())
        assertTrue(calls("refreshTerrainData").isEmpty())
        map.hostActive(false)
        commands.clear()
        for (n in 1..12) {
            map.update(MapRenderState(direction = RideMapDirection(true, true, n, 17.0, true),
                guide = RoutePoint(29.0, n.toDouble()), replayArgs = n.toString()))
        }
        assertTrue(commands.isEmpty())
        map.hostActive(true)
        assertTrue(calls("setRideDirection").single().endsWith("(true,true,12,17.0,true)"))
        assertTrue(calls("setGuidePoint").single().endsWith("([29.0,12.0])"))
        assertTrue(calls("setReplay").single().endsWith("(12)"))
    }

    @Test fun pageReloadRestoresVisibleDataAndDoesNotRepeatOverview() {
        val map = renderer(MapRenderState(live = LiveMapState(true, false), obscured = .3f))
        map.hostActive(false)
        map.fitRecorded()
        map.pageFinished()
        assertTrue(commands.single().endsWith("setHostActive(false)"))
        map.hostActive(true)
        map.pageStarted()
        map.pageFinished()
        assertEquals(2, calls("setLiveMapState").size)
        assertEquals(2, calls("setBottomObscured").size)
        assertEquals(1, calls("showRecordedOverview").size)
    }

    @Test fun lockingCancelsPendingOverviewAndReleaseIgnoresLateCallbacks() {
        val map = renderer()
        map.fitRecorded()
        map.update(MapRenderState(interactive = false))
        map.pageFinished()
        assertTrue(calls("showRecordedOverview").isEmpty())
        assertTrue(calls("setMapBrowsing").single().endsWith("(false)"))
        commands.clear()
        map.release()
        map.update(MapRenderState())
        map.fitRecorded()
        map.pageFinished()
        map.hostActive(true)
        assertFalse(map.visible)
        assertTrue(commands.isEmpty())
    }

    @Test fun lateCourseResponseCannotUndoClearingAndTicksDoNotResendGeometry() {
        val course = BikeCourse("山路", listOf(listOf(RoutePoint(29.0, 120.0), RoutePoint(29.0, 120.1))))
        val map = renderer(MapRenderState(course = course))
        map.pageFinished()
        map.update(MapRenderState(course = course, live = LiveMapState(true, false)))
        assertTrue(calls("setCourseOverlay").single().contains("window.courseRevision==1"))
        map.update(MapRenderState())
        assertTrue(calls("setCourseOverlay").last().startsWith("window.courseRevision=2;"))
        assertTrue(calls("setCourseOverlay").last().contains("setCourseOverlay([])"))
    }

    @Test fun initialAndUpdatedObscuredFractionsShareTheSameLimits() {
        assertEquals(0f, MapRenderState(obscured = Float.NaN).bottom, 0f)
        assertEquals(1f, MapRenderState(obscured = 2f).bottom, 0f)
        val map = renderer(MapRenderState(obscured = -1f))
        map.pageFinished()
        map.update(MapRenderState(obscured = Float.NaN))
        assertTrue(calls("setBottomObscured").single().endsWith("(0.0)"))
    }
}
