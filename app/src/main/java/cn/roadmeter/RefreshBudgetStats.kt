package cn.roadmeter

import kotlin.math.ceil

/** Duration versus display refresh period; this is not compositor-presented FPS or dropped frames. */
internal class RefreshBudgetStats {
    private var observed=0L
    private var firstDraw=0L
    private var invalid=0L
    private var droppedReports=0L
    private var overBudget=0L
    private var periodsExceeded=0L
    private var minimumHz:Double?=null
    private var maximumHz:Double?=null
    private fun plus(left:Long,right:Long)=if(Long.MAX_VALUE-left<right)Long.MAX_VALUE else left+right
    fun add(durationNs:Long,refreshHz:Double?,isFirstDraw:Boolean,dropped:Int) {
        droppedReports=plus(droppedReports,dropped.coerceAtLeast(0).toLong())
        if(isFirstDraw) {firstDraw++;return}
        val hz=refreshHz?.takeIf {it.isFinite() && it>0}
        if(durationNs<0 || hz==null) {invalid++;return}
        val period=1_000_000_000.0/hz
        if(!period.isFinite() || period<=0) {invalid++;return}
        observed++
        minimumHz=minOf(minimumHz ?: hz,hz)
        maximumHz=maxOf(maximumHz ?: hz,hz)
        if(durationNs.toDouble()>period)overBudget++
        val excess=(ceil(durationNs/period).toLong()-1L).coerceAtLeast(0)
        periodsExceeded=plus(periodsExceeded,excess)
    }
    fun hasData()=observed+firstDraw+invalid+droppedReports>0
    fun fields():Map<String,Any?> = linkedMapOf(
        "source" to "display_refresh_estimate","notActualDroppedFrames" to true,
        "observedFrames" to observed,"firstDrawFrames" to firstDraw,"invalidFrames" to invalid,
        "droppedReports" to droppedReports,"overRefreshBudgetFrames" to overBudget,
        "refreshPeriodsExceeded" to periodsExceeded,"minRefreshHz" to minimumHz,"maxRefreshHz" to maximumHz)
}
