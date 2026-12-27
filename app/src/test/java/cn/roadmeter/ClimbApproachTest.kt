package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class ClimbApproachTest {
    private val raw = (0..50).map { i ->
        TerrainSample(i * 30.0, 100.0 + (i - 20).coerceAtLeast(0) * 1.8, 0)
    }
    private val profile = analyzeTerrain(raw, fromGpx = true)
    private val notices = RiderNotices()
    private val live = Live("recording", 5, speedKmh = 18.0, gps = GpsSignal.Fix(5))
    private val tracking = CourseProgress(CourseState.ON_ROUTE)

    private fun fix(second: Int, distance: Int, state: Live = live, route: String = "a",
                    progress: CourseProgress = tracking, terrain: TerrainProfile? = profile,
                    segment: Int? = 0, busy: Boolean = false, stop: NextStopNotice? = null,
                    fixAge: Int = 0): RiderNotice? {
        val now = 90_000L + second * 1_000L
        val remaining = profile.samples.last().distanceM - profile.climbs.single().startM + distance
        return notices.update(state.copy(fixMeasurementMs = now - fixAge), route,
            progress.copy(remainingM = remaining), stop, now, busy, terrain, segment)
    }

    @Test fun oneBriefSilentNoticeWithLiveDistanceAndAStableNotificationTitle() {
        assertNull(fix(0, 165))
        assertNull(fix(1, 160))
        val notice = requireNotNull(fix(2, 155))
        assertEquals(RiderNoticeType.Climb, notice.type)
        assertEquals(RoadIcon.Mountain, notice.direction.icon)
        assertFalse(notice.direction.warning)
        assertEquals("160 米后上坡", notice.title)
        assertTrue(notice.detail.contains("坡长") && notice.detail.contains("均坡"))
        assertNull(notices.takeVoice(notice, 5, true, true) { error("unexpected speech") })
        assertEquals(notice, fix(2, 155))
        assertEquals("150 米后上坡", fix(3, 150)?.title)
        assertEquals(notice.notificationTitle, fix(6, 135)?.notificationTitle)
        assertNull(fix(7, 130))
        assertNull(fix(8, 125, state = live.copy(state = "paused")))
        for (s in 9..30) assertNull(fix(s, 165 - s * 5))
    }

    @Test fun interpolatedAheadDistanceScalesWithSpeedWithoutLateAlerts() {
        val fast = live.copy(recordedSpeedKmh = 36.0)
        assertNull(fix(0, 311, fast))
        assertNull(fix(1, 301, fast))
        assertEquals("290 米后上坡", fix(2, 291, fast)?.title)
        assertNull(fix(3, 45, fast, route = "b"))
        assertNull(fix(4, 35, fast, route = "b"))
        assertNull(fix(5, 25, fast, route = "b"))
        assertNull(fix(6, -5, fast, route = "b"))
    }

    @Test fun doNotSpeakOverTurnsStopsOrSegmentsAndDoNotReplayAfterInterruption() {
        assertNull(fix(0, 180))
        assertNull(fix(1, 170))
        assertNull(fix(2, 160, progress = tracking.copy(nextCueM = 124.0)))
        val stop = NextStopNotice("前方 300 米", "饮水点", null, "前方饮水点", 94_000L)
        assertEquals(RiderNoticeType.Stop, fix(3, 150, stop = stop)?.type)
        assertNull(fix(4, 140, busy = true))
        assertNull(fix(5, 130))
        assertEquals(RiderNoticeType.Climb, fix(6, 120)?.type)
        assertNull(fix(7, 110, progress = tracking.copy(nextCueM = 98.0)))
        for (s in 8..12) assertNull(fix(s, 180 - s * 10))
    }

    @Test fun requireFreshReliableForwardMotionAndAnUninterruptedElevationSource() {
        val cases = listOf<(Int, Int) -> RiderNotice?>(
            { s, d -> fix(s, d, state = live.copy(state = "autoPaused")) },
            { s, d -> fix(s, d, state = live.copy(recordingError = "error")) },
            { s, d -> fix(s, d, state = live.copy(gps = GpsSignal.Interrupted)) },
            { s, d -> fix(s, d, state = live.copy(gps = GpsSignal.Fix(31))) },
            { s, d -> fix(s, d, state = live.copy(recordedSpeedKmh = 0.0)) },
            { s, d -> fix(s, d, progress = tracking.copy(state = CourseState.OFF_ROUTE)) },
            { s, d -> fix(s, d, progress = tracking.copy(matchPending = true)) },
            { s, d -> fix(s, d, progress = tracking.copy(rejoinedUntilMs = Long.MAX_VALUE)) },
            { s, d -> fix(s, d, progress = tracking.copy(confirmingRejoin = true)) },
            { s, d -> fix(s, d, progress = tracking.copy(offRouteM = 35.0)) },
            { s, d -> fix(s, d, fixAge = 5_001) },
            { s, d -> fix(s, d, terrain = null) },
            { s, d -> fix(s, d, segment = 1) },
            { s, d -> fix(s, d, segment = null) }
        )
        for ((i, update) in cases.withIndex()) {
            for (s in 0..4) assertNull("case $i", update(s, 150 - 8 * s))
        }
        for (s in 0..4) assertNull(fix(s, 100 + 8 * s))
        assertNull(fix(5, 20))
    }

    @Test fun aTrackBoundaryOrMissingElevationsBlockTheNotice() {
        val gap = analyzeTerrain(raw.mapIndexed { i, sample ->
            if (i == 16) sample.copy(elevationM = null) else sample
        })
        assertNull(gap.climbAhead(450.0, 0))
        assertNotNull(gap.climbAhead(510.0, 0))
        val split = analyzeTerrain(raw.take(17) + raw.drop(16).map { it.copy(segment = 1) })
        assertNull(split.climbAhead(450.0, 0))
        assertNull(split.climbAhead(480.0, 0))
        assertNotNull(split.climbAhead(480.0, 1))
        assertNull(split.climbAhead(680.0, 1))
    }

    @Test fun profileAndDeliveryAreScopedToCurrentSelectionAndRide() {
        val route = BikeCourse("山路", listOf(listOf(RoutePoint(30.0, 120.0), RoutePoint(30.1, 120.0))))
        val terrain = RideTerrain(route.profileKey, profile)
        assertSame(profile, terrain.forCourse(route))
        assertNull(terrain.forCourse(route.copy()))
        assertNull(terrain.forCourse(null))
        for ((i, key) in listOf(5L to "a", 5L to "b", 6L to "b").withIndex()) {
            val state = live.copy(rideId = key.first)
            assertNull(fix(2 * i, 150, state, key.second))
            assertEquals(RiderNoticeType.Climb, fix(2 * i + 1, 140, state, key.second)?.type)
        }
    }
}
