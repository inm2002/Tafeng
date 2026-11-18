package cn.roadmeter

import java.util.Locale
import kotlin.math.abs

internal data class WeatherPlace(val label:String, val source:String, val resolvedAtMs:Long)

internal fun cleanWeatherPlace(value:String?):String? = value?.replace(Regex("[\\p{Cntrl}\\s]+")," ")?.trim()
    ?.takeUnless { it.isEmpty() || it.equals("null",true) || it in listOf("市辖区","城区","Unknown") }?.take(60)

/** Only named administrative areas; never substitute a street/building/POI for the requested city. */
internal fun formatWeatherPlace(city:String?,district:String?,region:String?=null,country:String?=null):String? {
    val cityName=cleanWeatherPlace(city)?.let { if(it.length>2 && it.endsWith("市"))it.dropLast(1) else it }
    val area=cleanWeatherPlace(district)
    val parts=listOfNotNull(cityName,area?.takeUnless { it==cityName || it.removeSuffix("市")==cityName })
    if(parts.isNotEmpty())return parts.joinToString(" · ")
    // A country alone does not identify a useful weather area; keep the coordinate fallback instead.
    return cleanWeatherPlace(region)?.takeUnless { it==cleanWeatherPlace(country) }
}

internal fun weatherPlaceCoordinates(lat:Double,lon:Double):String {
    if(!validWeatherCoordinates(lat,lon))return "位置未知"
    return String.format(Locale.US,"%.2f°%s · %.2f°%s",abs(lat),if(lat<0)"S" else "N",abs(lon),if(lon<0)"W" else "E")
}

internal fun weatherPlaceTitle(snapshot:WeatherSnapshot):String = cleanWeatherPlace(snapshot.placeLabel)?.let { "$it 附近" }
    ?: "区域未识别 · ${weatherPlaceCoordinates(snapshot.lat,snapshot.lon)}"

internal fun sameWeatherForecast(a:WeatherSnapshot?,b:WeatherSnapshot):Boolean =
    a!=null && a.source==b.source && a.lat==b.lat && a.lon==b.lon && a.fetchedAtMs==b.fetchedAtMs
