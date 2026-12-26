package cn.roadmeter

import org.junit.Assert.assertEquals
import org.junit.Test

class RideMapLayoutTest {
    @Test fun recenterDoesNotClaimACurrentFixWhenPausedOrWaiting() {
        val riding=Live(state="recording",gps=gnssFixSignal(3f),distanceM=98.0)
        assertEquals("回到当前位置",recenterText(riding,false))
        assertEquals("回到最近位置",recenterText(riding.copy(state="paused"),false))
        assertEquals("回到最近位置",recenterText(riding.copy(gps=GpsSignal.Interrupted),false))
        assertEquals("恢复跟随",recenterText(Live(),false))
        assertEquals("返回预览",recenterText(riding,true))
    }

    @Test fun distanceChangesUnitsAndNoFixDoesNotInventZero() {
        assertEquals("—",liveMapMetrics(Live())[1].value)
        assertEquals(MapMetric("已骑 m","210"),liveMapMetrics(Live(distanceM=210.0))[1])
        assertEquals(MapMetric("已骑 km","1.01"),liveMapMetrics(Live(distanceM=1010.0))[1])
        assertEquals("已暂停",liveMapMetrics(Live(state="paused"))[2].label)
    }

    @Test fun sensorSlotsStayFixedThroughSignalLossAndOnlyShowConfiguredReadouts() {
        val live=Live(hr=142,cadence=80,power3s=214)
        assertEquals(emptyList<MapMetric>(),liveMapSensors(live,DashboardEquipment(false,false,false)))
        val equipment=DashboardEquipment(true,true,false)
        assertEquals(listOf("214","142","80"),liveMapSensors(live,equipment).map {it.value})
        assertEquals(listOf("—","—","—"),liveMapSensors(Live(),equipment).map {it.value})
    }
}
