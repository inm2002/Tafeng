package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class EnvironmentModelsTest {
    private val now=1_700_000_000_000L
    private fun weather()=WeatherSnapshot(30.24,120.14,now,
        WeatherHour(now,15.0,1010.0,3.0,360.0,0),emptyList())

    @Test fun freshWeatherRequiresRecentFetchModelTimeAndNearbyLocation() {
        val data=weather()
        assertTrue(data.freshFor(30.24,120.14,now))
        assertTrue(data.freshFor(30.24,120.14,now+30*60_000))
        assertFalse(data.freshFor(30.24,120.14,now+30*60_000+1))
        assertFalse(data.freshFor(31.24,120.14,now))
        assertFalse(data.freshFor(Double.NaN,120.14,now))
        assertFalse(data.copy(fetchedAtMs=now+1).freshFor(30.24,120.14,now))
        assertFalse(data.copy(current=data.current.copy(timeMs=now-61*60_000)).freshFor(30.24,120.14,now))
        assertFalse(data.copy(current=data.current.copy(timeMs=now+6*60_000)).freshFor(30.24,120.14,now))
    }

    @Test fun automaticRefreshIsFifteenMinutesOrFiveKilometers() {
        val data=weather()
        assertFalse(data.needsRefresh(30.24,120.14,now+14*60_000))
        assertTrue(data.needsRefresh(30.24,120.14,now+15*60_000))
        assertFalse(data.needsRefresh(30.27,120.14,now))
        assertTrue(data.needsRefresh(30.30,120.14,now))
    }

    @Test fun distanceHandlesDateLineAndDoesNotRejectValidZeroCoordinates() {
        assertEquals(22.239,weatherDistanceKm(0.0,179.9,0.0,-179.9),.01)
        assertTrue(validWeatherCoordinates(0.0,0.0))
        assertFalse(validWeatherCoordinates(91.0,0.0))
        assertFalse(validWeatherCoordinates(0.0,Double.POSITIVE_INFINITY))
    }

    @Test fun directionNamesAreMeteorologicalFromDirection() {
        assertEquals("北风",windDirectionLabel(0.0))
        assertEquals("北风",windDirectionLabel(360.0))
        assertEquals("东北风",windDirectionLabel(45.0))
        assertEquals("西南风",windDirectionLabel(225.0))
        assertEquals("—",windDirectionLabel(null))
        assertEquals("—",windDirectionLabel(Double.NaN))
        assertEquals("雷雨伴冰雹",weatherLabel(99))
        assertEquals("天气未知",weatherLabel(null))
    }
}
