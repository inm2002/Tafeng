package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class DeviceManagementTest {
    @Test fun connectionTestShowsCurrentRetryAndHeartContactStatusAfterSignalLoss() {
        assertEquals("连接成功",connectionTestTitle(true,"接收中"))
        assertEquals("等待读数",connectionTestTitle(false,"接收中"))
        assertEquals("实时信号已中断",connectionTestTitle(false,"数据中断"))
        for(status in listOf("信号中断，2 秒后重连","正在连接","已连接，等待有效心率","暂未连接 · 点按重试")) {
            assertEquals(status,connectionTestTitle(false,status))
        }
    }

    @Test fun batteryThresholdIncludesDisableAndRejectsOutOfRangeInput() {
        assertEquals(0,parseSensorBatteryLimit("0"))
        assertEquals(1,parseSensorBatteryLimit("1"))
        assertEquals(20,parseSensorBatteryLimit("020"))
        assertEquals(99,parseSensorBatteryLimit("99"))
        for (input in listOf("", "100", "-1", "20%", "x", "5.5", "0000", " 5", "+5")) {
            assertNull(input,parseSensorBatteryLimit(input))
        }
    }

    @Test fun completedScanMayStillHaveNoMatchingDevicesForTheRequestedRole() {
        assertTrue(scanSummary(false,null,0,"power").contains("曲柄"))
        assertTrue(scanSummary(false,null,0,"hr").contains("心率"))
        assertTrue(scanSummary(false,null,0,null).contains("唤醒"))
        assertFalse(scanSummary(true,null,0,null).contains("未找到"))
        assertTrue(scanSummary(false,null,2,null).contains("尾号"))
    }

    @Test fun throttlingDoesNotPresentRetainedResultsAsCurrent() {
        assertEquals("请稍后再搜索",scanSummary(false,"请稍后再搜索",0,null))
        val retained=scanSummary(false,"请稍后再搜索",1,null)
        assertTrue(retained.contains("请稍后再搜索"))
        assertTrue(retained.contains("上次"))
    }
}
