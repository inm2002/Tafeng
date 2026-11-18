package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class BatteryOverviewTest {
    private fun record(id:Long,minutes:Int,step:Int,simulated:Boolean=false,state:String="saved"):BatteryRideAnalysis {
        val samples=(0..minutes).map {minute->BatterySample(minute*60_000L,minute*60_000L,minute*60_000L,"ride$id",
            100-minute/step,32.0,false,false,minute%2==0,false)}
        val ride=Ride(id,0,minutes*60_000L,minutes*60L,minutes*60L,1000.0,0.0,null,null,null,null,null,state,isSimulated=simulated)
        return BatteryRideAnalysis(ride,summarizeBattery(samples))
    }
    @Test fun emptyHasNoInventedRatesOrTemperatures() {
        val result=batteryOverview(emptyList())
        assertEquals(0,result.rides);assertEquals(0L,result.observedMs);assertNull(result.rate);assertNull(result.peakTemperatureC)
    }
    @Test fun rateIsTimeWeightedInsteadOfAveragingRides() {
        // 60 min at 6 points/h + 120 min at 12 points/h = 10 points/h, not 9.
        val result=batteryOverview(listOf(record(1,60,10),record(2,120,5)))
        assertEquals(10.0,result.rate!!,.0001);assertEquals(2,result.qualifiedRides)
        assertEquals(180*60_000L,result.observedMs);assertEquals(90*60_000L,result.screenOnMs)
    }
    @Test fun shortObservationIsShownButDoesNotBiasRate() {
        val result=batteryOverview(listOf(record(1,60,10),record(2,10,1)))
        assertEquals(2,result.rides);assertEquals(1,result.qualifiedRides)
        assertEquals(6.0,result.rate!!,.0001);assertEquals(70*60_000L,result.observedMs)
    }
    @Test fun examplesAndUnfinishedRidesAreExcluded() {
        val result=batteryOverview(listOf(record(1,60,10),record(2,120,5,true),record(3,60,2,state="recording")))
        assertEquals(1,result.rides);assertEquals(6.0,result.rate!!,.0001)
    }
    @Test fun validRateTimeExcludesChargingAndInvalidGaugeJump() {
        val initial=record(1,60,10)
        val summary=initial.summary.copy(dischargingMs=7_200_000L,observedMs=9_000_000L,pluggedMs=1_800_000L)
        val result=batteryOverview(listOf(initial.copy(summary=summary),record(2,120,5)))
        assertEquals(10.0,result.rate!!,.0001);assertEquals(1_800_000L,result.pluggedMs)
    }
}
