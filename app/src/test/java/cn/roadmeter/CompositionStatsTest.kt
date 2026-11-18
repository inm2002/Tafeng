package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class CompositionStatsTest {
    @Test fun elapsedCommitDurationsAreAggregatedAndDrainedWithoutPretendingToBeCpuTime() {
        val stats=CompositionStats()
        stats.record("home","home_calendar_week",4_000_000)
        stats.record("home","home_calendar_week",9_000_000)
        stats.record("home","home_calendar_week",-1)
        val row=stats.drain().single()
        assertEquals(2L,row["commits"]);assertEquals(13.0,row["compositionToCommitTotalMs"])
        assertEquals(9.0,row["compositionToCommitMaxMs"]);assertEquals(true,row["notCpuTime"])
        assertTrue(stats.drain().isEmpty())
    }
    @Test fun screenSectionKeysRemainSeparateAndOverflowIsBounded() {
        val stats=CompositionStats(3)
        stats.record("home","road_app",1)
        stats.record("history","road_app",2)
        repeat(100) {stats.record("screen$it","section$it",3)}
        val rows=stats.drain()
        assertEquals(3,rows.size);assertEquals(102L,rows.sumOf {it["commits"] as Long})
        assertEquals(100L,rows.single {it["screen"]=="other"}["commits"])
    }
    @Test fun concurrentRecordAndDrainDoNotLoseCommits() {
        val stats=CompositionStats()
        val threads=List(4) {Thread {repeat(2000){stats.record("home","week",1_000)}}}
        threads.forEach(Thread::start)
        var count=0L
        while(threads.any(Thread::isAlive))count+=stats.drain().sumOf {it["commits"] as Long}
        threads.forEach(Thread::join)
        count+=stats.drain().sumOf {it["commits"] as Long}
        assertEquals(8000L,count)
    }
    @Test fun exportAggregatesCompositionSeparatelyFromRenderedFrames() {
        val export=PerformanceExportAccumulator()
        repeat(2) {index->export.accept(PerformanceExportEvent("s",index.toLong(),1,1,"composition_summary",mapOf(
            "screen" to "home","section" to "home_calendar_week","commits" to 3L,
            "compositionToCommitTotalMs" to 12.0,"compositionToCommitMaxMs" to 7.0,"notCpuTime" to true)))}
        val report=export.report(1,100,0,0)
        val row=(report["compositionSections"] as List<*>).single() as Map<*,*>
        assertEquals(6L,row["commits"]);assertEquals(24.0,row["compositionToCommitTotalMs"])
        assertEquals(7.0,row["compositionToCommitMaxMs"]);assertEquals(true,row["notCpuTime"])
        assertTrue((report["screens"] as List<*>).isEmpty())
    }
    @Test fun interactionStacksRemainBoundedAndDoNotChangeExistingStallCounters() {
        val export=PerformanceExportAccumulator(recentLimit=2)
        repeat(4) {index->export.accept(PerformanceExportEvent("s",index.toLong(),1,1,"main_thread_sample",mapOf(
            "screen" to "home","sampleThresholdMs" to 80,"delayAtCaptureMs" to 82,
            "stack" to listOf("cn.roadmeter.Home.render(Home.kt:1)","unsafe arbitrary message"),"stackDepth" to 2)))}
        val report=export.report(1,100,0,0)
        assertTrue((report["recentSevereEvents"] as List<*>).isEmpty())
        val samples=report["recentInteractionSamples"] as List<*>
        assertEquals(2,samples.size)
        val fields=(samples.last() as Map<*,*>)["fields"] as Map<*,*>
        assertEquals(listOf("cn.roadmeter.Home.render(Home.kt:1)"),fields["stack"])
        assertEquals(4L,(report["limits"] as Map<*,*>)["interactionSamplesSeen"])
    }
}
