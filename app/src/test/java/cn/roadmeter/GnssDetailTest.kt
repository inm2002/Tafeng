package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class GnssDetailTest {
    @Test fun pauseAndResumePreserveActualDashboardFixButRestartDistanceAndClock() {
        for (speed in listOf(0.0, 4.0)) {
            val tracks=RideMotionTracks<Double> { a,b -> kotlin.math.abs(a-b) }
            val fix=TrackFix(0.0,10_000L,4.0,speed,0.2)
            tracks.clock.take(fix.timeMs)
            tracks.recorder.update(fix)
            tracks.display.update(fix)
            tracks.speed.update(fix.timeMs,0.0,0.0,4.0,speed,0.2)
            val until=tracks.speed.validUntilMs

            tracks.resetSegment(keepReceiver=true)
            assertEquals(speed,tracks.speed.speedMps(10_001L)!!,0.0)
            assertEquals(10_000L,tracks.speed.observedMs)
            assertNull(tracks.speed.speedMps(until+1))
            assertNull(tracks.display.update(fix))
            assertFalse(tracks.clock.take(10_000L))
            assertTrue(tracks.clock.take(10_500L))
            val next=fix.copy(point=30.0,timeMs=10_500L)
            assertEquals(0.0,tracks.recorder.update(next)!!.meters,0.0)
            tracks.resetSegment(keepReceiver=false)
            assertNull(tracks.speed.speedMps(10_001L))
            assertEquals(0L,tracks.speed.observedMs)
        }
    }

    @Test fun changingGpsSamplingIntervalPreservesReceiverStatusUntilNewFix() {
        assertEquals("卫星定位 ±4 m",gnssSubscriptionStatus(true,"卫星定位 ±4 m"))
        assertEquals("定位精度不足",gnssSubscriptionStatus(true,"定位精度不足"))
        assertEquals("正在搜索卫星",gnssSubscriptionStatus(true,null))
        assertEquals("手机定位已关闭",gnssSubscriptionStatus(false,"卫星定位 ±4 m"))
    }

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
