package cn.roadmeter

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** One distance, two independent wall clocks. Positive means the left ride is ahead. */
internal data class PassSplit(val leftMs: Long, val rightMs: Long) {
    val leadMs get() = rightMs - leftMs
}

/** Compare displayed seconds so the headline agrees with both clocks. A raw subsecond
 * difference is not a one-second win, even when the display crosses a second boundary. */
internal fun passDifference(
    leftMs: Long, rightMs: Long, leftSeconds: Long = scoreSeconds(leftMs),
    rightSeconds: Long = scoreSeconds(rightMs), baseline: String? = null
): String {
    if (leftMs == rightMs) return "用时相同"
    val value = abs(leftSeconds - rightSeconds)
    if (abs(leftMs - rightMs) < 1000L || value == 0L) return "相差不到 1 秒"
    val gap = if (value < 60) "$value 秒" else clockText(value)
    return (baseline?.let { "比$it" } ?: "") + (if (leftSeconds < rightSeconds) "快了 " else "慢了 ") + gap
}

internal class PassDistanceComparison private constructor(
    val distanceM: Double,
    val splits: List<PassSplit?>
) {
    val steps = splits.lastIndex
    // Keep normal GPS jitter near the middle rather than filling the entire height.
    val maxGapMs = splits.maxOf { abs(it?.leadMs ?: 0L) }.coerceAtLeast(5000L)

    fun meters(index: Int) = distanceM * index / steps
    fun index(fraction: Float) = (fraction.coerceIn(0f, 1f) * steps).roundToInt()

    companion object {
        /** Keep the actual common metres from the two gates. A longer attempt is never stretched. */
        fun of(left: PassWindow, right: PassWindow): PassDistanceComparison? {
            val distance = minOf(left.ride.distanceM, right.ride.distanceM)
            if (!distance.isFinite() || distance < 1) return null
            val steps = ceil(distance).toInt().coerceAtMost(600)
            val meters = DoubleArray(steps + 1) { if (it == steps) distance else distance * it / steps }
            val a = left.elapsedAt(meters)
            val b = right.elapsedAt(meters)
            val points = meters.indices.map { i ->
                if (a[i] >= 0 && b[i] >= 0) PassSplit(a[i], b[i]) else null
            }
            if ((1..steps).none { points[it] != null && points[it - 1] != null }) return null
            return PassDistanceComparison(distance, points)
        }
    }
}

internal fun Sample.hasComparisonFix() = hasRoutePosition() && distanceM.isFinite() &&
    horizontalAccuracyM?.let { it in 0.0..35.0 } != false &&
    fixObservedMs?.let { timeMs - it in -1000L..5000L } != false

/**
 * Walk once through the gate-clipped odometer and the requested distances. A stop keeps its
 * first arrival time. Its duration appears in the next moving interval. Missing odometer
 * increments often have zero width, so explicitly break the plot even between grid points.
 */
private fun PassWindow.elapsedAt(meters: DoubleArray): LongArray {
    val elapsed = LongArray(meters.size) { -1L }
    var next = 0
    var pauseIndex = 0
    var previous: Sample? = null
    var previousIndex = -1
    var interrupted = false

    fun advance(x: Double, time: Long, continuous: Boolean) {
        val startM = previous?.distanceM ?: 0.0
        val startMs = previous?.timeMs ?: ride.startMs
        val dt = time - startMs
        val dx = x - startM
        while (pauseIndex < pauses.size && (pauses[pauseIndex].resumeMs ?: Long.MAX_VALUE) <= startMs) pauseIndex++
        val paused = pauses.getOrNull(pauseIndex)?.startMs?.let { it < time } == true
        val connected = continuous && !interrupted && !paused &&
            dt in 0L..5000L && dx in 0.0..(dt * .05 + 5.0) && (dt > 0 || dx == 0.0)
        if (!connected && next > 0) elapsed[next - 1] = -1L
        while (next < meters.size && meters[next] <= x) {
            if (connected) {
                val fraction = if (dx > 0) (meters[next] - startM) / dx else 0.0
                elapsed[next] = startMs - ride.startMs + (fraction * dt).roundToLong()
            }
            next++
        }
    }

    for ((index, sample) in samples.withIndex()) {
        if (next >= meters.size) break
        if (sample.lat == null && sample.lon == null) continue
        if (!sample.hasComparisonFix()) {
            interrupted = true
            continue
        }
        val last = previous
        // A single empty timer row can fall between two good GNSS observations.
        val continuous = if (last == null) sample.distanceM == 0.0 || (index == 0 && startBracketed)
            else index - previousIndex <= 2 && last.segment == sample.segment &&
                (sample.fixObservedMs ?: sample.timeMs) - (last.fixObservedMs ?: last.timeMs) in 1L..5000L
        advance(sample.distanceM, sample.timeMs, continuous)
        previous = sample
        previousIndex = index
        interrupted = false
    }
    // The gate may fall between two one-second recorder slots. No extrapolation past a gap.
    if (endBracketed && next < meters.size && previous != null && previousIndex == samples.lastIndex) {
        ride.endMs?.let { advance(ride.distanceM, it, true) }
    }
    return elapsed
}
