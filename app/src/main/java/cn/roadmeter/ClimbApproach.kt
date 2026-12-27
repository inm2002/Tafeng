package cn.roadmeter

import kotlin.math.roundToInt

/** A brief visual prompt. The service can publish many updates for one position. */
internal class ClimbApproach {
    private val approach = RouteApproach()
    private var ride: Long? = null
    private var route: String? = null
    private var lastHillEndM = -1.0
    private var segment: Int? = null
    private var fixMs = 0L
    private var untilMs = 0L
    private var active: RiderNotice? = null

    private fun interrupt(): RiderNotice? {
        approach.reset()
        active = null
        fixMs = 0L
        return null
    }

    fun update(live: Live, courseKey: String?, progress: CourseProgress, terrain: TerrainProfile?,
               matchedSegment: Int?, now: Long, clear: Boolean): RiderNotice? {
        if (ride != live.rideId || route != courseKey) {
            ride = live.rideId
            route = courseKey
            lastHillEndM = -1.0
            interrupt()
        }
        if (segment != matchedSegment) {
            segment = matchedSegment
            interrupt()
        }
        val accuracy = (live.gps as? GpsSignal.Fix)?.accuracyM
        val speed = live.recordedSpeedKmh
        if (!clear || ride == null || terrain == null || terrain.climbs.isEmpty() || matchedSegment == null ||
            accuracy == null || accuracy !in 0..25 || (progress.offRouteM ?: 0.0) > 20 ||
            speed == null || !speed.isFinite() || speed < 1.0 || live.fixMeasurementMs <= 0 ||
            now - live.fixMeasurementMs !in 0..5_000L) return interrupt()
        if (now >= untilMs) active = null
        if (live.fixMeasurementMs == fixMs) return active
        fixMs = live.fixMeasurementMs
        val length = terrain.samples.lastOrNull()?.distanceM ?: return interrupt()
        val remaining = progress.remainingM?.takeIf { it in 0.0..(length + 2) } ?: return interrupt()
        val at = (length - remaining).coerceAtLeast(0.0)
        val motion = approach.advance(at, fixMs, speed)
        if (motion != RouteApproach.Motion.Forward) {
            active = null
            return null
        }
        val hill = terrain.climbAhead(at, matchedSegment) ?: return interrupt()
        val distance = hill.startM - at
        if (active == null) {
            // Aim for about half a minute of preparation. Never crowd a turn or
            // start a notice that would still be on screen at the foot of the hill.
            val mps = speed / 3.6
            val lead = (mps * 30).coerceIn(160.0, 300.0)
            if (hill.startM < lastHillEndM || distance !in maxOf(15.0, mps * 5)..lead ||
                progress.turnDueSoon(speed)) return null
            lastHillEndM = hill.endM
            untilMs = now + routeNoticeDurationMs
        }
        if (hill.endM != lastHillEndM || distance < 5) return interrupt()
        val meters = (distance / 10).roundToInt() * 10
        val detail = active?.detail ?: "坡长 ${courseDistanceLabel(hill.endM - hill.startM)} · 均坡 ${decimal(hill.averageGradePct)}%"
        active = RiderNotice(RiderNoticeType.Climb, "$meters 米后上坡", detail, "前方上坡 · $detail")
        return active
    }
}
