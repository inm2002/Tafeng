package cn.roadmeter

import java.security.MessageDigest
import java.util.UUID

internal const val LEGACY_VOICE_RUNTIME_ID="sherpa-2.0.1-ort-1.28.0-mobile-r2-batched-v3"

/** Per-request, privacy-preserving timing. Playback time is never reported as synthesis time. */
internal class VoiceTrace internal constructor(
    private val sink:DiagnosticSink,
    private val clock:()->Long,
    private val resources:()->Map<String,Any?>,
    backend:String, source:String, characterCount:Int, modelId:String?, voiceId:String?, parentRequestId:String?=null
) {
    val requestId:String=UUID.randomUUID().toString()
    private val started=clock()
    private val stages=linkedMapOf<String,Long>()
    private val measurements=linkedMapOf<String,Any?>()
    private val base=mapOf("requestId" to requestId,"parentRequestId" to parentRequestId?.takeIf { VOICE_REQUEST_ID.matches(it) },"backend" to safeVoiceToken(backend),
        "source" to safeVoiceToken(source),"characterCount" to characterCount.coerceAtLeast(0),
        "modelId" to modelId?.let(::safeVoiceToken),"voiceHash" to voiceId?.let(::voiceIdentityHash))
    private val initial=if(sink.captureDetails) resources() else emptyMap()
    private var ended=false
    private var audioDurationMs:Double?=null
    init { sink.event("voice","request",base+mapOf("startedElapsedMs" to started)+initial) }

    @Synchronized fun stage(action:String, fields:Map<String,Any?> = emptyMap()) {
        if(ended || !sink.captureDetails || action !in STAGES || action in stages)return
        val now=clock();stages[action]=now
        val safe=voiceMeasurementFields(fields)
        measurements.putAll(safe)
        (safe["audioDurationMs"] as? Number)?.toDouble()?.let { audioDurationMs=it }
        sink.event("voice",action,base+mapOf("requestAgeMs" to (now-started).coerceAtLeast(0))+safe)
    }

    @Synchronized fun finish(outcome:String, reason:String?=null) {
        if(ended)return
        ended=true
        val now=clock()
        val outcomeFields=mapOf("outcome" to (outcome.takeIf { it in OUTCOMES } ?: "failed"),
            "reason" to reason?.let { if(it in REASONS) safeVoiceToken(it) else "other" },
            "totalMs" to (now-started).coerceAtLeast(0))
        if(!sink.captureDetails) {
            sink.event("voice","result",base+outcomeFields)
            return
        }
        val end=resources()
        fun duration(from:String,to:String)=stages[from]?.let { a -> stages[to]?.let { b -> (b-a).coerceAtLeast(0) } }
        // A compatibility probe may run CPU and NNAPI before selecting the final audio. The
        // child's final result describes that selection; the first stage pair may describe CPU.
        val childLoad=(measurements["childLoadMs"] as? Number)?.toLong()
        val synthesis=(measurements["childSynthesisMs"] as? Number)?.toLong()
            ?: duration("synthesis_start","synthesis_end")
        val cpu0=initial["processCpuMs"] as? Long
        val cpu1=end["processCpuMs"] as? Long
        val fields=outcomeFields + mapOf<String,Any?>(
            "modelState" to when {childLoad!=null -> if(childLoad==0L) "reused" else "cold";
                "model_reused" in stages -> "reused";"load_start" in stages -> "cold";else -> "unknown"},
            "loadMs" to (childLoad ?: if("model_reused" in stages) 0L else duration("load_start","load_end")),"synthesisMs" to synthesis,
            "firstAudioMs" to stages["first_audio"]?.let { (it-started).coerceAtLeast(0) },
            "firstPlaybackMs" to stages["play_start"]?.let { (it-started).coerceAtLeast(0) },
            "playbackMs" to stages["play_start"]?.let { (now-it).coerceAtLeast(0) },
            "audioDurationMs" to audioDurationMs,
            "realtimeFactor" to audioDurationMs?.takeIf { it>0 }?.let { d -> synthesis?.div(d) },
            "appProcessCpuDeltaMs" to if(cpu0!=null && cpu1!=null) (cpu1-cpu0).coerceAtLeast(0) else null
        )
        sink.event("voice","result",base+measurements+fields+end)
    }

    companion object {
        private val STAGES=setOf("load_start","load_end","model_reused","synthesis_start","synthesis_end","first_audio","play_start",
            "acceleration_probe","acceleration_cpu_retry")
        private val OUTCOMES=setOf("completed","cancelled","failed","fallback")
        private val REASONS=setOf("user_stop","background","superseded","closed","timeout","engine_unavailable",
            "audio_focus_denied","model_unavailable","generation_failed","playback_failed","out_of_memory",
            "native_error","interrupted","configuration_changed","source_changed","pack_unsupported","pack_invalid","pack_missing",
            "pack_space","pack_busy","pack_duplicate","other")
    }
}

internal fun safeVoiceToken(value:String):String = value.takeIf { Regex("[A-Za-z0-9_.-]{1,80}").matches(it) } ?: "unknown"
internal val VOICE_REQUEST_ID=Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
internal fun voiceIdentityHash(value:String):String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
    .take(8).joinToString("") { "%02x".format(it.toInt() and 255) }

internal val voiceNumberKeys=setOf("characterCount","startedElapsedMs","requestAgeMs","sampleRateHz","channels","audioBytes",
    "audioDurationMs","referenceDurationMs","modelBytes","threads","steps","loadMs","synthesisMs","firstAudioMs",
    "firstPlaybackMs","playbackMs","totalMs","realtimeFactor","appProcessCpuDeltaMs","processCpuMs",
    "javaHeapUsedBytes","javaHeapMaxBytes","nativeHeapBytes","pssKb","thermalStatus","batteryPercent","batteryTemperatureC",
    "availableMemoryBytes","totalMemoryBytes","resourceSampleAgeMs","resourceSampleElapsedMs",
    "childProcessCpuMs","childProcessCpuDeltaMs","childNativeHeapBytes","childPssKb","childJavaHeapUsedBytes",
    "childLoadMs","childSynthesisMs","intervalMeters","clipCount","packBytes",
    "nnapiKernelCount","qnnKernelCount","webgpuKernelCount","cpuKernelCount","cpuBenchmarkMs",
    "requestedThreads","cpuSynthesisMs","cpu4BenchmarkMs","cpu4SynthesisMs","nnapiBenchmarkMs","webgpuBenchmarkMs","qnnBenchmarkMs","profileValidationMs",
    "hardwareAcceleratorCount","hardwareGpuCount","vulkanGpuAvailable","qnnHtpAvailable")
internal val voiceAccelerationDecisions=setOf("cpu_requested","nnapi_cached","qnn_cached","webgpu_cached","enabled","no_accelerator","no_hardware_nodes",
    "engine_unavailable","api_unavailable","insufficient_memory","no_nnapi_nodes","not_faster",
    "probe_failed","probe_interrupted","execution_timeout","not_tested","legacy_nnapi_skipped","cpu4_enabled","cpu4_cached","cpu4_deferred")
internal fun voiceMeasurementFields(fields:Map<String,Any?>):Map<String,Any?> = fields.filter { (key,value) ->
    (key in voiceNumberKeys && value is Number && value.toDouble().isFinite() &&
        (value.toDouble()>=0 || key=="batteryTemperatureC" && value.toDouble()>=-50)) ||
        (key=="executionProvider" && value in setOf("cpu","qnn","webgpu","nnapi")) ||
        (key=="executionMode" && value in setOf("cpu","cpu4","qnn","webgpu","nnapi","probe")) ||
        (key=="voiceRuntime" && value in setOf("ort_mobile_cpu","ort_mobile_ep")) ||
        (key=="processAbi" && value in setOf("arm64-v8a","x86_64","unknown")) ||
        (key=="runtimeId" && value==LEGACY_VOICE_RUNTIME_ID) ||
        (key=="accelerationDecision" && value in voiceAccelerationDecisions)
}
