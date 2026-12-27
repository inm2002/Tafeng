package cn.roadmeter

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs

internal data class BicycleLeg(val path:List<RoutePoint>,val cues:List<CourseCue> = emptyList())

private const val snapRadiusM=35
private const val maxResponseBytes=4*1024*1024
private const val invalidResponse="路网返回的路线数据不完整，请重新规划。"
private const val tooFarFromRoad="标点附近没有可骑行道路。请将标点移到路面后重试。"
private const val serviceBusy="骑行路网繁忙，请稍后重试。"
private class RoutePlanningException(message:String,val retrySeconds:Long=0):IOException(message)

private fun RoutePoint.validPoint()=lat in -90.0..90.0 && lon in -180.0..180.0
private fun meters(a:RoutePoint,b:RoutePoint)=1000*weatherDistanceKm(a.lat,a.lon,b.lat,b.lon)

internal fun bicycleLegUrl(from:RoutePoint,to:RoutePoint):String {
    if(!from.validPoint() || !to.validPoint())throw RoutePlanningException("标点位置无效，请重新选点。")
    fun coordinate(p:RoutePoint)=String.format(Locale.ROOT,"%.6f,%.6f",p.lon,p.lat)
    // The path prefix selects the worldwide bicycle graph on this FOSSGIS instance.
    return "https://routing.openstreetmap.de/routed-bike/route/v1/driving/"+coordinate(from)+";"+coordinate(to)+
        "?overview=full&geometries=geojson&steps=true&generate_hints=false&radiuses=$snapRadiusM;$snapRadiusM"
}

internal fun bicycleManeuver(type:String,modifier:String,road:String,exit:Int=0):String? {
    val side=when(modifier) {
        "left","slight left","sharp left" -> "左"
        "right","slight right","sharp right" -> "右"
        else -> null
    }
    return when(type) {
        "roundabout","rotary" -> if(exit in 1..30)"进入环岛，从第${exit}个出口驶出" else "进入环岛"
        "exit roundabout","exit rotary" -> "驶出环岛"
        "fork" -> side?.let {"岔路口靠${it}"}
        "turn","end of road","roundabout turn","continue","on ramp","off ramp" -> when {
            modifier=="uturn" -> "掉头"
            side==null -> if(type=="turn" && modifier=="straight")"直行" else null
            modifier.startsWith("slight") -> "沿路向${side}转弯"
            else -> {
                val action=if(modifier.startsWith("sharp")) "向${side}急转" else side+"转"
                // Leave ellipsizing to the display. Never save a partial name as a spoken cue.
                val street=road.filterNot { it.isISOControl() }.trim()
                if (street.isEmpty() || action.length + "进入".length + street.length > maxCourseNameLength) action
                else action + "进入" + street
            }
        }
        else -> null
    }
}

internal fun validateBicyclePath(from:RoutePoint,to:RoutePoint,snappedStart:RoutePoint,snappedEnd:RoutePoint,
                                 path:List<RoutePoint>,reportedDistance:Double) {
    if(!snappedStart.validPoint() || !snappedEnd.validPoint() || path.size !in 2..100_000 ||
        path.any {!it.validPoint()} || !reportedDistance.isFinite() || reportedDistance<0)
        throw RoutePlanningException(invalidResponse)
    if(meters(from,snappedStart)>snapRadiusM+1 || meters(to,snappedEnd)>snapRadiusM+1)
        throw RoutePlanningException(tooFarFromRoad)
    if(meters(path.first(),snappedStart)>2 || meters(path.last(),snappedEnd)>2)
        throw RoutePlanningException(invalidResponse)
    var length=0.0
    for(i in 1 until path.size)length+=meters(path[i-1],path[i])
    if(length<1)throw RoutePlanningException("两个标点位于同一处道路。请将下一点放远一些。")
    if(abs(length-reportedDistance)>maxOf(15.0,reportedDistance*.12))throw RoutePlanningException(invalidResponse)
}

private fun JSONArray.routePoint():RoutePoint {
    val lon=(opt(0) as? Number)?.toDouble() ?: throw RoutePlanningException(invalidResponse)
    val lat=(opt(1) as? Number)?.toDouble() ?: throw RoutePlanningException(invalidResponse)
    return RoutePoint(lat,lon).takeIf {it.validPoint()} ?: throw RoutePlanningException(invalidResponse)
}

internal fun parseBicycleLeg(body:String,from:RoutePoint,to:RoutePoint):BicycleLeg {
    try {
        val json=JSONObject(body)
        when(json.getString("code")) {
            "NoRoute" -> throw RoutePlanningException("两点之间没有连通的骑行路线，请调整标点。")
            "NoSegment" -> throw RoutePlanningException(tooFarFromRoad)
            "Ok" -> Unit
            else -> throw RoutePlanningException(invalidResponse)
        }
        val snapped=json.getJSONArray("waypoints")
        val route=json.getJSONArray("routes").getJSONObject(0)
        val geometry=route.getJSONObject("geometry")
        if(geometry.getString("type")!="LineString" || snapped.length()!=2)throw RoutePlanningException(invalidResponse)
        val coordinates=geometry.getJSONArray("coordinates")
        if(coordinates.length()>100_000)throw RoutePlanningException("本段路线过长，请增加途经点后分段规划。")
        val path=List(coordinates.length()){coordinates.getJSONArray(it).routePoint()}
        validateBicyclePath(from,to,snapped.getJSONObject(0).getJSONArray("location").routePoint(),
            snapped.getJSONObject(1).getJSONArray("location").routePoint(),path,route.getDouble("distance"))
        val steps=route.getJSONArray("legs").getJSONObject(0).getJSONArray("steps")
        val cues=buildList {
            for(i in 0 until steps.length()) {
                val step=steps.getJSONObject(i)
                val m=step.getJSONObject("maneuver")
                val instruction=bicycleManeuver(m.optString("type"),m.optString("modifier"),step.optString("name"),m.optInt("exit")) ?: continue
                add(CourseCue(m.getJSONArray("location").routePoint(),instruction))
            }
        }
        if(cues.size>2000 || path.size+cues.size>100_000)
            throw RoutePlanningException("本段路线过长，请增加途经点后分段规划。")
        return BicycleLeg(path,cues)
    } catch(_:JSONException) {throw RoutePlanningException(invalidResponse)}
}

private fun retrySeconds(header:String?):Long {
    val value=header?.trim() ?: return 30
    val seconds=value.toLongOrNull() ?: runCatching {
        (ZonedDateTime.parse(value,DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()-System.currentTimeMillis())/1000+1
    }.getOrDefault(30)
    return seconds.coerceIn(1,7*24*3600L)
}

private suspend fun requestLeg(address:String,from:RoutePoint,to:RoutePoint):BicycleLeg=withContext(Dispatchers.IO) {
    suspendCancellableCoroutine { continuation ->
        val connection=URL(address).openConnection() as HttpURLConnection
        continuation.invokeOnCancellation {connection.disconnect()}
        if(!continuation.isActive)return@suspendCancellableCoroutine
        try {
            connection.connectTimeout=8000
            connection.readTimeout=10000
            connection.instanceFollowRedirects=false
            connection.setRequestProperty("User-Agent","Tafeng-Android/1.0 (bicycle routing; +${ProjectUpdates.repository})")
            connection.setRequestProperty("Accept","application/json")
            val status=connection.responseCode
            if(status==429 || status==503)throw RoutePlanningException(serviceBusy,retrySeconds(connection.getHeaderField("Retry-After")))
            if(status!=200 && status!=400)throw RoutePlanningException("骑行路网服务暂时不可用，请稍后重试。")
            val stream=(if(status==200)connection.inputStream else connection.errorStream) ?: throw RoutePlanningException(invalidResponse)
            val body=stream.use { input ->
                val bytes=ByteArrayOutputStream()
                val block=ByteArray(8192)
                while(true) {
                    val n=input.read(block)
                    if(n<0)break
                    if(bytes.size()+n>maxResponseBytes)throw RoutePlanningException("本段路线过长，请添加途经点。")
                    bytes.write(block,0,n)
                }
                bytes.toString("UTF-8")
            }
            continuation.resume(parseBicycleLeg(body,from,to))
        } catch(error:IOException) {
            continuation.resumeWithException(when(error) {
                is RoutePlanningException -> error
                is SocketTimeoutException -> RoutePlanningException("骑行路网连接超时，请稍后重试。")
                else -> RoutePlanningException("无法连接骑行路网，请检查网络后重试。")
            })
        } finally {connection.disconnect()}
    }
}

private val requestMutex=Mutex()
private var lastFinishedNs:Long?=null
private var unavailableUntilNs=0L
private val recentLegs=LinkedHashMap<String,BicycleLeg>(8,.75f,true)

/** Interactive requests only. Serialize across editors, leave at least one second between starts,
 * honor Retry-After, and reuse recently requested legs in memory for undo/redraw. */
internal suspend fun planBicycleLeg(from:RoutePoint,to:RoutePoint):BicycleLeg {
    val address=bicycleLegUrl(from,to)
    return requestMutex.withLock {
        recentLegs[address]?.let {return@withLock it}
        val now=System.nanoTime()
        if(unavailableUntilNs!=0L && now<unavailableUntilNs)throw RoutePlanningException(serviceBusy)
        lastFinishedNs?.let {delay((1050-(now-it)/1_000_000).coerceAtLeast(0))}
        val result=try {
            withTimeoutOrNull(20_000){requestLeg(address,from,to)} ?: throw RoutePlanningException("骑行路网连接超时，请稍后重试。")
        } catch(error:RoutePlanningException) {
            if(error.retrySeconds>0)unavailableUntilNs=System.nanoTime()+error.retrySeconds*1_000_000_000
            throw error
        } finally {lastFinishedNs=System.nanoTime()}
        recentLegs[address]=result
        if(recentLegs.size>6)recentLegs.remove(recentLegs.keys.first())
        result
    }
}
