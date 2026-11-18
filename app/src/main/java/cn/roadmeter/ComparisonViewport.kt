package cn.roadmeter

import kotlin.math.ceil
import kotlin.math.floor

/** Elapsed-time coordinates only. Y ranges belong to the complete analysis selection. */
internal data class ComparisonViewport(val start:Double,val end:Double) {
    val span:Double get()=(end-start).coerceAtLeast(0.0)
    val traceStart:Long get()=floor(start).toLong()
    val traceEnd:Long get()=ceil(end).toLong()
}

internal const val ComparisonMinimumSpan=15.0

internal fun fitComparisonViewport(view:ComparisonViewport,start:Long,end:Long,
                                  minimumSpan:Double=ComparisonMinimumSpan):ComparisonViewport {
    val low=start.toDouble();val high=maxOf(start,end).toDouble();val full=high-low
    if(full<=0)return ComparisonViewport(low,low)
    val minimum=minimumSpan.takeIf {it.isFinite() && it>0}?.coerceAtMost(full) ?: minOf(ComparisonMinimumSpan,full)
    if(!view.start.isFinite() || !view.end.isFinite())return ComparisonViewport(low,high)
    val span=view.span.coerceIn(minimum,full)
    val from=view.start.coerceIn(low,high-span)
    return ComparisonViewport(from,from+span)
}

internal fun zoomComparisonViewport(view:ComparisonViewport,start:Long,end:Long,zoom:Double,
                                   anchorFraction:Double=.5,minimumSpan:Double=ComparisonMinimumSpan):ComparisonViewport {
    val current=fitComparisonViewport(view,start,end,minimumSpan)
    if(!zoom.isFinite() || zoom<=0 || current.span<=0)return current
    val anchor=anchorFraction.takeIf(Double::isFinite)?.coerceIn(0.0,1.0) ?: .5
    val full=(maxOf(start,end).toDouble()-start.toDouble()).coerceAtLeast(0.0)
    val minimum=minimumSpan.takeIf {it.isFinite() && it>0}?.coerceAtMost(full) ?: minOf(ComparisonMinimumSpan,full)
    val span=(current.span/zoom).coerceIn(minimum,full)
    val from=current.start+current.span*anchor-span*anchor
    return fitComparisonViewport(ComparisonViewport(from,from+span),start,end,minimumSpan)
}

internal fun panComparisonViewport(view:ComparisonViewport,start:Long,end:Long,deltaSeconds:Double):ComparisonViewport {
    val current=fitComparisonViewport(view,start,end)
    if(!deltaSeconds.isFinite())return current
    return fitComparisonViewport(ComparisonViewport(current.start+deltaSeconds,current.end+deltaSeconds),start,end)
}
