package cn.roadmeter

import kotlin.math.abs

/**
 * Metadata belongs to the exact point sequence. Geometry-only equality, hashing and
 * copy(name=...) stay unchanged. Geometry edits must map the heights explicitly.
 */
internal class ElevatedLine(
    private val points: List<RoutePoint>,
    val meters: List<Double?>
) : AbstractList<RoutePoint>(), RandomAccess {
    init { require(points.size == meters.size) }
    override val size get() = points.size
    override fun get(index: Int) = points[index]

    /** SegmentSlice keeps every interior vertex. Only its two gates can be new points. */
    fun clipped(path: List<RoutePoint>, from: Double, to: Double): ElevatedLine {
        fun height(position: Double): Double? {
            val edge = position.toInt()
            if (position == edge.toDouble()) return meters[edge]
            val a = points[edge]
            val b = points[edge + 1]
            val length = 1000 * weatherDistanceKm(a.lat, a.gpsLongitude(), b.lat, b.gpsLongitude())
            return interpolateCourseHeight(meters[edge], meters[edge + 1], length, position - edge)
        }
        return ElevatedLine(path, List(path.size) { i ->
            when (i) {
                0 -> height(from)
                path.lastIndex -> height(to)
                else -> meters[from.toInt() + i]
            }
        })
    }
}

// Never fill missing heights, long straight shortcuts or abrupt datum changes.
internal fun interpolateCourseHeight(start: Double?, end: Double?, length: Double, t: Double): Double? = when {
    start == null || end == null -> null
    length > 500 || abs(end - start) > 50 + .35 * length -> null
    else -> start + (end - start) * t
}

internal fun List<RoutePoint>.reversedCourseLine(): List<RoutePoint> =
    if (this is ElevatedLine) ElevatedLine(reversed(), meters.reversed()) else reversed()

internal fun embeddedProfile(segments: List<List<RoutePoint>>): List<List<Double?>>? {
    if (segments.none { it is ElevatedLine }) return null
    // Some exporters emit only zeroes for unknown elevation. An isolated valid
    // observation does not describe even one edge, nor do points across a break.
    val profile = segments.map { line ->
        val heights=(line as? ElevatedLine)?.meters ?: return@map null
        val reliable = (1 until heights.size).any { i ->
            val a = heights[i-1]
            val b = heights[i]
            a != null && b != null && (a != 0.0 || b != 0.0)
        }
        if (reliable) heights else null
    }
    if (profile.all { it == null }) return null
    return profile.mapIndexed { index, heights ->
        heights ?: java.util.Collections.nCopies<Double?>(segments[index].size,null)
    }
}
