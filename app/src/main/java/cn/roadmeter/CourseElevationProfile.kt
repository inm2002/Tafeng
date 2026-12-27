package cn.roadmeter

import kotlin.math.abs

/**
 * A GPX profile is a course prediction only. Never mix heights from different datums
 * or use them to replace the rider's measured altitude or ascent.
 */
internal fun courseElevationProfile(course: BikeCourse, cached: TerrainProfile? = null): TerrainProfile? {
    val local = cached?.takeIf { it.totalAscentM != null }
    if (local != null && local.coverage >= .99999) return local
    val elevations = course.embeddedElevations ?: return local
    val raw = ArrayList<TerrainSample>()
    val issue = sampleTerrainPath(course) { distance, segment, edge, length, t ->
        val start = elevations[segment][edge - 1]
        val end = elevations[segment][edge]
        val height = interpolateCourseHeight(start, end, length, t)
        raw += TerrainSample(distance, height, segment)
        true
    }
    if (issue != null) return local
    val profile = analyzeTerrain(smoothCourseHeights(raw), fromGpx = true)
    // Prefer the more complete source. A handful of stray <ele> tags isn't a profile.
    return profile.takeIf { it.coverage >= .8 && it.coverage > (local?.coverage ?: 0.0) } ?: local
}

/**
 * A constant gradient puts the center on the chord between each pair of neighbours.
 * Retain gentle undulations within the ascent deadband. Only apply the full smoothing
 * window to sharp deviations. A fixed 240 m window erases short rolling climbs.
 */
private fun smoothCourseHeights(samples: List<TerrainSample>): List<TerrainSample> =
    samples.mapIndexed { i, center ->
        var sum = center.elevationM ?: return@mapIndexed center
        val original = sum
        var residual = 0.0
        var count = 1
        for (step in 1..4) {
            val a = samples.getOrNull(i - step) ?: break
            val b = samples.getOrNull(i + step) ?: break
            if (a.segment != center.segment || b.segment != center.segment) break
            val left = a.elevationM ?: break
            val right = b.elevationM ?: break
            residual = maxOf(residual, abs(original - (left + right) * .5))
            sum += left + right
            count += 2
        }
        val weight = (residual / terrainRiseThresholdM - 1.0).coerceIn(0.0, 1.0)
        center.copy(elevationM = original + weight * (sum / count - original))
    }
