package cn.roadmeter

import kotlin.math.ceil

/** Fixed-memory histogram of rendered frames, not an FPS counter. Worker-thread confined. */
internal class PerformanceStats {
    private val histogram=LongArray(1002)
    var frames=0L;private set
    var firstDrawFrames=0L;private set
    var invalidFrames=0L;private set
    var droppedReports=0L;private set
    var suppressedSlowEvents=0L
    private var overBudget=0L
    private var over50=0L
    private var over100=0L
    private var over700=0L
    private var deadlineFrames=0L
    private var fallbackFrames=0L
    private var totalNs=0.0
    private var maxNs=0L
    private var minBudgetNs=Long.MAX_VALUE
    private var maxBudgetNs=0L
    fun add(durationNs:Long,budgetNs:Long,firstDraw:Boolean,dropped:Int,deadline:Boolean) {
        droppedReports+=dropped.coerceAtLeast(0)
        if(firstDraw) {firstDrawFrames++;return}
        if(durationNs<0 || budgetNs<=0) {invalidFrames++;return}
        frames++;totalNs+=durationNs;maxNs=maxOf(maxNs,durationNs)
        minBudgetNs=minOf(minBudgetNs,budgetNs);maxBudgetNs=maxOf(maxBudgetNs,budgetNs)
        if(deadline)deadlineFrames++ else fallbackFrames++
        if(durationNs>=budgetNs)overBudget++
        if(durationNs>=50_000_000)over50++
        if(durationNs>=100_000_000)over100++
        if(durationNs>=700_000_000)over700++
        val bucket=ceil(durationNs/1_000_000.0).toInt().coerceIn(0,1001)
        histogram[bucket]++
    }
    private fun percentile(fraction:Double):Double? {
        if(frames==0L)return null
        val target=ceil(frames*fraction).toLong();var count=0L
        histogram.forEachIndexed { index,n ->
            count+=n
            if(count>=target)return if(index==1001) maxNs/1_000_000.0 else index.toDouble()
        }
        return null
    }
    fun fields():Map<String,Any?> = linkedMapOf(
        "frames" to frames,"firstDrawFrames" to firstDrawFrames,"invalidFrames" to invalidFrames,
        "droppedReports" to droppedReports,"overBudgetFrames" to overBudget,
        "over50msFrames" to over50,"over100msFrames" to over100,"over700msFrames" to over700,
        "totalDurationMs" to totalNs/1_000_000.0,"maxDurationMs" to maxNs/1_000_000.0,
        "p50MsUpper" to percentile(.50),"p95MsUpper" to percentile(.95),"p99MsUpper" to percentile(.99),
        "minBudgetMs" to minBudgetNs.takeIf {frames>0}?.div(1_000_000.0),
        "maxBudgetMs" to maxBudgetNs.takeIf {frames>0}?.div(1_000_000.0),
        "deadlineFrames" to deadlineFrames,"fallbackBudgetFrames" to fallbackFrames,
        "suppressedSlowEvents" to suppressedSlowEvents)
    fun hasData()=frames+firstDrawFrames+invalidFrames+droppedReports>0
}
