package cn.roadmeter

import java.util.Random
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GnssAscentTest {
    private val reportedErrors = listOf(5.0, 8.0, 10.0)

    private class Trace(val accuracy: Double) {
        val terrain = Terrain()
        var gain = 0.0
            private set

        fun fix(distance: Int, altitude: Double) {
            val increment = terrain.push(distance.toDouble(), altitude, "卫星·平均海平面", accuracy)
            assertTrue("Invalid ascent increment $increment at $distance m", increment.isFinite() && increment >= 0.0)
            gain += increment
        }
    }

    // One fix per five horizontal metres (one second at 18 km/h). Both legs are 500 m.
    private fun hill(distance: Int): Double =
        60.0 + 0.02 * minOf(distance, 1000 - distance).coerceIn(0, 500)

    private fun within(label: String, value: Double, range: ClosedFloatingPointRange<Double>) {
        assertTrue("$label: $value m, expected $range m", value in range)
    }

    @Test fun gentleClimbIsCreditedByTheCrestAndNotCountedAgainOnDescent() {
        for (accuracy in reportedErrors) {
            val trace = Trace(accuracy)
            for (m in 0..500 step 5) trace.fix(m, hill(m))
            val atCrest = trace.gain
            // A distance-based smoother may still be settling on the first downhill fixes.
            within("crest with reported error $accuracy", atCrest, 6.5..11.0)
            for (m in 505..1100 step 5) trace.fix(m, hill(m))
            within("whole hill with reported error $accuracy", trace.gain, 7.0..11.5)
            within("late credit after crest", trace.gain - atCrest, 0.0..2.5)
        }
    }

    @Test fun cleanShortSteepCrestsRetainTheirHeightWithoutASummitPlateau() {
        for (accuracy in listOf(2.0, 5.0)) {
            for (length in listOf(60, 75)) {
                val trace = Trace(accuracy)
                val start = 300
                val end = start + 2 * length
                val trueGain = length * 0.10
                for (m in 0..end step 5) {
                    val uphillMetres = minOf(m - start, end - m).coerceIn(0, length)
                    trace.fix(m, 60.0 + uphillMetres * 0.10)
                }
                assertEquals("10% ramp, $length m length, $accuracy m accuracy", trueGain, trace.gain, 1.0)
                for (m in end + 5..end + 150 step 5) trace.fix(m, 60.0)
                assertEquals("level road after descent", trueGain, trace.gain, 1.0)
            }
        }
    }

    @Test fun aDenseClimbCannotProjectItsSlopeBackAcrossKilometresOfSparseFlatFixes() {
        val start = 5200
        for (accuracy in reportedErrors) {
            val trace = Trace(accuracy)
            // Eighty sparse intervals stay below the explicit long-gap cutoff, at one fixed elevation.
            for (m in 0..start step 65) trace.fix(m, 85.0)
            assertEquals("flat approach", 0.0, trace.gain, 0.01)
            for (intoClimb in 5..500 step 5) {
                val observedRise = intoClimb * 0.02
                trace.fix(start + intoClimb, 85.0 + observedRise)
                assertTrue("after $intoClimb m of hill at $accuracy, gain ${trace.gain} exceeds measured rise $observedRise",
                    trace.gain <= observedRise + 1.0)
            }
            within("500 m hill after 5.2 km sparse flat", trace.gain, 8.0..11.0)
        }
    }

    @Test fun returningToTheValleyRearmsTheCounterForASecondClimb() {
        for (accuracy in reportedErrors) {
            val trace = Trace(accuracy)
            for (m in 0..1100 step 5) trace.fix(m, hill(m))
            val first = trace.gain
            for (m in 1105..2200 step 5) trace.fix(m, hill(m - 1100))
            within("second ascent at $accuracy", trace.gain - first, 6.5..12.0)
            within("two independent 10 m ascents at $accuracy", trace.gain, 14.0..23.0)
        }
    }

    @Test fun twoMissingHeightsWithinAnOtherwiseContinuousClimbDoNotRestartIt() {
        for (accuracy in reportedErrors) {
            val continuous = Trace(accuracy)
            val interrupted = Trace(accuracy)
            for (m in 0..1100 step 5) {
                continuous.fix(m, hill(m))
                // RideLocation omits unusable vertical fixes. The next trusted fix is 3 s later.
                if (m != 300 && m != 305) interrupted.fix(m, hill(m))
            }
            within("short outage at $accuracy", interrupted.gain, 7.0..11.5)
            assertEquals("short outage compared with continuous track", continuous.gain, interrupted.gain, 2.0)
        }
    }

    @Test fun resettingTheMovingSegmentNeverBuysHeightFromTheOtherSideOfAPause() {
        val trace = Trace(8.0)
        for (m in 0..250 step 5) trace.fix(m, 25.0)
        trace.terrain.reset()
        // RideLocation restarts its horizontal distance after a real segment break.
        for (m in 0..250 step 5) trace.fix(m, 67.0)
        assertEquals("unobserved 42 m change", 0.0, trace.gain, 0.01)
        for (m in 255..1350 step 5) trace.fix(m, 7.0 + hill(m - 250))
        within("new observed climb after reset", trace.gain, 7.0..11.5)
    }

    @Test fun aLongDistanceWithoutTrustedHeightCannotConnectTwoPlateaus() {
        for (accuracy in reportedErrors) {
            val trace = Trace(accuracy)
            for (m in 0..250 step 5) trace.fix(m, 40.0)
            // No reset signal, no intervening heights; two independently stable plateaus.
            for (m in 475..725 step 5) trace.fix(m, 70.0)
            assertEquals("225 m gap, 30 m unknown change at $accuracy", 0.0, trace.gain, 0.1)
            for (m in 730..1825 step 5) trace.fix(m, 10.0 + hill(m - 725))
            within("climb observed after long gap", trace.gain, 7.0..11.5)
        }
    }

    @Test fun isolatedHighAndLowFixesDoNotCreateClimbsOnTheFlat() {
        for (accuracy in reportedErrors) {
            val trace = Trace(accuracy)
            for (m in 0..1300 step 5) {
                val error = when (m) {
                    250 -> 12.0
                    550 -> -15.0
                    850 -> 40.0
                    else -> 0.0
                }
                trace.fix(m, 80.0 + error)
            }
            within("single-fix outliers at $accuracy", trace.gain, 0.0..1.0)
        }
    }

    @Test fun elevationChangesAtOnePositionCannotAccumulateDistanceBasedAscent() {
        val trace = Trace(5.0)
        for (m in 0..200 step 5) trace.fix(m, 80.0)
        for (height in 80..130) trace.fix(200, height.toDouble())
        for (height in 130 downTo 80) trace.fix(200, height.toDouble())
        for (m in 205..400 step 5) trace.fix(m, 80.0)
        assertEquals(0.0, trace.gain, 0.01)
    }

    @Test fun noisyFlatAndGentleHillRemainDistinguishableAcrossIndependentRides() {
        for (accuracy in reportedErrors) {
            val flats = mutableListOf<Double>()
            val hills = mutableListOf<Double>()
            for (seed in 1L..12L) {
                val random = Random(seed)
                val flat = Trace(accuracy)
                val climb = Trace(accuracy)
                for (m in 0..2000 step 5) {
                    // Same realised error for both traces and all reported accuracy values.
                    // Short scatter is ~2 m RMS, with an additional low-frequency component.
                    val error = random.nextGaussian() * 2.0 + 0.75 * sin(m / 175.0)
                    flat.fix(m, 60.0 + error)
                    climb.fix(m, hill(m) + error)
                }
                flats += flat.gain
                hills += climb.gain
            }
            within("mean false ascent over 2 km at $accuracy", flats.average(), 0.0..4.0)
            within("worst flat run at $accuracy", flats.maxOrNull()!!, 0.0..9.0)
            // Evaluate the paired response as well as the total, so false flat gain cannot mask a missed climb.
            val response = hills.zip(flats) { h, f -> h - f }.average()
            within("mean response to 10 m climb at $accuracy", response, 5.5..13.5)
            within("mean estimated ascent on hill at $accuracy", hills.average(), 6.5..15.0)
        }
    }

    @Test fun shallowMonotonicDriftDoesNotGrowIntoAMuchLargerGain() {
        val trace = Trace(10.0)
        // A moving GNSS receiver cannot distinguish this 2 m drift from a genuine 0.1% climb.
        for (m in 0..2000 step 5) trace.fix(m, 85.0 + m * 0.001)
        within("2 m drift over 2 km", trace.gain, 0.0..2.2)
    }
}
