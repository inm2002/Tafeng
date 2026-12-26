package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class HistoryLapDetailsTest {
    private val ride = Ride(1, 0, 4000, 4, 3, 0.0, 0.0, null, null, null, null, null, "saved")
    private val laps = listOf(Lap(1, 0, 2000, 0.0, 2, 2), Lap(2, 2000, 4000, 0.0, 2, 1))
    private fun sample(second: Long) =
        Sample(second * 1000, second, 0.0, null, null, null, null, null, null, null, null, 1)

    @Test fun timerOnlyKeepsLapTimesWithoutAnInventedZeroOrEmptyAnalysis() {
        val data = trainingReview(ride, listOf(sample(1)), laps, 200)
        assertNull(data.historyRangeHint(hasWeather = false, canExtract = false))
        assertEquals(listOf(2L, 1L), data.laps.map { it.lap.movingSec })
        data.laps.forEach {
            assertEquals(LapDetails(null, false), historyLapDetails(it, data, false, false))
        }
    }

    @Test fun measuredStandstillAtBoundaryOnlyBelongsToFirstLap() {
        val data = trainingReview(ride, listOf(sample(2).copy(speedKmh = 0.0), sample(3)), laps, 200)
        assertNotNull(data.historyRangeHint(false, false))
        assertEquals(LapDetails(0.0, true), historyLapDetails(data.laps[0], data, false, false))
        assertEquals(LapDetails(null, false), historyLapDetails(data.laps[1], data, false, false))
    }

    @Test fun weatherWithoutSpeedStillOpensOnlyTheLapWithReadings() {
        val missing = sample(1).copy(windFromDegrees = 420.0, weatherText = "未知")
        val weather = sample(4).copy(weatherText = "小雨")
        assertFalse(missing.hasHistoryWeather())
        assertTrue(weather.hasHistoryWeather())
        val data = trainingReview(ride, listOf(missing, weather), laps, 200)
        assertTrue(data.metrics.isEmpty())
        assertNotNull(data.historyRangeHint(true, false))
        assertFalse(historyLapDetails(data.laps[0], data, true, false).canOpen)
        assertTrue(historyLapDetails(data.laps[1], data, true, false).canOpen)
    }

    @Test fun editableTrackWithoutMeasurementsKeepsTheSegmentTool() {
        val track = listOf(sample(1).copy(lat = 30.0, lon = 120.0), sample(2).copy(lat = 30.001, lon = 120.0))
        val data = trainingReview(ride, track, laps, 200)
        assertNotNull(data.historyRangeHint(false, true))
        assertTrue(historyLapDetails(data.laps[0], data, false, true).canOpen)
        assertFalse(historyLapDetails(data.laps[1], data, false, true).canOpen)
        assertNull(trainingReview(ride.copy(elapsedSec = 0), emptyList(), emptyList(), 200).historyRangeHint(true, true))
    }
}
