package cn.roadmeter

import java.time.Instant
import java.time.ZoneId

/** A readable identity without assuming a location that was never recorded. */
internal fun rideDisplayTitle(ride: Ride): String {
    return rideDisplayTitle(ride.title,ride.isSimulated,ride.startMs)
}
internal fun rideDisplayTitle(title:String?,simulated:Boolean,start:Long):String {
    title?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    if (simulated) return "示例骑行"
    val date = Instant.ofEpochMilli(start).atZone(ZoneId.systemDefault())
    val weekday = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")[date.dayOfWeek.value - 1]
    val period = when (date.hour) {
        in 5..10 -> "晨骑"
        in 11..13 -> "午间骑行"
        in 14..17 -> "午后骑行"
        in 18..21 -> "晚骑"
        else -> "夜骑"
    }
    return weekday + period
}
