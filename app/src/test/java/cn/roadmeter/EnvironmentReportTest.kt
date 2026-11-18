package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class EnvironmentReportTest {
    private fun sample(second: Long, segment: Int = 1) =
        Sample(second*1000,second,0.0,null,null,null,null,null,null,null,null,segment)

    @Test fun oldRidesDoNotInventEnvironmentOrPhysics() {
        val ride=Ride(1,0,2000,2,2,10.0,0.0,null,null,null,null,null,"saved")
        val review=trainingReview(ride,listOf(sample(0),sample(1)),emptyList(),200)
        assertTrue(review.metrics.none { it.isEnvironment })
        assertNull(review.physicsProfile)
        assertTrue(weatherPeriods(review.samples,0,2).isEmpty())
        assertNull(energyFromPower(review.samples))
    }

    @Test fun measuredPressureForecastAndSignedHeadwindRemainSeparate() {
        val s=sample(0).copy(pressureHpa=1002.1,temperatureC=-3.2,weatherPressureHpa=1007.0,
            windSpeedMps=4.0,headwindMps=-2.0,estimatedPowerW=120.0)
        assertEquals(1002.1,TrainingMetric.PRESSURE.measurement(s)!!,0.0)
        assertEquals(1007.0,TrainingMetric.WEATHER_PRESSURE.measurement(s)!!,0.0)
        assertEquals(-3.2,TrainingMetric.TEMPERATURE.measurement(s)!!,0.0)
        assertEquals(-2.0,TrainingMetric.HEADWIND.measurement(s)!!,0.0)
        assertEquals(120.0,TrainingMetric.RESISTANCE_POWER.measurement(s)!!,0.0)
        assertNull(TrainingMetric.PRESSURE.measurement(s.copy(pressureHpa=Double.NaN)))
        val wind=chartBounds(TrainingMetric.HEADWIND,-3.0,2.0)
        assertTrue(wind.floor < -3.0 && wind.ceiling > 2.0)
        assertEquals(0.0,chartBounds(TrainingMetric.WIND,0.0,0.0).floor,0.0)
        assertTrue(chartBounds(TrainingMetric.PRESSURE,1000.0,1000.1).ceiling < 1010.0)
    }

    @Test fun directionAcrossNorthHasOneNameAndBreaksAreNotBridged() {
        fun weather(s:Long,d:Double,segment:Int=1) = sample(s,segment).copy(
            windSpeedMps=3.0,windFromDegrees=d,weatherCode=2,weatherTimeMs=1700000000000)
        val rows=listOf(weather(0,359.0),weather(1,1.0),sample(2),weather(3,1.0),weather(4,1.0,2))
        val periods=weatherPeriods(rows,0,4)
        assertEquals(3,periods.size)
        assertEquals("北风",periods.first().windDirection)
        assertEquals(2,periods.first().count)
        assertEquals(1L,periods.first().endSec)
        assertEquals(4,periods.sumOf { it.count })
    }

    @Test fun periodCoverageUsesLastDuplicateAndHonorsForecastUpdatesAndSelection() {
        fun row(s:Long,time:Long=100L) = sample(s).copy(windSpeedMps=0.0,weatherTimeMs=time,weatherCode=0)
        val periods=weatherPeriods(listOf(row(0),sample(0),row(1),row(2,200),row(3,200)),0,2)
        assertEquals(2,periods.size)
        assertEquals(2,periods.sumOf { it.count })
        assertEquals("静风",periods.first().windDirection)
        assertEquals(1L,periods.first().startSec)
        assertEquals(2L,periods.last().endSec)
    }

    @Test fun reviewRetainsRecordingTimePhysicsProfile() {
        val ride=Ride(1,0,2000,2,2,10.0,0.0,null,null,null,null,null,"saved")
        val profile=RiderPhysicsProfile(riderMassKg=83.0,bikeMassKg=9.0)
        val review=trainingReview(ride,listOf(sample(0).copy(estimatedPowerW=180.0)),emptyList(),200,profile)
        assertEquals(profile,review.physicsProfile)
        assertTrue(TrainingMetric.RESISTANCE_POWER in review.metrics)
        assertFalse(TrainingMetric.POWER in review.metrics)
    }
}
