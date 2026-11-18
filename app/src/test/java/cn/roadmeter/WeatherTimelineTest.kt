package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class WeatherTimelineTest {
    private fun sample(second:Long,wind:Double?=2.0,direction:Double?=10.0,code:Int?=2,segment:Int=1,time:Long=second*1000)=
        Sample(time,second,0.0,null,null,null,null,null,null,null,null,segment,
            windSpeedMps=wind,windFromDegrees=direction,weatherCode=code)

    @Test fun threeHourSecondBySecondWeatherHasBoundedGeometryWithBothExtremes() {
        val samples=(0L..10379L).map {sample(it,when(it){5151L->70.12345;6001L->0.0;else->2.0+it/100000.0})}
        val timeline=weatherTimeline(samples,0,10800)
        assertEquals(10380,timeline.recordedSlots)
        assertEquals(10380,timeline.wind.count)
        assertTrue(timeline.wind.points.size<=1280)
        assertTrue(timeline.bands.size<=320)
        assertTrue(timeline.directions.size<=8)
        assertTrue(timeline.wind.points.any {it.sec==5151L && it.value==70.12345})
        assertTrue(timeline.wind.points.any {it.sec==6001L && it.value==0.0})
        assertEquals(70.12345,timeline.wind.high,0.0)
        assertEquals(0.0,timeline.wind.low,0.0)
        assertEquals(samples[3456].windSpeedMps,replaySampleAt(samples,3456)?.windSpeedMps)
        assertNull(replaySampleAt(samples,10500))
    }

    @Test fun missingSlotsPausesAndSegmentsNeverJoinTheWindOrWeatherRuns() {
        val samples=listOf(sample(0),sample(1),sample(2,null,null,null),sample(3),sample(5),sample(6,segment=2))
        val timeline=weatherTimeline(samples,0,6)
        assertEquals(6,timeline.recordedSlots)
        assertEquals(5,timeline.coveredSlots)
        assertEquals(4,timeline.wind.points.map {it.run}.distinct().size)
        assertEquals(4,timeline.bands.map {it.run}.distinct().size)
        assertFalse(timeline.bands.any {2L in it.start..it.end || 4L in it.start..it.end})
    }

    @Test fun finalDuplicateSlotWinsIncludingMissingValues() {
        val samples=listOf(sample(0),sample(1,12.0,time=1001),sample(1,null,null,null,time=1999),sample(2,5.0))
        val timeline=weatherTimeline(samples,0,2)
        assertEquals(3,timeline.recordedSlots)
        assertEquals(2,timeline.coveredSlots)
        assertEquals(2,timeline.wind.count)
        assertEquals(5.0,timeline.wind.high,0.0)
        assertFalse(timeline.wind.points.any {it.sec==1L})
        assertFalse(timeline.bands.any {1L in it.start..it.end})
    }

    @Test fun attributesOnlySourcesWithDataInsideTheSelectedRange() {
        val samples=listOf(sample(0).copy(weatherSource="模拟天气"),sample(1).copy(weatherSource="和风天气"),
            sample(2).copy(weatherSource="Open-Meteo"),sample(3,null,null,null).copy(weatherSource="模拟天气"),sample(4))
        assertEquals(setOf("和风天气","Open-Meteo"),weatherTimeline(samples,1,4).sources)
        assertTrue(weatherTimeline(samples,3,4).sources.isEmpty())
    }

    @Test fun conditionTextSurvivesWithoutWindOrMatchingWmoCode() {
        val sample=sample(7,null,null,null).copy(weatherSource="和风天气",weatherText="浮尘")
        val chart=weatherTimeline(listOf(sample),7,7)
        assertEquals(WeatherKind.OTHER,chart.bands.single().kind)
        assertEquals(1,chart.coveredSlots)
        assertEquals(setOf("和风天气"),chart.sources)
        assertEquals("浮尘",weatherPeriods(listOf(sample),7,7).single().weather)
        assertNull(weatherKind(null,"未知"))
    }

    @Test fun windDirectionsRemainRealCircularSamplesAndCalmDoesNotNeedABearing() {
        val samples=listOf(sample(0,direction=359.0),sample(1,direction=1.0),sample(2,0.0,direction=null))
        val timeline=weatherTimeline(samples,0,2,directionSlots=8)
        assertEquals(listOf(359.0,1.0,0.0),timeline.directions.map {it.fromDegrees})
        assertTrue(timeline.directions.last().calm)
        assertFalse(timeline.directions.take(2).any {it.calm || it.fromDegrees==180.0})
    }

    @Test fun invalidWindAndWeatherAreMissingButIndependentValidDirectionStillAppears() {
        val samples=listOf(sample(0,-1.0,Double.NaN,999),sample(1,Double.POSITIVE_INFINITY,360.0,null),sample(2,null,45.0,0))
        val timeline=weatherTimeline(samples,0,2)
        assertEquals(0,timeline.wind.count)
        assertEquals(2,timeline.coveredSlots)
        assertEquals(2,timeline.directions.size)
        assertEquals(listOf(WeatherKind.CLEAR),timeline.bands.map {it.kind})
    }

    @Test fun denseBandsKeepOnlyFinalContinuousRunInABinRatherThanBridgeAMissingInterval() {
        val samples=listOf(sample(0,code=0),sample(1,code=0),sample(2,null,null,null),sample(3,code=63),sample(4,code=63))
        val timeline=weatherTimeline(samples,0,4,bins=1)
        assertEquals(1,timeline.bands.size)
        assertEquals(WeatherBand(3,4,WeatherKind.RAIN,2),timeline.bands.single())
        assertTrue(timeline.wind.points.zipWithNext().all {(a,b)->a.run==b.run || b.sec>a.sec})
    }

    @Test fun singleZeroSampleIsDataAndEmptyRangeHasNoInventedObservations() {
        val timeline=weatherTimeline(listOf(sample(8,0.0,null,45)),8,8)
        assertEquals(1,timeline.wind.count)
        assertEquals(0.0,timeline.wind.average,0.0)
        assertEquals(1,timeline.wind.points.size)
        assertEquals(WeatherKind.FOG,timeline.bands.single().kind)
        assertTrue(timeline.directions.single().calm)
        assertEquals(0,weatherTimeline(emptyList(),0,10).coveredSlots)
    }

    @Test fun reportCacheUsesScalarKeysAndBoundsWeatherChartRanges() {
        val values=(0L..10L).map {sample(it)}
        val samples=object:AbstractList<Sample>() {
            override val size get()=values.size
            override fun get(index:Int)=values[index]
            override fun hashCode():Int=error("Do not hash full sample records")
        }
        val cache=ReportTraceCache(samples,capacity=2)
        val early=cache.weatherTimeline(samples,0,3)
        cache.weatherTimeline(samples,4,6)
        assertSame(early,cache.cachedWeatherTimeline(samples,0,3))
        cache.weatherTimeline(samples,7,10)
        assertNull(cache.cachedWeatherTimeline(samples,4,6))
        assertSame(early,cache.weatherTimeline(samples,0,3))
    }
}
