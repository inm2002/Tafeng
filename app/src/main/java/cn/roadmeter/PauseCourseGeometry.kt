package cn.roadmeter

import android.content.Context
import kotlin.math.*

internal sealed interface PauseRoadMatch {
    data class Found(val path: List<RoutePoint>) : PauseRoadMatch
    object Conflict : PauseRoadMatch
    object NeedsRecordedPass : PauseRoadMatch
    object Unavailable : PauseRoadMatch
}

internal typealias PauseRoadLookup = (List<RoutePoint>, List<RoutePoint>, Double) -> PauseRoadMatch

/** Optional local map check against obstacles along the actual, offset-corrected geometry. */
internal interface PauseBridgeValidator {
    fun permitsBridge(path: List<RoutePoint>, recordedPass: Boolean): Boolean
}

internal fun derivedRecordedCourse(context: Context, name: String, samples: List<Sample>, pauses: List<ReplayPause>): BikeCourse =
    deriveRecordedGeometry(name, samples, pauses, localPauseRoadLookup(context))

internal fun derivedStoredCourse(context: Context, course: BikeCourse): BikeCourse {
    if (course.pauseJoins.isEmpty()) return course
    val known = course.pauseJoins.filterKeys { course.validPauseJoin(it) != null }
    return joinCoursePauses(course, known, emptyMap(), localPauseRoadLookup(context))
}

internal fun deriveRecordedGeometry(
    name: String, samples: List<Sample>, pauses: List<ReplayPause>,
    roads: PauseRoadLookup = { _, _, _ -> PauseRoadMatch.Unavailable }
): BikeCourse = courseFromRuns(name, recordedRuns(samples), pauses, roads)

/** The 1.1.1 exporter attempted only automatic stops, without the near-restart shortcut. */
internal fun courseFromRuns(
    name: String, runs: List<RecordedRun>, pauses: List<ReplayPause>, roads: PauseRoadLookup,
    legacyExport: Boolean = false
): BikeCourse {
    val nearby = mutableSetOf<Int>()
    val joins = recordedPauseJoins(runs, pauses) { i, pause ->
        val left = runs[i-1]
        val right = runs[i]
        val gap = pauseDistance(left.points.last(), right.points.first())
        if (!plausibleStop(left.last, right.first, gap)) return@recordedPauseJoins false
        if (!legacyExport && nearRestart(pause, left.last, right.first, gap)) nearby.add(i)
        // Only automatic pauses can use the longer road-matching fallback.
        pause.automatic || i in nearby
    }
    val accuracy = joins.keys.associateWith { pauseAccuracy(runs, it) }
    return joinCoursePauses(BikeCourse(name, runs.map { it.points }), joins, accuracy, roads, nearby)
}

private fun pauseAccuracy(runs: List<RecordedRun>, i: Int) =
    listOfNotNull(runs[i - 1].last.horizontalAccuracyM, runs[i].first.horizontalAccuracyM)
        .filter { it.isFinite() && it > 0 }.maxOrNull()

/** Only called after an exact GPX comparison. Keep every previously exported road vertex.
 * Automatic joins may have reduced the number of boundaries, but cannot reorder them. */
internal fun repairManualStops(course: BikeCourse, runs: List<RecordedRun>, pauses: List<ReplayPause>,
                               roads: PauseRoadLookup): BikeCourse? {
    val manual = recordedPauseJoins(runs, pauses) { i, pause ->
        pause.reason == "manual" && shouldLinkPause(runs[i - 1].last, runs[i].first, pauses)
    }
    if (manual.size != course.segments.size - 1) return null
    val indices = manual.keys.sorted()
    val joins = (1 until course.segments.size).associateWith { manual.getValue(indices[it - 1]) }
    val accuracy = joins.keys.associateWith { pauseAccuracy(runs, indices[it - 1]) }
    return joinCoursePauses(course, joins, accuracy, roads, joins.keys).takeIf { it.segments.size == 1 }
}

private fun joinCoursePauses(
    course: BikeCourse, joins: Map<Int, Long>, accuracy: Map<Int, Double?>, roads: PauseRoadLookup,
    nearby: Set<Int> = emptySet()
): BikeCourse {
    if (joins.isEmpty()) return course.copy(pauseJoins = emptyMap())
    val visits by lazy { PauseVisitIndex(course.segments) }
    val stationary = stationaryRestarts(course.segments, joins, accuracy, roads)
    val sections = mutableListOf<MutableList<RoutePoint>>()
    for ((index, line) in course.segments.withIndex()) {
        val duration = joins[index]
        val previous = course.segments.getOrNull(index - 1)
        val bridge = if (index in stationary) emptyList() else if (duration != null && (duration in 1..3_600_000 || index in nearby) && previous != null &&
            previous.size >= 2 && line.size >= 2 && (accuracy[index] ?: 0.0) <= 35) {
            val approach = pauseContext(previous.asReversed()).asReversed()
            val departure = pauseContext(line)
            val gap = PauseGap(approach, departure)
            gap.bridge(accuracy[index], roads, index in nearby) { visits.find(index, gap) }
        } else null
        if (bridge == null) {
            sections.add(line.toMutableList())
        } else {
            val target = sections.last()
            for (p in bridge) if (target.last() != p) target.add(p)
            if (target.last() == line.first()) target.addAll(line.subList(1, line.size)) else target.addAll(line)
        }
    }
    return course.copy(segments = sections, pauseJoins = emptyMap())
}

/** At a traffic light a brief automatic restart can produce just one stationary fix.
 * Judge the entire cluster against one position; successive small jumps must not add up. */
private fun stationaryRestarts(
    lines: List<List<RoutePoint>>, joins: Map<Int,Long>, accuracy: Map<Int,Double?>, roads: PauseRoadLookup
): Set<Int> = buildSet {
    var i = 1
    while (i < lines.lastIndex) {
        if (lines[i].size != 1) { i++; continue }
        val first = i
        while (i < lines.size && lines[i].size == 1) i++
        if (i == lines.size || lines[i].size < 2 || lines[first-1].size < 2) continue
        val indices = first..i
        val origin = lines[first-1].last()
        if (indices.any { k -> (joins[k] ?: 0L) !in 1L..600_000L || (accuracy[k] ?: 0.0) > 12 ||
                    pauseDistance(origin, lines[k].first()) > 3.0 }) continue
        val before = pauseContext(lines[first-1].asReversed()).asReversed()
        val after = pauseContext(lines[i])
        val gap = PauseGap(before, after)
        val incoming = gap.approach ?: continue
        val outgoing = gap.departure ?: continue
        if (incoming.dot(outgoing) < .75) continue
        val map = roads(before, after, 10.0)
        if (map === PauseRoadMatch.Conflict || map === PauseRoadMatch.NeedsRecordedPass) continue
        if (roads is PauseBridgeValidator && !roads.permitsBridge(listOf(origin) + indices.map { lines[it].first() }, false)) continue
        addAll(indices)
    }
}

/** Only a local neighbourhood is evidence about the bearing at a stop. */
private fun pauseContext(points: List<RoutePoint>): List<RoutePoint> {
    var travelled = 0.0
    var end = 1
    while (end < points.size && end < 96 && travelled < 50) {
        travelled += pauseDistance(points[end - 1], points[end])
        end++
    }
    return points.subList(0, end)
}

internal fun pauseDistance(a: RoutePoint, b: RoutePoint) =
    1000 * weatherDistanceKm(a.lat, a.gpsLongitude(), b.lat, b.gpsLongitude())

internal data class PauseVector(val x: Double, val y: Double) {
    val length get() = hypot(x, y)
    operator fun times(factor: Double) = PauseVector(x * factor, y * factor)
    operator fun minus(other: PauseVector) = PauseVector(x - other.x, y - other.y)
    operator fun plus(other: PauseVector) = PauseVector(x + other.x, y + other.y)
    fun dot(other: PauseVector) = x * other.x + y * other.y
    fun cross(other: PauseVector) = x * other.y - y * other.x
    fun unit() = this * (1 / length)
}

internal class PauseGap(val before: List<RoutePoint>, val after: List<RoutePoint>) {
    val start = before.last()
    val end = after.first()
    private val lonScale = 111195.0 * cos(Math.toRadians(start.lat))
    fun vector(point: RoutePoint) = PauseVector(
        ((point.gpsLongitude() - start.gpsLongitude() + 540) % 360 - 180) * lonScale,
        (point.lat - start.lat) * 111195.0)
    private fun point(v: PauseVector) = RoutePoint(start.lat + v.y / 111195.0, start.lon + v.x / lonScale)
    val chord = vector(end)
    val distance = chord.length

    // Use bearings at two scales so a wandering fix at rest cannot define an approach.
    private fun direction(line: List<RoutePoint>, incoming: Boolean): PauseVector? {
        val base = vector(line.first())
        var near: PauseVector? = null
        for (p in line.drop(1)) {
            val delta = (vector(p) - base) * if (incoming) -1.0 else 1.0
            if (delta.length > 55) return null
            if (delta.length >= 7 && near == null) near = delta.unit()
            if (delta.length >= 18) {
                val far = delta.unit()
                return far.takeIf { near != null && near.dot(far) >= .85 }
            }
        }
        return null
    }

    val approach by lazy { direction(before.asReversed(), true) }
    val departure by lazy { direction(after, false) }

    fun bridge(accuracy: Double?, roads: PauseRoadLookup, nearby: Boolean, otherVisit: () -> PauseRoadMatch): List<RoutePoint>? {
        if (distance > 120 || abs(lonScale) < 1.0) return null
        val radius = ((accuracy ?: 9.0) + 7).coerceIn(8.0, 30.0)
        val road = roads(before, after, radius)
        if (road === PauseRoadMatch.Conflict) return null
        fun checked(middle: List<RoutePoint>?, recordedPass: Boolean = false): List<RoutePoint>? {
            if (middle == null || roads !is PauseBridgeValidator) return middle
            return middle.takeIf { roads.permitsBridge(listOf(start) + it + end, recordedPass) }
        }
        // A restart within GNSS error does not need an inferred detour or a minimum
        // length of approach. Keep explicit barrier and disconnected-road vetoes.
        if (nearby && distance <= sameStopRadiusM && road !== PauseRoadMatch.NeedsRecordedPass) return checked(emptyList())
        if (road is PauseRoadMatch.Found) {
            // On a longer gap a second, incompatible route between the same approaches
            // is evidence that even a geometrically good map match is not unique.
            if (distance >= 25) {
                val visit = otherVisit()
                if (visit === PauseRoadMatch.Conflict ||
                    visit is PauseRoadMatch.Found && !samePauseCorridor(this, road.path, visit.path)) return null
            }
            return checked(adapt(road.path, radius))
        }
        when (val visit = otherVisit()) {
            is PauseRoadMatch.Found -> return checked(adapt(visit.path, minOf(radius, 12.0)), recordedPass=true)
            PauseRoadMatch.Conflict, PauseRoadMatch.NeedsRecordedPass -> return null
            PauseRoadMatch.Unavailable -> Unit
        }
        if (road === PauseRoadMatch.NeedsRecordedPass) return null
        if (accuracy != null && accuracy > 18) return null
        if (distance <= 4) return checked(emptyList())
        if (distance > 30) return null
        val a = approach ?: return null
        val b = departure ?: return null
        // Both sides continue along the chord. A lateral jump to a parallel road fails this test.
        val entryMiss = abs(chord.cross(a))
        val exitMiss = abs(chord.cross(b))
        val aligned = entryMiss <= 4 && exitMiss <= 4 && a.dot(b) > .8
        // A bearing measured farther down a gentle bend can differ from the short missing
        // chord. Require the other observed approach to line up closely in that case.
        val gentleBend = a.dot(b) > .9 && minOf(entryMiss,exitMiss) <= 2 &&
            maxOf(entryMiss,exitMiss) <= minOf(6.0, distance * .42)
        if (chord.dot(a) > 0 && chord.dot(b) > 0 && (aligned || gentleBend)) return checked(emptyList())

        // Short corner: extend the measured incoming ray and trace the outgoing ray backwards.
        // Both must reach the same nearby corner in travel order. Never extrapolate a U-turn.
        val cross = a.cross(b)
        if (abs(cross) < .42 || a.dot(b) < -.75) return null
        val into = chord.cross(b) / cross
        val out = a.cross(chord) / cross
        if (into < -1.5 || out < -1.5 || into + out > distance * 1.65 + 2) return null
        return checked(if (into < 1.5 || out < 1.5) emptyList() else listOf(point(a * into)))
    }

    /** Blend endpoint offsets along the matched shape, avoiding sideways spurs at either end. */
    private fun adapt(path: List<RoutePoint>, radius: Double): List<RoutePoint>? {
        if (path.size !in 2..512 || path.any { !validWeatherCoordinates(it.lat, it.gpsLongitude()) }) return null
        val first = vector(path.first())
        val lastOffset = vector(path.last()) - chord
        if (first.length > radius || lastOffset.length > radius || (first - lastOffset).length > minOf(12.0, radius)) return null
        val lengths = DoubleArray(path.size)
        for (i in 1 until path.size) lengths[i] = lengths[i-1] + pauseDistance(path[i-1], path[i])
        val total = lengths.last()
        if (total < maxOf(.1, distance * .4) || total > distance * 1.9 + 10) return null
        return (1 until path.lastIndex).map { i ->
            val f = lengths[i] / total
            point(vector(path[i]) - first * (1-f) - lastOffset * f)
        }
    }
}
