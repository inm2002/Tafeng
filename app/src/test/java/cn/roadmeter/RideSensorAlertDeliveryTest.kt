package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class RideSensorAlertDeliveryTest {
    private val alerts = RideSensorAlerts()

    private fun battery(percent: Int?, address: String = "A", rideId: Long = 1, threshold: Int = 20) =
        alerts.update(rideId, true, address, percent, null, null, threshold, null, null, null)

    @Test fun interruptedBatterySentenceRetriesOnceThenStaysAcknowledgedAcrossReconnect() {
        battery(21)
        assertNull(alerts.next(0))
        battery(19)
        val first = requireNotNull(alerts.next(1_000))
        assertEquals(RideAlert.PowerBattery, first.condition.alert)
        alerts.playback(first, VoicePlayback.Speaking, 1_010)
        alerts.playback(first, VoicePlayback.Stopped, 1_510)
        assertNull(alerts.next(2_000))
        val retry = requireNotNull(alerts.next(4_100))
        alerts.playback(first, VoicePlayback.Finished, 4_101)
        assertNull(alerts.next(4_102))
        alerts.playback(retry, VoicePlayback.Finished, 6_000)
        battery(null)
        battery(19)
        assertNull(alerts.next(60_000))
    }

    @Test fun failedVoiceBacksOffAndOldDeviceThresholdOrRideCannotConsumeNewAlert() {
        battery(18)
        val failed = requireNotNull(alerts.next(0))
        alerts.playback(failed, VoicePlayback.Failed, 100)
        assertNull(alerts.next(59_000))
        val attempting = requireNotNull(alerts.next(60_100))
        assertTrue(battery(17, address = "B"))
        val replacement = requireNotNull(alerts.next(60_200))
        alerts.playback(attempting, VoicePlayback.Finished, 60_201)
        assertTrue(battery(17, address = "B", threshold = 25))
        val changed = requireNotNull(alerts.next(60_202))
        alerts.playback(replacement, VoicePlayback.Finished, 60_203)
        assertTrue(battery(17, address = "B", threshold = 25, rideId = 2))
        alerts.playback(changed, VoicePlayback.Finished, 60_204)
        assertNotNull(alerts.next(60_205))
    }

    @Test fun cadenceRetriesWhileStillLowAndSkipsOutdatedWarnings() {
        fun cadence(second: Int, rpm: Int) = alerts.update(1, true, "A", 80, null, null, 20,
            rpm, second * 1000L, 70..95)
        for (s in 0..5) cadence(s, 55)
        val first = requireNotNull(alerts.next(5_000))
        assertEquals(RideAlert.CadenceLow, first.condition.alert)
        alerts.playback(first, VoicePlayback.Stopped, 5_500)
        for (s in 6..8) cadence(s, 55)
        val retry = requireNotNull(alerts.next(8_500))
        assertTrue(cadence(9, 80))
        alerts.playback(retry, VoicePlayback.Finished, 9_001)
        assertNull(alerts.next(9_002))
        for (s in 10..15) cadence(s, 110)
        val high = requireNotNull(alerts.next(15_000))
        assertEquals(RideAlert.CadenceHigh, high.condition.alert)
        alerts.playback(high, VoicePlayback.Finished, 16_000)
        cadence(17, 110)
        assertNull(alerts.next(17_000))
    }
}
