package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class RideStatsTest {
    @Test fun missingDistanceAndStationaryTraceRemainDistinct() {
        val indoor=Ride(1,0,5000,5,5,0.0,0.0,180.0,200,null,null,null,"saved")
        assertNull(indoor.recordedDistanceKm)
        assertEquals(0.0,indoor.copy(maxSpeedKmh=0.0).recordedDistanceKm!!,0.0)
        assertEquals(2.5,indoor.copy(distanceM=2500.0).recordedDistanceKm!!,0.0)
    }
    @Test fun genuineZeroMissingAndRestoredRunningTotals() {
        val totals=RideTotals()
        totals.add(null,null,null)
        assertNull(totals.avgPower)
        assertNull(totals.avgHr)
        assertNull(totals.avgSpeedKmh(0.0,6_000))
        totals.add(0,140,0.0)
        assertEquals(0.0,totals.avgPower!!,0.0)
        assertEquals(0,totals.powerMax)
        assertEquals(0.0,totals.avgSpeedKmh(0.0,6_000)!!,0.0)
        val restored=RideTotals(0,1,140,1,0,0.0)
        restored.add(300,null,36.0)
        restored.add(null,100,null)
        assertEquals(150.0,restored.avgPower!!,0.0)
        assertEquals(120.0,restored.avgHr!!,0.0)
        assertEquals(300,restored.powerMax)
        assertEquals(36.0,restored.speedMax!!,0.0)
        assertEquals(30.0,restored.avgSpeedKmh(1000.0,120_000)!!,0.0)
    }
    @Test fun samePacketIsNotCountedTwiceAndPausedPacketsDoNotLeak() {
        val gate=ObservationGate()
        assertFalse(gate.accept(null,0))
        assertFalse(gate.accept(900,1000))
        assertTrue(gate.accept(1005,1000))
        assertFalse(gate.accept(1005,1000))
        assertFalse(gate.accept(1004,1000))
        assertFalse(gate.accept(1550,2000))
        assertTrue(gate.accept(2010,2000))
    }
    @Test fun missingSecondsPreserveTimingAndDoNotHoldOldValues() {
        val trends=RideTrends()
        trends.record(2,0,0.0)
        trends.record(4,null,24.5)
        assertEquals(60,trends.powerSeries.size)
        assertEquals(listOf(0,null,null),trends.powerSeries.takeLast(3))
        assertEquals(listOf(0.0,null,24.5),trends.speedSeries.takeLast(3))
        val frozen=trends.powerSeries
        assertSame(frozen,trends.powerSeries)
        trends.advance(5)
        assertEquals(0,frozen[57])
        assertEquals(0,trends.powerSeries[56])
    }
    @Test fun pauseIncludingSubsecondPauseAndLongRecoveryHaveGaps() {
        val trends=RideTrends()
        trends.record(8,250,20.0)
        trends.record(9,300,21.0)
        trends.pauseAt(9)
        trends.record(9,310,22.0)
        trends.record(10,275,23.0)
        assertEquals(listOf(250,null,275),trends.powerSeries.takeLast(3))
        trends.advance(7400)
        assertTrue(trends.powerSeries.all { it==null })
        assertTrue(trends.speedSeries.all { it==null })
        trends.record(7401,0,null)
        assertEquals(0,trends.powerSeries.last())
    }
    @Test fun sixtySecondsAcrossRingWrap() {
        val trends=RideTrends()
        for(i in 0..120) trends.record(i.toLong(),i,i.toDouble())
        assertEquals((61..120).toList(),trends.powerSeries)
        assertEquals((61..120).map(Int::toDouble),trends.speedSeries)
    }
    @Test fun modelTrendIsSeparateAndRetainsGapsAndZeroes() {
        val trends=RideTrends()
        trends.record(1,140,18.0,128.0)
        trends.record(2,null,21.0,0.0)
        trends.record(3,100,20.0,80.0)
        trends.pauseAt(3)
        assertEquals(listOf(128.0,0.0,null),trends.estimateSeries.takeLast(3))
        assertEquals(listOf(140,null,null),trends.powerSeries.takeLast(3))
        trends.advance(65)
        assertTrue(trends.estimateSeries.all { it==null })
    }
    @Test fun estimatedTotalsResumeWithoutMixingMeterSamples() {
        val totals=RideTotals(estimateSum=150.0,estimateCount=2,estimateMax=150.0)
        totals.add(220,null,16.0,0.0)
        totals.add(null,null,19.0)
        assertEquals(220.0,totals.avgPower!!,0.0)
        assertEquals(50.0,totals.avgEstimate!!,0.0)
        assertEquals(150.0,totals.peakEstimate!!,0.0)
    }
}
