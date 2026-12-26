package cn.roadmeter

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max

/** Another uninterrupted pass over the same road can supply geometry even without map data. */
internal class PauseVisitIndex(private val lines: List<List<RoutePoint>>) {
    private data class Fix(val line: Int, val position: Int, val longitude: Double)
    private data class Visit(val path: List<RoutePoint>, val residual: Double)
    private val bands = mutableMapOf<Int, MutableList<Fix>>()
    private fun band(latitude: Double) = floor(latitude * 10_000).toInt()

    init {
        lines.forEachIndexed { line, points ->
            points.forEachIndexed { i, p ->
                bands.getOrPut(band(p.lat)) { mutableListOf() }.add(Fix(line,i,p.gpsLongitude()))
            }
        }
        bands.values.forEach { row -> row.sortBy { it.longitude } }
    }

    private fun nearbyFixes(start: RoutePoint, tolerance: Double): List<Fix>? {
        val degrees = tolerance / 111195.0
        val width = degrees / cos(Math.toRadians(start.lat)).coerceAtLeast(1e-9)
        val west = start.gpsLongitude() - width
        val east = start.gpsLongitude() + width
        val spans = when {
            width >= 180 -> listOf(-180.0..180.0)
            west <= -180 -> listOf(-180.0..east, west+360..180.0)
            east >= 180 -> listOf(west..180.0, -180.0..east-360)
            else -> listOf(west..east)
        }
        val found = mutableListOf<Fix>()
        for (latitude in band(start.lat-degrees)..band(start.lat+degrees)) {
            val row = bands[latitude] ?: continue
            for (span in spans) {
                var low = 0
                var high = row.size
                while (low<high) {
                    val mid = (low+high) ushr 1
                    if (row[mid].longitude < span.start) low=mid+1 else high=mid
                }
                while (low<row.size && row[low].longitude <= span.endInclusive) {
                    if (found.size >= 384) return null
                    found.add(row[low++])
                }
            }
        }
        return found
    }

    // A different lap in the same uninterrupted line is independent evidence. Omit the
    // observed approaches themselves, including fixes used only to establish a bearing.
    private fun awayFromPause(line: List<RoutePoint>, atStart: Boolean): IntRange {
        if (line.isEmpty()) return IntRange.EMPTY
        var at = if (atStart) 0 else line.lastIndex
        val step = if (atStart) 1 else -1
        var metres = 0.0
        while (at + step in line.indices) {
            metres += pauseDistance(line[at],line[at + step])
            at += step
            if (metres > 60) return if (atStart) at..line.lastIndex else 0..at
        }
        return IntRange.EMPTY
    }

    fun find(boundary: Int, gap: PauseGap): PauseRoadMatch {
        if (boundary !in 1 until lines.size) return PauseRoadMatch.Unavailable
        val approach = gap.approach ?: return PauseRoadMatch.Unavailable
        val departure = gap.departure ?: return PauseRoadMatch.Unavailable
        val tolerance = 8.0
        val fixes = nearbyFixes(gap.start, tolerance) ?: return PauseRoadMatch.Conflict
        val visits = mutableListOf<Visit>()
        val before = awayFromPause(lines[boundary-1], false)
        val after = awayFromPause(lines[boundary], true)
        var searchedEdges = 0
        var candidatePoints = 0
        for (fix in fixes) {
            val line = lines[fix.line]
            val allowed = when(fix.line) {
                boundary-1 -> before
                boundary -> after
                else -> line.indices
            }
            if (fix.position !in allowed) continue
            val firstOffset = gap.vector(line[fix.position])
            if (firstOffset.length > tolerance) continue
            for (step in listOf(1, -1)) {
                val fromDirection = tangent(line, fix.position, -step, gap, allowed) ?: continue
                if (fromDirection.dot(approach) > -.86) continue
                var length = 0.0
                var previous = fix.position
                var end = previous + step
                val bridgeLimit = gap.distance * 1.9 + 10
                // A longer local detour cannot be inserted, but a witnessed arrival by
                // that detour contradicts a short cut. Never search an entire outing.
                var searchLimit = minOf(600.0, gap.distance * 4 + 60)
                var reachedExit = false
                while (end in allowed && abs(end - fix.position) < 256) {
                    // A short restart on a circuit can match many overlapping windows
                    // of the same pass. Bound the actual search, not the number of laps.
                    if (++searchedEdges > 32_768) return PauseRoadMatch.Conflict
                    length += pauseDistance(line[previous], line[end])
                    if (length > searchLimit) break
                    val offset = gap.vector(line[end]) - gap.chord
                    if (offset.length <= tolerance && (firstOffset-offset).length <= 5 &&
                        length >= max(1.0, gap.distance * .65)) {
                        val direction = tangent(line, end, step, gap, allowed)
                        if (direction != null && direction.dot(departure) >= .86) {
                            if (length > bridgeLimit) {
                                if (reachedExit) break
                                return PauseRoadMatch.Conflict
                            }
                            reachedExit = true
                            // Once this pass has exited, a later lap returning to the same
                            // junction is not an alternative path within this pass.
                            searchLimit = minOf(searchLimit, length + 2*tolerance)
                            val indices = if (step > 0) fix.position..end else fix.position downTo end
                            candidatePoints += abs(end - fix.position) + 1
                            if (candidatePoints > 8192) return PauseRoadMatch.Conflict
                            visits.add(Visit(indices.map { line[it] }, firstOffset.length + offset.length))
                        }
                    }
                    previous = end
                    end += step
                }
            }
        }
        val best = visits.minByOrNull { it.residual } ?: return PauseRoadMatch.Unavailable
        // A better snap can select a representative of one corridor, never choose between
        // two ridden paths that start and end at the same junctions.
        val shapes = visits.map { alignedPauseShape(gap, it.path) ?: return PauseRoadMatch.Conflict }
        // At equal progress, two paths within half the tolerance of the same chord
        // are within tolerance of one another. This also holds between linear vertices.
        if (shapes.all { it.followsChord(gap.chord) }) return PauseRoadMatch.Found(best.path)
        var comparisons = 0
        for ((i, other) in shapes.withIndex()) {
            for (j in 0 until i) {
                val prior = shapes[j]
                // Count vertex evaluations so many almost-identical laps cannot force
                // quadratic work for every pause. Ambiguity is preferable to guessing.
                comparisons += prior.points.size + other.points.size
                if (comparisons > 65_536 || !prior.agreesWith(other)) return PauseRoadMatch.Conflict
            }
        }
        return PauseRoadMatch.Found(best.path)
    }

    private fun tangent(line: List<RoutePoint>, at: Int, step: Int, gap: PauseGap, allowed: IntRange): PauseVector? {
        val origin = gap.vector(line[at])
        var i = at + step
        while (i in allowed && abs(i-at) <= 40) {
            val delta = gap.vector(line[i]) - origin
            if (delta.length >= 12) return delta.unit().takeIf { delta.length <= 42 }
            i += step
        }
        return null
    }

}

private const val corridorToleranceM = 8.0

private class PauseShape(val points: List<PauseVector>, private val fractions: DoubleArray) {
    fun followsChord(chord: PauseVector) = points.indices.all { i ->
        (points[i] - chord * fractions[i]).length <= corridorToleranceM / 2
    }

    fun agreesWith(other: PauseShape): Boolean {
        var i=0
        var j=0
        // Both polylines are linear between consecutive vertices. Check every breakpoint
        // of either one in travel order; shared vertices traversed in reverse can differ.
        while(i < points.lastIndex && j < other.points.lastIndex) {
            val next=minOf(fractions[i+1],other.fractions[j+1])
            if((at(i,next)-other.at(j,next)).length > corridorToleranceM)return false
            if(next==fractions[i+1])i++
            if(next==other.fractions[j+1])j++
        }
        return true
    }

    private fun at(i:Int, f:Double):PauseVector =
        points[i]+(points[i+1]-points[i])*((f-fractions[i])/(fractions[i+1]-fractions[i]))
}

private fun alignedPauseShape(gap:PauseGap,path:List<RoutePoint>):PauseShape? {
    if(path.size !in 2..512) return null
    val points=ArrayList<PauseVector>(path.size)
    val lengths=DoubleArray(path.size)
    for(p in path) {
        val v=gap.vector(p)
        if(!v.x.isFinite() || !v.y.isFinite()) return null
        if(points.isNotEmpty()) {
            val d=(v-points.last()).length
            if(d < .001)continue
            lengths[points.size]=lengths[points.lastIndex]+d
        }
        points.add(v)
    }
    if(points.size < 2)return null
    val total=lengths[points.lastIndex]
    val startOffset=points.first()
    val endOffset=points.last()-gap.chord
    if(startOffset.length>30 || endOffset.length>30 || (startOffset-endOffset).length>12)return null
    for(i in points.indices) {
        val fraction=lengths[i]/total
        lengths[i]=fraction
        // Compensate for measured endpoint offsets just as the displayed bridge does.
        points[i]=points[i]-startOffset*(1-fraction)-endOffset*fraction
    }
    return PauseShape(points,lengths)
}

internal fun samePauseCorridor(gap:PauseGap,first:List<RoutePoint>,second:List<RoutePoint>):Boolean {
    val a=alignedPauseShape(gap,first) ?: return false
    val b=alignedPauseShape(gap,second) ?: return false
    return a.agreesWith(b)
}
