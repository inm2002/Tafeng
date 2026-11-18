package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class VoiceTelemetryTest {
    @Test fun accelerationMeasurementsKeepActualProviderAndRejectArbitraryStrings() {
        val numeric=mapOf("nnapiKernelCount" to 3L,"cpuKernelCount" to 12L,"cpuBenchmarkMs" to 1000L,
            "nnapiBenchmarkMs" to 700L,"profileValidationMs" to 220L,"hardwareAcceleratorCount" to 1L,"hardwareGpuCount" to 1L)
        val accepted=numeric+mapOf("executionProvider" to "nnapi","accelerationDecision" to "enabled")
        assertEquals(accepted,voiceMeasurementFields(accepted))
        assertEquals(emptyMap<String,Any?>(),voiceMeasurementFields(mapOf(
            "accelerationDecision" to "private/file/name.wav","nnapiKernelCount" to -1L,"hardwareName" to "device-private")))
        assertEquals(mapOf("accelerationDecision" to "probe_interrupted"),
            voiceMeasurementFields(mapOf("accelerationDecision" to "probe_interrupted")))
    }
    private class Sink:DiagnosticSink {
        val events=mutableListOf<Pair<String,Map<String,Any?>>>()
        override fun event(category:String,action:String,fields:Map<String,Any?>) {
            assertEquals("voice",category);events+=action to fields
        }
    }
    @Test fun synthesisAndPlaybackAreMeasuredSeparatelyAndTerminalIsIdempotent() {
        var now=1000L;var cpu=10L
        val sink=Sink()
        val trace=VoiceTrace(sink,{now},{mapOf("processCpuMs" to cpu)},"zipvoice","preview",28,"zipvoice-v1","妈妈的声音")
        trace.stage("load_start")
        now=1100;trace.stage("load_end")
        trace.stage("synthesis_start")
        now=1300;trace.stage("first_audio",mapOf("audioBytes" to 100,"text" to "秘密录音文字"))
        now=1600;trace.stage("synthesis_end",mapOf("audioDurationMs" to 2000.0))
        now=1650;trace.stage("play_start")
        now=3650;cpu=123;trace.finish("completed")
        trace.finish("cancelled");trace.stage("first_audio")
        val result=sink.events.last().second
        assertEquals(1,sink.events.count {it.first=="result"})
        assertEquals(100L,result["loadMs"])
        assertEquals(500L,result["synthesisMs"])
        assertEquals(300L,result["firstAudioMs"])
        assertEquals(650L,result["firstPlaybackMs"])
        assertEquals(2000L,result["playbackMs"])
        assertEquals(.25,result["realtimeFactor"])
        assertEquals(113L,result["appProcessCpuDeltaMs"])
        assertFalse(sink.events.toString().contains("妈妈"))
        assertFalse(sink.events.toString().contains("秘密"))
    }
    @Test fun missingSynthesisEndStaysUnknownForSystemSpeechAndUnsafeFieldsAreDropped() {
        var now=0L;val sink=Sink()
        val trace=VoiceTrace(sink,{now},{emptyMap()},"system","ride",20,null,"system.voice")
        trace.stage("synthesis_start")
        now=200;trace.stage("play_start")
        now=5000;trace.finish("failed","file/path/secret.wav")
        val result=sink.events.last().second
        assertNull(result["synthesisMs"])
        assertEquals("other",result["reason"])
        assertEquals(4800L,result["playbackMs"])
        assertEquals(emptyMap<String,Any?>(),voiceMeasurementFields(mapOf("audioDurationMs" to Double.NaN,
            "modelBytes" to -1,"filename" to "private.wav")))
    }
    @Test fun selectedNnapiAudioTimingOverridesFirstCpuProbeStagePair() {
        var now=0L;val sink=Sink()
        val trace=VoiceTrace(sink,{now},{emptyMap()},"custom","preview",30,"zipvoice",null)
        trace.stage("acceleration_probe")
        trace.stage("load_start")
        now=100;trace.stage("load_end");trace.stage("synthesis_start")
        now=1100;trace.stage("synthesis_end") // First probe run: CPU took 1000 ms.
        now=1200;trace.stage("synthesis_start")
        now=1600;trace.stage("synthesis_end") // Deduplicated stage, final NNAPI audio took 400 ms.
        trace.stage("first_audio",mapOf("childLoadMs" to 0L,"childSynthesisMs" to 400L,
            "audioDurationMs" to 2000L,"executionProvider" to "nnapi"))
        trace.finish("completed")
        val result=sink.events.last().second
        assertEquals(400L,result["synthesisMs"])
        assertEquals(.2,result["realtimeFactor"])
        assertEquals(0L,result["loadMs"])
        assertEquals("reused",result["modelState"])
        assertEquals("nnapi",result["executionProvider"])
        assertTrue(sink.events.any {it.first=="acceleration_probe"})
        val fallback=VoiceTrace(sink,{now},{emptyMap()},"custom","preview",30,"zipvoice",null)
        fallback.stage("acceleration_cpu_retry")
        assertEquals("acceleration_cpu_retry",sink.events.last().first)
    }
    @Test fun stoppedRequestRejectsLateCallbacks() {
        val sink=Sink();val trace=VoiceTrace(sink,{0L},{emptyMap()},"system","preview",0,null,null)
        trace.finish("cancelled","background")
        trace.stage("play_start");trace.finish("completed")
        assertEquals(listOf("request","result"),sink.events.map {it.first})
    }
    @Test fun reusedModelAndChildMetricsSurviveTerminalResultAndFallbackHasParentLink() {
        val sink=Sink()
        val parent="11111111-1111-1111-1111-111111111111"
        val trace=VoiceTrace(sink,{0L},{emptyMap()},"custom","ride",30,"zipvoice",null,parent)
        trace.stage("model_reused")
        trace.stage("first_audio",mapOf("childProcessCpuDeltaMs" to 1200L,"childPssKb" to 150000L,
            "childNativeHeapBytes" to 500000L,"childSynthesisMs" to 300L))
        trace.finish("completed")
        val result=sink.events.last().second
        assertEquals("reused",result["modelState"])
        assertEquals(0L,result["loadMs"])
        assertEquals(1200L,result["childProcessCpuDeltaMs"])
        assertEquals(150000L,result["childPssKb"])
        assertEquals(parent,result["parentRequestId"])
    }
}
