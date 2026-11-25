package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class RideTimingRegressionTest {
    private fun row(ms:Long,watts:Int?,segment:Int=1)=Sample(ms,ms/1000,0.0,null,null,null,
        watts,null,null,null,null,segment)

    @Test fun recorderAssignsOneSlotPerDeadlineWithoutCatchingUp() {
        val clock=RecordingClock()
        assertNull(clock.take(607))
        assertEquals(1L,clock.take(999))
        assertNull(clock.take(1001))
        assertEquals(2L,clock.take(2001))
        assertEquals(6L,clock.take(5999))
        assertNull(clock.take(6001))
        clock.resume(149_001)
        assertNull(clock.take(149_002))
        assertEquals(150L,clock.take(150_000))
    }

    @Test fun boundaryJitterAndDoubleCallbacksKeepRealFieldsAndGaps() {
        val samples=listOf(row(13_001,0),row(13_999,140),row(15_001,180),
            row(105_999,90).copy(lat=1.0,lon=2.0),row(106_001,null).copy(hr=125),row(110_002,null,2))
        val fixed=legacyRecordingSlots(samples.asSequence(),0).toList()
        assertEquals(listOf(13L,14L,15L,106L,110L),fixed.map {it.elapsedSec})
        assertEquals(listOf(0,140,180,90,null),fixed.map {it.power})
        assertEquals(125,fixed[3].hr)
        assertEquals(1.0,fixed[3].lat!!,0.0)
        assertNull(replaySampleAt(fixed,16))
        assertNull(fixed.last().lat)
    }

    @Test fun pauseLinksRequireObservedEndpointsAndAnActualTimerStop() {
        val fixes=listOf(row(1000,0).copy(lat=1.0,lon=2.0),row(12000,0,2).copy(lat=1.0,lon=2.0001))
        val pauses=listOf(ReplayPause(2000,11000,true),ReplayPause(13000,null,false))
        assertNull(pauses.pauseAt(1000))
        assertTrue(pauses.pauseAt(10999)!!.automatic)
        assertNull(pauses.pauseAt(11000))
        assertEquals(1,pauseEndpoints(fixes,pauses).size)
        assertTrue(pauseEndpoints(fixes,emptyList()).isEmpty())
        assertTrue(pauseEndpoints(fixes,listOf(ReplayPause(2000,6000,false))).isEmpty())
    }

    @Test fun highCadenceCoastRestartsWithFreshCrankInterval() {
        val c=CrankCadence()
        assertNull(c.onPacket(10,100,0))
        assertEquals(90,c.onPacket(11,783,667))
        assertEquals(90,c.onPacket(11,783,1700))
        assertEquals(0,c.onPacket(11,783,2200))
        assertNull(c.onPacket(12,7000,7000))
        assertEquals(90,c.onPacket(13,7683,7667))
    }

    @Test fun slowCranksAreNotReportedAsCoastingBetweenTurns() {
        val c=CrankCadence()
        c.onPacket(0,0,0)
        assertEquals(20,c.onPacket(1,3072,3000))
        assertEquals(20,c.onPacket(1,3072,5700))
        assertEquals(20,c.onPacket(2,6144,6000))
    }

    @Test fun cleanPressureRespondsOnShortRiseAndAfterCrest() {
        val t=Terrain()
        for(i in 0..3)t.push(i*4.0,100+i*.24,"气压",1.0)
        assertEquals(6.0,t.grade!!,.01)
        for(i in 4..15)t.push(i*4.0,100.72,"气压",1.0)
        assertEquals(0.0,t.grade!!,.01)
        for(i in 16..21)t.push(i*4.0,100.72-(i-15)*.24,"气压",1.0)
        assertEquals(-6.0,t.grade!!,.01)
    }
}
