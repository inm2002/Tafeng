package cn.roadmeter

import kotlinx.coroutines.CancellationException

internal data class WeatherPayload(val raw: String, val snapshot: WeatherSnapshot)
internal class WeatherBackupFailure(val primary: String, val backup: String) : Exception(backup)

internal data class HourlyWeatherCache(val raw: String, val fetched: Long, val lat: Double, val lon: Double,
    val hours: List<WeatherHour>) {
    fun forLocation(latitude: Double, longitude: Double, now: Long): List<WeatherHour> {
        if (now - fetched !in 0 until 6 * 3_600_000L || weatherDistanceKm(lat, lon, latitude, longitude) > 15.0)
            return emptyList()
        val hourStart = now / 3_600_000L * 3_600_000L
        return hours.filter { it.timeMs in hourStart until hourStart + 25 * 3_600_000L }
    }
}

/** Used only while holding the repository lock. Reuse observations and forecasts independently. */
internal class WeatherProviderRouter {
    var forecast: HourlyWeatherCache? = null
    private var retryCurrentAt = 0L
    private var lastCurrentError: String? = null
    private var nextHourlyAt = 0L

    fun reset() {
        retryCurrentAt = 0
        lastCurrentError = null
        nextHourlyAt = 0
    }

    fun select(configured: Boolean, now: Long, lat: Double, lon: Double,
        reserve: () -> Boolean, nearLimit: () -> Boolean, current: () -> WeatherPayload,
        hourly: () -> HourlyWeatherCache, backup: () -> WeatherPayload): Pair<WeatherPayload, String?> {
        fun fallback(reason: String): Pair<WeatherPayload, String?> = try {
            backup() to reason
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw WeatherBackupFailure(reason, weatherFailureCode(e))
        }
        if (!configured) return backup() to null
        if (now < retryCurrentAt) return fallback(lastCurrentError ?: "unavailable")
        if (!reserve()) return fallback("budget")
        val payload = try {
            current()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val reason = weatherFailureCode(e)
            retryCurrentAt = now + when (reason) {
                "http_401", "http_403", "http_402", "http_429", "invalid_key" -> 3_600_000L
                else -> 5 * 60_000L
            }
            lastCurrentError = reason
            return fallback(reason)
        }
        retryCurrentAt = 0
        lastCurrentError = null
        val previous = forecast
        val freshHours = previous != null && now - previous.fetched in 0 until 3_600_000L &&
            previous.forLocation(lat, lon, now).isNotEmpty()
        val recentlyLoaded = previous != null && now - previous.fetched in 0 until 30 * 60_000L
        var forecastTime = now
        if (!freshHours && !recentlyLoaded && now >= nextHourlyAt && !nearLimit() && reserve()) {
            // Back off after failure. A successful forecast may be replaced sooner on a long ride.
            nextHourlyAt = now + 3_600_000L
            try {
                val loaded = hourly()
                forecast = loaded
                forecastTime = loaded.fetched
                nextHourlyAt = loaded.fetched + 30 * 60_000L
            }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* The current observation remains usable. */ }
        }
        val hours = forecast?.forLocation(lat, lon, forecastTime).orEmpty()
        return payload.copy(snapshot = payload.snapshot.copy(hourly = hours)) to null
    }
}
