package cn.roadmeter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplayPanelStateTest {
    @Test fun slowDragSettlesToNearestReachablePane() {
        assertEquals(.25f,replayPanelAnchor(.3f,0f),0f)
        assertEquals(.68f,replayPanelAnchor(.6f,0f),0f)
        assertEquals(1f,replayPanelAnchor(.9f,0f),0f)
    }
    @Test fun flickDirectionRevealsTheIntendedPane() {
        assertEquals(.68f,replayPanelAnchor(.3f,-1f),0f)
        assertEquals(1f,replayPanelAnchor(.7f,-1f),0f)
        assertEquals(.68f,replayPanelAnchor(.95f,1f),0f)
        assertEquals(.25f,replayPanelAnchor(.6f,1f),0f)
    }
    @Test fun boundariesNeverHideTheControls() {
        assertEquals(.25f,replayPanelAnchor(-2f,2f),0f)
        assertEquals(1f,replayPanelAnchor(4f,-2f),0f)
        assertEquals(.25f,replayPanelAnchor(.25f,1f),0f)
        assertEquals(1f,replayPanelAnchor(1f,-1f),0f)
    }
    @Test fun compactPaneRetainsAScrollViewportBelowItsHandle() {
        listOf(180f,280f,520f,760f).forEach {height->
            val minimum=replayPanelMinimumFraction(height,144f)
            assertTrue(height*minimum-48f>=96f-.001f)
            assertTrue(height*minimum<=height)
        }
    }
    @Test fun TinyAvailableHeightNeverPlacesThePaneOutsideTheWindow() {
        assertEquals(1f,replayPanelMinimumFraction(100f,144f),0f)
        assertEquals(1f,replayPanelMinimumFraction(0f,144f),0f)
        assertEquals(1f,replayPanelMinimumFraction(Float.NaN,144f),0f)
    }
    @Test fun CollapsedAnchorsUseReachableGeometryWithoutDeadFlicks() {
        assertEquals(.25f,replayPanelAnchor(.8f,0f,.8f),0f)
        assertEquals(1f,replayPanelAnchor(.8f,-1f,.8f),0f)
        assertEquals(.68f,replayPanelAnchor(1f,1f,.8f),0f)
        assertEquals(.25f,replayPanelAnchor(.1f,1f,.8f),0f)
    }
}
