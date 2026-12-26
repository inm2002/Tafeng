package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class GnssDetailTest {
    @Test fun trafficLightsNeverRequireSatelliteStatusForNormalRecording() {
        for (full in listOf(false,true)) {
            assertFalse(needsSatelliteStatus(detailVisible=false,detailedLog=false,fullCapture=full))
            for (debug in listOf(false,true))
                assertTrue(needsSatelliteStatus(detailVisible=true,detailedLog=debug,fullCapture=full))
        }
        assertTrue(needsSatelliteStatus(detailVisible=false,detailedLog=true,fullCapture=true))
        assertFalse(needsSatelliteStatus(detailVisible=false,detailedLog=true,fullCapture=false))
        // A paused ride still needs fixes to detect movement, separate from the sky plot.
        assertEquals(1000L,locationCapturePolicy(full=true,rideState="paused").intervalMs)
        assertEquals(500L,locationCapturePolicy(full=true,rideState="recording").intervalMs)
    }

    @Test fun locationStatusNeverClaimsZeroMeterAccuracy() {
        assertEquals("卫星定位 ±1 m",gnssFixSignal(0.1f).label)
        val fix=gnssFixSignal(3.8f)
        assertEquals("卫星定位 ±4 m",fix.label)
        assertEquals("±4m",fix.compactLabel)
        assertEquals("±4 m",fix.mapLabel)
        for(value in listOf(null, 0f, -1f, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertEquals("定位已就绪",gnssFixSignal(value).label)
            assertEquals("就绪",gnssFixSignal(value).mapLabel)
        }
    }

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
        val fix=gnssFixSignal(4f)
        assertSame(fix,gnssSubscriptionStatus(true,fix))
        assertSame(GpsSignal.Inaccurate,gnssSubscriptionStatus(true,GpsSignal.Inaccurate))
        assertSame(GpsSignal.Searching,gnssSubscriptionStatus(true,null))
        assertSame(GpsSignal.Searching,gnssSubscriptionStatus(true,GpsSignal.Disabled))
        assertSame(GpsSignal.Disabled,gnssSubscriptionStatus(false,fix))
    }

    @Test fun aFreshCallbackCanRestoreAStillSubscribedProviderBeforeTheEnabledNotification() {
        val recovered=GpsSignal.Disabled.recheckReceiver({true},{true})
        assertSame(GpsSignal.Searching,recovered)
        assertEquals(GpsAccess.READY,recovered.access)
        assertFalse(Live(gps=recovered).navigationFixReady)
        val accepted=gnssFixSignal(4f)
        // A late notification must not reset a valid fix. The normal path avoids Binder checks.
        assertSame(accepted,accepted.recheckReceiver({error("unexpected permission check")},{error("unexpected provider check")}))
        assertTrue(Live(gps=accepted).navigationFixReady)
    }

    @Test fun disabledRevokedOrStoppedReceiversStayClosed() {
        assertSame(GpsSignal.Disabled,GpsSignal.Disabled.recheckReceiver({true},{false}))
        assertSame(GpsSignal.Disabled,GpsSignal.Disabled.recheckReceiver({true},{throw IllegalStateException()}))
        assertSame(GpsSignal.PermissionRevoked,GpsSignal.Disabled.recheckReceiver({false},{error("missing permission")}))
        assertSame(GpsSignal.PermissionRevoked,GpsSignal.Disabled.recheckReceiver({true},{throw SecurityException()}))
        for(stopped in listOf(GpsSignal.Waiting,GpsSignal.PermissionRevoked,GpsSignal.Unavailable)) {
            assertSame(stopped,stopped.recheckReceiver({error("stopped")},{error("stopped")}))
        }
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
