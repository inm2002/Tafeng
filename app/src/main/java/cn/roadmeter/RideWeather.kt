package cn.roadmeter

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Weather and place lookups share the engine's lifetime, including idle previews.
 * The recorder only reads a forecast when it still applies to the current fix. */
internal class RideWeather(
    private val app: Context,
    private val scope: CoroutineScope,
    private val handler: Handler,
    private val location: RideLocation,
    private val inRide: () -> Boolean,
    private val capturing: () -> Boolean,
    private val publish: () -> Unit
) {
    private val repository = WeatherRepository(app)
    private val diagnostics = Diagnostics.get(app)
    private var placeJob: Job? = null
    private var nextAutoMs = 0L
    private var checkSource = true

    // SharedPreferences holds listeners weakly. Keep the registration and subscribe
    // before reading the initial revision so a concurrent config edit cannot be lost.
    private val registration = repository.settings.observeConfig {
        handler.post {
            config = repository.settings.config()
            updateQuota()
            invalidateSource()
            if (capturing()) refresh(false)
            publish()
        }
    }
    private var config = repository.settings.config()
    var snapshot = repository.cached()
        private set
    var loading = false
        private set
    var message = if (snapshot == null) "等待定位" else "已缓存天气 · 等待定位"
        private set
    var quotaNotice: String? = null
        private set
    var quotaRideNotice: String? = null
        private set

    private fun invalidateSource() {
        checkSource = true
        nextAutoMs = 0
    }

    private fun updateQuota() {
        val usage = if (config.configured) repository.settings.usage() else null
        quotaNotice = usage?.notice
        quotaRideNotice = usage?.rideNotice
    }

    private fun hasLocationPermission() =
        app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun loadCached() {
        scope.launch {
            val cached = repository.loadCached()
            if (snapshot == null && cached != null) {
                snapshot = cached
                if (!loading) message = "缓存天气 · 等待当前位置"
            }
            updateQuota()
            publish()
            enrichPlace()
        }
    }

    private fun enrichPlace() {
        val expected = snapshot ?: return
        if (!expected.placeLabel.isNullOrBlank() || !hasLocationPermission()) return
        if (placeJob?.isActive == true) return
        // Publish the job before it can complete synchronously or notify listeners.
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                drainLatestWeatherPlace(
                    current = { snapshot },
                    allowed = ::hasLocationPermission,
                    enrich = repository::enrichPlace,
                    apply = { enriched ->
                        snapshot = enriched
                        diagnostics.event("weather","place",mapOf("place" to enriched.placeLabel,"source" to enriched.placeSource,
                            "lat" to enriched.lat,"lon" to enriched.lon,"forecastAt" to enriched.current.timeMs))
                        publish()
                    },
                    failure = { error -> diagnostics.event("weather", "place-error", mapOf("type" to error.javaClass.simpleName)) }
                )
            } finally {
                placeJob = null
            }
        }
        placeJob = job
        job.start()
    }

    fun applicable(): WeatherHour? {
        if (!hasLocationPermission()) return null
        val lat = location.lat ?: return null
        val lon = location.lon ?: return null
        return snapshot?.takeIf { it.freshFor(lat, lon) }?.current
    }

    fun refresh(force: Boolean) {
        if (loading) return
        if (!hasLocationPermission()) {
            message = "需要精确定位以获取附近天气"
            if (force) publish()
            return
        }
        val lat = location.lat
        val lon = location.lon
        if (lat == null || lon == null) {
            message = if (snapshot == null) "等待精确定位" else "已缓存天气 · 等待定位"
            if (force) publish()
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (!force && now < nextAutoMs) return
        val riding = inRide()
        val interval = config.refreshIntervalMinutes(riding)
        if (!force && !checkSource &&
            snapshot?.needsRefresh(lat, lon, intervalMinutes = interval, riding = riding) == false) return
        val revision = config.revision
        checkSource = false
        nextAutoMs = maxOf(nextAutoMs, now + 60_000L)
        loading = true
        message = "正在更新天气"
        diagnostics.event("weather", "refresh", mapOf("manual" to force, "lat" to lat, "lon" to lon))
        scope.launch {
            try {
                val result = repository.refresh(lat, lon, force, riding)
                if (repository.settings.config().revision != revision || result.error == "config_changed") {
                    invalidateSource()
                    return@launch
                }
                snapshot = result.snapshot
                updateQuota()
                nextAutoMs = result.nextRefreshMs(nextAutoMs, riding, interval,
                    SystemClock.elapsedRealtime(), System.currentTimeMillis())
                diagnostics.event("weather","result",mapOf("status" to result.status.name,"error" to result.error,
                    "source" to result.snapshot?.source,"fallback" to result.fallbackReason,
                    "forecastAt" to result.snapshot?.current?.timeMs,"fetchedAt" to result.snapshot?.fetchedAtMs))
                message = result.rideMessage()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message = "天气暂不可用 · 可稍后重试"
            } finally {
                loading = false
                publish()
                enrichPlace()
                if (checkSource) handler.post { if (capturing()) refresh(false) }
            }
        }
    }
}

/** Backoff uses a monotonic deadline. Cache age comes from the forecast's wall clock. */
internal fun WeatherResult.nextRefreshMs(
    deadlineMs: Long, riding: Boolean, intervalMinutes: Int, nowMs: Long, wallMs: Long
): Long {
    if (status == WeatherStatus.STALE || status == WeatherStatus.UNAVAILABLE) return nowMs + 5 * 60_000L
    if (!riding || status == WeatherStatus.RATE_LIMITED) return deadlineMs
    val fetchedAtMs = snapshot?.fetchedAtMs ?: return deadlineMs
    val interval = intervalMinutes * 60_000L
    val age = (wallMs - fetchedAtMs).coerceAtLeast(0L)
    return nowMs + (interval - age).coerceIn(1_000L, interval)
}

internal fun WeatherResult.rideMessage(): String =
    if (fallbackReason != null && (status == WeatherStatus.FRESH || status == WeatherStatus.CACHED)) when (fallbackReason) {
        "budget" -> "和风额度已用完 · 当前使用 Open-Meteo"
        "http_401","http_403","invalid_key","credential_unavailable" -> "请检查和风配置 · 当前使用 Open-Meteo"
        else -> "和风暂不可用 · 当前使用 Open-Meteo"
    } else when (status) {
        WeatherStatus.FRESH -> if (snapshot?.source == "和风天气") "附近天气实况" else "附近天气预报"
        WeatherStatus.CACHED -> "已保存的附近天气"
        WeatherStatus.RATE_LIMITED -> "刚刚刷新过，请稍后再试"
        WeatherStatus.STALE -> weatherUnavailableText(error, cached = true)
        WeatherStatus.INVALID_LOCATION -> "等待精确定位"
        WeatherStatus.UNAVAILABLE -> weatherUnavailableText(error, cached = false)
    }
