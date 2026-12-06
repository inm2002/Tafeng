package cn.roadmeter

import android.content.SharedPreferences
import java.math.BigDecimal
import kotlin.math.floor
import kotlin.math.roundToInt

internal const val VOICE_DISTANCE_KEY = "voiceDistanceMeters"
internal const val MILESTONE_CADENCE = "milestoneCadence"
internal const val MILESTONE_DURATION = "milestoneDuration"
internal fun validVoiceDistanceMeters(value:Int):Boolean = value == 0 || value in 100..100_000 && value % 100 == 0

/** Legacy kilometres remain readable; opening settings never silently enables or rewrites speech. */
internal fun readVoiceDistanceMeters(p:SharedPreferences):Int {
    val current=if(p.contains(VOICE_DISTANCE_KEY)) runCatching { p.getInt(VOICE_DISTANCE_KEY,0) }.getOrDefault(0) else null
    return storedVoiceDistanceMeters(current,runCatching { p.getInt("voiceDistance",0) }.getOrDefault(0))
}
internal fun storedVoiceDistanceMeters(current:Int?,legacyKm:Int):Int =
    (current ?: when(legacyKm) {5 -> 5000;10 -> 10000;else -> 0}).takeIf(::validVoiceDistanceMeters) ?: 0

/** Exact decimal conversion: no float rounding, exponents, extra precision or silent clamping. */
internal fun parseVoiceDistanceKm(input:String):Int? {
    val normalized=input.trim().replace(',', '.')
    if(!Regex("[0-9]{1,3}(?:\\.[0-9])?").matches(normalized))return null
    val meters=runCatching { BigDecimal(normalized).movePointRight(3).intValueExact() }.getOrNull() ?: return null
    return meters.takeIf { it != 0 && validVoiceDistanceMeters(it) }
}

internal fun formatVoiceDistanceKm(meters:Int):String = BigDecimal.valueOf(meters.toLong(),3).stripTrailingZeros().toPlainString()
internal fun voiceDistanceLabel(meters:Int):String = if(meters==0) "关闭" else "每 ${formatVoiceDistanceKm(meters)} 公里"

/** One latest milestone per update. Recovery, interval changes and pauses never enqueue old speech. */
internal class DistanceAnnouncementsV2 {
    private var rideId:Long?=null
    private var lastBucket=0L
    private var configured=0
    fun next(live:Live, intervalMeters:Int, cadence:Boolean=false, duration:Boolean=false):String? {
        val interval=intervalMeters.takeIf(::validVoiceDistanceMeters) ?: 0
        val distance=live.distanceM.takeIf { it.isFinite() && it>=0.0 } ?: return null
        val bucketValue=if(interval>0) floor(distance/interval) else 0.0
        if(bucketValue>Long.MAX_VALUE.toDouble()/maxOf(1,interval))return null
        val bucket=bucketValue.toLong()
        if(live.rideId!=rideId || interval!=configured) {
            rideId=live.rideId;configured=interval;lastBucket=bucket;return null
        }
        if(live.rideId==null || interval==0)return null
        if(live.state!="recording") { lastBucket=maxOf(lastBucket,bucket);return null }
        if(bucket<=lastBucket)return null
        lastBucket=bucket
        val milestoneMeters=runCatching { Math.multiplyExact(bucket,interval.toLong()) }.getOrNull() ?: return null
        val milestone=BigDecimal.valueOf(milestoneMeters,3).stripTrailingZeros().toPlainString()
        return buildString {
            append("已骑行${milestone}公里。")
            live.rideAvgSpeedKmh?.takeIf { it.isFinite() && it>=0 }?.let { append("平均时速${it.roundToInt()}公里。") }
            live.power3s?.takeIf { it>=0 }?.let { append("功率${it}瓦。") }
            live.hr?.takeIf { it>0 }?.let { append("心率每分钟${it}次。") }
            if(cadence) live.cadence?.takeIf { it>=0 }?.let { append("踏频每分钟${it}转。") }
            if(duration && live.movingSec>0) {
                val hours=live.movingSec/3600
                val minutes=live.movingSec/60%60
                append("骑行时间")
                if(hours>0) append("${hours}小时")
                if(minutes>0) append("${minutes}分钟")
                if(live.movingSec<60) append("${live.movingSec}秒")
                append("。")
            }
        }
    }
}
