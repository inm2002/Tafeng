package cn.roadmeter

import java.util.UUID

/** Keep the identity seen in History. Distinguish unnamed outings on the same day. */
internal fun Ride.recordedRouteTitle() =
    title?.trim()?.takeIf { it.isNotEmpty() } ?: rideDisplayTitle(this) + " · " + dateText(startMs, "M月d日 HH:mm")

/** Diagnostics use a UUID. The database reference stays in local preferences only. */
internal sealed interface TemporaryRoute {
    val key: String
    fun entry(title: String, distance: Double) =
        CourseEntry(UUID.nameUUIDFromBytes(key.toByteArray()).toString(), title, distance)
}

/** A temporary navigation source. SQLite can reuse a row ID after deletion. */
internal data class RecordedRoute private constructor(val id: Long, val startMs: Long) : TemporaryRoute {
    override val key get() = "history/$id/$startMs"

    /** Initial selection reuses the open report's geometry. Recovery rebuilds it from the same activity. */
    fun resolve(read: (Long) -> Ride?, geometry: (Ride) -> BikeCourse): ChosenCourse? {
        val ride = read(id)?.takeIf { from(it) == this } ?: return null
        val raw = geometry(ride)
        // An isolated fix before or after a GPS gap is not a start or finish line.
        val course = if (raw.segments.all { it.size > 1 }) raw
            else raw.copy(segments = raw.segments.filter { it.size > 1 })
        val distance = course.distanceM
        if (!distance.isFinite() || distance <= 0) return null
        val navigator = CourseNavigator(course)
        // A long index build can outlive an edit or deletion initiated from another screen.
        val latest = read(id)?.takeIf { from(it) == this } ?: return null
        val title = latest.recordedRouteTitle()
        return ChosenCourse(entry(title, distance), if (title == course.name) course else course.copy(name = title), navigator, this)
    }

    companion object {
        fun from(ride: Ride?): RecordedRoute? = ride?.takeIf {
            it.id > 0 && it.startMs > 0 && it.status == "saved" && !it.isSimulated
        }?.let { RecordedRoute(it.id, it.startMs) }

        fun parse(key: String): RecordedRoute? {
            val parts = key.split('/')
            if (parts.size != 3 || parts[0] != "history") return null
            val id = parts[1].toLongOrNull() ?: return null
            val start = parts[2].toLongOrNull() ?: return null
            return RecordedRoute(id, start).takeIf { id > 0 && start > 0 && it.key == key }
        }
    }
}

/** A replacement confirmation only applies to the exact selection shown to the rider. */
internal data class RepeatRequest(val previous: ChosenCourse?, val confirmed: Boolean) {
    fun canApply(current: ChosenCourse?) = confirmed && previous === current

    companion object {
        fun forRoute(source: RecordedRoute, current: ChosenCourse?) =
            RepeatRequest(current, current == null || current.recorded == source)
    }
}
