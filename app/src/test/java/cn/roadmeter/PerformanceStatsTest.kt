package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class PerformanceStatsTest {
    private val budget60=1_000_000_000L/60
    private val budget120=1_000_000_000L/120
    private fun Map<String,Any?>.count(key:String)=(getValue(key) as Number).toLong()
    private fun Map<String,Any?>.number(key:String)=(getValue(key) as Number).toDouble()

    @Test fun firstDrawAndInvalidFramesDoNotEnterRenderedFrameDistribution() {
        val stats=PerformanceStats()
        assertFalse(stats.hasData())
        val empty=stats.fields()
        assertNull(empty["p50MsUpper"])
        assertNull(empty["minBudgetMs"])
        stats.add(900_000_000,budget60,true,0,true)
        stats.add(-1,budget60,false,0,false)
        stats.add(20_000_000,0,false,0,false)
        stats.add(20_000_000,-1,false,0,true)
        val excluded=stats.fields()
        assertTrue(stats.hasData())
        assertEquals(0L,excluded.count("frames"))
        assertEquals(1L,excluded.count("firstDrawFrames"))
        assertEquals(3L,excluded.count("invalidFrames"))
        assertEquals(0L,excluded.count("overBudgetFrames"))
        assertEquals(0L,excluded.count("deadlineFrames"))
        assertEquals(0L,excluded.count("fallbackBudgetFrames"))
        assertNull(excluded["p95MsUpper"])
        assertNull(excluded["maxBudgetMs"])
        assertEquals(0.0,excluded.number("maxDurationMs"),0.0)
        stats.add(0,budget60,false,0,false)
        val valid=stats.fields()
        assertEquals(1L,valid.count("frames"))
        assertEquals(0.0,valid.number("p99MsUpper"),0.0)
        assertEquals(0.0,valid.number("totalDurationMs"),0.0)
    }

    @Test fun droppedCallbacksAreAccountedSeparatelyAndNeverBecomeSlowOrInventedFrames() {
        val stats=PerformanceStats()
        stats.add(1_000_000,budget60,false,7,false)
        stats.add(2_000_000,budget60,false,-8,false)
        stats.add(999_000_000,budget60,true,3,true)
        stats.add(-1,budget60,false,2,true)
        val result=stats.fields()
        assertEquals(12L,result.count("droppedReports"))
        assertEquals(2L,result.count("frames"))
        assertEquals(0L,result.count("overBudgetFrames"))
        assertEquals(0L,result.count("over50msFrames"))
        assertEquals(2.0,result.number("maxDurationMs"),0.0)
        assertEquals(2.0,result.number("p95MsUpper"),0.0)
        assertEquals(3.0,result.number("totalDurationMs"),0.0)
    }

    @Test fun refreshRateBudgetsClassifyTheSameDurationDifferentlyAndIncludeTheDeadlineBoundary() {
        val sixty=PerformanceStats()
        val oneTwenty=PerformanceStats()
        sixty.add(10_000_000,budget60,false,0,false)
        oneTwenty.add(10_000_000,budget120,false,0,false)
        assertEquals(0L,sixty.fields().count("overBudgetFrames"))
        assertEquals(1L,oneTwenty.fields().count("overBudgetFrames"))
        for(budget in listOf(budget60,budget120)) {
            val boundary=PerformanceStats()
            boundary.add(budget-1,budget,false,0,false)
            boundary.add(budget,budget,false,0,false)
            boundary.add(budget+1,budget,false,0,false)
            assertEquals(2L,boundary.fields().count("overBudgetFrames"))
        }
    }

    @Test fun apiDeadlineAndRefreshFallbackCountsDescribeOnlyValidRenderedFrames() {
        val stats=PerformanceStats()
        stats.add(6_000_000,8_000_000,false,0,true)
        stats.add(6_000_000,budget60,false,0,false)
        stats.add(6_000_000,budget120,false,0,false)
        stats.add(-1,9_000_000,false,0,true)
        stats.add(800_000_000,4_000_000,true,0,true)
        val result=stats.fields()
        assertEquals(3L,result.count("frames"))
        assertEquals(1L,result.count("deadlineFrames"))
        assertEquals(2L,result.count("fallbackBudgetFrames"))
        assertEquals(result.count("frames"),result.count("deadlineFrames")+result.count("fallbackBudgetFrames"))
        assertEquals(8.0,result.number("minBudgetMs"),0.0)
        assertEquals(budget60/1_000_000.0,result.number("maxBudgetMs"),0.0)
    }

    @Test fun slowFrameThresholdsAreInclusiveAndNested() {
        val stats=PerformanceStats()
        listOf(49_999_999L,50_000_000L,99_999_999L,100_000_000L,699_999_999L,700_000_000L)
            .forEach { stats.add(it,budget60,false,0,false) }
        val result=stats.fields()
        assertEquals(6L,result.count("frames"))
        assertEquals(5L,result.count("over50msFrames"))
        assertEquals(3L,result.count("over100msFrames"))
        assertEquals(1L,result.count("over700msFrames"))
        assertEquals(700.0,result.number("maxDurationMs"),0.0)
    }

    @Test fun percentilesUseOneMillisecondUpperBoundsAndNearestRank() {
        val stats=PerformanceStats()
        repeat(50) { stats.add(1,budget60,false,0,false) }
        repeat(45) { stats.add(1_000_001,budget60,false,0,false) }
        repeat(4) { stats.add(2_000_001,budget60,false,0,false) }
        stats.add(5_000_000,budget60,false,0,false)
        val result=stats.fields()
        assertEquals(100L,result.count("frames"))
        assertEquals(1.0,result.number("p50MsUpper"),0.0)
        assertEquals(2.0,result.number("p95MsUpper"),0.0)
        assertEquals(3.0,result.number("p99MsUpper"),0.0)
        assertEquals(5.0,result.number("maxDurationMs"),0.0)
        val exact=PerformanceStats()
        exact.add(1_000_000,budget60,false,0,false)
        assertEquals(1.0,exact.fields().number("p95MsUpper"),0.0)
    }

    @Test fun overflowBucketRemainsAnHonestUpperBoundWithoutClampingLongStallsToOneSecond() {
        val exact=PerformanceStats()
        exact.add(1_000_000_000,budget60,false,0,false)
        assertEquals(1000.0,exact.fields().number("p50MsUpper"),0.0)
        val overflow=PerformanceStats()
        listOf(1_000_000_001L,1_500_000_000L,3_100_000_000L)
            .forEach { overflow.add(it,budget60,false,0,false) }
        val result=overflow.fields()
        // The overflow bin cannot recover its internal order: use the measured maximum as the upper bound.
        assertEquals(3100.0,result.number("p50MsUpper"),0.0)
        assertEquals(3100.0,result.number("p99MsUpper"),0.0)
        assertEquals(3100.0,result.number("maxDurationMs"),0.0)
        val extreme=PerformanceStats()
        extreme.add(Long.MAX_VALUE,budget60,false,0,false)
        assertEquals(Long.MAX_VALUE/1_000_000.0,extreme.fields().number("p95MsUpper"),0.0)
        assertTrue(extreme.fields().number("totalDurationMs").isFinite())
    }

    @Test fun allTwentyFourSummaryFieldsIncludingTheFinalReasonSurviveTheRealRecorderExport() {
        val stats=PerformanceStats()
        stats.add(70_000_000,budget60,false,2,false)
        stats.suppressedSlowEvents=9
        // Same envelope order as PerformanceMonitor: page (3), stats (18), window metadata (3).
        val fields=linkedMapOf<String,Any?>("screen" to "history_detail","state" to "idle","viewedRideId" to 42L)
        fields.putAll(stats.fields())
        fields.putAll(linkedMapOf("window" to "main","startElapsedMs" to 1234L,"reason" to "unit-test-export"))
        assertEquals(24,fields.size)
        assertEquals("reason",fields.keys.last())
        val root=Files.createTempDirectory("roadmeter-performance-test-").toFile()
        try {
            DiagnosticRecorder(File(root,"logs"),{1_700_000_000_000L},{1235L}).use { recorder ->
                for(detailed in listOf(true,false)) {
                    recorder.detailed=detailed
                    recorder.event("performance","frame_summary",fields+mapOf("outsideFieldBudget" to "must-not-be-written"))
                }
                val snapshot=recorder.snapshot(File(root,"export"))
                val lines=snapshot.files.flatMap { it.readLines() }.filter { it.isNotBlank() }
                assertEquals(2,lines.size)
                for(line in lines) {
                    fields.forEach { (key,value) ->
                        assertTrue("Lost performance field $key",line.contains(diagnosticJson(key)+":"+diagnosticJson(value)))
                    }
                    assertFalse(line.contains("outsideFieldBudget"))
                    assertFalse(line.contains("[truncated]"))
                }
            }
        } finally { root.deleteRecursively() }
    }
}
