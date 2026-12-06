package cn.roadmeter

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.net.URL
import javax.net.ssl.SSLException
import java.util.Locale
import kotlin.math.round

/** No networking occurs at construction or in cached(). Call only after authorized location is available. */
class WeatherRepository(context: Context) {
    private val application=context.applicationContext
    private val cacheFile=AtomicFile(File(context.applicationContext.filesDir,"weather-model-cache.json"))
    private val lock=Mutex()
    private val placeLock=Mutex()
    private val placeResolver by lazy { WeatherPlaceResolver(application) }
    internal val settings=WeatherProviderSettings(application)
    private val router=WeatherProviderRouter()
    private var lastRevision:Long?=null
    private var lastFallback:String?=null
    @Volatile private var snapshot: WeatherSnapshot?=null
    private var cachedResponse:String?=null
    private var lastResolvedPlace:Pair<Pair<Double,Double>,WeatherPlace>?=null
    private var lastPlaceAttempt:Pair<Pair<Double,Double>,Long>?=null
    private var diskLoaded=false
    private var lastManualMs=Long.MIN_VALUE
    private var lastFailureMs=Long.MIN_VALUE
    fun cached(): WeatherSnapshot?=snapshot

    /** Offline history only; callers still check freshFor() before treating it as current weather. */
    suspend fun loadCached(): WeatherSnapshot?=withContext(Dispatchers.IO) {
        lock.withLock { loadDisk();snapshot }
    }

    /** Must be called on IO while holding lock. A corrupt cache behaves as no cached weather. */
    private fun loadDisk() {
        if(diskLoaded)return
        diskLoaded=true
        runCatching {
            val data=JSONObject(String(cacheFile.readFully(),Charsets.UTF_8))
            val raw=data.getString("response")
            val lat=data.getDouble("lat");val lon=data.getDouble("lon");val fetched=data.getLong("fetched")
            val weather=if(data.optString("source")=="和风天气") {
                val forecast=data.optJSONObject("forecast")
                if(forecast!=null) router.forecast=runCatching {
                    val hours=forecast.getString("raw")
                    HourlyWeatherCache(hours,forecast.getLong("fetched"),forecast.getDouble("lat"),
                        forecast.getDouble("lon"),parseQWeatherHourly(hours))
                }.getOrNull()
                parseQWeatherNow(raw,lat,lon,fetched).copy(hourly=router.forecast?.forLocation(lat,lon,System.currentTimeMillis()).orEmpty())
            } else parseWeatherResponse(raw,lat,lon,fetched)
            snapshot=weather.copy(
                placeLabel=if(data.isNull("placeLabel"))null else cleanWeatherPlace(data.optString("placeLabel")),
                placeSource=if(data.isNull("placeSource"))null else cleanWeatherPlace(data.optString("placeSource")),
                placeTimeMs=if(data.isNull("placeTimeMs"))null else data.optLong("placeTimeMs").takeIf { it>0 })
            cachedResponse=raw
        }
    }

    /** Called independently after weather is displayed. A late place result cannot replace another forecast. */
    suspend fun enrichPlace(expected:WeatherSnapshot):WeatherSnapshot=withContext(Dispatchers.IO) {
        placeLock.withLock place@ {
            val current=lock.withLock { loadDisk();snapshot?.takeIf { sameWeatherForecast(it,expected) } }
                ?: return@place expected
            if(cleanWeatherPlace(current.placeLabel)!=null)return@place current
            val point=current.lat to current.lon
            val known=lastResolvedPlace?.takeIf { it.first==point }?.second
            val now=System.currentTimeMillis()
            if(known==null && lastPlaceAttempt?.let { it.first==point && now-it.second in 0 until 15*60_000L }==true)
                return@place current
            if(known==null && current.placeTimeMs?.let { now-it in 0 until 15*60_000L }==true)return@place current
            lastPlaceAttempt=point to now
            val place=known ?: placeResolver.resolve(current.lat,current.lon)
            if(place!=null)lastResolvedPlace=point to place
            val enriched=current.copy(placeLabel=place?.label,placeSource=place?.source,
                placeTimeMs=place?.resolvedAtMs ?: now)
            lock.withLock {
                if(sameWeatherForecast(snapshot,current)) {
                    snapshot=enriched
                    runCatching { persistCache() }
                    enriched
                } else expected
            }
        }
    }

    /** Called under lock. Weather and its named region are saved as one atomic payload. */
    private fun persistCache() {
        val value=snapshot ?: return
        val raw=cachedResponse ?: return
        val data=JSONObject().put("lat",value.lat).put("lon",value.lon).put("fetched",value.fetchedAtMs)
            .put("response",raw).put("placeLabel",value.placeLabel).put("placeSource",value.placeSource)
            .put("placeTimeMs",value.placeTimeMs).put("source",value.source)
        if(value.source=="和风天气") router.forecast?.let {
            data.put("forecast",JSONObject().put("raw",it.raw).put("fetched",it.fetched).put("lat",it.lat).put("lon",it.lon))
        }
        val bytes=data.toString().toByteArray(Charsets.UTF_8)
        val output=cacheFile.startWrite()
        try { output.write(bytes);cacheFile.finishWrite(output) }
        catch(error:Exception) { cacheFile.failWrite(output);throw error }
    }

    suspend fun clear()=withContext(Dispatchers.IO) {
        lock.withLock {
            cacheFile.delete();snapshot=null;cachedResponse=null;diskLoaded=true
            router.reset();router.forecast=null;lastRevision=null;lastFallback=null
            lastManualMs=Long.MIN_VALUE;lastFailureMs=Long.MIN_VALUE
        }
    }

    suspend fun refresh(lat: Double, lon: Double, force: Boolean=false, riding:Boolean=false): WeatherResult=withContext(Dispatchers.IO) {
        lock.withLock {
            if(!validWeatherCoordinates(lat,lon)) return@withLock WeatherResult(null,WeatherStatus.INVALID_LOCATION,"等待有效定位")
            loadDisk()
            val now=System.currentTimeMillis()
            val cached=snapshot
            val config=settings.config()
            val changed=lastRevision!=null && lastRevision!=config.revision
            val preferred=if(config.configured) "和风天气" else "Open-Meteo"
            if(changed) {
                router.reset();lastManualMs=Long.MIN_VALUE;lastFailureMs=Long.MIN_VALUE;lastFallback=null
            }
            lastRevision=config.revision
            val interval=if(config.configured && riding) config.intervalMinutes else 15
            if(!force && !changed && cached!=null && (cached.source==preferred || lastFallback!=null) &&
                !cached.needsRefresh(lat,lon,now,interval,riding))
                return@withLock WeatherResult(cached,WeatherStatus.CACHED,fallbackReason=lastFallback)
            if(force && lastManualMs!=Long.MIN_VALUE && now-lastManualMs in 0 until 15_000L)
                return@withLock WeatherResult(cached,WeatherStatus.RATE_LIMITED,"manual_cooldown")
            if(!force && lastFailureMs!=Long.MIN_VALUE && now-lastFailureMs in 0 until 5*60_000L)
                return@withLock WeatherResult(cached,if(cached==null) WeatherStatus.UNAVAILABLE else WeatherStatus.STALE,
                    "auto_cooldown")
            if(force) lastManualMs=now
            // Weather grids do not need a precise recorded track. Send only a ~1 km location.
            val latitude=round(lat*100)/100;val longitude=round(lon*100)/100
            try {
                fun backup():WeatherPayload {
                    val raw=request(weatherUrl(latitude,longitude))
                    val fetched=System.currentTimeMillis()
                    val parsed=parseWeatherResponse(raw,latitude,longitude,fetched)
                    if(!parsed.freshFor(lat,lon,fetched))throw WeatherFetchException("stale_forecast")
                    return WeatherPayload(raw,parsed)
                }
                // Read the credential only if an actual request can be made.
                val key by lazy { settings.apiKey(config.revision) }
                val (payload,fallback)=router.select(config.configured,now,latitude,longitude,
                    reserve={
                        if(settings.usage().blocked) false
                        else if(key==null) false
                        else settings.reserve(config.revision)
                    },
                    nearLimit={settings.usage().notice!=null},
                    current={
                        val raw=QWeatherClient.now(config.host,requireNotNull(key),latitude,longitude)
                        val fetched=System.currentTimeMillis()
                        val parsed=parseQWeatherNow(raw,latitude,longitude,fetched)
                        if(!parsed.freshFor(lat,lon,fetched))throw WeatherFetchException("stale_forecast")
                        WeatherPayload(raw,parsed)
                    },
                    hourly={
                        val raw=QWeatherClient.hourly(config.host,requireNotNull(key),latitude,longitude)
                        HourlyWeatherCache(raw,System.currentTimeMillis(),latitude,longitude,parseQWeatherHourly(raw))
                    },backup=::backup)
                if(settings.config().revision!=config.revision)
                    return@withLock WeatherResult(cached,WeatherStatus.CACHED,"config_changed")
                val fetched=System.currentTimeMillis()
                val place=cached?.takeIf { it.lat==latitude && it.lon==longitude }
                val result=payload.snapshot.copy(
                    placeLabel=place?.placeLabel,placeSource=place?.placeSource,placeTimeMs=place?.placeTimeMs)
                if(!result.freshFor(lat,lon,fetched))
                    throw WeatherFetchException("stale_forecast")
                snapshot=result
                cachedResponse=payload.raw
                lastFallback=if(fallback=="budget" && !settings.usage().blocked) "credential_unavailable" else fallback
                lastFailureMs=Long.MIN_VALUE
                // A cache write failure must not discard a successfully fetched forecast.
                runCatching { persistCache() }
                WeatherResult(result,WeatherStatus.FRESH,fallbackReason=lastFallback)
            } catch(error: CancellationException) { throw error }
            catch(error: Exception) {
                lastFailureMs=System.currentTimeMillis()
                WeatherResult(cached,if(cached==null) WeatherStatus.UNAVAILABLE else WeatherStatus.STALE,
                    weatherFailureCode(error),(error as? WeatherBackupFailure)?.primary)
            }
        }
    }

    private fun request(address: String): String {
        val connection=URL(address).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout=8_000;connection.readTimeout=12_000
            connection.instanceFollowRedirects=false;connection.useCaches=false
            connection.setRequestProperty("User-Agent","RoadMeter/0.7 (Android; personal cycling app)")
            connection.setRequestProperty("Accept","application/json")
            try { connection.connect() } catch (_: SocketTimeoutException) { throw WeatherFetchException("connect_timeout") }
            val code=connection.responseCode
            if(code!=HttpURLConnection.HTTP_OK) throw WeatherFetchException("http_$code")
            return connection.inputStream.use { stream ->
                val bytes=ByteArrayOutputStream();val buffer=ByteArray(8192)
                while(true) {
                    val count=stream.read(buffer);if(count<0)break
                    if(bytes.size()+count>512*1024)throw WeatherFetchException("response_size")
                    bytes.write(buffer,0,count)
                }
                bytes.toString("UTF-8")
            }
        } finally { connection.disconnect() }
    }
}

private class WeatherFetchException(val reason:String): IOException(reason)
internal fun weatherUnavailableText(reason: String?, cached: Boolean): String {
    val cause = when (reason) {
        "dns", "connect", "io" -> "无法连接天气服务"
        "connect_timeout", "response_timeout" -> "天气服务连接超时"
        "http_429", "budget" -> "天气服务已达请求限额"
        "tls" -> "天气服务连接验证失败"
        "stale_forecast" -> "天气服务尚未提供新预报"
        else -> "暂时无法更新天气"
    }
    return if (cached) "$cause · 显示上次预报" else cause
}

internal fun weatherFailureCode(error: Exception): String = when (error) {
    is WeatherBackupFailure -> error.backup
    is QWeatherException -> error.reason
    is WeatherFetchException -> error.reason
    is UnknownHostException -> "dns"
    is SSLException -> "tls"
    is SocketTimeoutException -> "response_timeout"
    is ConnectException -> "connect"
    is org.json.JSONException, is IllegalArgumentException -> "invalid_response"
    is IOException -> "io"
    else -> "unknown"
}

internal fun weatherUrl(lat: Double,lon: Double): String {
    val point=String.format(Locale.US,"latitude=%.2f&longitude=%.2f",lat,lon)
    val common="temperature_2m,weather_code,surface_pressure,wind_speed_10m,wind_direction_10m,wind_gusts_10m"
    return "https://api.open-meteo.com/v1/forecast?$point&current=$common,relative_humidity_2m,apparent_temperature"+
        "&hourly=$common,precipitation_probability&wind_speed_unit=ms&temperature_unit=celsius"+
        "&timeformat=unixtime&timezone=GMT&forecast_days=2"
}

private fun Double.checked(range: ClosedFloatingPointRange<Double>): Double? = takeIf { isFinite() && it in range }
private fun JSONObject.number(key:String,range:ClosedFloatingPointRange<Double>):Double?=optDouble(key,Double.NaN).checked(range)
private fun JSONArray?.number(index:Int,range:ClosedFloatingPointRange<Double>):Double?=this?.optDouble(index,Double.NaN)?.checked(range)

internal fun parseWeatherResponse(raw:String,lat:Double,lon:Double,fetchedAtMs:Long):WeatherSnapshot {
    val json=JSONObject(raw)
    require(!json.optBoolean("error",false)) { "Weather error response" }
    require(validWeatherCoordinates(lat,lon))
    for(key in listOf("current_units","hourly_units")) {
        val units=json.getJSONObject(key)
        require(units.getString("time")=="unixtime" && units.getString("temperature_2m")=="°C" &&
            units.getString("surface_pressure")=="hPa" && units.getString("wind_speed_10m")=="m/s" &&
            units.getString("wind_direction_10m")=="°" && units.getString("wind_gusts_10m")=="m/s") { "Unexpected weather units" }
    }
    val current=json.getJSONObject("current")
    val time=current.getLong("time")*1000
    require(time>0)
    val hour=WeatherHour(time,current.number("temperature_2m",-100.0..70.0),
        current.number("surface_pressure",200.0..1100.0),current.number("wind_speed_10m",0.0..100.0),
        current.number("wind_direction_10m",0.0..360.0),current.number("weather_code",0.0..99.0)?.toInt(),
        current.number("wind_gusts_10m",0.0..150.0),null,current.number("apparent_temperature",-120.0..90.0),
        current.number("relative_humidity_2m",0.0..100.0))
    val hourly=json.getJSONObject("hourly");val times=hourly.getJSONArray("time")
    val floor=time/3_600_000L*3_600_000L
    val forecast=buildList {
        for(index in 0 until times.length()) {
            val timestamp=times.optLong(index,0)*1000
            if(timestamp !in floor..floor+24*3_600_000L)continue
            add(WeatherHour(timestamp,hourly.optJSONArray("temperature_2m").number(index,-100.0..70.0),
                hourly.optJSONArray("surface_pressure").number(index,200.0..1100.0),
                hourly.optJSONArray("wind_speed_10m").number(index,0.0..100.0),
                hourly.optJSONArray("wind_direction_10m").number(index,0.0..360.0),
                hourly.optJSONArray("weather_code").number(index,0.0..99.0)?.toInt(),
                hourly.optJSONArray("wind_gusts_10m").number(index,0.0..150.0),
                hourly.optJSONArray("precipitation_probability").number(index,0.0..100.0)))
        }
    }.distinctBy { it.timeMs }.sortedBy { it.timeMs }
    // Probability belongs to the current forecast hour; it is not a real-time precipitation measurement.
    return WeatherSnapshot(lat,lon,fetchedAtMs,hour.copy(
        precipitationProbability=forecast.firstOrNull { it.timeMs==floor }?.precipitationProbability),forecast)
}
