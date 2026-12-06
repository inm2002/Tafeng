package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class ReadoutTimingStatsTest {
    @Test fun estimateGenerationIsTimedSeparatelyAndAWindowIsOnlyCountedOnce() {
        val stats=ReadoutTimingStats()
        stats.draw("estimate3s",null,110,140,null,generated=100)
        stats.draw("estimate3s",null,115,145,null,generated=100)
        stats.draw("estimate30s",null,110,150,null,generated=100)
        stats.draw("estimate3s",145,148,153,null)
        stats.missing("estimate3s","estimate_window")
        stats.missing("estimate3s","vertical_accuracy_poor")
        val report=stats.summary()
        val metrics=report["drawTimings"] as Map<*,*>
        val short=metrics["estimate3s"] as Map<*,*>
        val duration=short["generateToDraw"] as Map<*,*>
        assertEquals(1,duration["count"])
        assertEquals(40L,duration["maxMs"])
        assertEquals(10L,(short["generateToPublish"] as Map<*,*>)["maxMs"])
        assertFalse("receiveToDraw" in short)
        assertTrue("estimate30s" in metrics)
        assertEquals(mapOf("estimate3s" to mapOf("estimate_window" to 1,"vertical_accuracy_poor" to 1)),report["missingSamples"])
    }
    @Test fun sensorStartsAndAppLatenciesRemainDistinctAndMissingReasonsAreCounted() {
        val stats=ReadoutTimingStats()
        stats.draw("speed",110,120,135,100)
        stats.draw("speed",110,120,190,100)
        stats.draw("speed",200,200,200,197)
        stats.draw("cadence",110,112,117,null)
        stats.missing("cadence","awaiting_crank_interval")
        stats.missing("cadence","awaiting_crank_interval")
        stats.missing("heart","before_recording_block")
        stats.missing("power","no_fresh_value")
        val report=stats.summary()
        val metrics=report["drawTimings"] as Map<*,*>
        val speeds=metrics["speed"] as Map<*,*>
        val display=speeds["receiveToDraw"] as Map<*,*>
        assertEquals(2,display["count"]);assertEquals(33L,display["p95UpperMs"])
        assertEquals(25L,display["maxMs"])
        assertTrue("fixToReceive" in speeds)
        assertFalse("fixToReceive" in (metrics["cadence"] as Map<*,*>))
        assertEquals(mapOf("cadence" to mapOf("awaiting_crank_interval" to 2),
            "heart" to mapOf("before_recording_block" to 1),"power" to mapOf("no_fresh_value" to 1)),report["missingSamples"])
    }
}
