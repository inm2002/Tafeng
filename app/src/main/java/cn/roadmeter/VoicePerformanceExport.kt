package cn.roadmeter

import org.json.JSONObject
import java.util.ArrayDeque
import kotlin.math.ceil

internal data class VoiceExportEvent(val session:String,val sequence:Long?,val wallMs:Long?,val elapsedMs:Long?,
    val action:String,val fields:Map<String,Any?>,val version:String?=null)

/** Only measurements and non-content identifiers from the same exported log snapshot are retained. */
internal class VoiceExportAccumulator(private val recentLimit:Int=200,private val resultLimit:Int=100) {
    init { require(recentLimit in 1..200 && resultLimit in 1..100) }
    private val counts=linkedMapOf<String,Long>()
    private val recent=ArrayDeque<Map<String,Any?>>()
    private val results=ArrayDeque<Map<String,Any?>>()
    private var malformed=0L
    private var oversized=0L
    private var accepted=0L
    private var resultCount=0L
    fun unreadableLine() { malformed++ }
    fun oversizedLine() { oversized++ }
    fun accept(event:VoiceExportEvent) {
        if(event.action !in ACTIONS)return
        accepted++;counts[event.action]=(counts[event.action] ?: 0)+1
        val fields=linkedMapOf<String,Any?>().apply {
            putAll(voiceMeasurementFields(event.fields))
            put("requestId",event.fields["requestId"]?.toString()?.takeIf { UUID.matches(it) })
            put("parentRequestId",event.fields["parentRequestId"]?.toString()?.takeIf { UUID.matches(it) })
            put("backend",event.fields["backend"]?.toString()?.let(::safeVoiceToken) ?: "unknown")
            put("source",event.fields["source"]?.toString()?.let(::safeVoiceToken) ?: "unknown")
            put("modelId",event.fields["modelId"]?.toString()?.let(::safeVoiceToken))
            put("voiceHash",event.fields["voiceHash"]?.toString()?.takeIf { Regex("[0-9a-f]{16}").matches(it) })
            put("outcome",event.fields["outcome"]?.toString()?.takeIf { it in OUTCOMES })
            put("reason",event.fields["reason"]?.toString()?.let(::safeVoiceToken))
            put("modelState",event.fields["modelState"]?.toString()?.takeIf { it in setOf("cold","reused","unknown") })
        }
        val row=linkedMapOf<String,Any?>("session" to event.session.takeIf { UUID.matches(it) },
            "sequence" to event.sequence,"wallMs" to event.wallMs,"elapsedMs" to event.elapsedMs,
            "action" to event.action,"fields" to fields)
        if(recent.size==recentLimit)recent.removeFirst()
        recent.addLast(row)
        if(event.action=="result") {
            resultCount++
            if(results.size==resultLimit)results.removeFirst()
            results.addLast(fields+mapOf("session" to row["session"],"version" to event.version))
        }
    }
    fun report(logFiles:Int,logBytes:Long,dropped:Long,writeErrors:Long):Map<String,Any?> {
        val statistics=linkedMapOf<String,Any?>()
        val groups=results.toList().asReversed().groupBy {
            listOf(it["version"],it["session"],it["backend"],it["source"],it["modelId"],it["modelState"],
                it["steps"],it["executionProvider"],it["threads"]).joinToString("/") { key -> key?.toString() ?: "unknown" }
        }
        groups.entries.take(16).forEach { (key,items) ->
            statistics[key]=mapOf("retainedResultCount" to items.size,"configuration" to items.first().filterKeys {
                it in setOf("version","session","backend","source","modelId","modelState","steps","executionProvider","threads") },
                "outcomes" to items.groupingBy { it["outcome"] ?: "unknown" }.eachCount(),
                "timings" to METRICS.associateWith { metric ->
                    val values=items.mapNotNull { (it[metric] as? Number)?.toDouble() }.sorted()
                    mapOf("sampleCount" to values.size,"p50" to percentile(values,.50),"p95" to percentile(values,.95),
                        "max" to values.lastOrNull())
                })
        }
        return linkedMapOf("schema" to 1,"scope" to "same_exported_rolling_logs",
            "voiceEventCount" to accepted,"eventCounts" to counts.toMap(),"totalResultCount" to resultCount,
            "recentEventLimit" to recentLimit,"retainedEventCount" to recent.size,"omittedEventCount" to (accepted-recent.size),
            "resultSampleLimit" to resultLimit,"retainedResultCount" to results.size,
            "omittedResultCount" to (resultCount-results.size),"omittedStatisticsGroups" to (groups.size-16).coerceAtLeast(0),
            "statisticsOfRetainedResults" to statistics,"recentEvents" to recent.toList(),
            "logFiles" to logFiles,"logBytes" to logBytes,"diagnosticDroppedEvents" to dropped,"diagnosticWriteErrors" to writeErrors,
            "unreadableLines" to malformed,"oversizedLines" to oversized,
            "limits" to listOf("不包含参考录音、参考文字、播报正文、用户声线名称或音频文件。",
                "统计只覆盖本包保留的语音事件，不代表所有历史请求；分位数仅来自最近保留结果。",
                "loadMs为已标记加载阶段；synthesisMs为已标记生成阶段。播放时长不算作生成耗时。",
                "modelState分cold/reused/unknown；回退后的系统请求通过parentRequestId指向原自定义声音请求。milestone_skipped_busy表示忙时跳过新里程提示，不积压补播。",
                "firstAudioMs为收到首块音频；firstPlaybackMs为播放开始回调/提交时间，非麦克风实测扬声器发声。",
                "当前自定义声音返回完整片段，firstAudioMs包含整段生成与IPC读取，不代表模型流式首包延迟。",
                "0.17.1 起各后端 BenchmarkMs 包含冷加载与合成。生成会话的配置和回退事件可通过 requestId 与最终播放关联。",
                "Java/native内存只在请求起止取样，不是峰值。PSS/电池/温度来自异步低频快照，resourceSampleAgeMs给出样本年龄，可能缺测。",
                "appProcessCpuDeltaMs包含地图等主进程工作，不包括系统TTS或隔离推理进程；child前缀为推理进程单独返回的测量。",
                "childProcessCpuDeltaMs覆盖该次加载、生成及IPC音频文件写入；child内存为结果时快照，不是峰值。",
                "超时、取消或推理进程退出时可能无法取得child指标；缺失不等于0，也不据此推断低耗电。",
                "电池和温度为整机请求边界快照，不能用单次差值推断语音耗电；与ride/battery.csv及performance.json联合分析。",
                "没有result可能是仍在执行、进程被终止或日志淘汰/丢失，不能直接视为成功或失败。"))
    }
    companion object {
        const val MAX_LINE_CHARS=65_536
        private val UUID=Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
        private val ACTIONS=setOf("request","load_start","load_end","model_reused","synthesis_start","synthesis_end","first_audio","play_start","result","milestone_skipped_busy",
            "generation_config","acceleration_probe","acceleration_cpu_retry","acceleration_fallback")
        private val OUTCOMES=setOf("completed","cancelled","failed","fallback")
        private val METRICS=listOf("loadMs","synthesisMs","firstAudioMs","firstPlaybackMs","totalMs","realtimeFactor",
            "appProcessCpuDeltaMs","pssKb","nativeHeapBytes","childProcessCpuDeltaMs","childPssKb","childSynthesisMs")
        private fun percentile(sorted:List<Double>,quantile:Double):Double? =
            if(sorted.isEmpty())null else sorted[(ceil(sorted.size*quantile).toInt()-1).coerceAtLeast(0)]
    }
}

internal fun voicePerformanceJson(snapshot:DiagnosticSnapshot):JSONObject {
    val result=VoiceExportAccumulator()
    val versions=mutableMapOf<String,String>()
    snapshot.files.forEach { file -> file.useLines { lines -> lines.forEach line@{ line ->
        if(line.isBlank())return@line
        if(line.length>VoiceExportAccumulator.MAX_LINE_CHARS) { result.oversizedLine();return@line }
        try {
            val event=JSONObject(line)
            if(event.optString("category")=="diagnostics" && event.optString("action")=="session_start") {
                val version=event.optJSONObject("fields")?.optString("versionName").orEmpty()
                if(version.matches(Regex("[0-9A-Za-z.+_-]{1,40}")))versions[event.optString("session")]=version
                return@line
            }
            if(event.optString("category")!="voice")return@line
            val json=event.optJSONObject("fields") ?: JSONObject()
            val fields=json.keys().asSequence().associateWith { key ->
                when(val value=json.opt(key)) { is Number,is String,is Boolean -> value; else -> null }
            }
            fun number(key:String)=(event.opt(key) as? Number)?.toLong()
            result.accept(VoiceExportEvent(event.optString("session"),number("seq"),number("wallMs"),number("elapsedMs"),
                event.optString("action"),fields,versions[event.optString("session")]))
        } catch(_:org.json.JSONException) { result.unreadableLine() }
    } } }
    return jsonObject(result.report(snapshot.files.size,snapshot.files.sumOf { it.length() },snapshot.info.dropped,snapshot.info.writeErrors))
}
