package cn.roadmeter

import android.content.Context
import android.location.Address
import android.location.Geocoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Weather-grid region lookup. No device GPS lookup and no precise track upload. */
internal class WeatherPlaceResolver(private val context:Context) {
    companion object {
        // Old Android Geocoder may ignore interrupts. One worker and zero queued tasks cap that risk.
        private val geocoderWorker=ThreadPoolExecutor(0,1,30,TimeUnit.SECONDS,SynchronousQueue(),
            { task -> Thread(task,"Weather-place").apply { isDaemon=true } },ThreadPoolExecutor.AbortPolicy())
    }

    suspend fun resolve(lat:Double,lon:Double):WeatherPlace?=withContext(Dispatchers.IO) {
        if(!validWeatherCoordinates(lat,lon))return@withContext null
        androidPlace(lat,lon)?.let { return@withContext WeatherPlace(it,"Android Geocoder",System.currentTimeMillis()) }
        try {
            val label=parsePhotonWeatherPlace(requestPhotonWeatherPlace(lat,lon),lat,lon)
            label?.let { WeatherPlace(it,"Photon · OpenStreetMap",System.currentTimeMillis()) }
        } catch(error:CancellationException) { throw error }
        catch(_:Exception) { null }
    }

    @Suppress("DEPRECATION")
    private fun androidPlace(lat:Double,lon:Double):String? {
        val task=try { geocoderWorker.submit(Callable<Address?> {
            if(!Geocoder.isPresent())null else
                Geocoder(context.applicationContext,Locale.SIMPLIFIED_CHINESE).getFromLocation(lat,lon,1)?.firstOrNull()
        }) } catch(_:Exception) { return null }
        return try { task.get(3,TimeUnit.SECONDS)?.let { addressLabel(it) } }
        catch(_:Exception) { null }
        finally { task.cancel(true) }
    }

    private fun addressLabel(address:Address):String? {
        val city=address.locality ?: address.subAdminArea
        val district=address.subLocality ?: address.subAdminArea?.takeUnless { it==city }
        return formatWeatherPlace(city,district,address.adminArea,address.countryName)
    }
}

internal fun photonWeatherPlaceUrl(lat:Double,lon:Double):String =
    String.format(Locale.US,"https://photon.komoot.io/reverse?lat=%.2f&lon=%.2f&limit=1&radius=2",lat,lon)

/** Official low-volume Photon demo endpoint; caller caches and throttles by rounded weather coordinate. */
internal fun requestPhotonWeatherPlace(lat:Double,lon:Double):String {
    val connection=URL(photonWeatherPlaceUrl(lat,lon)).openConnection() as HttpURLConnection
    try {
        connection.connectTimeout=4_000;connection.readTimeout=5_000
        connection.instanceFollowRedirects=false;connection.useCaches=false
        connection.setRequestProperty("User-Agent","RoadMeter/0.8 (personal cycling app; weather-place lookup)")
        connection.setRequestProperty("Accept","application/json")
        // Without a language parameter Photon returns local OSM names, including Chinese in China.
        if(connection.responseCode!=200)throw java.io.IOException("Place lookup HTTP ${connection.responseCode}")
        return connection.inputStream.use { stream ->
            val bytes=ByteArrayOutputStream();val buffer=ByteArray(4096)
            while(true) {
                val count=stream.read(buffer);if(count<0)break
                if(bytes.size()+count>128*1024)throw java.io.IOException("Place lookup response too large")
                bytes.write(buffer,0,count)
            }
            bytes.toString("UTF-8")
        }
    } finally { connection.disconnect() }
}

internal fun parsePhotonWeatherPlace(raw:String,requestedLat:Double,requestedLon:Double):String? {
    val feature=JSONObject(raw).optJSONArray("features")?.optJSONObject(0) ?: return null
    val coordinates=feature.optJSONObject("geometry")?.optJSONArray("coordinates") ?: return null
    // Photon returns a nearest feature, not necessarily the exact input point. Reject distant matches.
    if(weatherDistanceKm(requestedLat,requestedLon,coordinates.optDouble(1),coordinates.optDouble(0))>3.0)return null
    val p=feature.optJSONObject("properties") ?: return null
    fun name(key:String)=if(p.isNull(key))null else cleanWeatherPlace(p.optString(key))
    return formatWeatherPlace(name("city"),name("district") ?: name("locality"),name("state"),name("country"))
}
