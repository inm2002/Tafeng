package cn.roadmeter

/** Only round completed pass displays. Keep milliseconds for ranking, GPS gates and speed. */
internal fun scoreSeconds(ms:Long)=(ms+500L)/1000L

internal data class CoursePass(val ride:Long,val activity:String,val result:SegmentResult,val number:Int?=null,
                               val simulated:Boolean=false,val originMs:Long?=null,
                               val wholeRideSeconds: Long? = null) {
    val durationMs get()=result.end-result.start
    // History displays the recorded whole seconds. Interpolated timing gates round instead.
    val displaySeconds get() = wholeRideSeconds ?: scoreSeconds(durationMs)
    fun title(name:String)=number?.let {"$name · 第 $it 趟"} ?: name
}

internal fun Store.coursePasses(entry:CourseEntry):List<CoursePass> {
    val query="""SELECT s.ride,r.title,r.isSimulated,r.start,s.start,s.end,s.ridingMs,s.interruption
        FROM segment_results s JOIN rides r ON r.id=s.ride WHERE s.course=? AND r.state='saved'
        ORDER BY s.start DESC,s.ride DESC"""
    val rows=readableDatabase.rawQuery(query,arrayOf(entry.id)).use { cursor ->
        buildList {
            while(cursor.moveToNext()){
                val start=cursor.getLong(4);val end=cursor.getLong(5)
                add(CoursePass(cursor.getLong(0),rideDisplayTitle(cursor.getString(1),cursor.getInt(2)!=0,cursor.getLong(3)),
                    SegmentResult(entry.id,entry.name,start,end,if(cursor.isNull(6))end-start else cursor.getLong(6),cursor.getString(7)),
                    simulated=cursor.getInt(2)!=0, originMs=cursor.getLong(3)))
            }
        }
    }
    return numberCoursePasses(rows)
}

internal fun numberCoursePasses(rows:List<CoursePass>):List<CoursePass> {
    val numbers=rows.groupBy { it.ride }.mapValues { (_,ride) -> completedPassNumbers(ride.map {it.result}) }
    return rows.map { row -> row.copy(number=numbers.getValue(row.ride)[row.result]) }
}

internal fun BikeCourse.supportsScores() = distanceM >= 60 && (1 until segments.size).all { validPauseJoin(it) != null }

internal fun Ride.canCoverRoute(course: BikeCourse) =
    status == "saved" && !isSimulated && distanceM >= course.distanceM * .85

/** Use the same gate, pause and finish rules for entry visibility and the detailed standings. */
internal fun Store.replayRouteScores(ride: Ride, matchers: List<SegmentMatcher>, checkActive: () -> Unit): List<List<SegmentResult>> {
    val results = replaySavedRoute(ride.id, matchers, checkActive, allowStopCheck = true).finish()
    if (results.any { it.isNotEmpty() } && this.ride(ride.id)?.startMs != ride.startMs) return List(matchers.size) { emptyList() }
    return results
}

/** A road book may share a content ID with a segment. Never write its passes into the segment index. */
internal fun Store.routePasses(entry:CourseEntry, course:BikeCourse, checkActive:()->Unit): List<CoursePass> {
    if (!course.supportsScores()) return emptyList()
    val matchers = listOf(SegmentMatcher(entry, course))
    val rows = mutableListOf<CoursePass>()
    for (ride in history()) {
        checkActive()
        if (!ride.canCoverRoute(course)) continue
        val passes = replayRouteScores(ride, matchers, checkActive).single().filter { it.eligible }
        for (pass in passes) rows.add(CoursePass(ride.id, rideDisplayTitle(ride), pass, originMs = ride.startMs))
    }
    return numberCoursePasses(rows.sortedByDescending { it.result.start })
}

internal class CourseStandings(rows: List<CoursePass>) {
    val ranked = rows.filter { it.result.eligible && !it.simulated }.sortedByDescending { it.result.start }
    val best = ranked.minByOrNull { it.durationMs }
    val latest = ranked.firstOrNull()
    // When the latest ride sets a record, compare it to the previous record.
    val reference = ranked.drop(1).minByOrNull { it.durationMs }

    /** Entering from history anchors the actual ride, even when it isn't the latest. */
    fun comparison(initialRide: Long?): Pair<CoursePass, CoursePass>? {
        val selected = (if (initialRide == null) latest else ranked.find { it.ride == initialRide }) ?: return null
        val other = ranked.asSequence().filter { it != selected }.minByOrNull { it.durationMs } ?: return null
        return selected to other
    }
}

internal data class PassComparison(val left: Ride, val right: Ride, val curve: PassDistanceComparison?)

private class RecordedPasses(val ride: Ride, val samples: List<Sample>, val pauses: List<ReplayPause>) {
    private val distances by lazy(LazyThreadSafetyMode.NONE) { HistoryDistanceTrace(samples, pauses) }

    fun window(row: CoursePass): PassWindow? {
        if (row.originMs != null && row.originMs != ride.startMs) return null
        // Comparing whole activities should reproduce the saved report, including its sensor
        // averages and exact timer. Only an attempt between two timing gates needs clipping.
        return if (row.wholeRideSeconds != null) PassWindow(ride, samples, pauses)
        else passWindow(ride, samples, pauses, row.result, distances)
    }
}

/** A pair of laps may share the same activity. Never retain full sample lists in the sheet. */
internal fun Store.comparePasses(a: CoursePass, b: CoursePass): PassComparison? {
    fun load(id: Long): RecordedPasses? {
        val source = ride(id)?.takeIf { it.status == "saved" } ?: return null
        val rows = samples(id)
        val pauses = replayPauses(source, events(id))
        if (ride(id)?.startMs != source.startMs) return null
        return RecordedPasses(source, rows, pauses)
    }
    val first = load(a.ride) ?: return null
    val left = first.window(a) ?: return null
    val right = (if (a.ride == b.ride) first else load(b.ride))?.window(b) ?: return null
    return PassComparison(left.ride, right.ride, PassDistanceComparison.of(left, right))
}

internal data class PassWindow(
    val ride: Ride, val samples: List<Sample>, val pauses: List<ReplayPause>,
    val startBracketed: Boolean = false, val endBracketed: Boolean = false
)

internal fun passWindow(original: Ride, samples: List<Sample>, events: List<ReplayPause>, result: SegmentResult,
    distances: HistoryDistanceTrace = HistoryDistanceTrace(samples, events)): PassWindow {
    val span = (result.end - result.start).coerceAtLeast(0)
    val startHit = samples.binarySearchBy(result.start) { it.timeMs }
    val startIndex = if (startHit >= 0) startHit else -startHit - 1
    val endHit = samples.binarySearchBy(result.end) { it.timeMs }
    val after = if (endHit >= 0) endHit + 1 else -endHit - 1
    val points = samples.subList(startIndex, after.coerceAtLeast(startIndex))
    val baseDistance = distances.metersAt(result.start)
    val first = points.firstOrNull()
    val clockOffset = first?.let { it.elapsedSec - (it.timeMs - result.start) / 1000 } ?: 0L
    val scoped = points.mapIndexed { index, sample ->
        sample.copy(distanceM = (distances.metersAtIndex(startIndex + index) - baseDistance).coerceAtLeast(0.0),
            elapsedSec = sample.elapsedSec - clockOffset)
    }
    val pauses = events.mapNotNull { pause ->
        val start = maxOf(result.start, pause.startMs)
        val end = minOf(result.end, pause.resumeMs ?: result.end)
        if (end > start) pause.copy(startMs = start, resumeMs = end) else null
    }
    val activeMs = minOf(result.ridingMs,(span - pauses.sumOf { (it.resumeMs ?: result.end) - it.startMs })).coerceIn(0,span)
    val power = scoped.mapNotNull { it.power }
    val heart = scoped.mapNotNull { it.hr?.takeIf { value -> value > 0 } }
    val ascent = segmentRecordedAscent(scoped)
    val ride = Ride(original.id, result.start, result.end, span / 1000, activeMs / 1000,
        distances.between(result.start,result.end) ?: 0.0, ascent ?: 0.0,
        power.average().takeIf { it.isFinite() }, power.maxOrNull(),
        heart.average().takeIf { it.isFinite() }, heart.maxOrNull(), scoped.mapNotNull { it.speedKmh }.maxOrNull(), original.status,
        exactActiveMs = activeMs, isSimulated = original.isSimulated, title = result.name, ftpAtStart = original.ftpAtStart, hasClimbData = ascent != null)
    // Only a gate between two valid positions supports a fractional first or last step.
    fun bracketed(right: Int): Boolean {
        val a = samples.getOrNull(right - 1) ?: return false
        val b = samples.getOrNull(right) ?: return false
        return a.hasComparisonFix() && b.hasComparisonFix() && a.segment == b.segment &&
            b.timeMs - a.timeMs in 1L..5000L &&
            events.none { it.startMs < b.timeMs && (it.resumeMs ?: Long.MAX_VALUE) > a.timeMs }
    }
    return PassWindow(ride, scoped, pauses, bracketed(startIndex), bracketed(after))
}

/** Only differences within a continuous recorder segment are attributable to this attempt. */
internal fun segmentRecordedAscent(samples: List<Sample>): Double? {
    var known = false
    var sum = 0.0
    var segment: Int? = null
    var previous: Double? = null
    for (sample in samples) {
        if (segment != sample.segment) {
            segment = sample.segment
            previous = null
        }
        val current = sample.cumulativeAscentM?.takeIf { it.isFinite() && it >= 0 } ?: continue
        previous?.let { last ->
            if (current >= last) {
                sum += current - last
                known = true
            }
        }
        previous = current
    }
    return sum.takeIf { known }
}
