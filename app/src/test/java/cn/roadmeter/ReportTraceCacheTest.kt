package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class ReportTraceCacheTest {
    private fun sample(second:Long,watts:Int?,segment:Int=1,timeMs:Long=second*1000)=
        Sample(timeMs,second,second*8.0,28.8,null,null,watts,null,null,null,null,segment)

    @Test fun repeatedChartReadsDoNotHashTheSampleListAndReuseThePreparedTrace() {
        val values=(0L..20L).map { sample(it,(it*10).toInt()) }
        val samples=object:AbstractList<Sample>() {
            override val size get()=values.size
            override fun get(index:Int)=values[index]
            override fun hashCode():Int=error("A report key must not traverse the sample list")
        }
        val cache=ReportTraceCache(samples)
        val first=cache.metric(samples,TrainingMetric.POWER,0,20)
        assertSame(first,cache.metric(samples,TrainingMetric.POWER,0,20))
        assertSame(first,cache.cachedMetric(samples,TrainingMetric.POWER,0,20))
        assertEquals(21,first.recordedSlots)
        assertEquals(100.0,first.trace.average,0.0)
    }

    @Test fun lapBoundaryWithTwoObservationsInOneSecondDoesNotReuseTheFullRangeResult() {
        val samples=listOf(sample(0,100),sample(1,100),sample(2,150,timeMs=2100),
            sample(2,900,segment=2,timeMs=2900),sample(3,900,segment=2))
        val cache=ReportTraceCache(samples)
        val entire=cache.metric(samples,TrainingMetric.POWER,0,2)
        val lap=cache.metric(samples.subList(0,3),TrainingMetric.POWER,0,2)
        assertEquals(900.0,entire.trace.high,0.0)
        assertEquals(150.0,lap.trace.high,0.0)
        assertEquals(3,lap.recordedSlots)
        assertSame(lap,cache.metric(samples.subList(0,3),TrainingMetric.POWER,0,2))
    }

    @Test fun cachingRetainsMeasuredZeroMissingSamplesAndPauseBreaks() {
        val samples=listOf(sample(0,0),sample(1,null),sample(2,100),sample(5,200,segment=2))
        val result=ReportTraceCache(samples).metric(samples,TrainingMetric.POWER,0,5)
        assertEquals(4,result.recordedSlots)
        assertEquals(3,result.trace.count)
        assertEquals(listOf(0L,2L,5L),result.trace.points.map { it.sec })
        assertEquals(0.0,result.trace.low,0.0)
        assertEquals(3,result.trace.points.map { it.run }.distinct().size)
    }

    @Test fun leastRecentlyUsedRangesAreBoundedWithoutChangingRecomputedValues() {
        val samples=(0L..12L).map { sample(it,(it*10).toInt()) }
        val cache=ReportTraceCache(samples,capacity=2)
        val early=cache.metric(samples,TrainingMetric.POWER,0,3)
        val middle=cache.metric(samples,TrainingMetric.POWER,4,7)
        cache.cachedMetric(samples,TrainingMetric.POWER,0,3)
        cache.metric(samples,TrainingMetric.POWER,8,12)
        assertSame(early,cache.cachedMetric(samples,TrainingMetric.POWER,0,3))
        assertNull(cache.cachedMetric(samples,TrainingMetric.POWER,4,7))
        val rebuilt=cache.metric(samples,TrainingMetric.POWER,4,7)
        assertNotSame(middle,rebuilt)
        assertEquals(middle,rebuilt)
    }

    @Test fun cachedPowerCurveNeverBridgesRecordingSegments() {
        val samples=(0L..4L).map { sample(it,100) }+(5L..9L).map { sample(it,300,segment=2) }
        val cache=ReportTraceCache(samples)
        val curve=cache.powerCurve()
        assertSame(curve,cache.powerCurve())
        assertEquals(listOf(5),curve.map { it.seconds })
        assertEquals(300.0,curve.single().watts,0.0)
        assertEquals(5L,curve.single().startSec)
    }

    @Test fun totalsAreSharedAndKeepMissingAndSignedPowerRules() {
        val samples=listOf(sample(0,100).copy(hr=120),sample(1,-100).copy(hr=140),
            sample(2,null).copy(hr=0),sample(3,500).copy(hr=160),sample(6,500,segment=2).copy(hr=null))
        val cache=ReportTraceCache(samples)
        assertNull(cache.cachedTotals())
        val totals=cache.totals()
        assertSame(totals,cache.cachedTotals())
        assertSame(totals,cache.totals())
        assertEquals(recordedWork(samples),totals.work)
        assertEquals(energyFromPower(samples),totals.energy)
        assertEquals(heartDistribution(samples),totals.heartBands)
        val work=totals.work!!
        assertEquals(1L,work.coveredSeconds)
        assertEquals(0.0,work.kilojoules,0.0)
        assertTrue(totals.energy!!.kcal>0.0)
    }

    @Test fun tenThousandDistinctWeatherRecordsRemainAccessibleInBoundedPages() {
        val samples=(1L..10_380L).map { sample(it,200).copy(windSpeedMps=2.0+it/100_000.0,
            windFromDegrees=350.0,weatherCode=2,weatherTimeMs=1_000_000) }
        val cache=ReportTraceCache(samples)
        assertNull(cache.cachedWeather(samples,0,10_800))
        val weather=cache.weather(samples,0,10_800)
        assertSame(weather,cache.cachedWeather(samples,0,10_800))
        assertSame(weather,cache.weather(samples,0,10_800))
        assertEquals(10_380,weather.periods.size)
        assertEquals(10_380,weather.coveredSlots)
        assertEquals(10_380,weather.recordedSlots)
        val totalPages=reportPage(weather.periods.size,0).totalPages
        var visited=0
        for(index in 0 until totalPages) {
            val page=reportPage(weather.periods.size,index)
            assertTrue(page.untilIndex-page.fromIndex<=6)
            assertEquals(visited,page.fromIndex)
            visited=page.untilIndex
        }
        assertEquals(weather.periods.size,visited)
        assertEquals(samples.last().windSpeedMps,weather.periods.last().windSpeedMps)
    }

    @Test fun weatherCacheRangesAndPagingClampWithoutInventingHours() {
        val samples=(1L..14L).map { sample(it,200).copy(windSpeedMps=it.toDouble(),windFromDegrees=90.0) }
        val cache=ReportTraceCache(samples,capacity=2)
        val whole=cache.weather(samples,1,14)
        val first=cache.weather(samples,1,4)
        val slice=samples.subList(4,10)
        val lap=cache.weather(slice,1,14)
        assertNull(cache.cachedWeather(samples,1,14))
        assertSame(first,cache.cachedWeather(samples,1,4))
        assertEquals(6,lap.periods.size)
        assertEquals(5L,lap.periods.first().startSec)
        assertEquals(10L,lap.periods.last().endSec)
        assertEquals(whole,cache.weather(samples,1,14))
        assertEquals(ReportPage(0,1,0,0),reportPage(0,10))
        assertEquals(ReportPage(0,3,0,6),reportPage(14,-10))
        assertEquals(ReportPage(2,3,12,14),reportPage(14,999))
        assertEquals(ReportPage(1,2,6,7),reportPage(7,1))
    }
}
