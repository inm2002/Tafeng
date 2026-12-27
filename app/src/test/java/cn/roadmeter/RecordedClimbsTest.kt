package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

class RecordedClimbsTest {
    private fun sample(second: Int, height: Double?, segment: Int = 0): Sample {
        val meter = second * 5.0
        return Sample(second * 1000L, second.toLong(), meter, 18.0, null, height, null, null, null,
            29.0 + meter / 111000, 121.0, segment, horizontalAccuracyM = 5.0)
    }

    private fun hill(m: Int) = 100.0 + max(0, min(m - 3000, 18600 - m)) * .05
    private fun ride(height: (Int) -> Double? = ::hill) =
        (0..4000).map { sample(it, height(it * 5)) }
    private fun climbs(samples: List<Sample>) = recordedClimbs(samples, emptyList())

    @Test fun freeRideHighlightsUseExactRecordedWindowNotModeledAscent() {
        val original = ride().map { it.copy(cumulativeAscentM = (it.distanceM - 3000).coerceIn(0.0, 7800.0) * .051) }
        val snapshot = original.toList()
        val result = climbs(original).single()
        assertEquals(600L, result.fromSec)
        assertEquals(2160L, result.toSec)
        assertEquals(7800.0, result.distanceM, .01)
        assertEquals(390.0, result.netRiseM, .01)
        assertEquals(397.8, result.ascentM!!, .01)
        assertEquals(1560L, result.durationSec)
        assertEquals(18.0, result.speedKmh, .01)
        assertEquals(5.0, result.gradePct, .01)
        assertEquals(24, result.profile.size)
        val selected = analysisSamplesInRange(original, result.fromSec, result.toSec)
        assertEquals(result.copy(profile = emptyList()), recordedClimbWindow(selected))
        assertEquals(7795.0, recordedClimbWindow(selected.drop(1))!!.distanceM, 0.0)
        assertEquals(snapshot, original)
    }

    @Test fun noDeviceAndNoAscentCounterStillHaveNetHeightOnly() {
        val result = climbs(ride()).single()
        assertNull(result.ascentM)
        assertEquals(390.0, result.netRiseM, .01)
        val reset = ride().map { it.copy(cumulativeAscentM = if (it.elapsedSec == 1000L) 0.0 else it.altitudeM) }
        assertNull(climbs(reset).single().ascentM)
    }

    @Test fun isolatedHolesAndNormalEmptyTimerSlotsDoNotSplitAClimb() {
        for (condition in listOf<(Int) -> Boolean>({ it == 6900 }, { it % 300 == 0 })) {
            val samples = ride { if (condition(it)) null else hill(it) }
            assertEquals(7800.0, climbs(samples).single().distanceM, 20.0)
        }
        val sparse = ride().mapIndexed { i, s ->
            if (i % 3 == 0) s else s.copy(lat = null, lon = null, altitudeM = null)
        }
        assertTrue(recordedGaps(sparse, emptyList()).isEmpty())
        assertEquals(7800.0, climbs(sparse).single().distanceM, 20.0)
    }

    @Test fun genuineGapsAndPausesRemainSeparateInBothOverviewAndSelection() {
        val outage = ride { if (it in 6800 until 7000) null else hill(it) }
        assertEquals(2, climbs(outage).size)
        assertNull(recordedClimbWindow(outage.subList(600, 2161)))
        assertTrue(recordedGaps(outage, emptyList()).isEmpty())
        val split = ride().map { if (it.distanceM >= 6900) it.copy(segment = 1) else it }
        assertEquals(2, climbs(split).size)
        assertNull(recordedClimbWindow(split.subList(600, 2161)))
        val reboot = ride().filterNot { it.elapsedSec in 1300..1360 }
        assertEquals(2, climbs(reboot).size)
        assertEquals(listOf(RecordedGap(1299, 1361)), recordedGaps(reboot, emptyList()))
        for (reason in listOf("auto", "manual", null)) {
            val pauses = listOf(ReplayPause(1_299_000, 1_361_000, reason))
            assertEquals(2, recordedClimbs(reboot, pauses).size)
            assertTrue(recordedGaps(reboot, pauses).isEmpty())
        }
    }

    @Test fun noFalseClimbOnNoiseDatumShiftOrPoorLocation() {
        val flat = listOf(
            ride { 100.0 + 2 * sin(it * PI / 40) },
            ride { 100.0 + it * .0015 },
            ride { 100.0 + min(500, max(0, it - 3000)) * .005 + if (it >= 3500) 30 else 0 },
            ride { null }, ride { Double.NaN },
            ride().map { it.copy(horizontalAccuracyM = 70.0) },
            ride().map { it.copy(distanceM = 0.0) }
        )
        for (samples in flat) assertTrue(climbs(samples).isEmpty())
        assertEquals(1, climbs(ride { hill(it) + 2 * sin(it * PI / 40) }).size)
    }

    @Test fun repeatedAscentKeepsEachPassInChronologicalOrder() {
        val passes = climbs(ride { val d = it % 10000; 100.0 + max(0, min(d - 1000, 9000 - d)) * .05 })
        assertEquals(2, passes.size)
        assertEquals(listOf(200L, 2200L), passes.map { it.fromSec })
        assertEquals(listOf(1000L, 3000L), passes.map { it.toSec })
    }

    @Test fun onlyActiveTimeWithoutPositionCountsAsGap() {
        val ticks = listOf(0, 1, 2, 3, 4, 5, 6, 106, 107, 108).map { sample(it, null) }
        val pauses = listOf(ReplayPause(26_000, 76_000, "auto"))
        assertEquals(listOf(RecordedGap(6, 26), RecordedGap(76, 106)), recordedGaps(ticks, pauses))
        assertTrue(recordedGaps((0..60 step 2).map { sample(it, null) }, emptyList()).isEmpty())
        assertTrue(recordedGaps((0..300 step 30).map { sample(it, null) }, emptyList()).isEmpty())
        assertTrue(recordedGaps((0..60 step 30).map { sample(it, null) }, emptyList()).isEmpty())
        assertTrue(recordedGaps(ticks, listOf(ReplayPause(7_000, null, "manual"))).isEmpty())
        assertTrue(recordedGaps(ticks.map { it.copy(lat = null, lon = null) }, emptyList()).isEmpty())
    }

    @Test fun sampleActivityFindsGpsLossExcludingBothStops() {
        val demo = DemoRides.generate(1_800_000_000_000L)
        val pauses = replayPauses(demo.startMs, demo.events)
        assertEquals(listOf(RecordedGap(4799, 4861)), recordedGaps(demo.samples, pauses))
        assertTrue(recordedClimbs(demo.samples, pauses).isNotEmpty())
    }
}
