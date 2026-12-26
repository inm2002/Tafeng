package cn.roadmeter

/** Bump this when gate, pause or replay semantics change, even if the SQLite schema stays the same. */
private const val segmentReviewRevision = "5"

internal data class ArchivedSegment(val matcher: SegmentMatcher, val revision: String)

internal fun segmentReviewKey(entry:CourseEntry,course:BikeCourse?=null):String {
    if(!entry.legacyGeometry)return segmentReviewRevision // Modern geometry is immutable under its content ID.
    requireNotNull(course)
    var geometry=1L
    for((i,block) in course.segments.withIndex()) {
        geometry=31*geometry+block.size
        geometry=31*geometry+(course.pauseJoins[i] ?: -1L)
        for(point in block) {
            geometry=31*geometry+point.lat.toBits()
            geometry=31*geometry+point.lon.toBits()
        }
    }
    return "$segmentReviewRevision:$geometry"
}

internal fun sameSegmentTimes(old:List<SegmentResult>,updated:List<SegmentResult>) =
    old.size==updated.size && old.indices.all { i ->
        val a=old[i]; val b=updated[i]
        a.id==b.id && a.start==b.start && a.end==b.end && a.ridingMs==b.ridingMs && a.interruption==b.interruption
    }

/** One chronological pass over the persisted sampling clock, GNSS clock and recording transitions.
 * A missing position can expire an attempt, but cannot consume a verified resume across a recording block. */
internal class RecordedSegmentReplay(private val matchers:List<SegmentMatcher>,private val events:List<RideEvent>,
                                     private val allowStopCheck:Boolean=false) {
    private val results=List(matchers.size) { mutableListOf<SegmentResult>() }
    private val continued=BooleanArray(matchers.size)
    private var eventIndex=0
    private var running=true
    private var lastEvent=Long.MIN_VALUE
    private var endedAt:Long?=null
    private var priorBlock:Int?=null
    private var lastFix:Long?=null
    private var usableFixes=0
    val hasLocations get()=usableFixes>=2

    init { matchers.forEach { it.reset() } }

    private fun transition(e:RideEvent) {
        lastEvent=e.timeMs
        if(e.reason=="finish") { endedAt=e.timeMs;return }
        running=e.running
        for((i,m) in matchers.withIndex()) {
            if(e.running) continued[i]=m.resume(e.timeMs)
            else {
                continued[i]=false
                // A route allows a manual stop only if the same two-sided position, speed and
                // odometer checks used at a traffic light succeed. Segment rankings stay strict.
                if(e.reason=="interrupted")m.interrupt("记录中断")
                else m.pause(e.timeMs,e.reason=="auto" || (allowStopCheck && e.reason=="manual"))
            }
            m.takeInterruption()?.let(results[i]::add)
        }
    }

    fun sample(s:Sample) {
        val time=s.fixObservedMs ?: s.timeMs
        while(eventIndex<events.size && events[eventIndex].timeMs<=time) {
            val event=events[eventIndex]
            // Auto-pause can run inside the fix callback. The recorder wrote that
            // confirmed position before its stop, even when both clocks tie.
            if (running && !event.running && event.timeMs==time && s.fixObservedMs==s.timeMs &&
                s.lat!=null && s.lon!=null) break
            transition(event)
            eventIndex++
        }
        // Keep an observation exactly on the finish event, but never construct a pass after it.
        if(!running || time<lastEvent || endedAt?.let {time>it}==true)return
        val accuracy=s.horizontalAccuracyM
        val lat=s.lat
        val lon=s.lon
        val point=if(lat!=null && lon!=null && lat in -90.0..90.0 && lon in -180.0..180.0 &&
            (accuracy==null || accuracy in 0.0..25.0)) RoutePoint(lat,lon) else null
        if(point!=null && lastFix?.let { time<=it }==true)return
        for((i,m) in matchers.withIndex()) {
            if(point!=null && priorBlock!=null && s.segment!=priorBlock && !continued[i])m.interrupt("记录不连续")
            m.expire(time)
            m.takeInterruption()?.let(results[i]::add)
            if(point!=null) {
                m.update(point,time,accuracy ?: 12.0,accuracy!=null,s)?.let(results[i]::add)
                m.takeInterruption()?.let(results[i]::add)
                continued[i]=false
            }
        }
        if(point!=null) { priorBlock=s.segment;lastFix=time;usableFixes++ }
    }

    fun finish():List<List<SegmentResult>> {
        while(eventIndex<events.size)transition(events[eventIndex++])
        for((i,m) in matchers.withIndex()) {
            m.interrupt("骑行结束")
            m.takeInterruption()?.let(results[i]::add)
        }
        return results.map { passes -> passes.sortedBy { it.start } }
    }
}
