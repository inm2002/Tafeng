package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class RideAlertTest {
    @Test fun cadenceRequiresFreshSustainedPedallingAndRecoversFromPauses() {
        val alerts = CadenceAlerts()
        val target = 70..95
        fun update(t: Int, rpm: Int?) = alerts.update(rpm, t * 1000L, target)
        for (t in 0..4) assertNull(update(t, 50))
        assertNull(update(4, 50))
        assertNull(update(5, null))
        for (t in 6..10) assertNull(update(t, 50))
        assertEquals(RideAlert.CadenceLow, update(11, 50))
        alerts.delivered()
        assertNull(update(12, 50))
        for (t in 13..16) assertNull(update(t, 70))
        for (t in 17..21) assertNull(update(t, 50))
        assertEquals(RideAlert.CadenceLow, update(22, 50))
        alerts.delivered()
        for (t in 23..27) assertNull(update(t, 110))
        assertEquals(RideAlert.CadenceHigh, update(28, 110))
        alerts.delivered()
        assertNull(alerts.update(110, 29_000, null))
        for (t in 30..40) assertNull(update(t, 0))
        assertNull(update(41, 110))
        assertNull(update(49, 110))
    }

    @Test fun batteryThresholdIsInclusiveAndDeduplicatesAcrossReconnects() {
        val alerts = BatteryAlerts()
        assertFalse(alerts.pending("A", null, 20))
        assertTrue(alerts.pending("A", 20, 20))
        alerts.delivered("A")
        assertFalse(alerts.pending("A", null, 20))
        assertFalse(alerts.pending("A", 19, 20))
        assertTrue(alerts.pending("B", 0, 20))
        assertFalse(alerts.pending("A", 23, 20))
        assertFalse(alerts.pending("A", 19, 20))
        assertFalse(alerts.pending("A", 25, 20))
        assertTrue(alerts.pending("A", 18, 20))
        assertFalse(alerts.pending("A", 0, 0))
    }

    @Test fun eachAlertResolvesToItsOwnClipAndOlderPacksHaveLocalizedFallbacks() {
        val pack = VoicePackManifest("qa", "qa", "", "", 0, 0, emptySet(), emptySet(), emptyMap())
        for (alert in RideAlert.entries) {
            val id = "event." + alert.event
            val withAlert = pack.copy(events = setOf(alert.event), clips = mapOf(id to VoicePackClip(id,"clip.wav",1,"")))
            assertEquals(listOf(VoicePackPart.Clip(id)), VoicePackComposer.plan(alert.phrase, withAlert))
            assertNull(VoicePackComposer.plan(alert.phrase, pack))
            for (locale in listOf("en-US","ja-JP","es-ES","ar-SA"))
                assertFalse(VoicePackComposer.systemText(alert.phrase,locale).isNullOrBlank())
        }
    }
}
