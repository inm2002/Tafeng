package cn.roadmeter

private const val maxPauseMs = 240_000L
private const val maxPauseGapM = 25.0

/** A pause is a boundary between two real lines. Its unknown path contributes zero metres. */
internal fun BikeCourse.validPauseJoin(index: Int): Long? {
    val duration = pauseJoins[index]?.takeIf { it in 1..maxPauseMs } ?: return null
    val before = segments.getOrNull(index - 1)?.takeIf { it.size >= 2 }?.last() ?: return null
    val after = segments.getOrNull(index)?.takeIf { it.size >= 2 }?.first() ?: return null
    if (before.lat !in -90.0..90.0 || after.lat !in -90.0..90.0) return null
    val gapM = 1000 * weatherDistanceKm(before.lat, before.gpsLongitude(), after.lat, after.gpsLongitude())
    return duration.takeIf { gapM in 0.0..maxPauseGapM }
}

internal fun recordedSegmentCourse(name: String, samples: List<Sample>, pauses: List<ReplayPause>): BikeCourse {
    val runs = recordedRuns(samples)
    val marked = BikeCourse(name, runs.map { it.points }, pauseJoins = recordedAutoPauseJoins(runs, pauses))
    return marked.copy(pauseJoins = marked.pauseJoins.filterKeys { marked.validPauseJoin(it) != null })
}

internal fun recordedAutoPauseJoins(runs: List<RecordedRun>, pauses: List<ReplayPause>): Map<Int, Long> {
    val joins = mutableMapOf<Int, Long>()
    for (i in 1 until runs.size) {
        val left = runs[i - 1].last
        val right = runs[i].first
        if (!runs[i].cleanStart || left.segment == right.segment || left.timeMs >= right.timeMs) continue
        if (left.speedKmh?.let { it !in 0.0..5.0 } == true) continue
        val at = pauses.binarySearchBy(left.timeMs) { it.startMs }
        val index = if (at >= 0) at else -at - 1
        val pause = pauses.getOrNull(index) ?: continue
        val resumed = pause.resumeMs ?: continue
        if (!pause.automatic || pause.startMs - left.timeMs !in 0L..5000L || right.timeMs - resumed !in 0L..5000L) continue
        if (pauses.getOrNull(index + 1)?.startMs?.let { it <= right.timeMs } == true) continue
        joins[i] = resumed - pause.startMs
    }
    return joins
}

internal fun BikeCourse.segmentSections(): List<BikeCourse> {
    val result = mutableListOf<BikeCourse>()
    var start = 0
    while (start < segments.size) {
        if (segments[start].size < 2) { start++; continue }
        var end = start + 1
        val joins = mutableMapOf<Int, Long>()
        while (end < segments.size) {
            val duration = validPauseJoin(end) ?: break
            joins[end - start] = duration
            end++
        }
        result.add(BikeCourse(name, segments.subList(start, end), pauseJoins = joins))
        start = end
    }
    return result
}

/** Slider coordinates are fractional indices, so sparse GPX edges can be clipped precisely. */
internal class SegmentSlice(private val points: List<RoutePoint>, boundaries: Set<Int> = emptySet()) {
    private val meters = DoubleArray(points.size)
    init {
        for (i in 1 until points.size) {
            val a = points[i - 1]
            val b = points[i]
            meters[i] = meters[i - 1] + if (i in boundaries) 0.0
                else 1000 * weatherDistanceKm(a.lat, a.gpsLongitude(), b.lat, b.gpsLongitude())
        }
    }
    val length get() = meters.lastOrNull() ?: 0.0
    fun position(fraction: Float, end: Boolean = false): Double {
        if (points.size < 2 || fraction <= 0f) return 0.0
        if (fraction >= 1f) return points.lastIndex.toDouble()
        val target = length * fraction
        val at = meters.binarySearch(target)
        if (at >= 0) {
            var i = at
            if (end) while (i > 0 && meters[i-1] == target) i--
            else while (i < meters.lastIndex && meters[i+1] == target) i++
            return i.toDouble()
        }
        val hi = -at - 1
        return hi - 1 + (target - meters[hi - 1]) / (meters[hi] - meters[hi - 1])
    }
    private fun point(index: Double): RoutePoint {
        val i = index.toInt()
        val a = points[i]
        if (index == i.toDouble()) return a
        val b = points[i + 1]
        val f = index - i
        val delta = (b.gpsLongitude() - a.gpsLongitude() + 540) % 360 - 180
        return RoutePoint(a.lat + (b.lat - a.lat) * f, (a.gpsLongitude() + f * delta + 540) % 360 - 180)
    }
    fun section(from: Double, to: Double): List<RoutePoint> = buildList {
        if (to <= from || points.isEmpty()) return@buildList
        add(point(from))
        for (i in from.toInt() + 1 until kotlin.math.ceil(to).toInt()) add(points[i])
        add(point(to))
    }
}

internal class SegmentSelection(private val group: BikeCourse) {
    private val offsets = group.segments.runningFold(0) { total, line -> total + line.size }
    val slice = SegmentSlice(group.segments.flatten(), offsets.drop(1).dropLast(1).toSet())
    fun selected(name: String, from: Double, to: Double): BikeCourse {
        val lines = mutableListOf<List<RoutePoint>>()
        val pauses = mutableMapOf<Int, Long>()
        group.segments.forEachIndexed { i, _ ->
            val low = maxOf(from, offsets[i].toDouble())
            val high = minOf(to, offsets[i + 1] - 1.0)
            if (high > low) {
                if (lines.isNotEmpty()) group.pauseJoins[i]?.let { pauses[lines.size] = it }
                lines.add(slice.section(low, high))
            }
        }
        return BikeCourse(name, lines, pauseJoins = pauses)
    }
}
