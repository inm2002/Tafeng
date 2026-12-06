package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class TerrainTest {
    @Test fun movingPressureFollowsSustainedChangesWhileRejectingAnIsolatedSpike() {
        val p=RidePressureFilter()
        for(t in 1..5)assertEquals(1000f,p.add(1000f,t*200L,true)!!,0f)
        assertEquals(1000f,p.add(980f,1200,true)!!,0f)
        assertEquals(1000f,p.add(1000f,1400,true)!!,0f)
        for(t in 8..14)p.add(999f,t*200L,true)
        assertTrue(p.add(999f,3000,true)!!<999.2f)
        assertNull(p.add(998f,2990,true))
        assertEquals(990f,p.add(990f,9000,true)!!,0f)
    }
    @Test fun measuredAndEstimatedPowerStayDistinctOnFlatShortRampAndLongClimbWithEitherHeightSource() {
        for(hasBarometer in listOf(true,false))for(hasMeter in listOf(true,false)) {
            val height=Terrain()
            val model=RidePowerEstimate()
            val profile=RiderPhysicsProfile()
            var gain=0.0
            var flat:Double?=null;var shortGrade:Double?=null;var longGrade:Double?=null
            for(m in 0..1980 step 5) {
                // Independent target elevations: 180 m plain, 150 m at 4%, 150 m plain, 1.5 km at 6%.
                val z=80.0+(m-180).coerceIn(0,150)*.04+(m-480).coerceAtLeast(0)*.06
                gain+=height.push(m.toDouble(),z,if(hasBarometer)"气压·相对高度" else "卫星·平均海平面",
                    if(hasBarometer)Double.NaN else 2.0)
                val base=cyclingResistance(18.0,height.grade,null,null,null,profile,null,null)
                model.add(m*200L,18.0,height.grade,base,profile)
                if(m==160)flat=height.grade
                if(m==325)shortGrade=height.grade
                if(m==1980)longGrade=height.grade
            }
            assertEquals(0.0,flat!!,.01);assertEquals(4.0,shortGrade!!,.01)
            assertEquals(6.0,longGrade!!,.01);assertEquals(96.0,gain,.01)
            val live=Live(power3s=0.takeIf {hasMeter},estimate3=model.short,hasClimbData=height.hasHeight)
            assertEquals(!hasMeter,live.usingEstimatedPower)
            if(hasMeter)assertEquals(0,live.displayPower3s) else assertTrue(live.displayPower3s!!>100)
        }
    }
    @Test fun signedGradeAndAscentUseHorizontalDistance() {
        val hill=Terrain()
        var gain=0.0
        for(i in 0..40) gain+=hill.push(i*3.0,120.0+i*0.18,"气压·卫星校准",1.0)
        assertEquals(6.0,hill.grade!!,0.01)
        assertEquals(7.2,gain,0.01)
        for(i in 1..40) gain+=hill.push(120+i*3.0,127.2-i*0.18,"气压·卫星校准",1.0)
        assertEquals(-6.0,hill.grade!!,0.01)
        assertEquals(7.2,gain,0.01)
    }
    @Test fun flatRoadRejectsElevationJitterAndStationaryChanges() {
        val hill=Terrain()
        var gain=0.0
        for(i in 0..200) gain+=hill.push(i.toDouble(),100.0+(i%2)*0.4,"气压·卫星校准",1.0)
        for(i in 0..100) gain+=hill.push(200.0,100.0+i,"气压·卫星校准",1.0)
        assertEquals(0.0,gain,0.001)
        assertTrue(kotlin.math.abs(hill.grade!!)<0.3)
        assertEquals(120,hill.profile.size)
    }
    @Test fun resetAndAltitudeSourceChangesNeverCreateClimbs() {
        val hill=Terrain()
        for(i in 0..50) hill.push(i*4.0,i*0.2,"卫星估算",3.0)
        assertEquals(5.0,hill.grade!!,0.01)
        assertEquals(0.0,hill.push(204.0,300.0,"气压·相对高度",1.0),0.001)
        assertNull(hill.grade)
        hill.reset()
        assertEquals(0.0,hill.push(1000.0,2000.0,"气压·相对高度",1.0),0.001)
        assertNull(hill.grade)
    }
    @Test fun poorGnssVerticalAccuracySuppressesGrade() {
        val hill=Terrain()
        for(i in 0..80) hill.push(i*2.0,40.0+i*0.1,"卫星估算",10.0)
        assertNull(hill.grade)
    }
    @Test fun moderateGnssHeightTracksClimbAndUsesALongerGradeBaseline() {
        val hill = Terrain()
        var gain = 0.0
        for (i in 0..300) gain += hill.push(i.toDouble(), 500.0 + i * 0.08, "卫星·椭球高", 10.0)
        assertEquals(24.0, gain, 0.01)
        assertEquals(8.0, hill.grade!!, 0.01)
        assertTrue(hill.hasHeight)
        hill.push(301.0, 900.0, "卫星·椭球高", 25.0)
        assertFalse(hill.hasHeight)
        assertNull(hill.grade)
    }
    @Test fun relativeBarometricFlatAndMissingHeightAreDifferent() {
        val ride = Ride(1, 0, 1000, 1, 1, 5.0, 0.0, null, null, null, null, null, "saved")
        assertNull(ride.copy(hasClimbData=false).recordedAscent(false))
        assertEquals(0.0, ride.copy(hasClimbData=true).recordedAscent(false)!!, 0.0)
        assertEquals(14.0, ride.copy(ascentM=14.0).recordedAscent(false)!!, 0.0)
        assertEquals(0.0, ride.recordedAscent(true)!!, 0.0)
    }
}
