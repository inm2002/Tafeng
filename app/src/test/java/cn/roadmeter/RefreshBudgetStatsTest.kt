package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class RefreshBudgetStatsTest {
    @Test fun sameDurationUsesEachFramesDisplayRateAndPreservesSystemBudgetSeparation() {
        val stats=RefreshBudgetStats()
        stats.add(12_000_000L,60.0,false,0)
        stats.add(12_000_000L,120.0,false,0)
        stats.add(20_000_000L,120.0,false,0)
        val f=stats.fields()
        assertEquals(3L,f["observedFrames"])
        assertEquals(2L,f["overRefreshBudgetFrames"])
        assertEquals(3L,f["refreshPeriodsExceeded"])
        assertEquals(60.0,f["minRefreshHz"]);assertEquals(120.0,f["maxRefreshHz"])
        assertEquals(true,f["notActualDroppedFrames"])
        assertFalse(f.containsKey("overBudgetFrames"));assertFalse(f.containsKey("fps"))
    }
    @Test fun firstDrawInvalidMetricsAndReportLossAreNotCountedAsSlowFrames() {
        val stats=RefreshBudgetStats()
        stats.add(800_000_000,120.0,true,7)
        stats.add(-1,120.0,false,2)
        stats.add(20_000_000,null,false,1)
        stats.add(20_000_000,Double.NaN,false,0)
        stats.add(20_000_000,0.0,false,-5)
        val f=stats.fields()
        assertEquals(0L,f["observedFrames"]);assertEquals(1L,f["firstDrawFrames"])
        assertEquals(4L,f["invalidFrames"]);assertEquals(10L,f["droppedReports"])
        assertEquals(0L,f["overRefreshBudgetFrames"]);assertEquals(0L,f["refreshPeriodsExceeded"])
        assertNull(f["minRefreshHz"]);assertNull(f["maxRefreshHz"])
        assertTrue(stats.hasData())
    }
    @Test fun exactBudgetIsNotOverAndZeroOrIdleDoesNotInventMissedFrames() {
        val stats=RefreshBudgetStats()
        assertFalse(stats.hasData())
        stats.add(0,100.0,false,0)
        stats.add(10_000_000,100.0,false,0)
        stats.add(10_000_001,100.0,false,0)
        stats.add(20_000_000,100.0,false,0)
        val f=stats.fields()
        assertEquals(4L,f["observedFrames"]);assertEquals(2L,f["overRefreshBudgetFrames"])
        assertEquals(2L,f["refreshPeriodsExceeded"])
    }
    @Test fun extremeDurationsSaturateInsteadOfWrappingToNegativeCounts() {
        val stats=RefreshBudgetStats()
        repeat(2) {stats.add(Long.MAX_VALUE,1_000_000_000.0,false,0)}
        assertEquals(Long.MAX_VALUE,stats.fields()["refreshPeriodsExceeded"])
    }
    @Test fun exportKeepsRefreshProxyApartFromDeadlineAndBoundedAcrossScreens() {
        val export=PerformanceExportAccumulator(groupLimit=3)
        fun event(seq:Long,screen:String,stats:RefreshBudgetStats)=PerformanceExportEvent("s",seq,seq,seq,
            "refresh_budget_summary",stats.fields()+mapOf("screen" to screen,"window" to "main"))
        val first=RefreshBudgetStats().apply {add(12_000_000,60.0,false,0)}
        val second=RefreshBudgetStats().apply {add(12_000_000,120.0,false,1)}
        export.accept(event(1,"home",first));export.accept(event(2,"home",second))
        repeat(5) {export.accept(event(3L+it,"screen$it",second))}
        val report=export.report(1,100,0,0)
        val groups=(report["refreshBudgetScreens"] as List<*>).map {it as Map<*,*>}
        assertEquals(3,groups.size)
        val home=groups.first {it["screen"]=="home"}
        assertEquals(2L,home["observedFrames"]);assertEquals(1L,home["overRefreshBudgetFrames"])
        assertEquals(60.0,home["minRefreshHz"]);assertEquals(120.0,home["maxRefreshHz"])
        assertEquals(7L,groups.sumOf {it["observedFrames"] as Long})
        assertEquals(6L,groups.sumOf {it["refreshPeriodsExceeded"] as Long})
        assertTrue((report["screens"] as List<*>).isEmpty())
        assertEquals(false,report["hasFrameSummaries"])
        assertEquals(4L,(report["limits"] as Map<*,*>)["refreshSummariesGroupedAsOther"])
    }
}
