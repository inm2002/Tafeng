package cn.roadmeter

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class RideControlLayoutTest {
    private fun portraitButtonWidth(screenDp:Int) = ((screenDp - 2*14 - 48 - 3*6) / 3f).dp

    @Test fun autoPauseKeepsItsFullLabelAtLargeFontSizes() {
        val text=RidePauseAction.KeepPaused.label
        val narrow=portraitButtonWidth(320)
        assertEquals(RideControlLayout.Stacked,rideControlLayout(narrow,1f,text))
        assertEquals(RideControlLayout.TwoLines,rideControlLayout(narrow,1.3f,text))
        assertEquals(RideControlLayout.TwoLines,rideControlLayout(narrow,2f,text))
        assertEquals(RideControlLayout.Inline,rideControlLayout(146.dp,1.3f,text))
    }

    @Test fun lockAndRideActionsUseTheSameArrangementAtTheSameWidth() {
        for(label in listOf("暂停","继续","保存","计圈","锁定")) {
            assertEquals(RideControlLayout.Inline,rideControlLayout(portraitButtonWidth(320),1.3f,label))
            assertEquals(RideControlLayout.Stacked,rideControlLayout(portraitButtonWidth(320),1.6f,label))
        }
    }
}
