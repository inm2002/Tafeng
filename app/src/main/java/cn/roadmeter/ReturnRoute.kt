package cn.roadmeter

private val directionNote = Regex(
    """左转|右转|直行|靠左|靠右|掉头|调头|环岛|向[左右]|起点|终点|\b(?:turn|left|right|straight|roundabout|start|finish)\b""",
    RegexOption.IGNORE_CASE
)

private fun CourseCue.outboundOnly(): Boolean =
    CourseManeuver.parse(name) != null || CourseManeuver.standaloneExit(name) != null ||
        directionNote.containsMatchIn(name)

/** The navigator derives turns again from the reversed geometry. A waypoint may
 * also contain free-form instructions which the standard GPX parser didn't recognise. */
internal fun BikeCourse.reversedRoute(title: String): BikeCourse = BikeCourse(
    name = title,
    segments = segments.asReversed().map { it.reversedCourseLine() },
    cues = cues.asReversed().filterNot { it.outboundOnly() },
    pauseJoins = pauseJoins.filterKeys { validPauseJoin(it) != null }.mapKeys { segments.size - it.key }
)

/** Bound to this outing and the last persisted outbound row. Recovery must
 * never append the return journey to its own navigation target. */
internal data class ReturnRoute private constructor(
    val id: Long, val startMs: Long, val count: Int, val throughMs: Long
) : TemporaryRoute {
    override val key get() = "return/$id/$startMs/$count/$throughMs"
    fun belongsTo(rideId: Long?, rideStart: Long?) = rideId == id && rideStart == startMs

    fun resolve(ride: Ride, rows: List<Sample>, events: List<RideEvent>, roads: PauseRoadLookup): ChosenCourse? {
        if (!matches(ride) || rows.getOrNull(count - 1)?.timeMs != throughMs) return null
        val samples = historyObservations(rows.subList(0, count))
        val pauses = replayPauses(ride, events.takeWhile { it.timeMs <= throughMs })
        val outbound = deriveRecordedGeometry("原路返回", samples, pauses, roads)
        // Isolated fixes cannot serve as start/finish markers or bridge a GPS dropout.
        val lines = outbound.segments.filter { it.size >= 2 }
        val course = outbound.copy(segments = lines).reversedRoute(outbound.name)
        if (!course.distanceM.isFinite() || course.distanceM < 30.0) return null
        return ChosenCourse(entry(course.name, course.distanceM), course, CourseNavigator(course), this)
    }

    private fun matches(ride: Ride) = belongsTo(ride.id, ride.startMs) && ride.status != "saved" && !ride.isSimulated

    companion object {
        fun capture(ride: Ride, rows: List<Sample>): ReturnRoute? {
            val time = rows.lastOrNull()?.timeMs ?: return null
            return ReturnRoute(ride.id, ride.startMs, rows.size, time).takeIf { it.matches(ride) && it.valid() }
        }

        fun parse(key: String): ReturnRoute? {
            val parts = key.split('/')
            if (parts.size != 5 || parts[0] != "return") return null
            return ReturnRoute(parts[1].toLongOrNull() ?: return null, parts[2].toLongOrNull() ?: return null,
                parts[3].toIntOrNull() ?: return null, parts[4].toLongOrNull() ?: return null)
                .takeIf { it.valid() && it.key == key }
        }
    }

    private fun valid() = id > 0 && startMs > 0 && count >= 2 && throughMs >= startMs
}
