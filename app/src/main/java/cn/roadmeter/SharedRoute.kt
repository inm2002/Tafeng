package cn.roadmeter

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** A null result must stop sharing. Only an explicit zero opts into sharing the original. */
internal fun privateSharedRoute(course: BikeCourse, radiusM: Int): BikeCourse? {
    if (radiusM == 0) return course
    if (radiusM != 200 && radiusM != 500 && radiusM != 1000) return null
    val start = course.segments.firstOrNull { it.isNotEmpty() }?.first()?.onSphere() ?: return null
    val end = course.segments.lastOrNull { it.isNotEmpty() }?.last()?.onSphere() ?: return null
    // Match weatherDistanceKm's spherical model. Include a millimetre for boundary rounding.
    val angle = (radiusM + 0.001) / 6_371_000.0
    val chord = 2 * sin(angle / 2)
    val sine = sin(angle)
    val kept = mutableListOf<List<RoutePoint>>()
    for (segment in course.segments) {
        var run = mutableListOf<RoutePoint>()
        var previous: SpherePoint? = null
        fun split() {
            if (run.size >= 2) kept.add(run)
            run = mutableListOf()
            previous = null
        }
        for (point in segment) {
            val current = point.onSphere() ?: return null
            if ((current - start).length <= chord || (current - end).length <= chord) {
                if (previous != null) split()
                continue
            }
            val from = previous
            if (from != null) {
                // Includes equivalent longitudes at the dateline and poles.
                if ((from - current).length < 1e-13) continue
                if (crossesPrivateArea(from, current, start, end, sine)) split()
            }
            run.add(point)
            previous = current
        }
        split()
    }
    // Never copy identifying text, waypoints or instructions to reconnect segments.
    return if (kept.isEmpty()) null else BikeCourse("骑行路线", kept)
}

/** Both endpoints are outside. Check the shorter great-circle arc, including a tangent. */
private fun crossesPrivateArea(
    a: SpherePoint, b: SpherePoint, start: SpherePoint, end: SpherePoint, sine: Double
): Boolean {
    val normal = a.cross(b - a)
    val length = normal.length
    if (length < 1e-13) return true // Antipodal endpoints have no unique shortest path.
    fun crosses(center: SpherePoint): Boolean {
        // Distance to the great circle, then check the nearest point lies on this arc.
        if (abs(center.dot(normal)) > sine * length) return false
        return center.dot(normal.cross(a)) >= 0 && center.dot(b.cross(normal)) >= 0
    }
    return crosses(start) || crosses(end)
}

private class SpherePoint(val x: Double, val y: Double, val z: Double) {
    val length get() = sqrt(dot(this))
    fun dot(other: SpherePoint) = x * other.x + y * other.y + z * other.z
    operator fun minus(other: SpherePoint) = SpherePoint(x - other.x, y - other.y, z - other.z)
    fun cross(other: SpherePoint) = SpherePoint(
        y * other.z - z * other.y, z * other.x - x * other.z, x * other.y - y * other.x
    )
}

private fun RoutePoint.onSphere(): SpherePoint? {
    val longitude = gpsLongitude()
    if (!validWeatherCoordinates(lat, longitude)) return null
    val phi = Math.toRadians(lat)
    val lambda = Math.toRadians(longitude)
    return SpherePoint(cos(phi) * cos(lambda), cos(phi) * sin(lambda), sin(phi))
}
