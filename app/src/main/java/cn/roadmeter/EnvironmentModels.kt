package cn.roadmeter

import kotlin.math.*

/** Weather model values: 2 m air temperature, surface pressure and 10 m wind (FROM true north). */
data class WeatherHour(
    val timeMs: Long,
    val temperatureC: Double?,
    val pressureHpa: Double?,
    val windSpeedMps: Double?,
    val windFromDegrees: Double?,
    val weatherCode: Int?,
    val gustMps: Double? = null,
    val precipitationProbability: Double? = null,
    val apparentTemperatureC: Double? = null,
    val relativeHumidityPercent: Double? = null,
    val weatherText: String? = null,
    val visibilityKm: Double? = null,
    val precipitationMm: Double? = null,
    val dewPointC: Double? = null,
    val seaLevelPressureHpa: Double? = null
)

data class WeatherSnapshot(
    val lat: Double,
    val lon: Double,
    val fetchedAtMs: Long,
    val current: WeatherHour,
    val hourly: List<WeatherHour>,
    val source: String = "Open-Meteo",
    val placeLabel: String? = null,
    val placeSource: String? = null,
    val placeTimeMs: Long? = null,
    val attributionUrl: String? = null,
    val attributionSources: List<String> = emptyList()
) {
    fun freshFor(latitude: Double, longitude: Double, nowMs: Long = System.currentTimeMillis()): Boolean =
        validWeatherCoordinates(latitude, longitude) && nowMs - fetchedAtMs in 0..30 * 60_000L &&
            nowMs - current.timeMs in -5 * 60_000L..60 * 60_000L &&
            weatherDistanceKm(lat, lon, latitude, longitude) <= 15.0

    fun needsRefresh(latitude: Double, longitude: Double, nowMs: Long = System.currentTimeMillis(),
        intervalMinutes: Int = 15, riding: Boolean = false): Boolean =
        nowMs - fetchedAtMs !in 0 until intervalMinutes * 60_000L ||
            (!riding && (!freshFor(latitude, longitude, nowMs) || weatherDistanceKm(lat, lon, latitude, longitude) > 5.0))
}

enum class WeatherStatus { FRESH, CACHED, STALE, UNAVAILABLE, INVALID_LOCATION, RATE_LIMITED }
data class WeatherResult(val snapshot: WeatherSnapshot?, val status: WeatherStatus, val error: String? = null,
    val fallbackReason: String? = null)

internal fun validWeatherCoordinates(lat: Double, lon: Double): Boolean =
    lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0

internal fun weatherDistanceKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    if(!validWeatherCoordinates(lat1,lon1) || !validWeatherCoordinates(lat2,lon2)) return Double.POSITIVE_INFINITY
    val a=sin(Math.toRadians(lat2-lat1)/2).pow(2) + cos(Math.toRadians(lat1))*cos(Math.toRadians(lat2))*
        sin(Math.toRadians(lon2-lon1)/2).pow(2)
    return 6371.0*2*asin(sqrt(a.coerceIn(0.0,1.0)))
}

/** Meteorological direction names describe where the wind comes from. */
fun windDirectionText(degrees: Double?): String {
    if(degrees==null || !degrees.isFinite() || degrees !in 0.0..360.0) return "—"
    val names=listOf("北风","东北风","东风","东南风","南风","西南风","西风","西北风")
    return names[((degrees/45.0).roundToInt())%8]
}

fun weatherDescription(code: Int?): String = when(code) {
    0 -> "晴"; 1 -> "晴间多云"; 2 -> "多云"; 3 -> "阴"; 45,48 -> "雾"
    51,53,55 -> "毛毛雨"; 56,57 -> "冻毛毛雨"; 61 -> "小雨"; 63 -> "中雨"; 65 -> "大雨"
    66,67 -> "冻雨"; 71 -> "小雪"; 73 -> "中雪"; 75 -> "大雪"; 77 -> "雪粒"
    80,81,82 -> "阵雨"; 85,86 -> "阵雪"; 95 -> "雷雨"; 96,99 -> "雷雨伴冰雹"
    else -> "天气未知"
}

fun weatherLabel(code: Int?): String = weatherDescription(code)
fun windDirectionLabel(fromDegrees: Double?): String = windDirectionText(fromDegrees)
