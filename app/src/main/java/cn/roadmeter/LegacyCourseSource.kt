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

/** Only run when explicitly opening an older unlabelled multi-line route. Endpoints merely shortlist rides. */
internal fun legacyCourseGeometry(context:Context,course:BikeCourse):BikeCourse {
    if(course.segments.size<2 || course.cues.isNotEmpty())return derivedStoredCourse(context,course)
    val start=course.segments.first().first()
    val end=course.segments.last().last()
    val limit=8
    val source=try {
        Store(context).use {store ->
            // The (ride,time) index allows these two per-ride endpoint probes without reading its full track.
            val query="""SELECT r.id FROM rides r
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
                buildList {while(c.moveToNext()) add(c.getLong(0))}
            }
            if(ids.size>limit)return@use null
            var unique:Pair<List<Sample>,List<ReplayPause>>?=null
            for(id in ids) {
                // An export can have many fewer vertices than the source has one-second sensor rows.
                // Skip the search altogether when a plausible source exceeds the migration budget.
                val oversized=store.readableDatabase.rawQuery(
                    "SELECT 1 FROM samples WHERE ride=? LIMIT 1 OFFSET 120000",arrayOf(id.toString())
                ).use {it.moveToFirst()}
                if(oversized)return@use null
                val samples=store.samples(id)
                if(!sameRecordedGeometry(course.segments,routeSegments(samples)))continue
                if(unique!=null)return@use null
                val ride=store.ride(id) ?: continue
                unique=samples to replayPauses(ride,store.events(id))
            }
            unique
        }
    } catch(_:SQLiteException){null}
    return if(source!=null)derivedRecordedCourse(context,course.name,source.first,source.second)
        else derivedStoredCourse(context,course)
}
