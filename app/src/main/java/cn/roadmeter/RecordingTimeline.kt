package cn.roadmeter

import kotlin.math.abs

/** Deadlines belong to the ride's monotonic timeline. A late tick never creates a burst of backfilled samples. */
internal class RecordingClock {
    private var next=1L

    fun resume(elapsedMs:Long) { next=(elapsedMs+500)/1000+1 }

    private fun deadlineSlot(elapsedMs:Long) = (elapsedMs+5)/1000
    fun due(elapsedMs:Long) = deadlineSlot(elapsedMs) >= next

    fun take(elapsedMs:Long):Long? {
        if(!due(elapsedMs))return null
        val slot=(elapsedMs+500)/1000
        next=slot+1
        return slot
    }

    fun delayMs(elapsedMs:Long)=(next*1000-elapsedMs).coerceIn(1L,1000L)

    // A stop is not another elapsed second. A tick a few ms early already owns its deadline.
    fun boundarySlot(elapsedMs:Long) = maxOf(next-1,deadlineSlot(elapsedMs))
}

private fun Sample.isPositionOnly() = lat!=null && lon!=null && fixObservedMs!=null &&
    horizontalAccuracyM!=null && power==null && hr==null && cadence==null &&
    powerReceivedMs==null && cadenceReceivedMs==null && cyclingEstimateW==null && weatherTimeMs==null

/** A quick restart or a late timer tick can share its slot with a later stop.
 * Keep the extra physical fix without replacing or adding a timed sensor slot. */
internal fun List<Sample>.supplementalPosition(index:Int):Boolean {
    if (index==0) return false
    val prior=this[index-1]
    val row=this[index]
    if (prior.elapsedSec!=row.elapsedSec || !row.isPositionOnly()) return false
    val observed=row.fixObservedMs ?: return false
    return (prior.segment!=row.segment || row.timeMs-prior.timeMs>=1000L) &&
        observed<=row.timeMs && (prior.fixObservedMs==null || observed>prior.fixObservedMs)
}

internal fun List<Sample>.sensorSlot(index:Int):Boolean =
    !supplementalPosition(index) && (index==lastIndex || this[index+1].elapsedSec!=this[index].elapsedSec ||
        supplementalPosition(index+1))

/** Route matching reads every physical fix. The 1 Hz report and FIT views use the
 * last position in a slot without replacing its power/heart observations or their time.
 * The GNSS observation clock may lead the slot clock by less than a second. */
internal fun recordedSlots(rows:Sequence<Sample>):Sequence<Sample> = sequence {
    var pending:Sample?=null
    for (row in rows) {
        val prior=pending
        if (prior!=null && prior.segment==row.segment && prior.elapsedSec==row.elapsedSec &&
            row.timeMs-prior.timeMs in 0L until 1000L && row.isPositionOnly() &&
            row.fixObservedMs!=null && row.fixObservedMs<=row.timeMs &&
            (prior.fixObservedMs==null || row.fixObservedMs>prior.fixObservedMs)) {
            pending=prior.copy(distanceM=row.distanceM,speedKmh=row.speedKmh,grade=row.grade,
                altitudeM=row.altitudeM,lat=row.lat,lon=row.lon,pressureHpa=row.pressureHpa,
                headingDeg=row.headingDeg,cumulativeAscentM=row.cumulativeAscentM,
                fixObservedMs=row.fixObservedMs,horizontalAccuracyM=row.horizontalAccuracyM)
        } else {
            if (prior!=null) yield(prior)
            pending=row
        }
    }
    pending?.let {yield(it)}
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
