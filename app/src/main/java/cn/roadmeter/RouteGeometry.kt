package cn.roadmeter

import kotlin.math.abs
import kotlin.math.round

internal data class RoutePoint(val lat: Double, val lon: Double)

/** Longitude is unwrapped so a short dateline crossing fits into one viewport. */
internal fun routeSegments(samples: List<Sample>): List<List<RoutePoint>> {
    val runs = mutableListOf<MutableList<RoutePoint>>()
    var previous: Sample? = null
    var lastLongitude: Double? = null
    for (sample in samples) {
        val lat = sample.lat
        val lng = sample.lon
        // The recorder also ticks between real GNSS fixes, particularly on older phones.
        // A missing slot is not evidence of a lost segment; the next actual fix supplies the gap.
        if (lat == null && lng == null) continue
        if (lat == null || lng == null || lat !in -90.0..90.0 || lng !in -180.0..180.0) {
            previous = null
            continue
        }
        val offset = lastLongitude?.let { round((it - lng) / 360) * 360 } ?: 0.0
        val point = RoutePoint(lat, lng + offset)
        val last = previous
        if (last == null || sample.segment != last.segment || sample.timeMs - last.timeMs !in 0L..5_000L) {
            runs.add(mutableListOf(point))
        } else if (runs.last().last() != point) {
            runs.last().add(point)
        }
        lastLongitude = point.lon
        previous = sample
    }
    return runs
}

internal fun List<List<RoutePoint>>.coordinatesJson(): String =
    joinToString(prefix = "[", postfix = "]", separator = ",") { run ->
        run.joinToString(prefix = "[", postfix = "]", separator = ",") { "[${it.lat},${it.lon}]" }
    }

internal fun RoutePoint.gpsLongitude(): Double =
    if (abs(lon) <= 180) lon else ((lon + 180) % 360 + 360) % 360 - 180
