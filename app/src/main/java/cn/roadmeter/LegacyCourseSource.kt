package cn.roadmeter

import android.content.Context
import android.database.sqlite.SQLiteException

internal fun legacySegmentGeometry(course:BikeCourse, derive:(BikeCourse)->BikeCourse):BikeCourse {
    if(course.segments.size<2 || (1 until course.segments.size).any {course.validPauseJoin(it)==null})return course
    return try {derive(course).takeIf {it.segments.size==1 && it.distanceM>=60} ?: course}
    catch(cancel:java.util.concurrent.CancellationException){throw cancel}
    catch(_:Exception){course}
}

/** GPX serializes canonical longitudes; retain all points and run boundaries when checking identity. */
internal fun sameRecordedGeometry(saved:List<List<RoutePoint>>,recorded:List<List<RoutePoint>>):Boolean {
    if(saved.size!=recorded.size)return false
    fun longitude(p:RoutePoint)=p.gpsLongitude().let {if(it==180.0) -180.0 else it}
    return saved.indices.all { i ->
        val a=saved[i];val b=recorded[i]
        a.size==b.size && a.indices.all {j -> a[j].lat==b[j].lat && longitude(a[j])==longitude(b[j])}
    }
}

/** An imported break is authoritative unless the full 1.1.1 recording can explain it. */
internal fun BikeCourse.canRecoverManualStops(): Boolean =
    segments.size > 1 && cues.isEmpty() && pauseJoins.isEmpty() &&
        segments.all { it.size >= 2 } && (1 until segments.size).all { i ->
            pauseDistance(segments[i-1].last(), segments[i].first()) <= sameStopRadiusM
        }

internal data class RecordedCourseSource(val ride: Ride, val runs: List<RecordedRun>, val pauses: List<ReplayPause>)

/** Check uniqueness before consulting names. A second exact match with another title is still ambiguous. */
internal fun <T> recoverRecordedCourse(course: BikeCourse, originalName: String?, candidates: List<T>,
                                       roads: PauseRoadLookup, load: (T) -> RecordedCourseSource?): BikeCourse? {
    if (originalName != null && !course.canRecoverManualStops()) return null
    var match: RecordedCourseSource? = null
    for (candidate in candidates) {
        val current = load(candidate) ?: return null // Cannot rule out a second match.
        val runs = current.runs
        val exported = when {
            runs.size == course.segments.size -> runs.map { it.points }
            originalName != null && runs.size > course.segments.size && current.pauses.any { it.automatic } ->
                courseFromRuns(course.name, runs, current.pauses, roads, legacyExport = true).segments
            else -> continue
        }
        if (!sameRecordedGeometry(course.segments, exported)) continue
        if (match != null) return null
        match = current
    }
    val source = match ?: return null
    if (originalName == null) return courseFromRuns(course.name, source.runs, source.pauses, roads)
    // 1.1.1 stored this title in the GPX. Editing the library name/category only changes its header.
    val savedName = source.ride.title?.trim()?.takeIf { it.isNotEmpty() }
        ?: dateText(source.ride.startMs, "yyyy-MM-dd HH-mm") + " 骑行"
    if (source.ride.isSimulated || originalName != savedName) return null
    return repairManualStops(course, source.runs, source.pauses, roads)
}

/** Endpoints merely shortlist rides. Keep the old route intact on query or evidence failure. */
internal fun legacyCourseGeometry(context:Context, course:BikeCourse, originalName:String? = null):BikeCourse {
    if(course.segments.size<2 || course.cues.isNotEmpty())return derivedStoredCourse(context,course)
    val start=course.segments.first().first()
    val end=course.segments.last().last()
    val limit=8
    val recovered=try {
        Store(context).use {store ->
            // The (ride,time) index allows these two per-ride endpoint probes without reading its full track.
            val query="""SELECT r.id,r.start FROM rides r
                JOIN samples first ON first.rowid=(SELECT rowid FROM samples WHERE ride=r.id
                    AND lat BETWEEN -90 AND 90 AND lon BETWEEN -180 AND 180 ORDER BY time,rowid LIMIT 1)
                JOIN samples last ON last.rowid=(SELECT rowid FROM samples WHERE ride=r.id
                    AND lat BETWEEN -90 AND 90 AND lon BETWEEN -180 AND 180 ORDER BY time DESC,rowid DESC LIMIT 1)
                WHERE r.state='saved' AND first.lat=CAST(? AS REAL) AND last.lat=CAST(? AS REAL)
                AND (ABS(first.lon-?)<1e-8 OR ABS(ABS(first.lon-?)-360)<1e-8)
                AND (ABS(last.lon-?)<1e-8 OR ABS(ABS(last.lon-?)-360)<1e-8) LIMIT ?"""
            val ids=store.readableDatabase.rawQuery(query,arrayOf(start.lat.toString(),end.lat.toString(),
                start.gpsLongitude().toString(),start.gpsLongitude().toString(),
                end.gpsLongitude().toString(),end.gpsLongitude().toString(),(limit+1).toString())).use {c->
                buildList {while(c.moveToNext()) add(c.getLong(0) to c.getLong(1))}
            }
            if(ids.isEmpty() || ids.size>limit)return@use null
            recoverRecordedCourse(course, originalName, ids, localPauseRoadLookup(context)) { (id, startMs) ->
                // An export can have many fewer vertices than the source has one-second sensor rows.
                // Skip the search altogether when a plausible source exceeds the migration budget.
                val oversized=store.readableDatabase.rawQuery(
                    "SELECT 1 FROM samples WHERE ride=? LIMIT 1 OFFSET 120000",arrayOf(id.toString())
                ).use {it.moveToFirst()}
                if(oversized)return@recoverRecordedCourse null
                val runs=recordedRuns(store.samples(id))
                val events=store.events(id)
                val ride=store.ride(id)?.takeIf {it.startMs == startMs && it.status == "saved"}
                    ?: return@recoverRecordedCourse null
                RecordedCourseSource(ride, runs, replayPauses(ride,events))
            }
        }
    } catch(_:SQLiteException){null}
    return recovered ?: derivedStoredCourse(context,course)
}
