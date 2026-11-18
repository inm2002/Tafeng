package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class VoicePerformanceExportTest {
    private val id="11111111-1111-1111-1111-111111111111"
    @Test fun reportRetainsBoundedEventsAndComputesPercentilesFromIndividualResults() {
        val accumulator=VoiceExportAccumulator(recentLimit=3,resultLimit=2)
        (1..4).forEach { n -> accumulator.accept(VoiceExportEvent(id,n.toLong(),100L,n.toLong(),"result",
            mapOf("requestId" to id,"backend" to "zipvoice","source" to "preview","outcome" to "completed",
                "firstPlaybackMs" to n*100,"synthesisMs" to n*50))) }
        val report=accumulator.report(1,1000,2,0)
        assertEquals(4L,report["totalResultCount"])
        assertEquals(3,report["retainedEventCount"])
        assertEquals(2L,report["omittedResultCount"])
        val group=(report["statisticsOfRetainedResults"] as Map<*,*>).values.single() as Map<*,*>
        val timings=group["timings"] as Map<*,*>
        val first=timings["firstPlaybackMs"] as Map<*,*>
        assertEquals(300.0,first["p50"])
        assertEquals(400.0,first["p95"])
        assertEquals(2L,report["diagnosticDroppedEvents"])
    }
    @Test fun comparisonSeparatesSessionsAndStepCounts() {
        val accumulator=VoiceExportAccumulator()
        val base=mapOf("backend" to "custom","source" to "creation_trial","modelState" to "cold","threads" to 2)
        for(steps in listOf(4,8)) {
            accumulator.accept(VoiceExportEvent(id,1,1,1,"result",base+("steps" to steps),"0.17.2"))
        }
        accumulator.accept(VoiceExportEvent("22222222-2222-2222-2222-222222222222",1,1,1,"result",base+("steps" to 8),"0.17.1"))
        val groups=accumulator.report(1,100,0,0)["statisticsOfRetainedResults"] as Map<*,*>
        assertEquals(3,groups.size)
    }

    @Test fun referenceDataAndExceptionsCannotLeakThroughSummary() {
        val accumulator=VoiceExportAccumulator()
        accumulator.accept(VoiceExportEvent(id,1,1,1,"request",mapOf("requestId" to id,"backend" to "system",
            "referenceText" to "private reference","text" to "private spoken","voiceName" to "private name",
            "filename" to "private.wav","error" to "private error","characterCount" to 30,"audioBytes" to Double.NaN)))
        accumulator.accept(VoiceExportEvent(id,2,2,2,"unrecognized",emptyMap()))
        val report=accumulator.report(1,500,0,0)
        assertEquals(1L,report["voiceEventCount"])
        assertFalse(report.toString().contains("private"))
        assertFalse(report.toString().contains("NaN"))
    }
    @Test fun probeAndFinalInferenceCanBeMatchedOnTheirActualAbi() {
        val accumulator=VoiceExportAccumulator()
        accumulator.accept(VoiceExportEvent(id,1,1,1,"generation_config",mapOf("requestId" to id,"executionMode" to "probe")))
        accumulator.accept(VoiceExportEvent(id,2,2,2,"result",mapOf("requestId" to id,"executionProvider" to "cpu",
            "processAbi" to "arm64-v8a","voiceRuntime" to "ort_mobile_cpu","runtimeId" to LEGACY_VOICE_RUNTIME_ID)))
        val events=accumulator.report(1,200,0,0)["recentEvents"] as List<*>
        val config=(events[0] as Map<*,*>)["fields"] as Map<*,*>
        val result=(events[1] as Map<*,*>)["fields"] as Map<*,*>
        assertEquals("probe",config["executionMode"])
        assertEquals(config["requestId"],result["requestId"])
        assertEquals("arm64-v8a",result["processAbi"])
        assertEquals(LEGACY_VOICE_RUNTIME_ID,result["runtimeId"])
    }
    @Test fun exportKeepsChildCostFallbackLinkAndBusySkipWithoutAudioOrText() {
        val accumulator=VoiceExportAccumulator()
        accumulator.accept(VoiceExportEvent(id,1,1,1,"result",mapOf("requestId" to id,
            "backend" to "custom","source" to "ride","modelState" to "cold","outcome" to "fallback","reason" to "timeout")))
        accumulator.accept(VoiceExportEvent(id,2,2,2,"request",mapOf("requestId" to id,
            "parentRequestId" to id,"backend" to "system","source" to "ride")))
        accumulator.accept(VoiceExportEvent(id,3,3,3,"result",mapOf("requestId" to id,
            "backend" to "custom","source" to "ride","modelState" to "reused","outcome" to "completed",
            "childProcessCpuDeltaMs" to 1600L,"childPssKb" to 100000L,"childLoadMs" to 0L,"childSynthesisMs" to 600L)))
        accumulator.accept(VoiceExportEvent(id,4,4,4,"milestone_skipped_busy",mapOf("intervalMeters" to 100)))
        val report=accumulator.report(1,1000,0,0)
        assertEquals(1L,(report["eventCounts"] as Map<*,*>)["milestone_skipped_busy"])
        val recent=report["recentEvents"] as List<*>
        assertEquals(id,((recent[1] as Map<*,*>)["fields"] as Map<*,*>)["parentRequestId"])
        val child=(recent[2] as Map<*,*>)["fields"] as Map<*,*>
        assertEquals(1600L,child["childProcessCpuDeltaMs"])
        assertEquals(100000L,child["childPssKb"])
        assertEquals(2,(report["statisticsOfRetainedResults"] as Map<*,*>).size)
    }
}
