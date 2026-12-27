package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class NextStopTest {
    private fun point(m: Int, y: Int = 0) =
        RoutePoint(Math.toDegrees(y / 6_371_000.0), Math.toDegrees(m / 6_371_000.0))
    private val course = BikeCourse("堤岸", listOf(listOf(point(0), point(2_000))))
    private val stop = NextStop("out", course.distanceM, 900.0, 0, "集合点")
    private val tracker = NextStopTracker().apply { select(stop) }
    private fun progress(x: Int) = CourseProgress(CourseState.ON_ROUTE, remainingM = course.distanceM - x)
    private var now = 0L
    private fun fix(x: Int, segment: Int? = 0, accuracy: Double = 4.0, age: Long = 0,
                    status: CourseProgress = progress(x), speed: Double? = 22.0, busy: Boolean = false) {
        now += 1_000
        tracker.update(status, segment, accuracy, now - age, now, speed, busy)
    }

    @Test fun mapAndDecimalInputShareMeasuredDistanceEvenAcrossAGap() {
        val broken = BikeCourse("分段", listOf(listOf(point(0), point(500)), listOf(point(3_000), point(4_000))))
        val track = StopMileage(broken)
        assertEquals(1_500.0, track.slice.length, .001)
        assertEquals(1.0, track.indexFor("0.500")!!, .00001)
        assertEquals(0, track.segmentAt(1.0))
        assertEquals(1, track.segmentAt(2.0))
        assertEquals(track.slice.metersAt(1.0), track.slice.metersAt(2.0), 0.0)
        for (text in listOf("0.625", ".625", "0，625", " 0,625 ")) {
            val i = track.indexFor(text)!!
            assertEquals(2.125, i, .00001)
            assertEquals(625.0, track.slice.metersAt(i), .00001)
        }
        assertEquals(track.lastIndex, track.indexFor("1.500")!!, 0.0)
        for (text in listOf("1.501", "0", "-1", "NaN", "1e0", "1.2345", "", ".", "km", "0."))
            assertNull(text, track.indexFor(text))
    }

    @Test fun tagProjectsOnTheReturnLegAndKeepsItsLateralOffset() {
        val ride = BikeCourse("折返", listOf(listOf(point(0), point(1000)), listOf(point(1000, 80), point(0, 80))))
        val search = SupplyCorridor(ride, 700.0) {}
        search.accept(point(430, 120), "shop=convenience\rname=镇口小店")
        val found = search.stops().single()
        assertEquals(1, found.segment)
        assertEquals(870.0, found.aheadM, .05)
        val plan = NextStop("back", ride.distanceM, found.aheadM + 700, found.segment, found.name, found.offsetM)
        assertTrue(plan.validFor("back", ride))
        val alert = plan.alert(276.0, 1_000L)
        assertEquals("距路线约 40 米", alert.detail)
        assertEquals("前方 280 米，镇口小店，距路线约 40 米。", alert.speech)
    }

    @Test fun routeSwitchCancelsBothArmedAndVisibleStops() {
        tracker.bind("out", course.copy(name = "改名"))
        assertEquals(stop, tracker.target.value)
        fix(600); fix(606)
        assertNotNull(tracker.notice.value)
        tracker.bind("back", course.copy(segments = listOf(course.segments.single().reversed())))
        assertNull(tracker.target.value)
        assertNull(tracker.notice.value)
        assertNull(tracker.takeVoice(now))
        assertFalse(stop.copy(segment = 1).validFor("out", course))
        assertFalse(stop.copy(atM = Double.NaN).validFor("out", course))
        assertFalse(stop.copy(offsetM = 251.0).validFor("out", course))
        assertFalse(stop.copy(lengthM = 2_005.0).validFor("out", course))
    }

    @Test fun realNavigatorAtSixMetresPerSecondFiresOnceWithinThreeHundredMetres() {
        val nav = CourseNavigator(course)
        val spoken = mutableListOf<Pair<Int, String>>()
        for (m in 0..960 step 6) {
            val point = point(m)
            val progress = nav.update(point.lat, point.lon, 4.0, now + 1_000)
            fix(m, nav.matchedSegment, status = progress)
            tracker.takeVoice(now)?.let { spoken += m to it }
        }
        assertEquals(1, spoken.size)
        assertTrue(spoken.single().first in 600..606)
        assertTrue(spoken.single().second.contains("集合点"))
        assertNull(tracker.target.value)
        assertNull(tracker.notice.value)
        assertTrue(course.cues.isEmpty())
    }

    @Test fun onceOnlyAcrossScreenChangesPauseAndRecoveredRecording() {
        fix(620); fix(626)
        val notice = tracker.notice.value!!
        assertEquals(notice.speech, tracker.takeVoice(now))
        assertNull(tracker.takeVoice(now))
        assertEquals(notice, tracker.notice.value)
        val saved = tracker.target.value!!
        assertTrue(saved.announced)
        tracker.interrupt()
        assertNull(tracker.notice.value)
        tracker.select(saved)
        fix(650); fix(658)
        assertNull(tracker.notice.value)
        assertNull(tracker.takeVoice(now))
        fix(900)
        assertNull(tracker.target.value)
    }

    @Test fun aBlockedSlotDoesNotConsumeTheReminderAndMutedDisplayCountsOnce() {
        fix(620); fix(626)
        assertNotNull(tracker.notice.value)
        assertEquals(stop, tracker.target.value)
        fix(632, busy = true)
        assertNull(tracker.notice.value)
        assertEquals(stop, tracker.target.value)
        fix(638)
        tracker.markDelivered(now)
        assertTrue(tracker.target.value!!.announced)
        tracker.interrupt()
        fix(650); fix(656)
        assertNull(tracker.notice.value)
        assertNull(tracker.takeVoice(now))
        val long = stop.copy(name="宁波市自行车骑行爱好者集合点")
        assertEquals("前方 200 米，下一站。",long.copy(offsetM=null).alert(200.0,now).speech)
    }

    @Test fun expiredOrInterruptedVoiceDoesNotQueueBehindATurn() {
        fix(701); fix(707)
        assertNull(tracker.takeVoice(now + 5_000))
        tracker.select(stop)
        fix(712); fix(718)
        fix(724, status = progress(724).copy(nextCueM = 60.0))
        assertNull(tracker.notice.value)
        assertNull(tracker.takeVoice(now))
        tracker.select(stop)
        fix(730); fix(736)
        tracker.interrupt()
        assertNull(tracker.notice.value)
        assertNull(tracker.takeVoice(now))
    }

    @Test fun turnOrRejoinDefersUntilClearAndNeverSpeaksAfterPassing() {
        fix(601)
        fix(607, status = progress(607).copy(nextCueM = 116.0)) // a turn will interrupt in under 5 s
        fix(613, status = progress(613).copy(nextCueM = 145.0), speed = 40.0)
        fix(619, busy = true)
        fix(625, status = progress(625).copy(confirmingRejoin = true))
        fix(631, status = progress(631).copy(rejoinApproach = true))
        fix(637, status = progress(637).copy(rejoinedUntilMs = now + 2_000))
        assertEquals(stop, tracker.target.value)
        fix(643)
        assertNotNull(tracker.takeVoice(now))
        tracker.select(stop)
        fix(886); fix(892, busy = true); fix(901)
        assertNull(tracker.takeVoice(now))
        assertNull(tracker.target.value)
    }

    @Test fun stalePendingAndOffRouteFixesRequireFreshForwardMotion() {
        fix(610)
        fix(616, accuracy = 26.0)
        fix(622, status = progress(622).copy(matchPending = true))
        fix(628, status = progress(628).copy(state = CourseState.OFF_ROUTE))
        fix(634, status = progress(634).copy(offRouteM = 28.0))
        fix(640, age = 5_001)
        fix(646, segment = null)
        fix(652)
        assertEquals(stop, tracker.target.value)
        assertNull(tracker.notice.value)
        fix(658, speed = null)
        assertNotNull(tracker.notice.value)
        fix(664, accuracy = Double.NaN)
        assertNull(tracker.notice.value)
        assertNull(tracker.takeVoice(now))
    }

    @Test fun stationaryDriftReverseJumpAndWrongVisitDoNotCountAsApproach() {
        fix(635); fix(644, speed = 0.0); fix(650, speed = 0.0)
        fix(645); fix(640); fix(637); fix(638)
        fix(814)
        assertEquals(stop, tracker.target.value)
        tracker.select(stop.copy(segment = 1))
        fix(820); fix(826)
        assertNull(tracker.notice.value)
        fix(832, segment = 1); fix(838, segment = 1)
        assertNotNull(tracker.notice.value)
        fix(844, segment = 2)
        assertNull(tracker.notice.value)
        assertNull(tracker.target.value)
    }

    @Test fun replacementAndFinishDiscardAnyOldNotice() {
        fix(641); fix(647)
        tracker.select(stop.copy(name = "新地点"))
        assertNull(tracker.takeVoice(now))
        fix(650); fix(656)
        assertTrue(tracker.notice.value!!.title.endsWith("新地点"))
        fix(662, status = CourseProgress(CourseState.ARRIVED))
        assertNull(tracker.target.value)
        assertNull(tracker.takeVoice(now))
    }
}
