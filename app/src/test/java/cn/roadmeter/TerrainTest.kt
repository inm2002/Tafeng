package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class TerrainTest {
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
}
