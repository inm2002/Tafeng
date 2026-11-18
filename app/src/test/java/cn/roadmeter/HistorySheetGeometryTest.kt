package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class HistorySheetGeometryTest {
    private val geometry=HistorySheetGeometry(800f,64f)
    @Test fun anchorsKeepAVisibleHandleAndAnExactDataPage() {
        assertEquals(0f,geometry.offset(HistorySheetAnchor.DATA),.001f)
        assertEquals(360f,geometry.offset(HistorySheetAnchor.OVERVIEW),.001f)
        assertEquals(736f,geometry.offset(HistorySheetAnchor.MAP),.001f)
        assertEquals(.08f,geometry.obscuredFraction(HistorySheetAnchor.MAP),.001f)
        assertEquals(.55f,geometry.obscuredFraction(HistorySheetAnchor.OVERVIEW),.001f)
    }
    @Test fun nestedScrollLeavesExcessDistanceForTheContentAtTheExpandedLimit() {
        assertEquals(-80f,geometry.consume(80f,-150f),.001f)
        assertEquals(0f,geometry.consume(0f,-150f),.001f)
        assertEquals(36f,geometry.consume(700f,100f),.001f)
    }
    @Test fun slowReleaseUsesTheClosestAnchorAndFlingsMoveInTheDragDirection() {
        assertEquals(HistorySheetAnchor.OVERVIEW,geometry.target(420f,0f,700f))
        assertEquals(HistorySheetAnchor.DATA,geometry.target(360f,-900f,700f))
        assertEquals(HistorySheetAnchor.MAP,geometry.target(360f,900f,700f))
        assertEquals(HistorySheetAnchor.OVERVIEW,geometry.target(720f,-900f,700f))
    }
    @Test fun veryShortViewportNeverProducesNegativeOrOutOfBoundsOffsets() {
        val short=HistorySheetGeometry(40f,64f)
        HistorySheetAnchor.entries.forEach {
            assertEquals(0f,short.offset(it),.001f)
            assertEquals(1f,short.obscuredFraction(it),.001f)
        }
        assertEquals(0f,short.consume(0f,100f),.001f)
    }
}
