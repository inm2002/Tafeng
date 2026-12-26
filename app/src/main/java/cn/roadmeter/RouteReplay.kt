package cn.roadmeter

internal data class ReplayPause(val startMs: Long, val resumeMs: Long?, val reason: String?) {
    val automatic get() = reason == "auto"
    val recordedStop get() = automatic || reason == "manual"
}

internal fun replayPauses(ride: Ride, events: List<RideEvent>) = replayPauses(ride.startMs, events)

internal fun replayPauses(startMs: Long, events: List<RideEvent>): List<ReplayPause> = buildList {
    var stop:RideEvent?=null
    for(event in events) {
        if(event.running) {
            stop?.let { if(event.timeMs>it.timeMs) add(ReplayPause(it.timeMs,event.timeMs,it.reason)) }
            stop=null
        } else if(stop==null && event.timeMs>=startMs && event.reason!="interrupted" && event.reason!="finish") stop=event
        else if(stop!=null && (event.reason=="interrupted" || stop.reason=="auto" && event.reason=="manual")) {
            stop=stop.copy(reason=event.reason)
        }
    }
    stop?.let {add(ReplayPause(it.timeMs,null,it.reason))}
}

internal fun List<ReplayPause>.pauseAt(timeMs:Long):ReplayPause? {
    val match=binarySearchBy(timeMs) {it.startMs}
    val prior=getOrNull(if(match>=0) match else -match-2)
    return prior?.takeIf {it.resumeMs==null || timeMs<it.resumeMs}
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
