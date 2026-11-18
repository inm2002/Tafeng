package cn.roadmeter

/** Binary bounds over the recorder's chronological samples. Never drops duplicate boundary seconds. */
internal fun comparisonSampleWindow(samples:List<Sample>,start:Long,end:Long):List<Sample> {
    if(end<start || samples.isEmpty())return emptyList()
    fun bound(value:Long,after:Boolean):Int {
        var low=0;var high=samples.size
        while(low<high) {
            val middle=low+(high-low)/2
            if(samples[middle].elapsedSec<value || after && samples[middle].elapsedSec==value)low=middle+1 else high=middle
        }
        return low
    }
    return samples.subList(bound(start,false),bound(end,true))
}

/** Overscan retains a prepared detailed trace during a small pan; statistics still use the exact view. */
internal fun comparisonTraceCoverage(view:ComparisonViewport,start:Long,end:Long):ComparisonViewport {
    val margin=view.span*.35
    return ComparisonViewport((view.start-margin).coerceAtLeast(start.toDouble()),
        (view.end+margin).coerceAtMost(end.toDouble()))
}

/** Session-local counters; updated only on the UI thread, emitted once on close, not per frame. */
internal class ComparisonRenderStats {
    var geometryBuilds=0L;private set
    var geometryPoints=0L;private set
    var geometryBuildNanos=0L;private set
    var draws=0L;private set
    var drawSubmissionNanos=0L;private set
    var maxDrawSubmissionNanos=0L;private set
    fun built(points:Int,nanos:Long) {geometryBuilds++;geometryPoints+=points;geometryBuildNanos+=nanos}
    fun drawn(nanos:Long) {draws++;drawSubmissionNanos+=nanos;maxDrawSubmissionNanos=maxOf(maxDrawSubmissionNanos,nanos)}
    fun snapshot():Map<String,Long> = mapOf("geometryBuilds" to geometryBuilds,"geometryPoints" to geometryPoints,
        "geometryBuildNanos" to geometryBuildNanos,"draws" to draws,"drawSubmissionNanos" to drawSubmissionNanos,
        "maxDrawSubmissionNanos" to maxDrawSubmissionNanos)
}

/** Enabled by the showcase instrumentation only; no production callback or per-frame export. */
internal object ComparisonRenderProbe {
    @Volatile var enabled=false
    @Volatile var active:ComparisonRenderStats?=null
}
