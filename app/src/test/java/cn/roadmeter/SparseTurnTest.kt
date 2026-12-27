package cn.roadmeter

import kotlin.math.abs
import kotlin.math.hypot
import org.junit.Assert.*
import org.junit.Test

class SparseTurnTest {
    private val motion = GnssMotion<Double> { a, b -> abs(a - b) }

    private fun step(t: Int, x: Double, v: Double? = 10.0, error: Double? = .5) =
        motion.update(TrackFix(x, 1000L * t, 5.0, v, error))

    private fun approach() {
        assertEquals(0.0, step(0, 0.0)!!.meters, 0.0)
        assertEquals(30.0, step(3, 30.0)!!.meters, 0.0)
    }

    @Test fun waitForExitAndCreditOnceWithoutSpikingSpeed() {
        approach()
        assertEquals(0.0, step(6, 32.0)!!.meters, 0.0)
        val exit = step(9, 2.0)!!
        assertEquals(60.0, exit.meters, 0.0)
        assertEquals(10.0, exit.mps!!, 0.0)
        assertEquals(30.0, step(12, -28.0)!!.meters, 0.0)
    }

    @Test fun doNotCreditAStopJustBecauseTheRiderTurnsAround() {
        approach()
        step(6, 31.0)
        assertEquals(30.0, step(9, 1.0)!!.meters, 0.0)
        motion.reset()
        approach()
        step(6, 27.0)
        step(9, 33.0)
        assertEquals(30.0, step(12, 3.0)!!.meters, 0.0)
    }

    @Test fun twoAmbiguousStepsSubtractAlreadyRecordedNetMovement() {
        approach()
        assertEquals(0.0, step(6, 45.0)!!.meters, 0.0)
        assertEquals(11.0, step(9, 41.0)!!.meters, 0.0)
        assertEquals(79.0, step(12, 11.0)!!.meters, 0.0)
    }

    @Test fun ignoreStraightStopAndRestartEvenIfSpeedIsStale() {
        for ((x, y) in listOf(21.0 to 30.0, 24.0 to 42.0)) {
            motion.reset()
            approach()
            step(6, x)
            step(9, y)
            assertEquals(30.0, step(12, y + 30.0)!!.meters, 0.0)
        }
    }

    @Test fun sidewaysNoiseAtTheAccuracyLimitIsNotATurn() {
        val tracker = GnssMotion<Pair<Double, Double>> { a, b -> hypot(a.first - b.first, a.second - b.second) }
        val points = listOf(0.0 to -5.0, 17.0 to 5.0, 18.0 to -5.0, 35.0 to 5.0)
        val steps = points.mapIndexed { i, p -> tracker.update(TrackFix(p, i * 3000L, 5.0, 8.0, .5))!! }
        assertEquals(listOf(0.0, 24.0, 0.0, 24.0), steps.map { it.meters })
    }

    @Test fun noEvidenceFromPositionOnlyStopOrBadSpeed() {
        for ((v, error) in listOf(null to null, 0.0 to .5, 10.0 to null, 10.0 to 1.5, 10.0 to 4.0)) {
            motion.reset()
            approach()
            step(6, 32.0, v, error)
            assertTrue(step(9, 2.0)!!.meters <= 30.0)
        }
    }

    @Test fun resetsAndRejectedFixesDiscardPendingMotion() {
        for (event in listOf("pause", "gap", "jump")) {
            motion.reset()
            approach()
            step(6, 32.0)
            when (event) {
                "pause" -> motion.reset(keepReceiver = true)
                "gap" -> assertTrue(step(13, 2.0)!!.gap)
                "jump" -> assertNull(step(7, 500.0))
            }
            if (event != "gap") assertTrue(step(9, 2.0)!!.meters <= 30.0)
            assertEquals(30.0, step(if (event == "gap") 16 else 12, -28.0)!!.meters, 0.0)
        }
    }

    @Test fun repeatedCallbacksBetweenRealFixesNeitherAddDistanceNorExtendTheGapDeadline() {
        approach()
        for (t in 4..5) assertNull(step(t, 30.0))
        assertEquals(0.0, step(6, 32.0)!!.meters, 0.0)
        for (t in 7..8) assertNull(step(t, 32.0))
        assertEquals(60.0, step(9, 2.0)!!.meters, 0.0)
        assertEquals(0.0, step(12, 4.0)!!.meters, 0.0)
        for (t in 13..19) assertNull(step(t, 4.0))
        val back = step(20, 34.0)!!
        assertTrue(back.gap)
        assertEquals(0.0, back.meters, 0.0)
    }

    @Test fun doNotReconstructLongDriftOrNormalFrequencySteps() {
        approach()
        for (i in 1..4) step(3 + 3 * i, 30.0 + i)
        assertEquals(30.0, step(18, 4.0)!!.meters, 0.0)
        motion.reset()
        for ((i, x) in listOf(0.0, 18.0, 19.0, 1.0).withIndex()) {
            val output = step(i, x, 18.0)!!
            assertEquals(if (i == 1 || i == 3) 18.0 else 0.0, output.meters, 0.0)
        }
    }

    private fun delayed(ms: Long, x: Double) =
        motion.update(TrackFix(x, ms, 5.0, 10.0, .5))!!

    @Test fun lateThenEarlyUsesTheCombinedIntervalOnce() {
        delayed(0, -20.0)
        delayed(2000, 0.0)
        assertEquals(0.0, delayed(5200, 17.0).meters, 0.0)
        val exit = delayed(6000, 40.0)
        assertEquals(40.0, exit.meters, .001)
        assertEquals(10.0, exit.mps!!, 0.0)
        assertEquals(20.0, delayed(8000, 60.0).meters, 0.0)
    }

    @Test fun forwardRecoveryIsBoundedByObservedDisplacement() {
        delayed(0, -30.0)
        delayed(3000, 0.0)
        assertEquals(0.0, delayed(7200, 30.0).meters, 0.0)
        assertEquals(59.5, delayed(10200, 59.5).meters, .001)
    }

    @Test fun twoInconsistentSpeedsCannotJustifyForwardRecovery() {
        delayed(0, -20.0)
        delayed(2000, 0.0)
        delayed(5200, 14.0)
        // The exit chord is 42 m and the two speed integrals total only 40 m.
        assertEquals(8.0, delayed(6000, 56.0).meters, .001)
    }
}
