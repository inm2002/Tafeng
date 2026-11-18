package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class GnssDetailTest {
    @Test fun twoFrequenciesCountAsOneSpacecraftAndConstellationsKeepSeparateIds() {
        val gps=SatelliteReading(1,12,41f,90f,33f,false)
        val secondBand=gps.copy(cn0=22f,used=true)
        val beidou=gps.copy(system=5)
        val sky=uniqueSatellites(listOf(secondBand,gps,beidou))
        assertEquals(2,sky.size)
        assertEquals(1,sky.count { it.used })
        assertEquals(gps.copy(used=true),sky.first())
        assertEquals(beidou,sky.last())
    }

    @Test fun fixAndSkyExpireIndependentlyAndMissingReportIsDifferentFromZero() {
        val fix=GnssFixInfo(4_000L,30.0,120.0,5f,null,false,null)
        val data=GnssDetail(GpsAccess.READY,9_000L,fix,emptyList(),6_000L,null,true)
        assertTrue(data.freshFix)
        assertTrue(data.freshSky)
        assertEquals(5L,data.fixAgeSeconds)
        assertFalse(data.copy(nowMs=9_001L).freshFix)
        assertTrue(data.copy(nowMs=15_000L).freshSky)
        assertFalse(data.copy(nowMs=16_001L).freshSky)
        assertFalse(data.copy(satellites=null,skyAtMs=null).freshSky)
        assertNull(data.copy(fix=null).fixAgeSeconds)
    }
}
