package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class VoiceDistanceTest {
    @Test fun parseRequiresExplicitValidPrecisionAndRange() {
        assertEquals(100,parseVoiceDistanceKm("0.1"))
        assertEquals(1500,parseVoiceDistanceKm(" 1.5 "))
        assertEquals(1500,parseVoiceDistanceKm("1,5"))
        assertEquals(100000,parseVoiceDistanceKm("100"))
        listOf("","0","0.0","0.05","1.00","100.1","101","-1","1e1","NaN","Infinity","1,000").forEach {
            assertNull(it,parseVoiceDistanceKm(it))
        }
        assertEquals("0.1",formatVoiceDistanceKm(100))
        assertEquals("1.5",formatVoiceDistanceKm(1500))
        assertEquals("10",formatVoiceDistanceKm(10000))
    }
    @Test fun migrationDoesNotReenableDisabledOrInvalidSettings() {
        assertEquals(5000,storedVoiceDistanceMeters(null,5))
        assertEquals(10000,storedVoiceDistanceMeters(null,10))
        assertEquals(0,storedVoiceDistanceMeters(null,1))
        assertEquals(0,storedVoiceDistanceMeters(0,5))
        assertEquals(0,storedVoiceDistanceMeters(151,10))
        assertEquals(1500,storedVoiceDistanceMeters(1500,10))
    }
    @Test fun fractionalMilestonesRemainExactAndKeepZeroPower() {
        val cues=DistanceAnnouncementsV2()
        val live=Live(rideId=1,state="recording",distanceM=0.0,rideAvgSpeedKmh=25.6,power3s=0,hr=132)
        assertNull(cues.next(live,100))
        assertNull(cues.next(live.copy(distanceM=99.99),100))
        assertEquals("已骑行0.1公里。平均时速26公里。功率0瓦。心率每分钟132次。",cues.next(live.copy(distanceM=100.0),100))
        assertNull(cues.next(live.copy(distanceM=150.0),100))
        assertTrue(cues.next(live.copy(distanceM=300.0),100)!!.startsWith("已骑行0.3公里。"))
    }
    @Test fun recoveryReconfigurationAndPauseNeverQueueCatchup() {
        val cues=DistanceAnnouncementsV2()
        val live=Live(rideId=2,state="recording",distanceM=1700.0)
        assertNull(cues.next(live,500))
        assertTrue(cues.next(live.copy(distanceM=2000.0),500)!!.startsWith("已骑行2公里。"))
        assertNull(cues.next(live.copy(distanceM=2100.0),100))
        assertNull(cues.next(live.copy(distanceM=2200.0,state="paused"),100))
        assertNull(cues.next(live.copy(distanceM=2200.0),100))
        assertTrue(cues.next(live.copy(distanceM=2300.0),100)!!.startsWith("已骑行2.3公里。"))
        assertNull(cues.next(live.copy(rideId=3,distanceM=5000.0),100))
        assertNull(cues.next(live.copy(rideId=3,distanceM=5100.0),0))
        assertNull(cues.next(live.copy(rideId=3,distanceM=5200.0),99))
    }
    @Test fun milestoneReadoutsUseAvailableCadenceAndExcludePausedTime() {
        val cues=DistanceAnnouncementsV2()
        val live=Live(rideId=7,state="recording",cadence=0,elapsedSec=4500,movingSec=3660)
        cues.next(live,100,true,true)
        assertEquals("已骑行0.1公里。踏频每分钟0转。骑行时间1小时1分钟。",
            cues.next(live.copy(distanceM=100.0),100,true,true))
        assertEquals("已骑行0.2公里。骑行时间18秒。",
            cues.next(live.copy(distanceM=200.0,cadence=null,movingSec=18),100,true,true))
        assertEquals("已骑行0.3公里。",cues.next(live.copy(distanceM=300.0),100,false,false))
    }
    @Test fun invalidGpsDistanceDoesNotProduceSpeechOrOverflow() {
        val cues=DistanceAnnouncementsV2()
        val live=Live(rideId=1,state="recording",distanceM=0.0)
        cues.next(live,100)
        listOf(Double.NaN,Double.POSITIVE_INFINITY,-100.0,Double.MAX_VALUE).forEach {
            assertNull(cues.next(live.copy(distanceM=it),100))
        }
        assertTrue(cues.next(live.copy(distanceM=100.0),100)!!.startsWith("已骑行0.1公里。"))
    }
}
