package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class DemoRideTest {
    private val start=Instant.parse("2026-11-15T01:00:00Z").toEpochMilli()
    private val demo by lazy { DemoRides.generate(start) }

    @Test fun longRideIsDeterministicAndHasConsistentTimingDistanceAndFourLaps() {
        assertEquals(demo,DemoRides.generate(start))
        assertEquals(10_800_000L,demo.endMs-demo.startMs)
        assertEquals(10_380L,demo.activeSeconds)
        assertEquals(10_380,demo.samples.size)
        assertEquals(4,demo.laps.size)
        assertEquals(10_800L,demo.laps.sumOf { it.elapsedSec })
        assertEquals(demo.activeSeconds,demo.laps.sumOf { it.movingSec })
        assertEquals(demo.distanceM,demo.laps.sumOf { it.distanceM },1e-7)
        assertTrue("Expected roughly 80 km: ${demo.distanceM}",demo.distanceM in 72_000.0..88_000.0)
        assertEquals(demo.distanceM,demo.samples.last().distanceM,0.0)
        assertTrue(demo.ascentM in 700.0..1800.0)
        assertTrue(demo.samples.zipWithNext().all { (a,b) -> b.timeMs>a.timeMs && b.elapsedSec>a.elapsedSec && b.distanceM>=a.distanceM })
        assertTrue(demo.samples.all { it.timeMs==start+it.elapsedSec*1000L })
    }

    @Test fun stopsDoNotProduceSamplesOrBridgeRecordingSegments() {
        val paused=listOf(2701L..2880L,7201L..7440L)
        assertTrue(demo.samples.none { s -> paused.any { s.elapsedSec in it } })
        assertEquals(listOf(true,false,true,false,true,false),demo.events.map { it.running })
        assertEquals(listOf(0L,2700L,2880L,7200L,7440L,10800L),demo.events.map { (it.timeMs-start)/1000 })
        val jumps=demo.samples.zipWithNext().filter { (a,b) -> b.elapsedSec-a.elapsedSec>1 }
        assertEquals(2,jumps.size)
        assertTrue(jumps.all { (a,b) -> b.segment==a.segment+1 })
        assertEquals(listOf(1,2,3),demo.samples.map { it.segment }.distinct())
        assertEquals(2700L,demo.samples.first { it.elapsedSec==2700L }.elapsedSec)
        assertTrue(energyFromPower(demo.samples)!!.coverageMillis<demo.activeSeconds*1000)
    }

    @Test fun sensorAndGpsDropoutsRemainNullAndResumeWithoutDistanceBackfill() {
        val bySecond=demo.samples.associateBy { it.elapsedSec }
        assertTrue((3600L..3659L).all { bySecond.getValue(it).power==null && bySecond.getValue(it).cadence==null })
        assertNotNull(bySecond.getValue(3660).power)
        assertTrue((6100L..6160L).all { bySecond.getValue(it).hr==null })
        assertNotNull(bySecond.getValue(6161).hr)
        val distance=bySecond.getValue(4799).distanceM
        for(second in 4800L..4860L) {
            val sample=bySecond.getValue(second)
            assertNull(sample.lat);assertNull(sample.lon);assertNull(sample.speedKmh)
            assertNull(sample.grade);assertNull(sample.headingDeg);assertNull(sample.estimatedPowerW)
            assertEquals(distance,sample.distanceM,0.0)
        }
        assertEquals(distance,bySecond.getValue(4861).distanceM,0.0)
        assertTrue(bySecond.getValue(4862).distanceM>distance)
        assertEquals(4,routeSegments(demo.samples).size)
        val power=trainingTrace(demo.samples,TrainingMetric.POWER,0,10_800)
        assertTrue(power.points.map { it.run }.distinct().size>=5)
    }

    @Test fun plausibleSignalsIncludeClimbsCoastingSprintsAndWeatherWithCorrectProvenance() {
        val rows=demo.samples
        assertTrue(rows.mapNotNull { it.power }.max() in 500..980)
        assertTrue(rows.any { it.power==0 && it.cadence==0 })
        assertTrue(rows.mapNotNull { it.hr }.all { it in 100..190 })
        assertTrue(rows.mapNotNull { it.speedKmh }.max() in 40.0..60.0)
        assertTrue(rows.any { (it.grade ?: 0.0)>4 } && rows.any { (it.grade ?: 0.0)<-4 })
        assertTrue(rows.all { it.altitudeM!! in 10.0..221.0 && it.pressureHpa!! in 960.0..1020.0 })
        assertTrue(rows.all { it.temperatureC!! in 18.0..25.0 && it.windSpeedMps!! in 2.0..4.0 })
        assertTrue(rows.all { it.windFromDegrees!! in 0.0..<360.0 })
        assertTrue(rows.all { it.timeMs-it.weatherTimeMs!! in 0L..899_999L })
        assertTrue(rows.all { it.weatherSource=="模拟天气" })
        assertTrue(rows.any { it.pressureHpa!=it.weatherPressureHpa })
        assertTrue(rows.any { (it.headwindMps ?: 0.0)>1 } && rows.any { (it.headwindMps ?: 0.0)<-1 })
    }

    @Test fun syntheticHistoryDoesNotEnterRealHomeDaysEnergyOrMonthTotals() {
        val synthetic=Ride(9,start,demo.endMs,10_800,demo.activeSeconds,demo.distanceM,demo.ascentM,
            200.0,980,140.0,180,50.0,"saved",demo.activeSeconds*1000,true,DemoRides.TITLE)
        val actual=synthetic.copy(id=10,isSimulated=false,title=null,distanceM=15_000.0)
        val zone=ZoneId.of("Asia/Shanghai")
        val today=Instant.ofEpochMilli(start).atZone(zone).toLocalDate()
        assertTrue(homeDays(listOf(synthetic),zone).isEmpty())
        val week=homeWeek(homeDays(listOf(synthetic,actual),zone),today,mapOf(9L to 9999.0,10L to 500.0))
        assertEquals(1,week.count)
        assertEquals(15_000.0,week.distanceM,0.0)
        assertEquals(500.0,week.energyKcal!!,0.0)
        assertTrue(week.days.flatMap { it.rides }.none { it.isSimulated })
    }
}
