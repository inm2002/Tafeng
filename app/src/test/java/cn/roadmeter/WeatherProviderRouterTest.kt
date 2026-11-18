package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class WeatherProviderRouterTest {
    private val start = 10 * 3_600_000L
    private val observation = WeatherHour(start, 20.0, null, 2.0, 180.0, 0)
    private val current = WeatherPayload("current", WeatherSnapshot(30.0, 120.0, start, observation, emptyList(), "和风天气"))
    private val backup = WeatherPayload("legacy", current.snapshot.copy(source = "Open-Meteo"))
    private val forecast = HourlyWeatherCache("hourly", start, 30.0, 120.0,
        listOf(observation, observation.copy(timeMs = start + 3_600_000L)))
    private val router = WeatherProviderRouter()
    private val calls = mutableListOf<String>()

    private fun select(now: Long = start, lat: Double = 30.0, configured: Boolean = true, blocked: Boolean = false,
        nearLimit: Boolean = false, currentError: String? = null, hourlyError: Boolean = false): Pair<WeatherPayload, String?> =
        router.select(configured, now, lat, 120.0, reserve = { calls.add("reserve"); !blocked }, nearLimit = { nearLimit },
            current = {
                calls.add("current")
                currentError?.let { throw QWeatherException(it) }
                current
            }, hourly = {
                calls.add("hourly")
                if (hourlyError) throw QWeatherException("http_500")
                forecast.copy(fetched = now, lat = lat)
            }, backup = { calls.add("backup"); backup })

    @Test fun defaultAndBudgetStopNeverSendQWeatherRequests() {
        assertEquals(backup to null, select(configured = false))
        assertEquals(listOf("backup"), calls)
        calls.clear()
        assertEquals(backup to "budget", select(blocked = true))
        assertEquals(listOf("reserve", "backup"), calls)
    }

    @Test fun prioritizeCurrentBeforeForecastAndReuseTheHourlyResponse() {
        assertEquals(2, select().first.snapshot.hourly.size)
        assertEquals(listOf("reserve","current","reserve","hourly"), calls)
        calls.clear()
        assertEquals(2, select(now = start + 10 * 60_000L).first.snapshot.hourly.size)
        assertEquals(listOf("reserve","current"), calls)
        assertTrue(select(now = start + 20 * 60_000L, lat = 31.0).first.snapshot.hourly.isEmpty())
        assertFalse(calls.contains("hourly"))
        assertEquals(2, select(now = start + 30 * 60_000L, lat = 31.0).first.snapshot.hourly.size)
        assertEquals(1, calls.count { it=="hourly" })
    }

    @Test fun failedForecastKeepsCurrentAndDoesNotRetryAtEveryObservation() {
        assertEquals(current to null, select(hourlyError = true))
        calls.clear()
        assertEquals(current to null, select(now = start + 10 * 60_000L))
        assertEquals(listOf("reserve","current"), calls)
    }

    @Test fun newForecastIsVisibleAsSoonAsTheNetworkResponseArrives() {
        val result = router.select(true,start,30.0,120.0,{ true },{ false },{ current },
            { forecast.copy(fetched = start + 2_000L) },{ backup })
        assertEquals(forecast.hours, result.first.snapshot.hourly)
    }

    @Test fun diagnosticsKeepBothFailuresIfTheBackupAlsoFails() {
        try {
            router.select(true,start,30.0,120.0,{ true },{ false },{ throw QWeatherException("http_403") },
                { forecast },{ throw java.net.UnknownHostException() })
            fail("expected both sources to be unavailable")
        } catch (e: WeatherBackupFailure) {
            assertEquals("http_403", e.primary)
            assertEquals("dns", e.backup)
        }
    }

    @Test fun nearLimitReservesOnlyTheObservation() {
        assertEquals(current to null, select(nearLimit = true))
        assertEquals(listOf("reserve","current"), calls)
    }

    @Test fun rejectedCredentialsUseBackupAndCoolDownUntilReconfigured() {
        assertEquals(backup to "http_401", select(currentError = "http_401"))
        calls.clear()
        assertEquals(backup to "http_401", select(now = start + 15 * 60_000L))
        assertEquals(listOf("backup"), calls)
        router.reset()
        assertEquals("和风天气", select().first.snapshot.source)
    }

    @Test fun intervalUsesRideTimeWhileApplicabilityStillDependsOnPosition() {
        val s = current.snapshot
        assertFalse(s.needsRefresh(31.0,120.0,start+60_000L,10,true))
        assertFalse(s.freshFor(31.0,120.0,start+60_000L))
        assertTrue(s.needsRefresh(31.0,120.0,start+60_000L,10,false))
        assertTrue(s.needsRefresh(30.0,120.0,start+10*60_000L,10,true))
        assertFalse(s.needsRefresh(30.0,120.0,start+10*60_000L,15,true))
    }
}
