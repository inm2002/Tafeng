package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class TrackAuditTest {
    private val tracker=GnssMotion<Double> { a,b -> abs(a-b) }
    private fun fix(s:Int,x:Double,v:Double?=null,error:Double?=null,a:Double=4.0)=
        tracker.update(TrackFix(x,(s+1L)*1000,a,v,error))

    @Test fun newTimestampsOnFrozenMovingCoordinatesCannotAddPhantomDistance() {
        fix(0,0.0,6.0,0.5)
        assertEquals(6.0,fix(1,6.0,6.0,0.5)!!.meters,0.0)
        for(i in 2..31) {
            assertNull(fix(i,6.0,6.0,0.5))
            assertTrue(tracker.repeatedMovingFix)
        }
        val back=fix(32,192.0,6.0,0.5)!!
        assertTrue(back.gap)
        assertFalse(tracker.repeatedMovingFix)
        assertEquals(0.0,back.meters,0.0)
        assertEquals(6.0,fix(33,198.0,6.0,0.5)!!.meters,0.0)
    }
    @Test fun sameReceiverCannotSeedAPausedSegmentFromStaleMovingCoordinates() {
        val tracks=RideMotionTracks<Double> { a,b -> abs(a-b) }
        fun sample(s:Int,x:Double,v:Double)=tracks.recorder.update(TrackFix(x,s*1000L,5.0,v,0.5))
        sample(1,0.0,5.0)
        for(t in 2..31) {
            if(t==12 || t==14) tracks.resetSegment(keepReceiver=true)
            assertNull(sample(t,0.0,5.0+(t%2)*0.01))
            assertTrue(tracks.recorder.repeatedMovingFix)
        }
        assertEquals(0.0,sample(32,155.0,5.0)!!.meters,0.0)
        assertEquals(5.0,sample(33,160.0,5.0)!!.meters,0.0)
        tracks.resetSegment(keepReceiver=false)
        assertEquals(0.0,sample(34,160.0,5.0)!!.meters,0.0)
    }
    @Test fun lowSpeedMovementAndStopReportsRemainFresh() {
        fix(0,0.0,0.8,0.1)
        assertEquals(0.8,fix(1,0.8,0.8,0.1)!!.meters,0.0)
        for(i in 2..12) assertEquals(0.0,fix(i,0.8,0.0,0.3)!!.mps!!,0.0)
        assertFalse(tracker.repeatedMovingFix)
        assertFalse(fix(13,1.6,0.8,0.1)!!.gap)
    }
    @Test fun aSingleDuplicateDoesNotSplitContinuousMovement() {
        fix(0,0.0,5.0,0.25)
        assertNull(fix(1,0.0,5.0,0.25))
        val back=fix(2,10.0,5.0,0.25)!!
        assertFalse(back.gap)
        assertEquals(10.0,back.meters,0.0)
        tracker.reset()
        assertNotNull(fix(3,10.0,5.0,0.25))
    }
    @Test fun stationaryPositionNoiseDoesNotAddDistance() {
        var distance=0.0
        for (i in 0..180) distance+=fix(i,if(i%2==0) -3.5 else 3.5)!!.meters
        assertEquals(0.0,distance,0.0)
        assertEquals(0.0,fix(181,-3.5)!!.mps!!,0.0)
    }
    @Test fun firstFixHasNoDistanceAndSlowSingleSecondStepsAccumulate() {
        assertEquals(0.0,fix(0,500.0)!!.meters,0.0)
        var distance=0.0
        for (i in 1..120) distance+=fix(i,500+i*1.2)!!.meters
        assertTrue("measured "+distance, distance in 132.0..144.1)
    }
    @Test fun resolvedDopplerSpeedIsNotInflatedByPositionNoise() {
        var distance=0.0
        for(i in 0..30) distance+=fix(i,i*1.0+(if(i%2==0) -2 else 2),1.0,0.1)!!.meters
        assertEquals(30.0,distance,0.001)
    }
    @Test fun firstReliableDopplerReadingAfterPositionOnlyFixUpdatesWithoutOdometerConfirmation() {
        fix(0,0.0)
        val fresh=fix(1,1.5,3.0,0.3)!!
        assertEquals(3.0,fresh.mps!!,0.0)
        assertEquals(0.0,fresh.meters,0.0)
        assertEquals(5.0,fix(2,5.5,5.0,0.25)!!.mps!!,0.0)
    }
    @Test fun oneTeleportIsIgnoredAndConfirmedRelocationStartsCleanSegment() {
        fix(0,0.0,5.0,0.2); fix(1,5.0,5.0,0.2)
        assertNull(fix(2,2500.0,5.0,0.2))
        val back=fix(3,15.0,5.0,0.2)!!
        assertFalse(back.gap); assertEquals(10.0,back.meters,0.001)
        assertNull(fix(4,3000.0,5.0,0.2))
        val reloc=fix(5,3005.0,5.0,0.2)!!
        assertTrue(reloc.gap); assertEquals(0.0,reloc.meters,0.0)
        assertEquals(5.0,fix(6,3010.0,5.0,0.2)!!.meters,0.0)
        val tunnel=fix(13,3400.0,5.0,0.2)!!
        assertTrue(tunnel.gap); assertEquals(0.0,tunnel.meters,0.0)
    }
    @Test fun stationaryNativeSpeedWithDriftingGnssStaysStill() {
        var sum=0.0
        for(i in 0..80) sum+=fix(i,(i%3-1)*2.0,0.0,0.7)!!.meters
        assertEquals(0.0,sum,0.0)
        tracker.reset()
        assertEquals(0.0,fix(90,2000.0,10.0,0.5)!!.meters,0.0)
    }
    @Test fun staleOrRepeatedFixDoesNotAutoResume() {
        val d=AutoPauseDetector()
        repeat(9) { assertFalse(d.transition("autoPaused",18.0,1000L)) }
        assertFalse(d.transition("autoPaused",18.0,9000L))
        assertFalse(d.transition("autoPaused",18.0,10000L))
        assertFalse(d.transition("autoPaused",18.0,11000L))
        assertTrue(d.transition("autoPaused",18.0,12000L))
        d.reset()
        for(i in 0 until 8) assertFalse(d.transition("recording",0.0,1000L+i*1000))
        assertTrue(d.transition("recording",0.0,9000))
    }
    @Test fun gradientWorksAtNormalDownhillSpeedAndPressureSpikeCannotInflateAscent() {
        val hill=Terrain()
        for(i in 0..20) hill.push(i*20.0,150.0-i*1.2,"气压·相对高度",Double.NaN)
        assertEquals(-6.0,hill.grade!!,0.01)
        assertEquals(0.0,hill.push(420.0,500.0,"气压·相对高度",Double.NaN),0.0)
        assertNull(hill.grade)
        assertEquals(0.0,hill.push(440.0,124.0,"气压·相对高度",Double.NaN),0.0)
        assertNull(hill.grade)
        hill.push(460.0,950.0,"卫星·椭球高",11.0)
        assertNull(hill.grade)
    }
}
