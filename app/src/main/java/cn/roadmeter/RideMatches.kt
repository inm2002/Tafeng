package cn.roadmeter

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.round

// Full rides need enough independent positions to distinguish shared intersections and short
// detours. Compare in travelled order, never by an unordered set of nearby GPS coordinates.
private const val minRouteM = 300.0
private const val spacingM = 12.0
private const val endpointM = 30.0
private const val maxSpreadM = 36.0
private const val normalSpreadM = 14.0
private const val maxLocalAdjustment = .02
private const val metresPerDegree = 6371000.0 * Math.PI / 180.0

private fun longitudeDelta(delta: Double) = delta - 360 * round(delta / 360)
private fun distanceTolerance(distanceM: Double) = maxOf(15.0, distanceM * .03)

private class RouteShape(size: Int) {
    val lat = DoubleArray(size)
    val lon = DoubleArray(size)
}

private class Offsets(size: Int) {
    val east = DoubleArray(size)
    val north = DoubleArray(size)
}

/** The comparison sheet allows any two rows to be chosen. Bound the diameter of the whole
 * group at every distance, not just A to B and A to C. No past tracks have to be retained. */
private class RouteBand(private val anchor: RouteShape) {
    private val scale = DoubleArray(anchor.lat.size) { metresPerDegree * cos(Math.toRadians(anchor.lat[it])) }
    private val low = Offsets(scale.size)
    private val high = Offsets(scale.size)
    private val offset = Offsets(scale.size)

    fun near(index: Int, lat: Double, lon: Double): Boolean =
        weatherDistanceKm(anchor.lat[index], anchor.lon[index], lat, lon) * 1000 <= endpointM

    // Even 0.4% drift over the first half of a 77 km ride shifts the middle by 77 m. Correct
    // only along the next local chord. Progress is strictly forward (0.98..1.02 cells per
    // step), pinned to both ends, never a nearest-road lookup across a hairpin or crossing.
    private fun align(path: RouteShape) {
        val end = scale.lastIndex
        var shift = 0.0
        for (i in scale.indices) {
            val at = i + shift
            val j = minOf(at.toInt(), end - 1)
            val dx = longitudeDelta(path.lon[j + 1] - path.lon[j]) * scale[i]
            val dy = (path.lat[j + 1] - path.lat[j]) * metresPerDegree
            val x = longitudeDelta(path.lon[j] - anchor.lon[i]) * scale[i] + dx * (at - j)
            val y = (path.lat[j] - anchor.lat[i]) * metresPerDegree + dy * (at - j)
            offset.east[i] = x
            offset.north[i] = y
            val lengthSquared = dx * dx + dy * dy
            if (lengthSquared > 4.0) {
                val along = (x * dx + y * dy) / lengthSquared
                shift -= along.coerceIn(-maxLocalAdjustment, maxLocalAdjustment)
            }
            val remaining = maxOf(0, end - i - 1)
            val bound = minOf(10.0, remaining * maxLocalAdjustment)
            shift = shift.coerceIn(-bound, bound)
        }
    }

    fun include(path: RouteShape): Boolean {
        align(path)
        var sum = 0.0
        var consecutive = 0
        for (i in scale.indices) {
            val y = offset.north[i]
            val x = offset.east[i]
            val height = maxOf(high.north[i], y) - minOf(low.north[i], y)
            val width = maxOf(high.east[i], x) - minOf(low.east[i], x)
            val squared = height * height + width * width
            val limit = if (i == 0 || i == scale.lastIndex) endpointM else maxSpreadM
            if (squared > limit * limit) return false
            // A sustained parallel side street can disappear in an otherwise excellent average.
            consecutive = if (squared > 20.0 * 20.0) consecutive + 1 else 0
            if (consecutive >= 7) return false
            sum += squared
        }
        if (sum > normalSpreadM * normalSpreadM * scale.size) return false
        // Commit only after every test. A rejected ride must not influence later comparisons.
        for (i in scale.indices) {
            low.north[i] = minOf(low.north[i], offset.north[i])
            high.north[i] = maxOf(high.north[i], offset.north[i])
            low.east[i] = minOf(low.east[i], offset.east[i])
            high.east[i] = maxOf(high.east[i], offset.east[i])
        }
        return true
    }
}

/** A transient, read-only comparison anchored to one saved ride. Equal fractions of measured
 * distance tolerate small differences in wheel/GPS distance without seeking across switchbacks. */
internal class RideMatchGroup(private val source: Ride) {
    private val intervals = ceil(source.distanceM / spacingM).toInt().coerceIn(1, 100_000)
    private var band: RouteBand? = null
    private var shortest = source.distanceM
    private var longest = source.distanceM

    val range: ClosedFloatingPointRange<Double> get() {
        val margin = distanceTolerance(source.distanceM)
        return source.distanceM - margin..source.distanceM + margin
    }

    fun nearEndpoints(startLat: Double, startLon: Double, endLat: Double, endLon: Double): Boolean {
        val route = band ?: return false
        return route.near(0, startLat, startLon) && route.near(intervals, endLat, endLon)
    }

    fun candidate(ride: Ride): Boolean {
        val end = ride.endMs ?: return false
        if (ride.status != "saved" || ride.isSimulated || end <= ride.startMs ||
            !ride.distanceM.isFinite() || ride.distanceM < minRouteM) return false
        val lower = minOf(shortest, ride.distanceM)
        return maxOf(longest, ride.distanceM) - lower <= distanceTolerance(lower)
    }

    fun add(ride: Ride, points: Sequence<Sample>, events: List<RideEvent>, checkActive: () -> Unit): Boolean {
        if (!candidate(ride) || events.any { it.reason == "interrupted" }) return false
        if ((band == null) != (ride.id == source.id && ride.startMs == source.startMs)) return false
        val shape = resample(ride, points, replayPauses(ride, events), checkActive) ?: return false
        val existing = band
        if (existing == null) band = RouteBand(shape) else if (!existing.include(shape)) return false
        shortest = minOf(shortest, ride.distanceM)
        longest = maxOf(longest, ride.distanceM)
        return true
    }

    private fun resample(
        ride: Ride, points: Sequence<Sample>, pauses: List<ReplayPause>, checkActive: () -> Unit
    ): RouteShape? {
        val shape = RouteShape(intervals + 1)
        val step = ride.distanceM / intervals
        var last: Sample? = null
        var next = 0
        var rows = 0
        var travelled = 0.0
        var leftStart = false
        for (fix in points) {
            if (rows++ % 128 == 0) checkActive()
            if (fix.lat == null && fix.lon == null) continue
            if (!fix.hasRoutePosition() || !fix.distanceM.isFinite() || fix.distanceM < 0 ||
                fix.timeMs !in ride.startMs..ride.endMs!!) return null
            if (fix.horizontalAccuracyM?.let { it !in 0.0..35.0 } == true ||
                fix.fixObservedMs?.let { fix.timeMs - it !in -1000L..5000L } == true) continue
            val before = last
            last = fix
            if (before == null) {
                if (fix.distanceM > endpointM || fix.timeMs - ride.startMs > 15_000) return null
                if (band?.near(0, fix.lat!!, fix.lon!!) == false) return null
                shape.lat[next] = fix.lat!!
                shape.lon[next++] = fix.lon!!
                continue
            }
            val delta = fix.distanceM - before.distanceM
            if (delta < 0 || fix.distanceM > ride.distanceM + 1) return null
            val dt = (fix.fixObservedMs ?: fix.timeMs) - (before.fixObservedMs ?: before.timeMs)
            val lat = before.lat!!
            val lon = before.lon!!
            if (!leftStart) leftStart = weatherDistanceKm(shape.lat[0], shape.lon[0], lat, lon) >= .06
            if (fix.segment != before.segment) {
                if (!shouldLinkPause(before, fix, pauses)) return null
            } else {
                if (dt !in 1L..5000L || fix.timeMs - before.timeMs !in 0L..5000L) return null
                val chord = weatherDistanceKm(lat, lon, fix.lat!!, fix.lon!!) * 1000
                if (maxOf(delta, chord) > .04 * dt + 12) return null
                if (delta > 0) travelled += chord
            }
            if (delta == 0.0) continue
            while (next < intervals && next * step <= fix.distanceM) {
                val fraction = ((next * step - before.distanceM) / delta).coerceIn(0.0, 1.0)
                shape.lat[next] = lat + fraction * (fix.lat!! - lat)
                shape.lon[next] = longitudeDelta(lon + fraction * longitudeDelta(fix.lon!! - lon))
                next++
            }
        }
        val finish = last ?: return null
        val stop = pauses.lastOrNull()?.takeIf { it.recordedStop && it.resumeMs == null }?.startMs ?: ride.endMs!!
        if (stop - finish.timeMs > 15_000 || ride.distanceM - finish.distanceM > endpointM) return null
        if (!leftStart || abs(travelled - ride.distanceM) > ride.distanceM * .20) return null
        for (i in next..intervals) {
            shape.lat[i] = finish.lat!!
            shape.lon[i] = finish.lon!!
        }
        return shape
    }
}
