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

private fun recordedAutoPauseJoins(runs: List<RecordedRun>, pauses: List<ReplayPause>) =
    recordedPauseJoins(runs, pauses) { _, pause -> pause.automatic }

internal fun BikeCourse.segmentSections(): List<BikeCourse> = sections(null)

/** Assign cues against the original course. Looking up a cue on each nearby section
 * separately would copy it onto parallel roads. Ordinary segment checks need no cue index. */
internal fun BikeCourse.trimSections(): List<BikeCourse> {
    if (cues.isEmpty()) return segmentSections()
    val owners = IntArray(segments.size) { -1 }
    val groups = sections(owners)
    if (groups.size <= 1) return groups.map { it.copy(cues = cues) }
    val assigned = placedCourseCues(this).groupBy({ owners[it.segment] }, { it.cue })
    return groups.mapIndexed { i, group -> group.copy(cues = assigned[i].orEmpty()) }
}

private fun BikeCourse.sections(owners: IntArray?): List<BikeCourse> {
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
        owners?.fill(result.size, start, end)
        result.add(BikeCourse(name, segments.subList(start, end), pauseJoins = joins))
        start = end
    }
    return result
}

/** Count only measured edges. Raw tracks break at every gap, validated pause joins stay together. */
internal fun reachesSegmentMinimum(route: List<List<RoutePoint>>, joined: Boolean = false): Boolean {
    var meters = 0.0
    for (line in route) {
        if (!joined) meters = 0.0
        for (i in 1 until line.size) {
            val a = line[i - 1]
            val b = line[i]
            meters += 1000 * weatherDistanceKm(a.lat, a.gpsLongitude(), b.lat, b.gpsLongitude())
            if (reachesMinimumSegmentDistance(meters)) return true
        }
    }
    return false
}

internal fun initialSegmentSection(lines:List<BikeCourse>)=lines.indexOfFirst {
    reachesSegmentMinimum(it.segments, joined=true)
}.coerceAtLeast(0)

/** Map coordinates are fractional indices. A pause has two indices at one measured distance. */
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
    fun metersAt(position: Double): Double {
        if (points.size < 2 || position.isNaN() || position <= 0.0) return 0.0
        if (position >= points.lastIndex) return length
        val i = position.toInt()
        return meters[i] + (position - i) * (meters[i + 1] - meters[i])
    }

    fun position(fraction: Float, end: Boolean = false): Double = positionAt(length * fraction, end)

    fun positionAt(meters: Double, end: Boolean = false): Double {
        if (points.size < 2 || meters.isNaN() || meters <= 0.0) return 0.0
        if (meters >= length) return points.lastIndex.toDouble()
        return locate(meters, end)
    }

    private fun locate(target: Double, end: Boolean): Double {
        val at = meters.binarySearch(target)
        val hi = -at - 1
        // Avoid a microscopic stub when a typed metre value differs from a pause gate by rounding.
        var i = when {
            at >= 0 -> at
            target - meters[hi - 1] < 1e-6 -> hi - 1
            meters[hi] - target < 1e-6 -> hi
            else -> return hi - 1 + (target - meters[hi - 1]) / (meters[hi] - meters[hi - 1])
        }
        if (end) while (i > 0 && meters[i-1] == meters[i]) i--
        else while (i < meters.lastIndex && meters[i+1] == meters[i]) i++
        return i.toDouble()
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
        group.segments.forEachIndexed { i, line ->
            val low = maxOf(from, offsets[i].toDouble())
            val high = minOf(to, offsets[i + 1] - 1.0)
            if (high > low) {
                if (lines.isNotEmpty()) group.pauseJoins[i]?.let { pauses[lines.size] = it }
                val path = slice.section(low, high)
                lines.add(if (line is ElevatedLine) line.clipped(path, low - offsets[i], high - offsets[i]) else path)
            }
        }
        return BikeCourse(name, lines, pauseJoins = pauses)
    }

    fun selectedCourse(name: String, from: Double, to: Double): BikeCourse {
        val result = selected(name, from, to)
        if (result.segments.isEmpty() || group.cues.isEmpty()) return result
        val startM = slice.metersAt(from)
        val endM = slice.metersAt(to)
        val cues = placedCourseCues(group).mapNotNull { match ->
            val line = match.segment
            // The two pause endpoints share a distance. Also require a selected edge on this line.
            // Use navigation's 2 cm matching tolerance for projections at the cut itself.
            match.cue.takeIf {
                offsets[line] < to && offsets[line+1] - 1 > from &&
                    match.distanceM >= startM - .02 && match.distanceM <= endM + .02
            }
        }
        return result.copy(cues = cues)
    }
}
