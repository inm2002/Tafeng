package cn.roadmeter

import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

class RecordingWindowTest {
    /** Feed the same measurements to the old selector and to the windowed recording path.
     * The straight synthetic track runs at 18 km/h. All times are measured in milliseconds. */
    private class Ride(private val windowed: Boolean = true) {
        val window = RecordFixWindow<TrackFix<Double>>()
        val recorder = GnssMotion<Double> { a, b -> abs(b - a) }
        private val timer = RecordingClock()
        private val gate = ObservationGate()
        private var acceptedMs = 0L
        var saved = 0
        var deferred = 0
        var gaps = 0
        var meters = 0.0

        fun input(t: Long, x: Double = t * 0.005, speed: Double = 5.0) {
            val fix = TrackFix(x, t, 5.0, speed, 0.5)
            val immediate = if (windowed)
                window.select(t, fix.reliableMotionForTiming, acceptedMs, true) { fix }
            else window.clock.take(t, fix.reliableMotionForTiming)
            if (immediate) accept(fix, false)
        }

        private fun accept(fix: TrackFix<Double>, delayed: Boolean) {
            val movement = recorder.update(fix) ?: return
            if (delayed) {
                window.clock.acceptedDeferred(fix.timeMs)
                deferred++
            }
            check(fix.timeMs > acceptedMs)
            acceptedMs = fix.timeMs
            meters += movement.meters
            if (movement.gap) gaps++
        }

        fun tick(now: Long): Long? {
            if (!timer.due(now)) return null
            if (windowed) window.finish(now)?.let { accept(it, true) }
            checkNotNull(timer.take(now))
            if (!gate.accept(acceptedMs, 0)) return null
            saved++
            return acceptedMs
        }
    }

    @Test fun mixedCallbackIntervalsRecoverRealMeasurementsAcrossEightHoursWithoutExtraDistance() {
        // Relative timing of eight consecutive seconds from Android 16. The receiver alternates
        // between one and two callbacks per window. The 503 and 502 ms intervals cross deadlines.
        val inputs = listOf(666L, 1636, 2139, 3001, 3645, 4637, 5139, 6004, 6639, 7639)
        val ticks = listOf(999L, 2000, 2999, 3999, 5000, 5999, 7000, 7999)
        val recorded = listOf(666L, 1636, 2139, 3001, 4637, 5139, 6004, 7639)
        val before = Ride(windowed = false)
        val after = Ride()
        val cycles = 3_600
        repeat(cycles) { cycle ->
            val start = cycle * 8_000L
            var i = 0
            ticks.forEachIndexed { slot, offset ->
                while (i < inputs.size && inputs[i] <= offset) {
                    val time = start + inputs[i++]
                    before.input(time)
                    after.input(time)
                }
                before.tick(start + offset)
                assertEquals(start + recorded[slot], after.tick(start + offset))
            }
        }
        assertEquals(cycles * 6, before.saved)
        assertEquals(cycles * 8, after.saved)
        assertEquals(cycles * 2, after.deferred)
        assertEquals(0, after.gaps)
        val distance = ((cycles - 1) * 8_000L + recorded.last() - recorded.first()) * 0.005
        assertEquals(distance, before.meters, 1e-6)
        assertEquals(distance, after.meters, 1e-6)
    }

    @Test fun aLateOneHzCallbackContributesDistanceEvenWhenANewerFixIsSaved() {
        // Android 16, seconds 503–505, shifted by 502 s. The second measurement
        // preceded the tick, but its callback ran after it. Vary the speed here
        // to distinguish using the middle fix from joining the endpoints.
        val ride = Ride()
        ride.input(988, 0.0, 4.0)
        assertEquals(988L, ride.tick(1001))
        assertNull(ride.tick(2002))
        assertEquals(0.0, ride.meters, 0.0)

        ride.input(2000, 5.06, 6.0)
        ride.input(2976, 10.428, 5.0)
        assertEquals(2976L, ride.tick(3001))
        assertEquals(1.012 * 5.0 + 0.976 * 5.5, ride.meters, 1e-9)
        assertNull(ride.tick(4001))
        assertEquals(2, ride.saved)
        assertEquals(0, ride.deferred)
    }

    @Test fun aSingleRepeatedOneHzPositionDoesNotRestartTheDistanceClock() {
        // Seconds 431–433 of the 1 Hz replay. The middle report has a new
        // timestamp but the exact previous moving coordinate.
        val ride = Ride()
        ride.input(949, 0.0)
        assertEquals(949L, ride.tick(1001))
        ride.input(1955, 0.0)
        assertNull(ride.tick(2001))
        assertEquals(0.0, ride.meters, 0.0)
        ride.input(2943, 9.97)
        assertEquals(2943L, ride.tick(3001))
        assertEquals(9.97, ride.meters, 1e-9)
        assertEquals(0, ride.gaps)
    }

    @Test fun onlyTheLatestCandidateIsConsumedOnceAtTheActualDeadline() {
        val ride = Ride()
        ride.input(920)
        assertEquals(920L, ride.tick(1000))
        ride.input(1370)
        ride.input(1510)
        assertNull(ride.tick(1994))
        assertEquals(1510L, ride.tick(1995))
        ride.input(2010)
        ride.input(2510)
        assertEquals(2510L, ride.tick(3000))
        assertNull(ride.tick(4000))
        assertEquals(1, ride.deferred)
        assertEquals(7.95, ride.meters, 1e-9)
    }

    @Test fun onlyFreshReliableMotionInAnEmptyRecordingWindowCanBeDeferred() {
        fun finish(delta: Long = 500, age: Long = 500, previousMoving: Boolean = true,
                   moving: Boolean = true, recording: Boolean = true, lastAccepted: Long = 1000): Long? {
            val window = RecordFixWindow<Long>()
            assertTrue(window.select(1000, previousMoving, 0, true) { error("immediate") })
            assertNull(window.finish(1050))
            val t = 1000 + delta
            assertFalse(window.select(t, moving, lastAccepted, recording) { t })
            val result = window.finish(t + age)
            assertNull(window.finish(t + age + 1))
            return result
        }
        assertEquals(1450L, finish(delta = 450, age = 1500))
        assertNull(finish(delta = 449))
        assertNull(finish(age = 1501))
        assertNull(finish(age = -1))
        assertNull(finish(previousMoving = false))
        assertNull(finish(moving = false))
        assertNull(finish(recording = false))
        assertNull(finish(lastAccepted = 900))
    }

    @Test fun aPauseDiscardsPendingMotionAndNeverBridgesTheNextSegment() {
        val ride = Ride()
        ride.input(900)
        assertEquals(900L, ride.tick(1000))
        ride.input(1400)
        ride.window.reset()
        ride.recorder.reset(keepReceiver = true)
        assertNull(ride.tick(2000))
        ride.input(2900, 4.5) // Receiver repeats the previous segment's last moving fix.
        assertNull(ride.tick(3000))
        ride.input(3900, 200.0)
        assertEquals(3900L, ride.tick(4000))
        assertEquals(0.0, ride.meters, 0.0)
        assertEquals(0, ride.deferred)
    }

    @Test fun repeatedMovingFixesAndDeferredSpikesDoNotRefreshOrInflateTheOdometer() {
        val ride = Ride()
        ride.input(900, 0.0)
        assertEquals(900L, ride.tick(1000))
        for (t in 1400L..6400L step 1000L) {
            ride.input(t, 0.0)
            assertNull(ride.tick(t + 600))
            assertTrue(ride.recorder.repeatedMovingFix)
        }
        ride.input(7400, 32.5)
        assertEquals(7400L, ride.tick(8000))
        assertEquals(1, ride.gaps)
        assertEquals(0.0, ride.meters, 0.0)
        ride.input(8100, 150.0)
        assertNull(ride.tick(9000))
        ride.input(9100, 41.0)
        assertEquals(9100L, ride.tick(10000))
        assertEquals(8.5, ride.meters, 1e-9)
        assertEquals(0, ride.deferred)
    }
}
