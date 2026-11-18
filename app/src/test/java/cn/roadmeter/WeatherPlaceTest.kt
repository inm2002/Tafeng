package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class WeatherPlaceTest {
    private fun snapshot()=WeatherSnapshot(30.24,120.14,1_700_000_000_000L,
        WeatherHour(1_700_000_000_000L,16.0,null,null,null,0),emptyList())

    @Test fun cityAndAreaAreNamedWithoutInventingADistrict() {
        assertEquals("杭州 · 北山街道",formatWeatherPlace("杭州市","北山街道","浙江省","中国"))
        assertEquals("杭州 · 西湖区",formatWeatherPlace("杭州市","西湖区"))
        assertEquals("上海",formatWeatherPlace("上海市","上海市"))
        assertEquals("Berlin · Mitte",formatWeatherPlace("Berlin","Mitte"))
    }

    @Test fun missingAndGenericNamesHaveAnHonestCoordinateFallback() {
        assertNull(formatWeatherPlace(null,null))
        assertNull(formatWeatherPlace(null,null,null,"中国"))
        assertEquals("浙江省",formatWeatherPlace(null,"市辖区","浙江省"))
        assertNull(cleanWeatherPlace("null"))
        assertEquals("杭州 西湖区",cleanWeatherPlace("  杭州\n西湖区  "))
        assertEquals("区域未识别 · 30.24°N · 120.14°E",weatherPlaceTitle(snapshot()))
        assertEquals("0.00°N · 0.00°E",weatherPlaceCoordinates(0.0,0.0))
        assertEquals("33.86°S · 151.20°W",weatherPlaceCoordinates(-33.86,-151.2))
        assertEquals("位置未知",weatherPlaceCoordinates(Double.NaN,120.0))
    }

    @Test fun cachedPlaceBelongsToItsOwnForecastAndIsNotTheLatestGpsName() {
        val old=snapshot().copy(placeLabel="杭州 · 西湖区",placeSource="Android Geocoder",placeTimeMs=1_699_999_999_000L)
        assertEquals("杭州 · 西湖区 附近",weatherPlaceTitle(old))
        assertTrue(sameWeatherForecast(old,old.copy(placeLabel="新名称")))
        assertFalse(sameWeatherForecast(old,old.copy(lat=31.24)))
        assertFalse(sameWeatherForecast(old,old.copy(lon=121.14)))
        assertFalse(sameWeatherForecast(old,old.copy(fetchedAtMs=old.fetchedAtMs+1)))
        assertFalse(sameWeatherForecast(null,old))
    }
}
