package cn.roadmeter

import java.time.Instant
import java.time.ZoneId

/** Only values rendered on the home page; pressure/GNSS samples and ride trends are intentionally absent. */
internal data class HomeDisplayKey(
    val gps:GpsSignal,val powerName:String?,val powerStatus:String,val heartName:String?,val heartStatus:String,
    val watts:Int?,val heart:Int?,val powerBatteryPercent:Int?,val heartBatteryPercent:Int?,val weatherStatus:String,val weatherPlace:String?,
    val temperature:Double?,val windSpeed:Double?,val windFrom:Double?,val weatherFetchedAt:Long?,
    val localDay:Long,val weatherOlderThanDay:Boolean,val lastWeatherTime:Long?,
    val weatherSource:String?,val weatherQuotaNotice:String?,val weatherCondition:String?
)
internal data class HomeWeatherDisplay(val weatherStatus:String,val weatherPlace:String?,val temperature:Double?,
    val windSpeed:Double?,val windFrom:Double?,val weatherFetchedAt:Long?,val weatherOlderThanDay:Boolean,val lastWeatherTime:Long?,
    val weatherSource:String?,val weatherQuotaNotice:String?,val weatherCondition:String?)
internal fun HomeDisplayKey.weatherDisplay()=HomeWeatherDisplay(weatherStatus,weatherPlace,temperature,
    windSpeed,windFrom,weatherFetchedAt,weatherOlderThanDay,lastWeatherTime,weatherSource,weatherQuotaNotice,weatherCondition)

internal fun homeDisplayKey(live:Live,powerName:String?,powerStatus:String,heartName:String?,heartStatus:String,
                            nowMs:Long=System.currentTimeMillis(),zone:ZoneId=ZoneId.systemDefault()):HomeDisplayKey {
    val weather=live.weather
    return HomeDisplayKey(live.gps,powerName,powerStatus,heartName,heartStatus,live.power,live.hr,
        live.powerBatteryPercent,live.heartBatteryPercent,
        live.weatherStatus,weather?.let(::weatherPlaceTitle),weather?.current?.temperatureC,
        weather?.current?.windSpeedMps,weather?.current?.windFromDegrees,weather?.fetchedAtMs,
        Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate().toEpochDay(),
        weather?.fetchedAtMs?.let {nowMs-it>86_400_000L} ?: false,
        weather?.current?.timeMs?.takeUnless {live.weatherApplicable},weather?.source,live.weatherQuotaNotice,
        weather?.current?.takeIf {live.weatherApplicable}?.let {it.weatherText ?: it.weatherCode?.let(::weatherDescription)})
}

/** Preview sampling policy is independent of UI refresh policy and never lowers recording quality. */
internal data class LocationCapturePolicy(val intervalMs:Long,val pressure:Boolean,val freshnessMs:Long)
internal fun locationCapturePolicy(full:Boolean, rideState:String="idle") = when {
    // Replacing the GPS request at a traffic light can interrupt delivery for several seconds.
    // Keep the receiver cadence stable. Only the recording state may accumulate distance.
    rideState=="recording" || rideState=="autoPaused" -> LocationCapturePolicy(500L,true,5000L)
    full -> LocationCapturePolicy(1000L,true,5000L)
    else -> LocationCapturePolicy(10_000L,false,20_000L)
}
