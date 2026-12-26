package cn.roadmeter

import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test

class OfflineImportFeedbackTest {
    @Test fun busyImportNeverLaunchesPickerAndCanBeRetriedWhenFree() {
        var launches=0
        assertTrue(openMapDocument(true) { launches++ }.orEmpty().contains("正在进行"))
        assertEquals(0,launches)
        assertNull(openMapDocument(false) { launches++ })
        assertEquals(1,launches)
    }

    @Test fun blockedAndMissingPickerHaveActionableMessages() {
        val blocked=openMapDocument(false) { throw SecurityException() }
        val missing=openMapDocument(false) { throw IllegalStateException() }
        assertTrue(blocked.orEmpty().contains("文件访问设置"))
        assertTrue(missing.orEmpty().contains("系统文件管理器"))
    }

    @Test(expected=CancellationException::class)
    fun cancellationIsNotReportedAsAMissingPicker() {
        openMapDocument(false) { throw CancellationException() }
    }

    @Test fun routeReportsOnlyItsOwnCompletedImportIncludingFastFailures() {
        val error=MapImportState(result="地图文件无法读取。",importTicket="chosen")
        assertEquals(error.result,error.routeImportResult("chosen"))
        assertNull(error.routeImportResult(null))
        assertNull(error.routeImportResult("other"))
        assertNull(error.copy(running=true).routeImportResult("chosen"))
        assertNull(error.copy(importTicket=null).routeImportResult(null))
        val ready=error.copy(readyId="map",result="已就绪")
        assertEquals("已就绪",ready.routeImportResult("chosen"))
    }
}
