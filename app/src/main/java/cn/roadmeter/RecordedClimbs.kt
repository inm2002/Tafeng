package cn.roadmeter

import kotlin.math.abs

internal data class RideClimb(
    val fromSec: Long, val toSec: Long, val distanceM: Double, val netRiseM: Double,
    val ascentM: Double?, val profile: List<Float>
) {
    val durationSec get() = toSec - fromSec
    val gradePct get() = netRiseM / distanceM * 100
    val speedKmh get() = distanceM * 3.6 / durationSec
}

private const val profileStepM = 10.0

private fun Sample.usableHeight(): Boolean =
    hasRoutePosition() && distanceM.isFinite() && distanceM >= 0 &&
        altitudeM?.let { it in -500.0..9000.0 } == true &&
        horizontalAccuracyM?.let { it in 0.0..35.0 } != false &&
        fixObservedMs?.let { timeMs - it in -1000L..5000L } != false

/** Only a short interval between real observations may be sampled. A sudden change of altitude
 * datum (even with no segment change) must never become a climb on a nearly flat road. */
private fun continuousHeight(left: Sample, right: Sample): Boolean {
    val dt = (right.fixObservedMs ?: right.timeMs) - (left.fixObservedMs ?: left.timeMs)
    val dx = right.distanceM - left.distanceM
    return left.segment == right.segment && dt in 1L..5000L && right.timeMs - left.timeMs in 0L..5000L &&
        dx in 0.0..minOf(60.0, dt * .04 + 5.0) &&
        abs(right.altitudeM!! - left.altitudeM!!) <= minOf(12.0, 4.0 + dx * .35)
}

/** Search a temporary equal-distance profile, then map both ends back to original samples.
 * A recorder tick with no position is normal. Do not join runs across a stop or a long outage. */
internal fun recordedClimbs(samples: List<Sample>, pauses: List<ReplayPause>): List<RideClimb> {
    val result = ArrayList<RideClimb>()
    val run = ArrayList<Int>()
    var pauseIndex = 0
    var missingHeights = 0
    fun flush() {
        if (run.size >= 8 && samples[run.last()].distanceM - samples[run.first()].distanceM >= 300.0) {
            detectRun(samples, run, result)
        }
        run.clear()
        missingHeights = 0
    }
    for ((i, s) in samples.withIndex()) {
        val previous = run.lastOrNull()?.let(samples::get)
        while (pauseIndex < pauses.size && pauses[pauseIndex].startMs <= s.timeMs) {
            flush()
            pauseIndex++
        }
        if (previous != null && previous.segment != s.segment) flush()
        if (s.lat == null && s.lon == null) continue
        if (!s.usableHeight()) {
            if (!s.hasRoutePosition() || ++missingHeights > 1) flush()
            continue
        }
        if (run.isNotEmpty() && previous != null) {
            if (!continuousHeight(previous, s)) flush()
            else if (s.distanceM == previous.distanceM) {
                // Retain the last observation at this distance, without producing a vertical edge.
                run[run.lastIndex] = i
                missingHeights = 0
                continue
            }
        }
        missingHeights = 0
        run.add(i)
    }
    flush()
    return result
}

private fun detectRun(samples: List<Sample>, run: List<Int>, result: MutableList<RideClimb>) {
    fun point(i: Int) = samples[run[i]]
    val base = point(0).distanceM
    val length = point(run.lastIndex).distanceM - base
    val grid = ArrayList<TerrainSample>()
    var right = 1
    var offset = 0.0
    while (offset < length) {
        while (right < run.lastIndex && point(right).distanceM < base + offset) right++
        val a = point(right - 1)
        val b = point(right)
        val fraction = (base + offset - a.distanceM) / (b.distanceM - a.distanceM)
        val low = a.altitudeM!!
        val height = low + (b.altitudeM!! - low) * fraction
        grid.add(TerrainSample(offset, height, 0))
        offset += profileStepM
    }
    grid.add(TerrainSample(length, point(run.lastIndex).altitudeM, 0))
    val terrain = analyzeTerrain(grid)
    // The profile filter can shift a flat-to-slope junction by one grid cell.
    fun endpoint(distance: Double, start: Boolean): Int {
        val target = base + distance
        val at = run.binarySearchBy(target) { samples[it].distanceM }
        var index = if (at >= 0) at else (-at - 1).coerceAtMost(run.lastIndex)
        if (index > 0 && abs(point(index - 1).distanceM - target) < abs(point(index).distanceM - target)) index--
        var pos = index
        while (pos > 0 && point(pos - 1).distanceM >= target - profileStepM) pos--
        while (pos < run.size && point(pos).distanceM <= target + profileStepM) {
            val h = point(pos).altitudeM!!
            val best = point(index).altitudeM!!
            val better = if (start) h < best || (h == best && pos > index)
                         else h > best || (h == best && pos < index)
            if (better) index = pos
            pos++
        }
        return run[index]
    }
    for (candidate in terrain.climbs) {
        val first = endpoint(candidate.startM, true)
        val last = endpoint(candidate.endM, false)
        val climb = recordedClimbWindow(samples.subList(first, last + 1)) ?: continue
        if (climb.distanceM < 300 || climb.netRiseM < 20 || climb.gradePct !in 2.0..35.0) continue
        val shape = List(24) { i ->
            val meter = candidate.startM + i * (candidate.endM - candidate.startM) / 23
            terrain.samples[(meter / profileStepM).toInt().coerceAtMost(grid.lastIndex)].elevationM!!.toFloat()
        }
        result.add(climb.copy(profile = shape))
    }
}

/** Statistics for an original or adjusted selection never come from the resampled profile.
 * Older activities only contain absolute height. Label their difference explicitly as net rise. */
internal fun recordedClimbWindow(samples: List<Sample>): RideClimb? {
    val first = samples.firstOrNull() ?: return null
    val last = samples.last()
    if (!first.usableHeight() || !last.usableHeight() || first.segment != last.segment) return null
    val duration = last.elapsedSec - first.elapsedSec
    val distance = last.distanceM - first.distanceM
    val rise = last.altitudeM!! - first.altitudeM!!
    if (duration <= 0 || distance <= 0.0 || rise <= 0.0) return null
    var previous = first
    var missingHeights = 0
    for (index in 1 until samples.size) {
        val current = samples[index]
        if (current.segment != first.segment) return null
        if (current.lat == null && current.lon == null) continue
        if (!current.usableHeight()) {
            if (!current.hasRoutePosition() || ++missingHeights > 1) return null
            continue
        }
        if (!continuousHeight(previous, current)) return null
        previous = current
        missingHeights = 0
    }
    // A bad counter can fall and return to its old value. Summing just the rising
    // edges in that case would count the recovery as extra ascent.
    val startCounter = first.cumulativeAscentM
    val endCounter = last.cumulativeAscentM
    val ascent = if (startCounter != null && endCounter != null)
        segmentRecordedAscent(samples)?.takeIf { abs(it - (endCounter - startCounter)) < .001 }
    else null
    return RideClimb(first.elapsedSec, last.elapsedSec, distance, rise, ascent, emptyList())
}
