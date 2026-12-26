package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class DashboardSpeedTest {
    private fun DashboardSpeed.fix(t: Long, x: Double, speed: Double?, error: Double? = 0.25, accuracy: Double = 3.0) =
        update(t, x, 0.0, accuracy, speed, error)

    @Test fun reportedSpeedIsImmediateAndConfidentNearZeroCanClearTheDisplay() {
        val m = DashboardSpeed()
        m.fix(1000, 0.0, 6.0)
        assertEquals(6.0, m.speedMps(1000)!!, 0.0)
        assertEquals("native", m.source)
        assertEquals(1000L, m.observedMs)
        m.fix(2000, 3.1, 0.10, 0.12)
        assertEquals(0.0, m.speedMps(2000)!!, 0.0)
    }

    @Test fun impreciseZeroOrNearZeroCannotEraseSlowPositionBasedMovement() {
        for (reported in listOf(0.0, 0.2)) {
            val m = DashboardSpeed()
            for (t in 0L..18_000L step 500) {
                m.fix(t, t * 0.00165, reported, 2.0, 7.0)
                val reading = m.speedMps(t)
                assertTrue("slow climb at $t ms, reported $reported ±2 m/s", reading == null || reading > 0.5)
            }
            assertEquals("position", m.source)
            assertEquals(1.65, m.speedMps(18_000)!!, 0.1)
        }
    }

    @Test fun impreciseZeroNeedsPositionEvidenceAtAStopButPreciseZeroIsImmediate() {
        val m = DashboardSpeed()
        m.fix(1000, 20.0, 0.0, 2.0)
        assertNull(m.speedMps(1000))
        assertEquals("unavailable", m.source)
        for (t in 1500L..9000L step 500) m.fix(t, 20.0, 0.0, 2.0)
        assertEquals("position", m.source)
        assertEquals(0.0, m.speedMps(9000)!!, 0.0)
        m.reset()
        m.fix(9500, 20.0, 0.0, 0.2)
        assertEquals("native", m.source)
        assertEquals(0.0, m.speedMps(9500)!!, 0.0)
    }

    @Test fun confirmedStopDoesNotReplayApproachSpeedOrBlinkBlank() {
        for (period in listOf(100L, 500L, 1000L)) {
            val m = DashboardSpeed()
            for (t in 0L..10_000L step period) m.fix(t, t * 0.0063, 6.3, 0.5, 5.0)
            for (i in 1..(9000L / period).toInt()) {
                val now = 10_000 + period * i
                m.fix(now, 63.0 + if (i % 2 == 0) 0.1 else 0.0, 0.0, 0.5, 5.0)
                if ((i - 1) * period >= 1000) {
                    assertEquals(0.0, m.speedMps(now)!!, 0.0)
                    assertEquals(now, m.observedMs)
                }
            }
            m.fix(20_000, 64.1, 1.2, 0.5, 5.0)
            assertEquals(1.2, m.speedMps(20_000)!!, 0.0)
        }
    }

    @Test fun moderateZeroDoesNotErasePositionEvidenceOfSlowClimbing() {
        val m = DashboardSpeed()
        for (t in 0L..20_000L step 500) {
            m.fix(t, t * 0.0016, 0.0, 0.5, 5.0)
            assertNotEquals("native_checked", m.source)
        }
        assertEquals(1.6, m.speedMps(20_000)!!, 0.1)
    }

    @Test fun interleavedRepeatedCoordinatesDoNotFlashZeroOnASlowClimb() {
        val m = DashboardSpeed()
        for (t in 0L..20_500L step 500) {
            m.fix(t, (t / 1000) * 1.6, 0.0, 0.5, 5.0)
            assertNotEquals("native_checked", m.source)
            if (t >= 12_000) assertEquals(1.6, m.speedMps(t)!!, 0.25)
        }
    }

    @Test fun stopConfirmationNeedsFreshUninterruptedEvidence() {
        val m = DashboardSpeed()
        m.fix(0, 10.0, 0.0, 0.5)
        m.fix(100, 10.0, 0.0, 0.5)
        assertNull(m.speedMps(100))
        m.fix(500, 10.0, null)
        m.fix(700, 10.0, 0.0, 0.5)
        assertNull(m.speedMps(700))
        m.fix(2500, 10.0, 0.0, 0.5)
        assertNotEquals("native_checked", m.source)
        m.reset()
        m.fix(2600, 10.0, 0.0, 0.5)
        assertNull(m.speedMps(2600))
    }

    @Test fun expiryUsesObservationTimeAndIgnoredPacketsCannotExtendIt() {
        val m = DashboardSpeed()
        for (t in 1000L..8500L step 250) m.fix(t, t / 200.0, 5.0)
        val deadline = m.validUntilMs
        assertEquals(10_000L, deadline)
        m.fix(8500, 9000.0, 18.0)
        m.fix(8450, 9000.0, 18.0)
        m.fix(8600, Double.NaN, 18.0)
        assertEquals(8500L, m.observedMs)
        assertEquals(5.0, m.speedMps(deadline)!!, 0.0)
        assertNull(m.speedMps(deadline + 1))
        assertNull(m.speedMps(8499))
        m.reset()
        assertNull(m.speedMps(8500))
        assertEquals(0L, m.validUntilMs)
    }

    @Test fun abruptReportedSpikeKeepsOriginalTimestampAndRepeatedChangeIsAccepted() {
        val m = DashboardSpeed()
        m.fix(1000, 0.0, 4.0)
        m.fix(1250, 1.0, 22.0)
        assertEquals(4.0, m.speedMps(1250)!!, 0.0)
        assertEquals(1000L, m.observedMs)
        assertEquals(2000L, m.validUntilMs)
        m.fix(1500, 2.0, 4.0)
        assertEquals(1500L, m.observedMs)
        m.fix(1750, 3.0, 8.0)
        m.fix(2000, 5.0, 8.1)
        assertEquals(8.1, m.speedMps(2000)!!, 0.0)
    }

    @Test fun stagnantOrMovingNativeFieldsYieldToSustainedOppositePositionEvidence() {
        val stoppedReport = DashboardSpeed()
        val movingReport = DashboardSpeed()
        for (t in 0L..14_000L step 500) {
            stoppedReport.fix(t, t * 0.006, if (t < 7000) 6.0 else 0.0)
            movingReport.fix(t, 10.0, if (t < 7000) 0.0 else 6.0)
        }
        assertEquals("position", stoppedReport.source)
        assertEquals(6.0, stoppedReport.speedMps(14_000)!!, 0.1)
        assertEquals("position", movingReport.source)
        assertEquals(0.0, movingReport.speedMps(14_000)!!, 0.01)
        stoppedReport.fix(14_500, 87.0, 6.0)
        assertEquals("native", stoppedReport.source)
    }

    @Test fun missingNativeAccuracyNeedsContinuousReadingsAndMatchingDisplacement() {
        val m = DashboardSpeed()
        m.fix(1000, 0.0, 5.0, null)
        assertNull(m.speedMps(1000))
        for (t in 1500L..8000L step 500) m.fix(t, (t - 1000) * 0.005, 5.0, null)
        assertEquals("native_checked", m.source)
        assertEquals(5.0, m.speedMps(8000)!!, 0.0)
        val parked = DashboardSpeed()
        for (t in 0L..9000L step 500) parked.fix(t, 0.0, 7.0, null)
        assertEquals("position", parked.source)
        assertEquals(0.0, parked.speedMps(9000)!!, 0.0)
        for (t in 9500L..12_000L step 500) parked.fix(t, 0.0, 0.0, null)
        assertEquals("native_checked", parked.source)
    }

    @Test fun positionOnlyUsesBothAxesAndPoorShortBaselinesRemainUnknown() {
        val m = DashboardSpeed()
        for (t in 0L..12_000L step 500) {
            val distance = t * 0.006
            m.update(t, distance * cos(0.9), distance * sin(0.9), 4.0, null, null)
        }
        assertEquals("position", m.source)
        assertEquals(6.0, m.speedMps(12_000)!!, 0.1)
        val insufficient = DashboardSpeed()
        for (t in 0L..4500L step 500) insufficient.fix(t, t * 0.001, null, null, 18.0)
        assertNull(insufficient.speedMps(4500))
        assertEquals("unavailable", insufficient.source)
        assertEquals(0L, insufficient.validUntilMs)
    }

    @Test fun subsecondPositionExcursionCannotMasqueradeAsHighSpeedWhileParked() {
        for (hz in listOf(1, 2, 4)) for (phase in 0L..875L step 125) {
            for (reported in listOf<Double?>(0.0, null)) {
                val m = DashboardSpeed()
                for (t in 0L..25_000L step (1000L / hz)) {
                    val offset = if (t >= 18_000 + phase && t < 18_750 + phase) 12.0 else 0.0
                    m.fix(t, offset, reported, reported?.let { 0.25 })
                    val v = m.speedMps(t)
                    assertTrue("stationary at $hz Hz, $t ms: $v", v == null || v <= 3.0/3.6)
                }
            }
        }
    }

    @Test fun sustainedWalkingPaceOnAPoorerFixNeedsEnoughDistanceBeforeShowingSpeed() {
        for (hz in listOf(1, 2, 4)) {
            val m = DashboardSpeed()
            for (t in 0L..18_000L step (1000L / hz)) {
                m.fix(t, t * 0.00165, null, null, 7.0)
                if (t <= 4000) assertNull(m.speedMps(t))
            }
            assertEquals("position", m.source)
            assertEquals(1.65, m.speedMps(18_000)!!, 0.1)
        }
    }

    @Test fun gapAndBadNativeFieldsCannotReuseOldSpeedOrFitAcrossTheBreak() {
        val m = DashboardSpeed()
        for (t in 0L..6000L step 500) m.fix(t, t * 0.006, 6.0)
        m.fix(12_000, 500.0, 7.0, 4.0)
        assertNull(m.speedMps(12_000))
        m.fix(12_500, 501.0, Double.NaN)
        assertNull(m.speedMps(12_500))
        m.fix(13_000, 502.0, 6.2)
        assertEquals(6.2, m.speedMps(13_000)!!, 0.0)
    }
}
