package cn.roadmeter

/** Qualify travel along the matched track, not just proximity to a bend or a parallel leg. */
internal class RouteApproach {
    enum class Motion { Interrupted, Waiting, Forward }

    private var previous: Double? = null
    private var previousMs = 0L
    private var startM = 0.0

    fun reset() { previous = null }

    fun advance(along: Double, fixMs: Long, speedKmh: Double?): Motion {
        val last = previous
        val elapsed = fixMs - previousMs
        previous = along
        previousMs = fixMs
        if (last == null || elapsed !in 1..5_000L || along - last !in -3.0..(8.0 + elapsed * .025)) {
            startM = along
            return Motion.Interrupted
        }
        // A stopped rider's position can still drift several metres along a straight road.
        val stopped = speedKmh != null && (!speedKmh.isFinite() || speedKmh < 1.0)
        if (stopped || along < last - 1.0) startM = along
        return if (along > last && along - startM >= 6.0) Motion.Forward else Motion.Waiting
    }
}

internal const val routeNoticeDurationMs = 5_000L

/** Let the entire notice finish before a maneuver's advance prompt. */
internal fun CourseProgress.turnDueSoon(speedKmh: Double?): Boolean {
    val cue = nextCueM ?: return false
    val speed = speedKmh?.takeIf { it.isFinite() && it >= 0 } ?: 15.0
    return cue <= maxOf(100.0, advanceCueMeters(speed)) + speed / 3.6 * routeNoticeDurationMs / 1000
}
