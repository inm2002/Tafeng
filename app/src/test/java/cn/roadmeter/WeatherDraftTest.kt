package cn.roadmeter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WeatherDraftTest {
    private val saved = WeatherProviderConfig("example.qweatherapi.com", true, 1L, 15, 120, 3000)
    private val blank = saved.copy(host = "", configured = false)
    private val dummy = "x".repeat(16)

    @Test fun editingLimitsOrIntervalAloneKeepsTheCurrentKey() {
        assertEquals(WeatherDraftCheck(false, false), checkWeatherDraft(saved, saved.host, "", false, 15, "120", "3000"))
        assertTrue(checkWeatherDraft(saved, saved.host, "", false, 10, "120", "3000").ready)
        assertTrue(checkWeatherDraft(saved, saved.host, "", false, 15, "150", "3000").ready)
    }

    @Test fun newHostAndFirstSetupRequireFreshCredentials() {
        val host = "other.qweatherapi.com"
        for (config in listOf(blank, saved)) {
            assertFalse(checkWeatherDraft(config, host, "", false, 15, "120", "3000").ready)
            assertFalse(checkWeatherDraft(config, host, "short", false, 15, "120", "3000").ready)
            assertTrue(checkWeatherDraft(config, host, dummy, false, 15, "120", "3000").ready)
            assertFalse(checkWeatherDraft(config, "example.org", dummy, false, 15, "120", "3000").ready)
        }
    }

    @Test fun lostKeyDraftCannotSilentlyFallBackToTheOldCredential() {
        val lost = checkWeatherDraft(saved, saved.host, "", true, 10, "120", "3000")
        assertTrue(lost.changed)
        assertFalse(lost.ready)
    }

    @Test fun invalidLimitsAndUnsupportedIntervalsCannotBeApplied() {
        for (bad in listOf("", "0", "10000001", "-1")) {
            assertFalse(checkWeatherDraft(saved, saved.host, "", false, 10, bad, "3000").ready)
            assertFalse(checkWeatherDraft(saved, saved.host, "", false, 10, "120", bad).ready)
        }
        assertFalse(checkWeatherDraft(saved, saved.host, "", false, 11, "120", "3000").ready)
        assertTrue(checkWeatherDraft(saved, saved.host, "", false, 10, "1", "10000000").ready)
    }
}
