package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class PerformanceExportTest {
    private fun event(action:String,sequence:Long,fields:Map<String,Any?>)=PerformanceExportEvent(
        "session-a",sequence,10_000-sequence,sequence*1000,action,fields)
    private fun report(a:PerformanceExportAccumulator)=a.report(2,4096,3,1)
    private fun Map<String,Any?>.objectAt(key:String)=get(key) as Map<*,*>
    private fun Map<String,Any?>.objectsAt(key:String)=(get(key) as List<*>).map { it as Map<*,*> }

    @Test fun aggregatesCountsAndDurationsButNeverAveragesWindowPercentiles() {
        val a=PerformanceExportAccumulator()
        a.accept(event("frame_summary",1,mapOf("screen" to "history_detail","window" to "main",
            "frames" to 20,"firstDrawFrames" to 1,"invalidFrames" to 2,"totalDurationMs" to 100.0,
            "maxDurationMs" to 9.0,"p95MsUpper" to 8.0,"minBudgetMs" to 16.6,"maxBudgetMs" to 16.6,
            "overBudgetFrames" to 2,"deadlineFrames" to 20)))
        a.accept(event("frame_summary",2,mapOf("screen" to "history_detail","window" to "main",
            "frames" to 30,"firstDrawFrames" to 1,"totalDurationMs" to 200.0,"maxDurationMs" to 20.0,
            "p95MsUpper" to 18.0,"minBudgetMs" to 8.3,"maxBudgetMs" to 16.6,"overBudgetFrames" to 3,
            "droppedReports" to 4,"suppressedSlowEvents" to 5,"fallbackBudgetFrames" to 30)))
        val group=report(a).objectsAt("screens").single()
        assertEquals(50L,group["frames"]);assertEquals(2L,group["firstDrawFrames"])
        assertEquals(2L,group["invalidFrames"]);assertEquals(5L,group["overBudgetFrames"])
        assertEquals(4L,group["droppedReports"]);assertEquals(300.0,group["totalDurationMs"])
        assertEquals(20.0,group["maxDurationMs"]);assertEquals(8.3,group["minBudgetMs"])
        assertFalse(group.containsKey("p95MsUpper"));assertFalse(group.containsKey("fps"))
    }

    @Test fun severeEventsUseWhitelistAndOnlyStackTraceLocationsSurvive() {
        val a=PerformanceExportAccumulator()
        a.accept(event("main_thread_stall",1,mapOf("screen" to "https://secret.test/?lat=30.25",
            "window" to "route_replay","state" to "idle","delayAtCaptureMs" to 552.0,
            "lat" to 30.25,"lon" to 120.14,"url" to "secret-url","message" to "secret-place",
            "viewText" to "secret-view","stackDepth" to 3,"stack" to listOf(
                "cn.roadmeter.MainActivity.onCreate(MainActivity.kt:42)",
                "coordinates=30.25,120.14", "https://secret.test"))))
        val r=report(a);val fields=r.objectsAt("recentSevereEvents").single()["fields"] as Map<*,*>
        assertEquals("unknown",fields["screen"]);assertEquals(552.0,fields["delayAtCaptureMs"])
        assertEquals(listOf("cn.roadmeter.MainActivity.onCreate(MainActivity.kt:42)"),fields["stack"])
        assertEquals(true,fields["stackTruncated"])
        assertEquals(2L,r.objectAt("limits")["stackLocationsOmitted"])
        listOf("secret", "30.25", "120.14", "viewText").forEach { assertFalse(r.toString().contains(it)) }
    }

    @Test fun recentEventsKeepPersistedOrderWithExplicitCapAndLossCounters() {
        val a=PerformanceExportAccumulator()
        repeat(55) { i -> a.accept(event("slow_frame",i+1L,mapOf("screen" to "history_detail",
            "window" to "main","durationMs" to 55.0,"budgetMs" to 16.6))) }
        a.accept(event("gesture",56,mapOf("screen" to "history_detail","gestureDyDp" to -120)))
        val r=report(a);val recent=r.objectsAt("recentSevereEvents")
        assertEquals(50,recent.size);assertEquals(6L,recent.first()["seq"]);assertEquals(55L,recent.last()["seq"])
        assertEquals(5L,r.objectAt("limits")["severeEventsOmitted"])
        assertEquals(3L,r.objectAt("coverage")["diagnosticDroppedEvents"])
        assertEquals(1L,r.objectAt("coverage")["diagnosticWriteErrors"])
        assertEquals(1L,(r.objectAt("coverage")["eventCounts"] as Map<*,*>)["gesture"])
    }

    @Test fun boundedGroupsPreserveTotalsAndInvalidNumbersDoNotPolluteThem() {
        val a=PerformanceExportAccumulator(groupLimit=3)
        repeat(10) { i -> a.accept(event("frame_summary",i+1L,mapOf("screen" to "screen"+i,
            "window" to "main","frames" to 1,"overBudgetFrames" to -1,
            "totalDurationMs" to Double.NaN,"maxDurationMs" to Double.POSITIVE_INFINITY))) }
        val r=report(a);val groups=r.objectsAt("screens")
        assertEquals(3,groups.size);assertEquals(10L,groups.sumOf { it["frames"] as Long })
        assertEquals(8L,r.objectAt("limits")["summariesGroupedAsOther"])
        assertTrue(groups.all { it["overBudgetFrames"]==0L && it["maxDurationMs"]==null && it["totalDurationMs"]==0.0 })
    }

    @Test fun probeAndShowcaseAreExplicitAndWindowResourcesRemainAllowlisted() {
        val a=PerformanceExportAccumulator()
        a.accept(event("window_attached",1,mapOf("window" to "performance_probe","fontScale" to 1.5,
            "widthPx" to 1080,"heightPx" to 1920,"windowTitle" to "private-title")))
        a.accept(event("frame_summary",2,mapOf("screen" to "performance_probe","window" to "performance_probe","frames" to 1)))
        a.accept(event("resources",3,mapOf("screen" to "history_detail","javaHeapUsedBytes" to 1024,
            "powerSaveMode" to false,"processCpuMs" to 10,"lat" to 30.25)))
        val r=a.report(1,500,0,0,"cn.roadmeter.showcase")
        assertEquals(true,r["isShowcasePackage"]);assertEquals(true,r.objectsAt("screens").single()["syntheticProbe"])
        val window=r.objectsAt("windowConfigurations").single()["fields"] as Map<*,*>
        assertEquals(1.5,window["fontScale"]);assertFalse(window.containsKey("windowTitle"))
        val resource=(r["latestResources"] as Map<*,*>)["fields"] as Map<*,*>
        assertEquals(1024,resource["javaHeapUsedBytes"]);assertFalse(resource.containsKey("lat"))
    }

    @Test fun oldOrDamagedLogsDoNotClaimThatZeroFramesProvesSmoothness() {
        val a=PerformanceExportAccumulator();a.unreadableLine();a.oversizedLine()
        val r=report(a)
        assertEquals(false,r["available"]);assertEquals(false,r["hasFrameSummaries"])
        assertTrue(r.objectsAt("screens").isEmpty());assertTrue(r.objectsAt("recentSevereEvents").isEmpty())
        assertEquals(1L,r.objectAt("coverage")["unreadableLogLines"])
        assertEquals(1L,r.objectAt("coverage")["oversizedLogLines"])
    }
}
