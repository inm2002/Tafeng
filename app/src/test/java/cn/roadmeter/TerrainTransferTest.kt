package cn.roadmeter

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class TerrainTransferTest {
    @Test fun areaAndRouteDownloadsShareOneSlotAndOnlyTheirOwnerCanCancelByHandle() = runBlocking {
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
        try {
            val requests=TerrainTransfers(scope)
            val route=BikeCourse("路书",emptyList())
            val area=requests.startArea("city",2) { report->report(1,2);awaitCancellation() }!!
            withTimeout(5000){requests.state.first { it.areaId=="city" && it.done==1 }}
            assertNull(requests.start(route,1){fail("another transfer is still running")})
            area.cancelAndJoin()
            val done=requests.start(route,1){ it(1,1) }!!
            done.await()
            assertNull(requests.state.value.areaId)
            assertTrue(requests.state.value.belongsTo(route,null))
        } finally {scope.cancel()}
    }
    @Test fun failedTransferAndCancellationReportStatusAndAllowRetry() = runBlocking {
        val uncaught=CompletableDeferred<Throwable>()
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default+CoroutineExceptionHandler { _, cause -> uncaught.complete(cause) })
        try {
            val requests=TerrainTransfers(scope)
            val course=BikeCourse("测试路线", listOf(listOf(RoutePoint(30.2,120.1),RoutePoint(30.3,120.2))))
            suspend fun result()=withTimeout(5000) { requests.state.first { it.course==course && !it.running } }
            requests.start(course,2) { throw IOException("网络未连接") }
            assertEquals("网络未连接",result().message)
            assertFalse(uncaught.isCompleted)
            val started=CompletableDeferred<Unit>()
            requests.start(course,2) { report -> report(1,2); started.complete(Unit); awaitCancellation() }
            withTimeout(5000) { started.await() }
            requests.cancel()
            assertTrue(result().message.contains("已取消"))
            requests.start(course,1) { report -> report(1,1) }
            assertTrue(result().message.contains("已保存"))
            assertFalse(uncaught.isCompleted)
        } finally { scope.cancel() }
    }
}
