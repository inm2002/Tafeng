package cn.roadmeter

/** Desired Leaflet scale. A null request freezes the last stable scale until moving again. */
internal fun rideCameraZoom(progress: CourseProgress?, speedKmh: Double?, wide: Boolean): Double? {
    val speed = speedKmh?.takeIf { it.isFinite() && it >= 5.0 } ?: return null
    if (progress == null) return 17.5
    if (progress.matchPending || progress.confirmingRejoin) return null
    if (progress.state != CourseState.ON_ROUTE || progress.rejoinApproach) return 17.5
    val cue = progress.nextCueM
    val turn = cue != null && progress.maneuver?.turn?.let { it != CourseTurn.STRAIGHT } == true
    val lookAhead = (speed / 3.6 * 14).coerceIn(85.0, 185.0)
    if (turn && cue != null && cue <= lookAhead) {
        // Leave room for the exit and the next junction, especially in landscape.
        val farEdge = cue + (progress.upcomingTurn(speed)?.gapM ?: 0.0)
        return when {
            farEdge > (if (wide) 120 else 215) -> 17.0
            wide || farEdge > 110 || speed >= 30 -> 17.5
            else -> 18.0
        }
    }
    val clear = minOf(cue ?: Double.MAX_VALUE, progress.remainingM ?: return 17.5)
    return when {
        clear >= 650 || (speed >= 32 && clear >= 300) -> 16.5
        clear >= 330 -> 17.0
        else -> 17.5
    }
}
