package cn.roadmeter

import kotlin.math.roundToLong

/** Recomputing a clipped edge from lat/lon can round an exact 60 m just below the limit. */
internal fun reachesMinimumSegmentDistance(meters: Double) = meters.isFinite() && meters >= 60.0 - 1e-6

/** Distances are absolute along one section and independent of map zoom or slider scale. */
internal data class RouteTrim(val startM: Double, val endM: Double) {
    val distanceM get() = endM - startM
    val canSave get() = reachesMinimumSegmentDistance(distanceM)

    fun move(end: Boolean, meters: Double, lengthM: Double): RouteTrim {
        if (!meters.isFinite() || !lengthM.isFinite() || lengthM < 0.0) return this
        val start = startM.coerceIn(0.0, lengthM)
        val finish = endM.coerceIn(start, lengthM)
        return if (end) RouteTrim(start, meters.coerceIn(start, lengthM))
        else RouteTrim(meters.coerceIn(0.0, finish), finish)
    }

    fun step(end: Boolean, forward: Boolean, lengthM: Double): RouteTrim {
        val current = if (end) endM else startM
        return move(end, current + if (forward) 10.0 else -10.0, lengthM)
    }

    /** A mistyped distance should be corrected explicitly instead of silently moving a gate. */
    fun input(end: Boolean, text: String, lengthM: Double): RouteTrim? {
        val meters = text.trim().toDoubleOrNull() ?: return null
        if (!meters.isFinite() || !lengthM.isFinite() || meters < 0.0 || lengthM < 0.0) return null
        val lower = if (end) startM else 0.0
        val upper = if (end) lengthM else endM
        // Accept the exact one-decimal boundary shown by the input hint, keeping the original GPS edge.
        if (meters < lower && meters != (lower * 10).roundToLong() / 10.0) return null
        if (meters > upper && meters != (upper * 10).roundToLong() / 10.0) return null
        return move(end, meters, lengthM)
    }

    companion object {
        fun full(lengthM: Double) = RouteTrim(0.0, lengthM.takeIf { it.isFinite() && it > 0 } ?: 0.0)
    }
}
