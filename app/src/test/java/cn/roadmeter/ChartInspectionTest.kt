package cn.roadmeter

import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Test

class ChartInspectionTest {
    @Test fun labelFollowsTheCursorAndFlipsAtTheRightEdge() {
        val plot=IntRect(20,100,380,220)
        val window=IntSize(400,800)
        val label=IntSize(90,60)
        assertEquals(IntOffset(34,107),chartReadoutOffset(plot,.02f,window,label,7))
        assertEquals(IntOffset(276,107),chartReadoutOffset(plot,.98f,window,label,7))
    }

    @Test fun aPartlyScrolledPlotKeepsTheLabelOnScreen() {
        val window=IntSize(320,460)
        val label=IntSize(134,90)
        assertEquals(IntOffset(17,7),chartReadoutOffset(IntRect(-90,-30,310,50),.25f,window,label,7))
        assertEquals(IntOffset(169,363),chartReadoutOffset(IntRect(-90,420,310,500),1f,window,label,7))
    }
}
