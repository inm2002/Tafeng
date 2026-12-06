package cn.roadmeter

internal data class ReplayPause(val startMs:Long,val resumeMs:Long?,val automatic:Boolean)

internal fun replayPauses(ride:Ride,events:List<RideEvent>):List<ReplayPause> = buildList {
    var stop:RideEvent?=null
    for(event in events) {
        if(event.running) {
            stop?.let { if(event.timeMs>it.timeMs) add(ReplayPause(it.timeMs,event.timeMs,it.reason=="auto")) }
            stop=null
        } else if(stop==null && event.timeMs>=ride.startMs && event.reason!="interrupted" && event.reason!="finish") stop=event
        else if(stop?.reason=="auto" && event.reason in setOf("manual","interrupted")) stop=stop.copy(reason=event.reason)
    }
    stop?.let {add(ReplayPause(it.timeMs,null,it.reason=="auto"))}
}

internal fun List<ReplayPause>.pauseAt(timeMs:Long):ReplayPause? {
    val match=binarySearchBy(timeMs) {it.startMs}
    val prior=getOrNull(if(match>=0) match else -match-2)
    return prior?.takeIf {it.resumeMs==null || timeMs<it.resumeMs}
}

internal fun pauseEndpoints(samples:List<Sample>,pauses:List<ReplayPause>):List<List<RoutePoint>> {
    if(pauses.isEmpty())return emptyList()
    val fixes=samples.filter { it.lat!=null && it.lat in -90.0..90.0 && it.lon!=null && it.lon in -180.0..180.0 }
    return pauses.mapNotNull { pause ->
        val end=pause.resumeMs ?: return@mapNotNull null
        val left=fixes.binarySearchBy(pause.startMs) {it.timeMs}
        val right=fixes.binarySearchBy(end) {it.timeMs}
        val before=fixes.getOrNull(if(left>=0)left else -left-2) ?: return@mapNotNull null
        val after=fixes.getOrNull(if(right>=0)right else -right-1) ?: return@mapNotNull null
        if(before.segment==after.segment || pause.startMs-before.timeMs>5000 || after.timeMs-end>5000) return@mapNotNull null
        listOf(RoutePoint(before.lat!!,before.lon!!),RoutePoint(after.lat!!,after.lon!!))
    }
}

/** Recorded seconds are discrete. A pause or a missing sample never borrows a nearby value. */
internal fun replaySampleAt(samples: List<Sample>, second: Long): Sample? {
    var low = 0
    var high = samples.size
    while (low < high) {
        val middle = low + (high - low) / 2
        if (samples[middle].elapsedSec <= second) low = middle + 1 else high = middle
    }
    return samples.getOrNull(low - 1)?.takeIf { it.elapsedSec == second }
}

/** Completion is a separate state: explicitly show the last observation, not a fabricated end-second sample. */
internal fun replayDisplaySample(samples:List<Sample>,second:Long,duration:Long):Sample? =
    if(second>=duration) samples.lastOrNull {it.elapsedSec<=duration} else replaySampleAt(samples,second)
