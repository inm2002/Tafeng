package cn.roadmeter

import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test

class PauseContinuityTest {
    private fun fix(ms: Long, segment: Int, x: Int) = Sample(
        ms, ms / 1000, 100.0, 0.0, null, null, null, null, null,
        0.0, x / 111195.0, segment, horizontalAccuracyM = 5.0, fixObservedMs = ms
    )
    private val left = fix(3000, 1, 0)
    private val right = fix(21000, 2, 6)
    private val manual = listOf(ReplayPause(3200, 20000, "manual"))
    private val auto = listOf(manual.single().copy(reason = "auto"))
    private fun ride(start: Sample = left, end: Sample = right) =
        listOf(fix(1000, 1, -40), start, end, fix(end.timeMs + 2000, end.segment, 46))

    @Test fun manualStopConnectsEvenShortApproachesWithoutChangingTheActivity() {
        val samples = ride()
        val course = deriveRecordedGeometry("补水", samples, manual)
        assertEquals(1, course.segments.size)
        assertEquals(4, course.segments.single().size)
        assertEquals(1, pauseEndpoints(samples, manual).size)
        assertTrue(canExtractHistorySegment(routeSegments(samples), manual) { course })
        val xml = ByteArrayOutputStream().also { CourseGpx.write(course, it) }
        assertEquals(1, CourseGpx.read(xml.toByteArray().inputStream(), "补水").segments.size)
        assertEquals(2, routeSegments(samples).size)
        assertEquals(2, recordedSegmentCourse("计时", samples, manual).segmentSections().size)
        assertNull(replaySampleAt(samples, 12))
        assertEquals(100.0, samples.last().distanceM, 0.0)
        assertEquals(2, deriveRecordedGeometry("补水", samples, manual) { _,_,_ -> PauseRoadMatch.Conflict }.segments.size)
    }

    @Test fun explicitManualStopIsDistinctFromUnknownReasonOrInterruptedRide() {
        val resumed = RideEvent(20000, true)
        val stop = RideEvent(3200, false, "auto")
        val takeover = RideEvent(5000, false, "manual")
        val interruption = RideEvent(7000, false, "interrupted")
        fun pauses(vararg events: RideEvent) = replayPauses(0L, events.toList() + resumed)
        assertEquals(manual, pauses(stop, takeover))
        for (events in listOf(pauses(stop, takeover, interruption), pauses(interruption),
            pauses(stop.copy(reason = null)), pauses(stop, interruption, takeover),
            pauses(stop.copy(reason = "finish")), listOf(manual.single().copy(resumeMs = null)))) {
            assertTrue(pauseEndpoints(ride(), events).isEmpty())
            assertEquals(2, deriveRecordedGeometry("中断", ride(), events).segments.size)
        }
    }

    @Test fun stopsCannotHideRelocationBadFixLossOrExtraBoundaries() {
        for (end in listOf(fix(21000, 2, 16), fix(21000, 2, 150), right.copy(segment = 3),
            right.copy(horizontalAccuracyM = 32.0), right.copy(fixObservedMs = 19980),
            right.copy(distanceM = 180.0), right.copy(timeMs = 26600))) {
            assertFalse(shouldLinkPause(left, end, manual))
            assertEquals(2, deriveRecordedGeometry("偏移", ride(end = end), manual).segments.size)
        }
        assertFalse(shouldLinkPause(left.copy(pressureHpa = 1010.0), right.copy(pressureHpa = 1006.0), manual))
        val empty = right.copy(timeMs = 20200, lat = null, lon = null)
        assertEquals(1, pauseEndpoints(listOf(left, empty, right), manual).size)
        assertTrue(pauseEndpoints(listOf(left, empty.copy(lat = 91.0), right), manual).isEmpty())
        assertFalse(shouldLinkPause(left, right, manual + ReplayPause(20100, 20500, "manual")))
    }

    @Test fun coincidentFixesAfterLongRestAreDeduplicatedAndDoNotCloseTheNextGap() {
        val end = fix(7_201_000, 2, 0)
        val pauses = listOf(ReplayPause(3200, 7_200_000, "manual"))
        val samples = listOf(fix(1000, 1, -30), left, end, fix(7_202_000, 2, 5),
            fix(7_212_000, 3, 7), fix(7_213_000, 3, 10))
        val course = deriveRecordedGeometry("休息", samples, pauses)
        assertEquals(listOf(3, 2), course.segments.map { it.size })
        assertEquals(1, pauseEndpoints(samples, pauses).size)
    }

    @Test fun automaticRunUpIsBoundedBySpeedAndDirection() {
        val moving = fix(21000, 2, 20).copy(speedKmh = 18.0)
        assertTrue(shouldLinkPause(left, moving, auto))
        assertFalse(shouldLinkPause(left, moving, manual))
        assertFalse(shouldLinkPause(left, moving.copy(speedKmh = 5.0), auto))
        val farther = fix(21000, 2, 31).copy(speedKmh = 27.0, headingDeg = 90.0)
        assertTrue(shouldLinkPause(left, farther, auto))
        assertFalse(shouldLinkPause(left, farther.copy(headingDeg = 0.0), auto))
        assertFalse(shouldLinkPause(left, farther.copy(headingDeg = null), auto))
        assertFalse(shouldLinkPause(left, farther.copy(lon = 40 / 111195.0, speedKmh = 40.0), auto))
    }
}
