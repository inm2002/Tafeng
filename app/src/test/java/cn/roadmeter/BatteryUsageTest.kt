package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class BatteryUsageTest {
    @Test fun inspectionShowsObservedLevelsAndPreservesGaps() {
        val observations=listOf(point(0,90),point(1,null),point(5,86),point(6,85,session="recovered"))
        assertEquals(90,batterySampleAt(observations,12_000)?.levelPercent)
        assertEquals(observations[1],batterySampleAt(observations,58_000))
        assertNull(batterySampleAt(observations,120_000))
        assertNull(batterySampleAt(observations,325_000))
        assertEquals(observations.last(),batterySampleAt(observations,360_000))
        assertNull(batterySampleAt(observations,400_000))
    }
    private fun point(minute: Int, percent: Int?, plugged: Boolean? = false, screen: Boolean = true,
                      session: String = "first", charging: Boolean? = plugged,
                      temperature: Double? = 32.0) = BatterySample(
        1_700_000_000_000L + minute * 60_000L, minute * 60_000L, 100_000L + minute * 60_000L,
        session, percent, temperature, plugged, charging, screen, false, -180.0)
    private fun steady(minutes: Int = 60) = (0..minutes).map { point(it, 80 - it / 10) }

    @Test fun liveSummaryDoesNotCloseAnOngoingDischargeRun() {
        val live = BatteryAccumulator()
        steady(30).forEach(live::add)
        val first = live.summary()
        assertEquals(3, first.dischargePercent)
        assertEquals(first, live.summary())
        live.add(point(31, 78)) // The gauge reverses one percentage point.
        assertEquals(2, live.summary().dischargePercent)
        assertNull(live.summary().estimatedRemainingMinutes)
        live.add(point(32, 77))
        assertEquals(3, live.summary().dischargePercent)
        assertEquals(32 * 60_000L, live.summary().rateObservationMs)
        assertEquals(3, first.dischargePercent)
    }

    @Test fun recoveredReadingsAndLiveReadingsAgreeAcrossPowerAndSessionBoundaries() {
        val before = steady(60)
        val live = BatteryAccumulator(before)
        val after = (61..95).map { point(it, 74 - (it - 61) / 10, session = "recovered") }
        after.forEach(live::add)
        assertEquals(1, live.summary().gapCount)
        assertEquals(9, live.summary().dischargePercent) // 80→74 before recovery, then 74→71.
        assertNotNull(live.summary().estimatedRemainingMinutes)
        val plugged = point(96, 71, plugged = true, session = "recovered")
        live.add(plugged)
        assertNull(live.summary().estimatedRemainingMinutes)
        assertEquals(summarizeBattery(before + after + plugged), live.summary())
    }

    @Test fun emptyAndOldRidesHaveNoInventedReadings() {
        val result = summarizeBattery(emptyList())
        assertEquals(0, result.sampleCount)
        assertNull(result.startPercent); assertNull(result.endPercent)
        assertEquals(0L, result.observedMs); assertNull(result.dropPerHour)
        assertNull(result.estimatedRemainingMinutes)
    }
    @Test fun shortRidesDoNotClaimAUsableDrainRate() {
        val result = summarizeBattery(steady(20))
        assertEquals(2, result.dischargePercent)
        assertEquals(20 * 60_000L, result.observedMs)
        assertNull(result.dropPerHour); assertNull(result.estimatedRemainingMinutes)
    }
    @Test fun longRideUsesElapsedObservationTimeNotMovingTime() {
        val result = summarizeBattery(steady())
        assertEquals(6, result.dischargePercent)
        assertEquals(3_600_000L, result.dischargingMs)
        assertEquals(6.0, result.dropPerHour!!, 0.0001)
        assertEquals(735L, result.estimatedRemainingMinutes)
        assertEquals(80, result.startPercent); assertEquals(74, result.endPercent)
    }
    @Test fun coarseGaugeNeedsEnoughMeasuredDrop() {
        val result = summarizeBattery((0..60).map { point(it, if(it < 50) 80 else 79) })
        assertNull(result.dropPerHour); assertNull(result.estimatedRemainingMinutes)
    }
    @Test fun gaugeReboundDoesNotDoubleCountTheSamePercentagePoint() {
        val result = summarizeBattery(listOf(point(0,80),point(1,79),point(2,80),point(3,79)))
        assertEquals(1, result.dischargePercent)
    }
    @Test fun gaugeRecoversToStartWithoutInventingLoss() {
        val result = summarizeBattery(listOf(point(0,80),point(1,79),point(2,80)))
        assertEquals(0, result.dischargePercent)
    }
    @Test fun chargingBreaksDischargeAndSuppressesRemainingTime() {
        val samples = steady(30) + (31..50).map { point(it,77 + (it - 30) / 2,plugged=true) }
        val result = summarizeBattery(samples)
        assertEquals(3, result.dischargePercent)
        assertEquals(19 * 60_000L, result.pluggedMs)
        assertEquals(19 * 60_000L, result.chargingMs)
        assertNull(result.estimatedRemainingMinutes)
    }
    @Test fun pluggedFullBatteryStillCountsAsPluggedNotAsDischarging() {
        val result = summarizeBattery((0..60).map { point(it,100,plugged=true,charging=false) })
        assertEquals(3_600_000L,result.pluggedMs)
        assertEquals(0L,result.chargingMs)
        assertEquals(0,result.dischargePercent); assertNull(result.dropPerHour)
    }
    @Test fun latestShortRunAfterChargingCannotBorrowAnOldEstimate() {
        val samples = steady(40) + listOf(point(41,76,true),point(42,77,true),point(43,77)) +
            (44..50).map { point(it,77) }
        val result = summarizeBattery(samples)
        assertNotNull(result.dropPerHour)
        assertNull(result.estimatedRemainingMinutes)
    }
    @Test fun recoveryDoesNotBridgeDifferentSessionsEvenWhenMonotonicClocksLookClose() {
        val result = summarizeBattery(steady(30) + (31..40).map { point(it,70,session="recovered") })
        assertEquals(1,result.gapCount)
        assertEquals(39 * 60_000L,result.observedMs)
        assertEquals(3,result.dischargePercent)
        assertNull(result.estimatedRemainingMinutes)
    }
    @Test fun rebootClockAndLongSuspensionNeverBecomeObservedIntervals() {
        val result = summarizeBattery(listOf(point(0,80),point(1,79),point(10,65),
            point(11,64).copy(monotonicMs=10L,session="new-boot")))
        assertEquals(2,result.gapCount)
        assertEquals(60_000L,result.observedMs)
        assertEquals(1,result.dischargePercent)
    }
    @Test fun missingOrOutOfRangeLevelsNeverBecomeZero() {
        val result = summarizeBattery(listOf(point(0,80),point(1,null),point(2,-1),point(3,79)))
        assertEquals(0,result.dischargePercent)
        assertNull(result.dropPerHour)
        assertNull(summarizeBattery(listOf(point(0,null))).startPercent)
    }
    @Test fun implausibleGaugeJumpIsNotReportedAsDrain() {
        val result = summarizeBattery(listOf(point(0,80),point(1,20),point(2,19)))
        assertEquals(1,result.dischargePercent)
        assertNull(result.dropPerHour)
    }
    @Test fun screenTransitionsUsePrecedingStateAndTemperatureIsValidated() {
        val result = summarizeBattery(listOf(point(0,80),point(1,80,screen=false,temperature=36.5),
            point(2,80,screen=false,temperature=Double.NaN),point(3,80,screen=true,temperature=100.0)))
        assertEquals(60_000L,result.screenOnMs)
        assertEquals(36.5,result.peakTemperatureC!!,0.001)
    }
    @Test fun wallClockChangesDoNotAffectDuration() {
        val samples = steady().mapIndexed { i,p -> p.copy(timeMs=p.timeMs - i * 999_999L) }
        assertEquals(3_600_000L,summarizeBattery(samples).observedMs)
    }
    @Test fun samplingGateUsesMinuteTicksAndImmediateStateBoundaries() {
        val gate=BatterySamplingGate()
        assertFalse(gate.accept(point(0,80)))
        gate.start()
        assertTrue(gate.accept(point(0,80)))
        assertFalse(gate.accept(point(0,80).copy(monotonicMs=110_000L)))
        assertTrue(gate.accept(point(0,80,screen=false).copy(monotonicMs=120_000L)))
        assertFalse(gate.accept(point(1,80,screen=false)))
        assertTrue(gate.accept(point(2,80,screen=false)))
        assertFalse(gate.accept(point(2,80,screen=false),force=true))
        assertTrue(gate.accept(point(2,80,screen=false).copy(monotonicMs=230_000L),force=true))
        gate.stop()
        assertFalse(gate.accept(point(3,79),force=true))
        gate.start()
        assertTrue(gate.accept(point(3,79)))
    }
}
