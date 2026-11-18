package cn.roadmeter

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
