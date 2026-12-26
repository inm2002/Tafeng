package cn.roadmeter

internal fun Sample.hasRoutePosition() =
    lat != null && lon != null && validWeatherCoordinates(lat, lon)

/** Batch-local state. An empty recording slot leaves the preceding observation intact.
 * A malformed position replaces it so a later resume cannot cross the damaged fix. */
internal class LiveRouteLinks(
    private val previous: () -> Pair<Long, Sample>? = { null },
    pauses: () -> List<ReplayPause>
) {
    private val stops by lazy(LazyThreadSafetyMode.NONE, pauses)
    private var last: Sample? = null
    private var lastRow = 0L

    fun append(rowId: Long, point: Sample): Long? {
        if (point.lat == null && point.lon == null) return null
        // Only the first non-empty slot can need a lookbehind. Rides start in segment 1.
        if (last == null && point.segment > 1 && point.hasRoutePosition()) {
            previous()?.let { (id, sample) ->
                lastRow = id
                last = sample
            }
        }
        val left = last
        val from = lastRow
        last = point
        lastRow = rowId
        if (left == null || left.segment == point.segment || !left.hasRoutePosition() || !point.hasRoutePosition()) return null
        return if (shouldLinkPause(left, point, stops)) from else null
    }
}
