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
    // Shared by all normal courses in this replay. Timed segments always require a gate crossing.
    private val terminalStop = if (allowStopCheck) RouteTerminalStop() else null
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
        if (running || e.reason == "interrupted") terminalStop?.reset()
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
        if(point!=null && lastFix?.let { time<=it }==true) {
            terminalStop?.reset()
            return
        }
        terminalStop?.observe(s, point)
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
            terminalStop?.complete(m,lastEvent)?.let(results[i]::add)
            m.interrupt("骑行结束")
            m.takeInterruption()?.let(results[i]::add)
        }
        return results.map { passes -> passes.sortedBy { it.start } }
    }
}

/**
 * A fix can be rounded to just before the finish line even when the rider stops
 * exactly there. Require a fresh approach followed by one uninterrupted final stop.
 * Retain constant space, including for a long wait before saving.
 */
private class RouteTerminalStop {
    private val approach = ArrayDeque<RoutePoint>(4)
    private var firstStop: RoutePoint? = null
    private var arrival = 0L
    private var odometer = 0.0
    private var last: Sample? = null
    private var observed = 0L
    private var emptySlot = false
    private var observations = 0

    fun reset() {
        approach.clear()
        firstStop = null
        last = null
        emptySlot = false
        observations = 0
    }

    fun observe(sample: Sample, point: RoutePoint?) {
        val time = sample.fixObservedMs
        val speed = sample.speedKmh
        val accuracy = sample.horizontalAccuracyM
        // An empty recorder tick between two fresh GNSS observations supplies no
        // evidence. Allow one only before stopping, without extending the fix clock.
        val previous = last
        if (point == null && sample.lat == null && sample.lon == null && time == null &&
            speed == null && accuracy == null && previous != null && !emptySlot && firstStop == null &&
            sample.segment == previous.segment && sample.distanceM == previous.distanceM &&
            sample.timeMs - observed in 1L..2500L) {
            emptySlot = true
            return
        }
        if (point == null || time == null || sample.timeMs - time !in 0L..2000L ||
            speed == null || speed !in 0.0..80.0 || accuracy == null || accuracy !in 0.0..8.0 ||
            !sample.distanceM.isFinite()) return reset()
        if (previous != null && (previous.segment != sample.segment || time - observed !in 1L..2500L)) reset()
        emptySlot = false
        if (speed > 1.5) {
            if (firstStop != null) approach.clear()
            if (approach.size == 4) approach.removeFirst()
            approach.addLast(point)
            firstStop = null
            observations = 0
        } else {
            if (approach.size < 2) return reset()
            val anchor = firstStop
            if (anchor == null) {
                firstStop = point
                arrival = time
                odometer = sample.distanceM
            } else if (sample.distanceM - odometer !in 0.0..1.0 ||
                weatherDistanceKm(anchor.lat, anchor.lon, point.lat, point.lon) > .001) return reset()
            observations++
        }
        last = sample
        observed = time
    }

    fun complete(matcher: SegmentMatcher, lastEvent: Long): SegmentResult? {
        val stop = firstStop ?: return null
        val final = last ?: return null
        if (observations < 4 || observed - arrival < 4000L || lastEvent - observed !in 0L..3000L) return null
        return matcher.completeStoppedRoute(approach, stop, arrival, final)
    }
}
