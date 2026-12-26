package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class TrainingAnalysisTest {
    private fun sample(sec: Int, watts: Int?, segment: Int = 1, hr: Int? = null) =
        Sample(sec * 1000L,sec.toLong(),sec * 3.0,null,null,null,watts,null,hr,null,null,segment)

    @Test fun selectedFtpWindowRequiresMeasuredContinuousTestAndPreservesCoasting() {
        val rows = List(1300) { sample(it, if (it % 2 == 0) 0 else 480) }
        val effort = selectedFtpEffort(rows, 100, 1299, simulated = false)!!
        assertEquals(228, ftpFromTestAverage(effort.watts))
        assertNull(selectedFtpEffort(rows, 0, 1300, false))
        assertNull(selectedFtpEffort(rows, 100, 1299, true))
        val missing = rows.toMutableList().apply { this[800] = sample(800, null).copy(estimatedPowerW = 480.0) }
        assertNull(selectedFtpEffort(missing, 100, 1299, false))
        val paused = rows.map { if (it.elapsedSec >= 700) it.copy(segment=2) else it }
        assertNull(selectedFtpEffort(paused, 100, 1299, false))
        assertNull(ftpFromTestAverage(Double.NaN))
        assertNull(ftpFromTestAverage(0.0))
    }

    @Test fun reportRouteAndLapIndicesUseTheSameFinalSecondObservations() {
        val ride=Ride(1,0,2000,2,2,10.0,0.0,null,null,null,null,null,"saved")
        val rows=listOf(sample(0,900).copy(lat=31.0,lon=121.0),sample(0,100).copy(lat=30.0,lon=120.0),
            sample(1,200).copy(lat=30.001,lon=120.001))
        val review=trainingReview(ride,rows,listOf(Lap(1,0,2000,10.0,2,2)),200)
        assertEquals(2,review.samples.size)
        assertEquals(RoutePoint(30.0,120.0),review.route.first().first())
        assertEquals(2,review.route.flatten().size)
        assertEquals(2,review.laps.single().afterLastSample)
        assertEquals(150.0,review.laps.single().power!!,0.0)
    }

    @Test fun repeatingAfterRecoveryUsesTheReportGeometryAtLegacySegmentBoundaries() {
        val ride = Ride(1,1000,5000,4,4,14.0,0.0,null,null,null,null,null,"saved")
        val rows = listOf(sample(0,100),sample(1,150),sample(1,110,2),sample(2,195,2))
            .mapIndexed { i, s -> s.copy(lat = 30.0 + i * .00005, lon = 120.0) }
        val restored = historyObservations(rows)
        assertEquals(listOf(rows[0],rows[2],rows[3]), restored)
        assertEquals(trainingReview(ride,rows,emptyList(),200).route, routeSegments(restored))
    }

    @Test fun effortRequiresCompleteUninterruptedWindowsAndIncludesCoasting() {
        val samples = listOf(sample(0,900),sample(1,null),sample(2,400),sample(3,400),
            sample(5,500),sample(6,500),sample(7,0,2),sample(8,120,2),sample(9,180,2))
        val e = bestPowerEfforts(samples,listOf(3,5)).single()
        assertEquals(100.0,e.watts,0.0001)
        assertEquals(7L,e.startSec)
        assertEquals(9L,e.endSec)
    }
    @Test fun duplicateSecondsDoNotExtendABestEffortAndAThreeHourRideFindsTheLatePeak() {
        assertTrue(bestPowerEfforts(listOf(sample(8,300),sample(8,400)),listOf(2)).isEmpty())
        val samples = List(10800) { sample(it,if (it >= 9600) 400 else 150) }
        assertEquals(PowerEffort(1200,400.0,9600),bestPowerEfforts(samples,listOf(1200)).single())
    }
    @Test fun coverageSeparatesRecordedSecondsFromMeasuredTimeAndBreaksOnClockGaps() {
        val rows = listOf(
            sample(0, 950), sample(0, 100), sample(1, 0), sample(2, 900).copy(timeMs = 2700),
            sample(3, null).copy(timeMs = 3700), sample(4, 250).copy(timeMs = 4700),
            sample(5, 225, 2).copy(timeMs = 5700), sample(6, 200, 2).copy(timeMs = 6700),
            sample(8, 25, 2).copy(timeMs = 8700)
        )
        val ride = Ride(1, 0, 8700, 8, 8, 10.0, 0.0, null, null, null, null, null, "saved")
        val review = trainingReview(ride, rows, emptyList(), ftp = 200)
        assertEquals(PowerCoverage(8, 7, 2, 2000L), review.powerCoverage)
        assertEquals(1, review.powerCoverage.missingSlots)
        assertEquals(listOf(3, 0, 0, 1, 1, 1, 1), review.zoneCounts)
        assertEquals(listOf(PowerEffort(2, 212.5, 5)), bestPowerEfforts(rows, listOf(2, 3, Int.MAX_VALUE)))

        val trace = trainingTrace(rows, TrainingMetric.POWER, 0, 8)
        assertEquals(listOf(1, 1, 2, 3, 4, 4, 5), trace.points.map { it.run })
    }

    @Test fun windowUsesTimestampToleranceAtItsEdgesAndKeepsEarliestEqualMaximum() {
        val times = listOf(0L, 500L, 2000L, 2499L, 4000L, 5000L, 6000L)
        val rows = times.mapIndexed { index, ms -> sample(index, -10).copy(timeMs = ms) }
        assertEquals(listOf(PowerEffort(1, -10.0, 0), PowerEffort(2, -10.0, 0), PowerEffort(3, -10.0, 0)),
            bestPowerEfforts(rows, listOf(4, 1, 2, 3, 2)))
        val ride = Ride(1, 0, 6000, 6, 6, 0.0, 0.0, null, null, null, null, null, "saved")
        assertEquals(PowerCoverage(7, 7, 3, 4000), trainingReview(ride, rows, emptyList(), 0).powerCoverage)
        val missing = rows.map { it.copy(power = null) }
        assertEquals(PowerCoverage(7, 0, 0, 0), trainingReview(ride, missing, emptyList(), 0).powerCoverage)
    }

    @Test fun allCurveDurationsMatchDirectWindowAveragesAcrossMultipleBufferWraps() {
        val widths = listOf(1, 2, 5, 10, 15, 30, 60, 120, 180)
        val rows = List(547) { second ->
            val watts = if (second == 237) null else ((second * 97) % 911) - 120
            sample(second, watts, if (second < 313) 1 else 2)
        }
        val expected = widths.map { width ->
            rows.windowed(width).filter { it.first().segment == it.last().segment && it.all { s -> s.power != null } }
                .map { PowerEffort(width, it.sumOf { s -> s.power!!.toLong() }.toDouble() / width, it.first().elapsedSec) }
                .maxBy { it.watts }
        }
        assertEquals(expected, bestPowerEfforts(rows, widths))
    }
    @Test fun chartUsesLastObservationOfEachSecondIncludingMissingValues() {
        val trace = trainingTrace(listOf(sample(0, 900), sample(0, 100), sample(1, 500),
            sample(1, null), sample(8, 200)), TrainingMetric.POWER, 0, 10)
        assertEquals(2, trace.count)
        assertEquals(150.0, trace.average, .00001)
        assertEquals(200.0, trace.high, 0.0)
        assertTrue(trace.points.last().run > trace.points.first().run)
    }
    @Test fun effortsHaveOrderedUniqueDurationsAndZeroHeartIsMissing() {
        val rows = listOf(sample(0, -100, hr = 0), sample(1, 100, hr = 140), sample(2, 300, hr = 0))
        val efforts = bestPowerEfforts(rows, listOf(3, 2, 3, 5))
        assertEquals(listOf(2, 3), efforts.map { it.seconds })
        assertEquals(200.0, efforts.first().watts, 0.0)
        assertEquals(100.0, efforts.last().watts, 0.0)
        val heart = trainingTrace(rows, TrainingMetric.HEART, 0, 2)
        assertEquals(1, heart.count)
        assertEquals(140.0, heart.average, 0.0)
        assertTrue(bestPowerEfforts(emptyList()).isEmpty())
        assertTrue(bestPowerEfforts(listOf(sample(0, 800))).isEmpty())
    }
    @Test fun longRideChartPreservesPeaksBothSidesOfDropoutsAndCapsWork() {
        val samples = List(36_000) { sec ->
            sample(sec,when(sec) { 3->1200; 4->0; 10->null; else->180 },if (sec<18000) 1 else 2)
        }
        val trace = trainingTrace(samples,TrainingMetric.POWER,0,36_000,80)
        assertTrue(trace.points.size <= 80*4)
        assertEquals(35999,trace.count)
        assertEquals(0.0,trace.low,0.0)
        assertEquals(1200.0,trace.high,0.0)
        assertTrue(trace.points.any { it.sec == 3L && it.value == 1200.0 })
        assertTrue(trace.points.any { it.sec == 4L && it.value == 0.0 })
        assertTrue(trace.points.last().run > trace.points.first().run)
    }
    @Test fun lapBoundarySampleBelongsToEarlierLapAndMissingSensorsStayMissing() {
        val laps = listOf(Lap(1,0,1000,10.0,1,1),Lap(2,1000,3000,10.0,2,1))
        val rows = trainingLaps(laps,listOf(sample(0,50),sample(1,150),sample(2,null,hr=144),sample(3,null)))
        assertEquals(100.0,rows[0].power!!,0.0)
        assertNull(rows[0].heart)
        assertNull(rows[1].power)
        assertEquals(144.0,rows[1].heart!!,0.0)
        assertEquals(2,rows[1].firstSample)
        assertEquals(4,rows[1].afterLastSample)
    }
    @Test fun lapAveragesUseLastSecondObservationAndExcludeZeroHeart() {
        val rows = trainingLaps(listOf(Lap(1, 0, 3000, 10.0, 3, 3)),
            listOf(sample(0, 900, hr = 180), sample(0, 100, hr = 0), sample(1, 300, hr = 140)))
        assertEquals(200.0, rows.single().power!!, 0.0)
        assertEquals(140.0, rows.single().heart!!, 0.0)
    }

    @Test fun selectedSecondsMatchTheOpenedWindowAndPauseOnlyRangesHaveNoReadings() {
        val rows = listOf(sample(0, 140), sample(1, null), sample(10, 0, 2), sample(11, 180, 2))
        val window = selectedAnalysisSeconds(1.6f, 9.4f, 0, 11)
        assertEquals(2L..9L, window)
        val duringPause = analysisSamplesInRange(rows, window.first, window.last)
        assertTrue(duringPause.isEmpty())
        assertFalse(hasAnalysisReadings(duringPause, listOf(TrainingMetric.POWER), false))
        assertFalse(hasAnalysisReadings(analysisSamplesInRange(rows, 1, 1), listOf(TrainingMetric.POWER), false))
        assertTrue(hasAnalysisReadings(analysisSamplesInRange(rows, 10, 10), listOf(TrainingMetric.POWER), false))
        assertTrue(hasAnalysisReadings(listOf(sample(1, null).copy(weatherCode = 0)), emptyList(), true))
    }

    @Test fun selectionIncludesBothEffortEndpointsAndHonorsLapBoundaryOwnership() {
        val rows = listOf(sample(0, 10), sample(1, 40), sample(2, 300), sample(3, 400), sample(4, 0))
        val effort = bestPowerEfforts(rows, listOf(2)).single()
        assertEquals(listOf(2L, 3L), analysisSamplesInRange(rows, effort.startSec, effort.endSec).map { it.elapsedSec })
        val secondLap = trainingLaps(
            listOf(Lap(1, 0, 2000, 6.0, 2, 2), Lap(2, 2000, 4000, 6.0, 2, 2)), rows
        ).last()
        assertEquals(listOf(3L, 4L), analysisSamplesInRange(rows, 2, 4, secondLap).map { it.elapsedSec })
        assertTrue(analysisSamplesInRange(rows, 2, 2, secondLap).isEmpty())
        assertSame(rows, analysisSamplesInRange(rows, 0, 4))
    }
}
