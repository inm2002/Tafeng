package cn.roadmeter

import kotlin.math.abs

/** Deadlines belong to the ride's monotonic timeline. A late tick never creates a burst of backfilled samples. */
internal class RecordingClock {
    private var next=1L

    fun resume(elapsedMs:Long) { next=(elapsedMs+500)/1000+1 }

    fun take(elapsedMs:Long):Long? {
        if(elapsedMs<next*1000-5)return null
        val slot=(elapsedMs+500)/1000
        next=slot+1
        return slot
    }

    fun delayMs(elapsedMs:Long)=(next*1000-elapsedMs).coerceIn(1L,1000L)
}

/** Legacy recordings used floor(elapsed / 1000) even when a tick arrived just before its deadline. */
internal fun legacyRecordingSlots(rows:Sequence<Sample>,startMs:Long):Sequence<Sample> = sequence {
    var pending:Sample?=null
    for(row in rows) {
        val elapsed=row.timeMs-startMs
        val second=if(elapsed>=0 && elapsed/1000==row.elapsedSec) (elapsed+500)/1000 else row.elapsedSec
        val next=if(second==row.elapsedSec) row else row.copy(elapsedSec=second)
        val old=pending
        if(old==null || old.segment!=next.segment || old.elapsedSec!=second) {
            if(old!=null) yield(old)
            pending=next
        } else {
            val target=startMs+second*1000
            pending=if(abs(next.timeMs-target)<=abs(old.timeMs-target)) next.withMissingFrom(old)
                else old.withMissingFrom(next)
        }
    }
    pending?.let {yield(it)}
}

private fun Sample.withMissingFrom(other:Sample):Sample {
    val fix=if(lat==null && lon==null) other else this
    return copy(lat=fix.lat,lon=fix.lon,speedKmh=speedKmh ?: other.speedKmh,
        grade=grade ?: other.grade,altitudeM=altitudeM ?: other.altitudeM,
        headingDeg=headingDeg ?: other.headingDeg,power=power ?: other.power,
        hr=hr ?: other.hr,cadence=cadence ?: other.cadence,
        cyclingEstimateW=cyclingEstimateW ?: other.cyclingEstimateW,estimatedPowerW=estimatedPowerW ?: other.estimatedPowerW,headwindMps=headwindMps ?: other.headwindMps)
}
