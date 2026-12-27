package cn.roadmeter

import org.junit.Assert.assertEquals
import org.junit.Test

class RideWeatherTest {
    private val wall = 1_700_000_000_000L
    private val now = 300_000L
    private val deadline = now + 60_000L
    private val cached = WeatherSnapshot(30.2, 120.1, wall - 4 * 60_000L,
        WeatherHour(wall, null, null, null, null, null), emptyList())

    @Test fun customRefreshIntervalOnlyAppliesToConfiguredRides() {
        val config = WeatherProviderConfig("example.org", true, 1, 10, 12, 100)
        assertEquals(10, config.refreshIntervalMinutes(true))
        assertEquals(15, config.refreshIntervalMinutes(false))
        assertEquals(15, config.copy(configured = false).refreshIntervalMinutes(true))
    }

    @Test fun aCachedForecastUsesTheRemainingIntervalOnTheMonotonicClock() {
        val result = WeatherResult(cached, WeatherStatus.CACHED)
        assertEquals(now + 6 * 60_000L, result.nextRefreshMs(deadline, true, 10, now, wall))
        assertEquals(now + 1_000L, result.nextRefreshMs(deadline, true, 10, now, wall + 600_000))
        assertEquals(now + 600_000L, result.nextRefreshMs(deadline, true, 10, now, wall - 600_000))
        assertEquals(deadline, result.nextRefreshMs(deadline, false, 10, now, wall))
    }

    @Test fun failuresAndRateLimitsCannotForceAnImmediateNewRequest() {
        val result = WeatherResult(cached, WeatherStatus.STALE)
        assertEquals(now + 300_000L, result.nextRefreshMs(deadline, true, 10, now, wall))
        val unavailable = WeatherResult(null, WeatherStatus.UNAVAILABLE)
        assertEquals(now + 300_000L, unavailable.nextRefreshMs(deadline, false, 15, now, wall))
        val limited = result.copy(status = WeatherStatus.RATE_LIMITED)
        assertEquals(deadline, limited.nextRefreshMs(deadline, true, 10, now, wall))
    }

    @Test fun fallbackNoticeCannotMaskAnUnusableResponse() {
        val result = WeatherResult(cached, WeatherStatus.FRESH, fallbackReason = "budget")
        assertEquals("和风额度已用完 · 当前使用 Open-Meteo", result.rideMessage())
        assertEquals("等待精确定位", result.copy(status = WeatherStatus.INVALID_LOCATION).rideMessage())
    }
}
