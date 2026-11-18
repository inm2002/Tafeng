package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.sqrt

class CyclingPhysicsTest {
    private val profile=RiderPhysicsProfile(70.0,10.0)
    private fun sample(second:Long,power:Int?,segment:Int=1,timeMs:Long=second*1000)=
        Sample(timeMs,second,0.0,30.0,0.0,10.0,power,null,null,null,null,segment)

    @Test fun northWindOpposesNorthboundRiderAndAssistsSouthboundRider() {
        val north=windComponents(36.0,0.0,5.0,0.0)!!
        val south=windComponents(36.0,180.0,5.0,360.0)!!
        assertEquals(5.0,north.headwindMps,1e-9)
        assertEquals(15.0,north.relativeWindMps,1e-9)
        assertEquals(-5.0,south.headwindMps,1e-9)
        assertEquals(5.0,south.relativeWindMps,1e-9)
        assertEquals(0.0,north.crosswindMps,1e-9)
    }

    @Test fun crosswindUsesRelativeVectorAndForceProjection() {
        val result=estimateResistancePower(36.0,0.0,0.0,5.0,90.0,profile)!!
        assertEquals(5.0,result.crosswindMps,1e-9)
        assertEquals(sqrt(125.0),result.relativeWindMps,1e-9)
        val expected=.5*1.225*.32*sqrt(125.0)*10.0*10.0/.97
        assertEquals(expected,result.aeroWatts,1e-9)
        assertTrue(result.windDeltaWatts>0)
        assertTrue(result.usedStandardDensity)
    }

    @Test fun calmWeatherNeedsNoDirectionButMotionAndOtherMeasurementsAreRequired() {
        assertNotNull(windComponents(36.0,null,0.0,null))
        assertNull(windComponents(0.0,0.0,5.0,0.0))
        assertNull(windComponents(3.0,0.0,5.0,0.0))
        assertNull(windComponents(36.0,null,5.0,0.0))
        assertNull(windComponents(36.0,0.0,null,0.0))
        assertNull(windComponents(Double.NaN,0.0,5.0,0.0))
        assertNull(estimateResistancePower(36.0,null,0.0,5.0,0.0,profile))
        assertNull(estimateResistancePower(36.0,0.0,0.0,5.0,0.0,profile.copy(riderMassKg=0.0)))
    }

    @Test fun slopeAndStrongTailwindStaySignedButRequiredCrankPowerCannotBeNegative() {
        val uphill=estimateResistancePower(36.0,5.0,0.0,0.0,null,profile)!!
        val downhill=estimateResistancePower(36.0,-5.0,0.0,0.0,null,profile)!!
        assertTrue(uphill.climbingWatts>0)
        assertTrue(downhill.climbingWatts<0)
        assertEquals(0.0,downhill.steadyPowerWatts,1e-9)
        val tail=estimateResistancePower(36.0,0.0,0.0,20.0,180.0,profile)!!
        assertTrue(tail.aeroWatts<0)
        assertTrue(tail.windDeltaWatts<0)
        assertEquals(0.0,tail.steadyPowerWatts,1e-9)
    }

    @Test fun densityUsesSurfacePressureAndTemperatureWithExplicitFallback() {
        val measured=estimateResistancePower(36.0,0.0,null,0.0,null,profile,20.0,1000.0)!!
        assertFalse(measured.usedStandardDensity)
        assertEquals(100000/(287.05*293.15),measured.airDensity,1e-9)
        val missingPressure=estimateResistancePower(36.0,0.0,null,0.0,null,profile,20.0,null)!!
        assertTrue(missingPressure.usedStandardDensity)
        assertEquals(1.225,missingPressure.airDensity,1e-9)
    }

    @Test fun oneHourAtTwoHundredWattsIntegratesMechanicalWorkAndEfficiencySensitivity() {
        val result=energyFromPower((0L..3600).map { sample(it,200) })!!
        assertEquals(720.0,result.positiveWorkKj,1e-9)
        assertEquals(3600L,result.coveredSeconds)
        assertEquals(720/(4.184*.22),result.kcal,1e-9)
        assertEquals(720/(4.184*.25),result.lowKcal,1e-9)
        assertEquals(720/(4.184*.20),result.highKcal,1e-9)
    }

    @Test fun missingPowerAndPausesNeverFillUnknownCalories() {
        val result=energyFromPower(listOf(sample(0,200),sample(1,200),sample(2,null),sample(3,200),
            sample(4,200,2),sample(5,200,2),sample(9,200,2)))!!
        assertEquals(.4,result.positiveWorkKj,1e-9)
        assertEquals(2000L,result.coverageMillis)
        assertNull(energyFromPower(listOf(sample(0,null),sample(1,200))))
        assertNull(energyFromPower(listOf(sample(0,200),sample(1,200,timeMs=10_000))))
    }

    @Test fun finalDuplicateSecondWinsAndExactZeroCrossingsCountPositiveWorkOnly() {
        val duplicate=energyFromPower(listOf(sample(0,0),sample(1,100),sample(1,300),sample(2,300)))!!
        assertEquals(.45,duplicate.positiveWorkKj,1e-9)
        assertEquals(2000L,duplicate.coverageMillis)
        val crossing=energyFromPower(listOf(sample(0,-100),sample(1,100)))!!
        assertEquals(.025,crossing.positiveWorkKj,1e-9)
        val coast=energyFromPower(listOf(sample(0,0),sample(1,0)))!!
        assertEquals(0.0,coast.kcal,0.0)
        assertEquals(1L,coast.coveredSeconds)
    }
}
