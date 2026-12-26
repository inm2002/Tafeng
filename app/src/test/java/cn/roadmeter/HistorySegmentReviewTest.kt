package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class HistorySegmentReviewTest {
    private fun sample(second: Int, power: Int?, distance: Double, climb: Double?, leg: Int = 0) =
        Sample(1_000_100L + second * 1_000L, second.toLong(), distance, 12.0, null, null,
            power, null, null, 30.0, 120.0 + second / 10000.0, leg, cumulativeAscentM = climb)

    private fun activity(samples: List<Sample>) = trainingReview(
        Ride(5, 1_000_000L, 1_030_000L, 30L, 28L, 600.0, 45.0, 180.0, 900,
            null, null, 62.0, "finished"), samples, emptyList(), 200)

    @Test fun wholeRideAndRepeatedAttemptsKeepModelPowerScopedAndIndependentFromMeter() {
        val parent = activity(listOf(
            sample(1, 999, 10.0, 0.0).copy(cyclingEstimateW=600.0),
            sample(2, 60, 20.0, 0.0).copy(cyclingEstimateW=0.0),
            sample(3, null, 30.0, 0.0).copy(cyclingEstimateW=240.0),
            sample(4, 180, 40.0, 0.0).copy(estimatedPowerW=900.0),
            sample(12, null, 120.0, 0.0).copy(cyclingEstimateW=90.0),
            sample(13, null, 130.0, 0.0).copy(cyclingEstimateW=110.0)))
        assertEquals(HistoryPowerEstimate(TrainingMetric.CYCLING_ESTIMATE,208.0,600.0,5),parent.powerEstimate)
        val first=segmentReview(parent,SegmentResult("h","上坡",1_002_100,1_004_100))
        assertEquals(HistoryPowerEstimate(TrainingMetric.CYCLING_ESTIMATE,120.0,240.0,2),first.powerEstimate)
        assertEquals(2,first.powerCoverage.measuredSlots)
        assertEquals(120.0,first.ride.avgPower!!,0.0)
        assertEquals(180,first.ride.maxPower)
        val second=segmentReview(parent,SegmentResult("h","上坡",1_012_100,1_013_100))
        assertEquals(HistoryPowerEstimate(TrainingMetric.CYCLING_ESTIMATE,100.0,110.0,2),second.powerEstimate)
        assertNull(second.ride.avgPower)
        assertTrue(second.efforts.isEmpty())
        assertEquals(0,second.zoneCounts.sum())
        assertEquals(listOf(TrainingMetric.CYCLING_ESTIMATE),second.powerModels)
    }

    @Test fun oldResistanceOnlyAndEmptyRecordingsRetainTheirSources() {
        val empty = sample(1,null,0.0,null)
        assertNull(activity(listOf(empty)).powerEstimate)
        val legacy = activity(listOf(
            empty.copy(estimatedPowerW=999.0), // The last observation owns a repeated second.
            empty.copy(estimatedPowerW=0.0,cyclingEstimateW=Double.NaN),
            sample(2,null,0.0,null).copy(estimatedPowerW=200.0)))
        assertEquals(HistoryPowerEstimate(TrainingMetric.RESISTANCE_POWER,100.0,200.0,2),legacy.powerEstimate)
        assertEquals(listOf(TrainingMetric.RESISTANCE_POWER),legacy.powerModels)
        assertFalse(legacy.powerModels.single().isEnvironment)
        assertFalse(TrainingMetric.CYCLING_ESTIMATE.isEnvironment)
        assertTrue(TrainingMetric.HEADWIND.isEnvironment)
        assertTrue(TrainingMetric.POWER !in legacy.metrics)
    }

    @Test fun segmentNamesAndPassNumbersUseIdentityAndChronologicalOrder() {
        val first = SegmentResult("a", "沿河", 1000, 3000)
        val other = SegmentResult("b", "沿河", 2000, 4000)
        val again = first.copy(start = 5000, end = 7000)
        val trace = HistoryDistanceTrace(emptyList(), emptyList())
        val entries = historyAttempts(HistorySegments(listOf(again, other, first), emptyList(), trace))
        assertEquals(listOf("沿河 · 第 1 趟", "沿河", "沿河 · 第 2 趟"), entries.map { it.title })
        assertEquals(3, entries.distinctBy { it.key }.size)
        assertEquals("2 个赛段 · 3 趟", HistoryAttemptSelection(entries, entries.first()).countLabel)
        assertEquals("2 个赛段", HistoryAttemptSelection(entries.take(2), entries.first()).countLabel)
        val partial = first.copy(start=3001,end=4999,interruption="偏离赛段或折返")
        val withPartial = historyAttempts(HistorySegments(listOf(again, partial, other, first), emptyList(), trace))
        assertEquals(listOf(1,null,null,2),withPartial.map {it.pass})
        assertEquals("2 个赛段 · 完成 3 趟 · 未完成 1 趟", HistoryAttemptSelection(withPartial,withPartial.first()).countLabel)
    }

    @Test fun segmentAnalysisPreservesHistoricalFtpSourceIncludingMissingValues() {
        val parent = activity(listOf(sample(2, 120, 10.0, 0.0)))
        val match = SegmentResult("s", "河岸", 1_001_000L, 1_003_000L)
        for (saved in listOf(null, 0, 210)) {
            val scoped = segmentReview(parent.copy(ride = parent.ride.copy(ftpAtStart = saved), ftp = saved ?: 200), match)
            assertEquals(saved, scoped.ride.ftpAtStart)
            assertEquals(saved ?: 200, scoped.ftp)
        }
    }

    @Test fun sameNameAttemptsHaveIndependentTimesCurvesDistancesAndRoutes() {
        val parent = activity(listOf(
            sample(1, 999, 100.0, 35.0), sample(2, 120, 115.0, 36.0),
            sample(3, 180, 131.0, 37.0), sample(4, 0, 144.0, 37.0),
            sample(5, 999, 160.0, 38.0), sample(12, 200, 240.0, 47.0),
            sample(13, null, 253.0, 48.0)))
        val first = segmentReview(parent, SegmentResult("hill", "河堤", 1_001_101, 1_004_100))
        val second = segmentReview(parent, SegmentResult("hill", "河堤", 1_012_100, 1_013_100))
        assertEquals(listOf(120, 180, 0), first.samples.map { it.power })
        assertEquals(listOf(200, null), second.samples.map { it.power })
        assertEquals(43.985, first.ride.distanceM, 0.001)
        assertEquals(100.0, first.ride.avgPower!!, 0.001)
        assertEquals(1.0, first.ride.recordedAscent(false)!!, 0.001)
        assertEquals(0L, first.samples.first().elapsedSec)
        assertEquals(14.985, first.samples.first().distanceM, 0.001)
        assertEquals(parent.samples[1].lon!!, first.route.single().first().lon, 0.000001)
        assertEquals(240.0, parent.samples[5].distanceM, 0.001)
        assertEquals(13.0, second.ride.distanceM, 0.001)
    }

    @Test fun pauseIntervalsAndClimbCountersStayInsideBoundaries() {
        val parent = activity(listOf(sample(2, null, 120.0, 5.0), sample(3, null, 140.0, 7.0),
            sample(8, null, 145.0, 40.0, 1), sample(9, null, 160.0, 44.0, 1))).copy(
            pauses = listOf(ReplayPause(1_000_000, 1_002_600, "auto"), ReplayPause(1_004_100, 1_008_100, "auto")))
        val view = segmentReview(parent, SegmentResult("x", "爬坡", 1_002_100, 1_009_100))
        assertEquals(2_500L, view.ride.timerMs)
        assertEquals(6.0, view.ride.recordedAscent(false)!!, 0.001)
        assertNull(view.ride.avgPower)
        assertEquals(2, view.route.size)
        val legacy = segmentReview(parent.copy(samples = parent.samples.map { it.copy(cumulativeAscentM = null) }),
            SegmentResult("x", "爬坡", 1_002_100, 1_009_100))
        assertNull(legacy.ride.recordedAscent(true))
    }

    @Test fun overlapAndRepeatedTargetsNeverDoubleCountElapsedTime() {
        val ride = activity(emptyList()).ride
        val t = ride.startMs
        val matches = listOf(SegmentResult("target", "环线", t + 7_000, t + 12_000),
            SegmentResult("other", "直路", t + 9_000, t + 16_000),
            SegmentResult("overlap", "河堤", t + 11_000, t + 14_000),
            SegmentResult("target", "环线", t + 20_000, t + 23_000))
        val phases = ridePhaseTimeline(ride, matches, "target", t + 7_000)
        assertEquals(listOf(HistoryPhaseKind.WARMUP, HistoryPhaseKind.TARGET, HistoryPhaseKind.SEGMENT,
            HistoryPhaseKind.OUTSIDE, HistoryPhaseKind.TARGET, HistoryPhaseKind.OUTSIDE), phases.map { it.kind })
        assertEquals(30_000L, phases.sumOf { it.end - it.start })
        assertEquals(4_000L, phases.filter { it.kind == HistoryPhaseKind.SEGMENT }.sumOf { it.end - it.start })
        val casual = ridePhaseTimeline(ride, matches, null, null)
        assertEquals(9_000L, casual.first { it.kind == HistoryPhaseKind.SEGMENT }.let { it.end - it.start })
        assertEquals(HistoryPhaseKind.OUTSIDE, casual.first().kind)
        assertEquals(HistoryPhaseKind.OUTSIDE, casual.last().kind)
    }

    @Test fun manualWarmupDoesNotLabelTheRestOfTheRideAsTraining() {
        val ride = activity(emptyList()).ride
        assertTrue(ridePhaseTimeline(ride, emptyList(), "uncompleted", null).isEmpty())
        val phases = ridePhaseTimeline(ride, emptyList(), null, ride.startMs + 10_000)
        assertEquals(listOf(HistoryPhaseKind.WARMUP, HistoryPhaseKind.OUTSIDE), phases.map { it.kind })
        assertEquals(20_000L, phases.last().end - phases.last().start)
    }

    @Test fun phaseDistanceUsesOnlyItsShareOfEachContinuousInterval() {
        val samples = listOf(sample(0, null, 10.0, null), sample(1, null, 20.0, null),
            sample(2, null, 30.0, null), sample(3, null, 90.0, null, 1),
            sample(10, null, 200.0, null, 1), sample(11, null, 215.0, null, 1))
        val trace = HistoryDistanceTrace(samples, emptyList())
        val start = samples.first().timeMs
        assertEquals(10.0, trace.between(start + 500, start + 1500)!!, .0001)
        assertEquals(35.0, trace.between(start, start + 11_000)!!, .0001)
        assertNull(trace.between(start + 2_000, start + 3_000))
        assertNull(trace.between(start + 3_000, start + 10_000))
        val phases = ridePhaseTimeline(activity(samples).ride,
            listOf(SegmentResult("first", "同道", start + 500, start + 1300),
                SegmentResult("second", "同道", start + 800, start + 1500)), null, null)
        val inside = phases.filter { it.kind == HistoryPhaseKind.SEGMENT }.sumOf { trace.between(it.start, it.end) ?: 0.0 }
        val outside = phases.filter { it.kind == HistoryPhaseKind.OUTSIDE }.sumOf { trace.between(it.start, it.end) ?: 0.0 }
        assertEquals(10.0, inside, .0001)
        assertEquals(25.0, outside, .0001)
        val paused = HistoryDistanceTrace(samples, listOf(ReplayPause(start + 1200, start + 1600, "auto")))
        assertNull(paused.between(start + 1100, start + 1900))
    }

    @Test fun emptyAttemptNeverBorrowsActivityMetrics() {
        val parent = activity(listOf(sample(1, 999, 100.0, 34.0)))
        val empty = segmentReview(parent, SegmentResult("x", "赛段", 1_020_100, 1_025_100))
        assertTrue(empty.metrics.isEmpty())
        assertTrue(empty.route.isEmpty())
        assertEquals(5, empty.endSec.toInt())
        assertNull(empty.ride.recordedDistanceKm)
        assertNull(empty.ride.recordedAscent(false))
    }
}
