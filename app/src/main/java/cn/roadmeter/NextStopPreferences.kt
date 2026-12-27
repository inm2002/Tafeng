package cn.roadmeter

import android.content.SharedPreferences
import org.json.JSONObject

/** Recovered recordings may resume their own stop, including its one-shot acknowledgement.
 * Drafts belong only to the open preparation session. No reminder is written to the GPX. */
private const val key = "nextStop"

internal fun SharedPreferences.writeNextStop(rideId: Long?, stop: NextStop?) {
    if (rideId == null || stop == null) {
        if (contains(key)) edit().remove(key).apply()
        return
    }
    val value = JSONObject()
        .put("ride", rideId).put("route", stop.routeKey).put("length", stop.lengthM)
        .put("at", stop.atM).put("segment", stop.segment).put("name", stop.name)
        .put("offset", stop.offsetM).put("announced", stop.announced)
    edit().putString(key, value.toString()).apply()
}

internal fun SharedPreferences.recoveredNextStop(rideId: Long, course: ChosenCourse): NextStop? {
    val value = getString(key, null) ?: return null
    return try {
        val fields = JSONObject(value)
        if (fields.getLong("ride") != rideId) return null
        NextStop(fields.getString("route"), fields.getDouble("length"), fields.getDouble("at"),
            fields.getInt("segment"), fields.getString("name"),
            if (fields.has("offset")) fields.getDouble("offset") else null, fields.getBoolean("announced"))
            .takeIf { it.validFor(course.key, course.course) }
    } catch (_: org.json.JSONException) { null }
}
