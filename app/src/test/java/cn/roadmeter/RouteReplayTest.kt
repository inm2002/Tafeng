package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class RouteReplayTest {
    private fun sample(second: Long, watts: Int?) =
        Sample(second * 1000, second, second * 5.0, 18.0, null, null, watts, null, null, null, null, 1)

    @Test fun gapsAndRideEndsDoNotDisplayBorrowedReadings() {
        val samples = listOf(sample(1, 200), sample(2, 0), sample(61, 250))
        assertNull(replaySampleAt(samples, 0))
        assertEquals(0, replaySampleAt(samples, 2)?.power)
        assertNull(replaySampleAt(samples, 3))
        assertNull(replaySampleAt(samples, 60))
        assertEquals(250, replaySampleAt(samples, 61)?.power)
        assertNull(replaySampleAt(samples, 62))
        assertNull(replaySampleAt(emptyList(), 0))
    }

    @Test fun duplicateSecondsUseLastRecordedObservationIncludingMissingSensor() {
        val samples = listOf(sample(1, 200), sample(1, 210), sample(2, 250), sample(2, null))
        assertEquals(210, replaySampleAt(samples, 1)?.power)
        assertNotNull(replaySampleAt(samples, 2))
        assertNull(replaySampleAt(samples, 2)?.power)
    }

    @Test fun completedPlaybackLabelsLastObservationWithoutFillingIntermediateGaps() {
        val samples=listOf(sample(0,200),sample(162,0))
        assertNull(replayDisplaySample(samples,163,165))
        assertEquals(162L,replayDisplaySample(samples,165,165)?.elapsedSec)
        assertEquals(0,replayDisplaySample(samples,165,165)?.power)
        assertNull(replaySampleAt(samples,165))
        assertNull(replayDisplaySample(emptyList(),0,0))
    }

    @Test fun completionDoesNotBorrowObservationBeyondReportEnd() {
        val samples=listOf(sample(1,200),sample(2,0),sample(2,null),sample(5,300))
        assertNull(replayDisplaySample(samples,3,3)?.power)
        assertEquals(2L,replayDisplaySample(samples,3,3)?.elapsedSec)
    }
}
