package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class DistanceAnnouncementsTest {
    @Test fun onlyNewMilestonesAndAvailableReadingsAreSpoken() {
        val cues=DistanceAnnouncements()
        val l=Live(rideId=2,state="recording",distanceM=4999.0,power3s=0)
        assertNull(cues.next(l,intervalMeters=5_000))
        val msg=cues.next(l.copy(distanceM=5001.0),intervalMeters=5_000)!!
        assertTrue("5公里" in msg && "0瓦" in msg)
        assertFalse("心率" in msg)
        assertNull(cues.next(l.copy(distanceM=5100.0),intervalMeters=5_000))
        assertNull(cues.next(l.copy(rideId=3,distanceM=15200.0),intervalMeters=5_000))
        assertNull(cues.next(l.copy(rideId=3,distanceM=20400.0,state="paused"),intervalMeters=5_000))
    }
}
