package cn.roadmeter

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin

internal const val sameStopRadiusM = 12.0

/** A segment increment alone also occurs after lost GPS. Require a single recorded stop
 * with usable fixes on both sides and no other break before the recording resumed. */
private fun pauseBetween(left: Sample, right: Sample, pauses: List<ReplayPause>): ReplayPause? {
    if (right.segment != left.segment + 1 || right.timeMs <= left.timeMs) return null
    val at = pauses.binarySearchBy(left.timeMs) { it.startMs }
    val index = if (at >= 0) at else -at - 1
    val pause = pauses.getOrNull(index) ?: return null
    val resumed = pause.resumeMs ?: return null
    if (!pause.recordedStop || resumed <= pause.startMs ||
        pause.startMs - left.timeMs !in 0L..5000L || right.timeMs - resumed !in 0L..5000L) return null
    if (pauses.getOrNull(index + 1)?.startMs?.let { it <= right.timeMs } == true) return null
    if (pause.automatic && left.speedKmh?.let { it !in 0.0..5.0 } == true) return null
    return pause
}

internal fun recordedPauseJoins(
    runs: List<RecordedRun>, pauses: List<ReplayPause>,
    accept: (Int, ReplayPause) -> Boolean
): Map<Int, Long> = buildMap {
    for (i in 1 until runs.size) {
        if (!runs[i].cleanStart) continue
        val left = runs[i-1].last
        val right = runs[i].first
        val pause = pauseBetween(left, right, pauses) ?: continue
        if (accept(i, pause)) put(i, pause.resumeMs!! - pause.startMs)
    }
}

internal fun shouldLinkPause(left: Sample, right: Sample, pauses: List<ReplayPause>): Boolean {
    val pause = pauseBetween(left, right, pauses) ?: return false
    if (!left.hasRoutePosition() || !right.hasRoutePosition()) return false
    val gap = pauseDistance(left.routePoint(), right.routePoint())
    return plausibleStop(left, right, gap) && nearRestart(pause, left, right, gap)
}

private fun Sample.routePoint() = RoutePoint(lat!!, lon!!)

/** The timer is already stopped when an automatic restart first detects movement.
 * Allow that short run-up only with good fixes and a speed consistent with the gap. */
internal fun nearRestart(pause: ReplayPause, left: Sample, right: Sample, gap: Double): Boolean {
    val resumed = pause.resumeMs ?: return false
    val delay = (right.fixObservedMs ?: right.timeMs) - resumed
    if (pause.startMs - (left.fixObservedMs ?: left.timeMs) !in 0..5000L || delay !in 0..5000L) return false
    val accuracy = maxOf(left.horizontalAccuracyM ?: 15.0, right.horizontalAccuracyM ?: 15.0)
    if (accuracy > 15.0) return false
    if (gap <= sameStopRadiusM) return true
    if (!pause.automatic || gap > 35.0 || accuracy > 10.0 || left.speedKmh == null) return false
    val speed = right.speedKmh?.takeIf { it in 4.0..65.0 } ?: return false
    val startup = speed / 3.6 * (autoResumeDelayMs + delay) / 1000.0
    if (gap > startup + 5.0) return false
    if (gap <= 25.0) return true
    // Beyond a normal roll-away, require a measured departure bearing along the gap.
    val heading = right.headingDeg?.takeIf { it in 0.0..360.0 } ?: return false
    val chord = PauseGap(listOf(left.routePoint()), listOf(right.routePoint())).chord
    val angle = Math.toRadians(heading)
    return chord.dot(PauseVector(sin(angle), cos(angle))) >= .9 * chord.length
}

/** Links are a separate map overlay. Replay, climbing overlays and recorded metres
 * keep their original time and segment boundaries. */
internal fun pauseEndpoints(samples: List<Sample>, pauses: List<ReplayPause>): List<List<RoutePoint>> = buildList {
    if (pauses.isEmpty()) return@buildList
    var last: Sample? = null
    for (sample in samples) {
        if (sample.lat == null && sample.lon == null) continue
        val left = last
        if (left != null && shouldLinkPause(left, sample, pauses)) {
            add(listOf(left.routePoint(), sample.routePoint()))
        }
        last = sample
    }
}

internal fun plausibleStop(left: Sample, right: Sample, gap: Double): Boolean {
    fun reliable(sample: Sample): Boolean {
        val age = sample.fixObservedMs?.let { sample.timeMs - it }
        val accuracy = sample.horizontalAccuracyM
        return (age == null || age in -1000L..5000L) &&
            (accuracy == null || accuracy.isFinite() && accuracy > 0 && accuracy <= 35)
    }
    if (!reliable(left) || !reliable(right)) return false
    val interval = ((right.fixObservedMs ?: right.timeMs) - (left.fixObservedMs ?: left.timeMs)) / 1000.0
    if (interval <= 0) return false
    val error = maxOf(left.horizontalAccuracyM ?: 8.0, right.horizontalAccuracyM ?: 8.0).coerceAtMost(16.0)
    if (gap > 12.0 * interval + error || interval > 600 && gap > minOf(16.0, error + 4)) return false
    val odometer = right.distanceM - left.distanceM
    if (!odometer.isFinite() || odometer < -3 || odometer > gap * 1.9 + 15) return false
    // Across short stops pressure provides an independent veto for a lift or a change of deck.
    val p = left.pressureHpa
    val q = right.pressureHpa
    if (interval < 600 && p != null && q != null && p in 300.0..1100.0 && q in 300.0..1100.0) {
        val rise = abs(8434.5 * ln(p/q))
        if (rise > maxOf(12.0, gap * .45 + 6) + interval / 60) return false
    }
    return true
}
