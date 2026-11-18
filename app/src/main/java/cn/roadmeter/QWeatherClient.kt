package cn.roadmeter

import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.URL
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import java.util.Locale
import java.util.zip.GZIPInputStream
import javax.net.ssl.HttpsURLConnection

internal class QWeatherException(val reason: String) : IOException(reason)

private val projectDomain = Regex("(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+qweatherapi\\.com")

/** Accept the hostname pasted from the QWeather console, including its optional HTTPS scheme. */
internal fun normalizeQWeatherHost(input: String): String? {
    val value = input.trim()
    if (value.isEmpty() || value.length > 264) return null
    val uri = try {
        URI(if (value.startsWith("https://", ignoreCase = true)) value else "https://$value")
    } catch (_: java.net.URISyntaxException) {
        return null
    }
    val host = uri.host?.lowercase(Locale.ROOT) ?: return null
    if (uri.rawAuthority?.equals(host, ignoreCase = true) != true || uri.rawQuery != null ||
        uri.rawFragment != null || uri.rawPath !in listOf("", "/")) return null
    return host.takeIf { it.length <= 253 && projectDomain.matches(it) }
}

internal object QWeatherClient {
    fun now(host: String, key: String, lat: Double, lon: Double): String =
        request(host, key, lat, lon, hourly = false)

    fun hourly(host: String, key: String, lat: Double, lon: Double): String =
        request(host, key, lat, lon, hourly = true)

    private fun request(host: String, key: String, lat: Double, lon: Double, hourly: Boolean): String {
        val domain = normalizeQWeatherHost(host) ?: throw QWeatherException("invalid_host")
        if (key.length !in 1..256 || key.any { it.code !in 33..126 }) throw QWeatherException("invalid_key")
        if (!validWeatherCoordinates(lat, lon)) throw QWeatherException("invalid_location")
        val endpoint = if (hourly) "hourly" else "current"
        val location = String.format(Locale.US, "%.2f/%.2f", lat, lon)
        val query = if (hourly) "lang=zh&hours=24" else "lang=zh"
        val connection = URL("https://$domain/weather/v1/$endpoint/$location?$query").openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 8_000
            connection.readTimeout = 12_000
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Accept-Encoding", "gzip")
            connection.setRequestProperty("X-QW-Api-Key", key)
            try { connection.connect() }
            catch (_: java.net.SocketTimeoutException) { throw QWeatherException("connect_timeout") }
            val status = connection.responseCode
            if (status != 200) throw QWeatherException("http_$status")
            // Explicit Accept-Encoding disables Android's automatic gunzip. Limit the decoded size.
            return connection.inputStream.use { readQWeatherResponse(it, connection.contentEncoding) }
        } finally {
            connection.disconnect()
        }
    }
}

internal fun readQWeatherResponse(stream: InputStream, encoding: String?): String {
    val input = when (encoding?.trim()?.lowercase(Locale.ROOT)) {
        "gzip" -> GZIPInputStream(stream)
        null, "", "identity" -> stream
        else -> throw QWeatherException("unsupported_encoding")
    }
    return input.use {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = it.read(buffer)
            if (count < 0) break
            if (output.size() + count > 512 * 1024) throw QWeatherException("response_size")
            output.write(buffer, 0, count)
        }
        output.toString("UTF-8")
    }
}

private fun JSONObject?.number(key: String, range: ClosedFloatingPointRange<Double>): Double? =
    (this?.opt(key) as? Number)?.toDouble()?.takeIf { it.isFinite() && it in range }

private fun JSONObject?.quantity(key: String, unit: String, range: ClosedFloatingPointRange<Double>): Double? =
    this?.optJSONObject(key)?.takeIf { it.optString("unit") == unit }?.number("value", range)

// These are compatible categories for legacy charts. Detailed QWeather wording is preserved separately.
internal fun qWeatherToWmo(code: Int?): Int? = when (code) {
    100 -> 0
    102, 103 -> 1
    101 -> 2
    104 -> 3
    300 -> 80
    301 -> 82
    302, 303 -> 95
    304 -> 96
    305 -> 61
    306 -> 63
    307, 308, 310, 311, 312 -> 65
    309 -> 51
    313 -> 66
    400 -> 71
    401 -> 73
    402, 403 -> 75
    407 -> 85
    501, 509, 510, 514, 515 -> 45
    else -> null
}

private fun JSONObject.hour(timeKey: String): WeatherHour? {
    val timeMs = try { OffsetDateTime.parse(optString(timeKey)).toInstant().toEpochMilli() }
    catch (_: DateTimeParseException) { return null }
    catch (_: ArithmeticException) { return null }
    val condition = optJSONObject("condition")
    val wind = optJSONObject("wind")
    val precipitation = optJSONObject("precipitation")
    val text = (condition?.opt("text") as? String)?.trim()?.takeIf { it.isNotEmpty() }?.take(80)
    val temperature = quantity("temperature", "°C", -100.0..70.0)
    val speed = wind.quantity("speed", "m/s", 0.0..120.0)
    if (timeMs <= 0 || (text == null && temperature == null && speed == null)) return null
    return WeatherHour(
        timeMs = timeMs, temperatureC = temperature, pressureHpa = null,
        windSpeedMps = speed, windFromDegrees = wind?.optJSONObject("direction").number("degree", 0.0..360.0),
        weatherCode = qWeatherToWmo(condition?.optString("code")?.toIntOrNull()),
        gustMps = quantity("windGust", "m/s", 0.0..150.0),
        precipitationProbability = precipitation.number("probability", 0.0..1.0)?.times(100.0),
        apparentTemperatureC = quantity("feelsLike", "°C", -120.0..100.0),
        relativeHumidityPercent = number("humidity", 0.0..1.0)?.times(100.0),
        weatherText = text,
        visibilityKm = quantity("visibility", "m", 0.0..1_000_000.0)?.div(1000.0),
        precipitationMm = precipitation.quantity("amount", "mm", 0.0..2000.0),
        dewPointC = quantity("dewPoint", "°C", -120.0..70.0),
        seaLevelPressureHpa = quantity("pressure", "hPa", 800.0..1100.0)
    )
}

private fun qWeatherObject(raw: String): JSONObject = try { JSONObject(raw) }
catch (_: JSONException) { throw QWeatherException("invalid_response") }

internal fun parseQWeatherNow(raw: String, lat: Double, lon: Double, fetchedAtMs: Long): WeatherSnapshot {
    if (!validWeatherCoordinates(lat, lon) || fetchedAtMs <= 0) throw QWeatherException("invalid_location")
    val body = qWeatherObject(raw)
    val current = body.hour("validTime") ?: throw QWeatherException("invalid_response")
    val sources = body.optJSONObject("metadata")?.optJSONArray("attributions")
    val credits = buildList {
        if (sources != null) for (i in 0 until minOf(sources.length(), 20)) {
            val item = (sources.opt(i) as? String)?.trim().orEmpty()
            if (item.isNotEmpty()) add(item.take(512))
        }
    }
    return WeatherSnapshot(lat, lon, fetchedAtMs, current, emptyList(), source = "和风天气",
        attributionUrl = "https://www.qweather.com/", attributionSources = credits)
}

internal fun parseQWeatherHourly(raw: String): List<WeatherHour> {
    val hours = qWeatherObject(raw).optJSONArray("hours") ?: throw QWeatherException("invalid_response")
    val result = (0 until minOf(hours.length(), 240)).mapNotNull {
        hours.optJSONObject(it)?.hour("forecastTime")
    }.distinctBy { it.timeMs }.sortedBy { it.timeMs }
    if (result.isEmpty()) throw QWeatherException("invalid_response")
    return result
}
