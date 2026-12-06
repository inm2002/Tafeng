package cn.roadmeter

import java.util.ArrayDeque

/** A bounded, allowlisted projection of the same immutable logs included in the ZIP.
 * No Android/JSON dependency: aggregation and privacy rules are exercised on the JVM. */
internal data class PerformanceExportEvent(
    val session: String, val sequence: Long?, val wallMs: Long?, val elapsedMs: Long?,
    val action: String, val fields: Map<String, Any?>
)

internal class PerformanceExportAccumulator(
    private val recentLimit: Int = 50, private val groupLimit: Int = 64
) {
    init { require(recentLimit in 1..50 && groupLimit in 2..64) }
    companion object {
        const val MAX_STACK = 16
        const val MAX_LINE_CHARS = 65_536
        private val actions = setOf("frame_summary", "slow_frame", "main_thread_stall", "main_thread_delay",
            "resources", "monitor_started", "monitor_stopped", "window_attached", "window_detached",
            "window_unavailable", "flush_timeout", "gesture", "refresh_budget_summary",
            "composition_summary", "home_scroll", "main_thread_sample")
        private val windowLabels = setOf("main", "route_replay", "route_map", "performance_probe",
            "gnss", "weather", "diagnostics", "maps", "panel", "comparison_chart")
        private val severeActions = setOf("slow_frame", "main_thread_stall", "main_thread_delay")
        private val countKeys = listOf("frames", "firstDrawFrames", "invalidFrames", "droppedReports",
            "overBudgetFrames", "over50msFrames", "over100msFrames", "over700msFrames", "deadlineFrames",
            "fallbackBudgetFrames", "suppressedSlowEvents")
        private val severeNumbers = setOf("viewedRideId", "durationMs", "budgetMs", "refreshHz", "unknownDelayMs",
            "inputMs", "animationMs", "layoutMs", "drawMs", "syncMs", "commandMs", "swapMs", "gpuMs",
            "delayMs", "delayAtCaptureMs", "probeUptimeMs", "probeWallMs", "stackDepth", "sampleThresholdMs")
        private val resourceNumbers = setOf("viewedRideId", "intervalUptimeMs", "processCpuMs",
            "javaHeapUsedBytes", "javaHeapMaxBytes", "nativeHeapBytes", "thermalStatus")
        private val token = Regex("[A-Za-z][A-Za-z0-9_.-]{0,63}")
        // StackTraceElement locations only. Never retain arbitrary exception/Runnable/view text.
        private val stackLocation = Regex("[A-Za-z_$][A-Za-z0-9_.$<>/]*\\.[A-Za-z_$<>][A-Za-z0-9_$<>]*\\((?:[A-Za-z0-9_.$ -]+(?::[0-9]+)?|Native Method|Unknown Source)\\)")
        private fun count(value: Any?): Long? = (value as? Number)?.toDouble()
            ?.takeIf { it.isFinite() && it >= 0 && it % 1.0 == 0.0 }?.toLong()
        private fun number(value: Any?): Double? = (value as? Number)?.toDouble()?.takeIf { it.isFinite() && it >= 0 }
        private fun add(left: Long, right: Long) = if (Long.MAX_VALUE - left < right) Long.MAX_VALUE else left + right
        private fun label(value: Any?, fallback: String = "unknown"): String = (value as? String)
            ?.takeIf { token.matches(it) } ?: fallback
    }

    private class Group(val screen: String, val window: String) {
        var summaries = 0L
        val counts = countKeys.associateWith { 0L }.toMutableMap()
        var totalMs = 0.0
        var maximumMs: Double? = null
        var minimumBudgetMs: Double? = null
        var maximumBudgetMs: Double? = null
        fun accept(fields: Map<String, Any?>) {
            summaries = add(summaries, 1)
            countKeys.forEach { key -> count(fields[key])?.let { counts[key] = add(counts.getValue(key), it) } }
            number(fields["totalDurationMs"])?.let { totalMs = (totalMs + it).coerceAtMost(Double.MAX_VALUE) }
            number(fields["maxDurationMs"])?.let { maximumMs = maxOf(maximumMs ?: it, it) }
            number(fields["minBudgetMs"])?.takeIf { it > 0 }?.let { minimumBudgetMs = minOf(minimumBudgetMs ?: it, it) }
            number(fields["maxBudgetMs"])?.takeIf { it > 0 }?.let { maximumBudgetMs = maxOf(maximumBudgetMs ?: it, it) }
        }
        fun fields(): Map<String, Any?> = linkedMapOf<String, Any?>("screen" to screen, "window" to window,
            "summaryCount" to summaries, "syntheticProbe" to (screen == "performance_probe" || window == "performance_probe")).apply {
            putAll(counts);put("totalDurationMs", totalMs);put("maxDurationMs", maximumMs)
            put("minBudgetMs", minimumBudgetMs);put("maxBudgetMs", maximumBudgetMs)
        }
    }
    private val counts = linkedMapOf<String, Long>()
    private val groups = linkedMapOf<Pair<String, String>, Group>()
    private class RefreshGroup(val screen:String,val window:String) {
        private var summaries=0L
        private val counts=listOf("observedFrames","firstDrawFrames","invalidFrames","droppedReports",
            "overRefreshBudgetFrames","refreshPeriodsExceeded").associateWith {0L}.toMutableMap()
        private var minimumHz:Double?=null
        private var maximumHz:Double?=null
        fun accept(fields:Map<String,Any?>) {
            summaries=add(summaries,1)
            counts.keys.toList().forEach {key -> count(fields[key])?.let {counts[key]=add(counts.getValue(key),it)}}
            number(fields["minRefreshHz"])?.takeIf {it>0}?.let {minimumHz=minOf(minimumHz ?: it,it)}
            number(fields["maxRefreshHz"])?.takeIf {it>0}?.let {maximumHz=maxOf(maximumHz ?: it,it)}
        }
        fun fields()=linkedMapOf<String,Any?>("screen" to screen,"window" to window,
            "summaryCount" to summaries,"source" to "display_refresh_estimate","notActualDroppedFrames" to true,
            "syntheticProbe" to (screen=="performance_probe" || window=="performance_probe")).apply {
                putAll(counts);put("minRefreshHz",minimumHz);put("maxRefreshHz",maximumHz)
            }
    }
    private val refreshGroups=linkedMapOf<Pair<String,String>,RefreshGroup>()
    private class CompositionGroup(val screen:String,val section:String) {
        var summaries=0L;var commits=0L;var total=0.0;var maximum=0.0
        fun accept(fields:Map<String,Any?>) {
            summaries=add(summaries,1);commits=add(commits,count(fields["commits"]) ?: 0)
            number(fields["compositionToCommitTotalMs"])?.let {total=(total+it).coerceAtMost(Double.MAX_VALUE)}
            number(fields["compositionToCommitMaxMs"])?.let {maximum=maxOf(maximum,it)}
        }
        fun fields()=mapOf("screen" to screen,"section" to section,"summaryCount" to summaries,"commits" to commits,
            "compositionToCommitTotalMs" to total,"compositionToCommitMaxMs" to maximum,"notCpuTime" to true)
    }
    private val compositionGroups=linkedMapOf<Pair<String,String>,CompositionGroup>()
    private val interactionSamples=ArrayDeque<Map<String,Any?>>()
    private var interactionSampleCount=0L
    private var omittedRefreshGroups=0L
    private val recent = ArrayDeque<Map<String, Any?>>()
    private var severeCount = 0L
    private var omittedGroups = 0L
    private var stackLinesOmitted = 0L
    private var first: Map<String, Any?>? = null
    private var last: Map<String, Any?>? = null
    private var lastResources: Map<String, Any?>? = null
    private var lastMonitorConfig: Map<String, Any?>? = null
    private val windowConfigurations = linkedMapOf<String, Map<String, Any?>>()
    var unreadableLogLines = 0L
        private set
    var oversizedLogLines = 0L
        private set
    fun unreadableLine() { unreadableLogLines++ }
    fun oversizedLine() { oversizedLogLines++ }

    private fun envelope(event: PerformanceExportEvent) = linkedMapOf<String, Any?>(
        "session" to event.session.takeIf { it.length <= 80 && it.all { c -> c.isLetterOrDigit() || c == '-' || c == '_' } },
        "seq" to event.sequence, "wallMs" to event.wallMs, "elapsedMs" to event.elapsedMs, "action" to event.action)

    fun accept(event: PerformanceExportEvent) {
        if (event.action !in actions) return
        counts[event.action] = add(counts[event.action] ?: 0, 1)
        val timing = envelope(event)
        if (first == null) first = timing
        last = timing
        val screen = label(event.fields["screen"])
        val window = (event.fields["window"] as? String)?.takeIf { it in windowLabels } ?: "unknown"
        if (event.action == "window_attached" && window != "unknown") {
            val metrics = linkedMapOf<String, Any?>("window" to window)
            listOf("widthPx", "heightPx", "density", "fontScale", "refreshHz").forEach { key ->
                event.fields[key]?.takeIf { number(it) != null }?.let { metrics[key] = it }
            }
            windowConfigurations[window] = timing + ("fields" to metrics)
        }
        if (event.action == "monitor_started") {
            lastMonitorConfig = listOf("frameSummaryMs", "heartbeatMs", "stallThresholdMs").mapNotNull { key ->
                event.fields[key]?.takeIf { number(it) != null }?.let { key to it }
            }.toMap()
        }
        if (event.action == "frame_summary") {
            var key = screen to window
            if (key !in groups && groups.size >= groupLimit - 1) {
                key = "other_screens" to "unknown";omittedGroups++
            }
            groups.getOrPut(key) { Group(key.first, key.second) }.accept(event.fields)
        }
        if(event.action=="refresh_budget_summary" && event.fields["source"]=="display_refresh_estimate") {
            var key=screen to window
            if(key !in refreshGroups && refreshGroups.size>=groupLimit-1) {
                key="other_screens" to "unknown";omittedRefreshGroups++
            }
            refreshGroups.getOrPut(key) {RefreshGroup(key.first,key.second)}.accept(event.fields)
        }
        if(event.action=="composition_summary") {
            var key=screen to label(event.fields["section"])
            if(key !in compositionGroups && compositionGroups.size>=groupLimit-1)key="other_screens" to "other"
            compositionGroups.getOrPut(key) {CompositionGroup(key.first,key.second)}.accept(event.fields)
        }
        if (event.action in severeActions || event.action == "resources" || event.action=="main_thread_sample") {
            val safe = linkedMapOf<String, Any?>("screen" to screen, "window" to window,
                "syntheticProbe" to (screen == "performance_probe" || window == "performance_probe"),
                "state" to (event.fields["state"] as? String)?.takeIf { it in setOf("idle", "recording", "paused", "autoPaused", "interrupted", "saved") })
            val allowed = if (event.action == "resources") resourceNumbers else severeNumbers
            allowed.forEach { key ->
                val value = event.fields[key]
                if (number(value) != null) safe[key] = value
            }
            (event.fields["budgetSource"] as? String)?.takeIf { it in setOf("deadline", "refresh_estimate") }?.let { safe["budgetSource"] = it }
            if (event.action == "resources") (event.fields["powerSaveMode"] as? Boolean)?.let { safe["powerSaveMode"] = it }
            if (event.action == "main_thread_stall" || event.action=="main_thread_sample") {
                val original = (event.fields["stack"] as? List<*>)?.filterIsInstance<String>().orEmpty()
                val stack = original.filter { it.length <= 240 && stackLocation.matches(it) }.take(MAX_STACK)
                val declared = count(event.fields["stackDepth"]) ?: original.size.toLong()
                val omitted = (maxOf(declared, original.size.toLong()) - stack.size).coerceAtLeast(0)
                stackLinesOmitted = add(stackLinesOmitted, omitted)
                safe["stack"] = stack
                safe["stackTruncated"] = event.fields["stackTruncated"] == true || omitted > 0
            }
            val item = timing + ("fields" to safe)
            if (event.action == "resources") lastResources = item
            else if(event.action=="main_thread_sample") {
                interactionSampleCount=add(interactionSampleCount,1)
                if(interactionSamples.size>=recentLimit)interactionSamples.removeFirst()
                interactionSamples.addLast(item)
            }
            else {
                severeCount = add(severeCount, 1)
                if (recent.size >= recentLimit) recent.removeFirst()
                recent.addLast(item)
            }
        }
    }

    fun report(sourceFiles: Int, sourceBytes: Long, diagnosticDropped: Long, diagnosticWriteErrors: Long,
               packageName: String = "cn.roadmeter"): Map<String, Any?> = linkedMapOf(
        "format" to "roadmeter-performance", "schema" to 1, "available" to counts.isNotEmpty(),
        "packageName" to packageName.takeIf { it in setOf("cn.roadmeter", "cn.roadmeter.showcase") },
        "isShowcasePackage" to (packageName == "cn.roadmeter.showcase"),
        "hasFrameSummaries" to ((counts["frame_summary"] ?: 0) > 0),
        "method" to mapOf("source" to "immutable_diagnostic_log_snapshot", "ordering" to "persisted_log_order",
            "frameMetric" to "FrameMetrics.TOTAL_DURATION", "durationStatsExcludeFirstDrawAndInvalidFrames" to true,
            "budget" to "API 31+ DEADLINE when available; otherwise display refresh estimate",
            "refreshBudget" to "Independent TOTAL_DURATION/display refresh proxy; strictly over one period; ceil(duration/period)-1 excess periods; refresh rate sampled at most once per second",
            "composition" to "Committed section counts and elapsed entry-to-SideEffect latency; includes nested work and scheduling, not CPU time; summaries every 10 seconds",
            "interactionSamples" to "Existing 1s heartbeat, sample if unacknowledged at 80ms after recent touch/scroll, at most one stack per 5 seconds; independent of 250ms stall events",
            "aggregation" to "Counts and duration sums only; per-window percentiles are never averaged",
            "callbackTimestamp" to "slow_frame wallMs/elapsedMs are callback receipt times, not frame start",
            "clock" to "Envelope elapsedMs: elapsedRealtime; probeUptimeMs: uptimeMillis; do not subtract across domains"),
        "coverage" to mapOf("firstEvent" to first, "lastEvent" to last, "sourceFiles" to sourceFiles,
            "sourceBytes" to sourceBytes, "eventCounts" to counts.toMap(), "unreadableLogLines" to unreadableLogLines,
            "oversizedLogLines" to oversizedLogLines, "diagnosticDroppedEvents" to diagnosticDropped,
            "diagnosticWriteErrors" to diagnosticWriteErrors,
            "diagnosticCounterScope" to "Export-time recorder session; older sessions may contain additional loss markers"),
        "limits" to mapOf("recentSevereEvents" to recentLimit, "screenWindowGroups" to groupLimit,
            "stackLocationsPerEvent" to MAX_STACK, "logLineCharacters" to MAX_LINE_CHARS,
            "severeEventsSeen" to severeCount, "severeEventsOmitted" to (severeCount - recent.size).coerceAtLeast(0),
            "interactionSamplesSeen" to interactionSampleCount,"interactionSamplesOmitted" to (interactionSampleCount-interactionSamples.size).coerceAtLeast(0),
            "summariesGroupedAsOther" to omittedGroups,"refreshSummariesGroupedAsOther" to omittedRefreshGroups,
            "stackLocationsOmitted" to stackLinesOmitted),
        "screens" to groups.values.map { it.fields() }, "recentSevereEvents" to recent.toList(),
        "refreshBudgetScreens" to refreshGroups.values.map {it.fields()},
        "compositionSections" to compositionGroups.values.map {it.fields()},
        "recentInteractionSamples" to interactionSamples.toList(),
        "latestResources" to lastResources, "latestMonitorConfig" to lastMonitorConfig,
        "windowConfigurations" to windowConfigurations.values.toList(),
        "limitations" to listOf(
            "仅统计本机留存的性能事件。自 1.0.9-beta23 起，界面性能仅在开启调试模式时采集。缺少数据无法判断是否卡顿。",
            "仅观察前台已挂载的宿主窗口；不覆盖 WebView 独立渲染进程内部的完整 JS/GPU 路径。",
            "页面切换边界的上一帧可能带有新页面标签，需结合 UI 操作时间线判断。",
            "FrameMetrics 回调丢失、诊断队列丢弃和事件节流是不同计数；主线程探测不能替代完整 ANR 或系统追踪。",
            "耗时与超预算计数不是实际屏幕 FPS；窗口重叠、首次绘制排除及刷新率变化需结合原始日志分析。",
            "系统 DEADLINE 可能明显大于屏幕刷新周期。refreshBudgetScreens 单独比较帧耗时与显示刷新周期，是耗时代理计数而非实际丢帧/FPS；无绘制期间不填造帧，刷新率缺失记无效，不默认假定60Hz。",
            "组合提交统计包括首次进入及离屏后再次进入，不能把全部提交都当成无用重组；组合到提交耗时不是CPU用时，也不是Compose官方重组次数。短延迟栈是有限交互采样，不能单凭一个栈认定每个慢帧的根因。",
            "showcase 测试包可能包含合成数据或注入卡顿；performance_probe 已单独标记，其他测试需结合原始 qa 标记。"
        )
    )
}
