package cn.roadmeter

// Two indexed seeks using sampleOrder(ride,time). Keep unrelated tracks out of the cursor
// window, including rides of the same distance in a different city or the other direction.
private const val endpointsQuery = """
    SELECT r.id,r.start,a.lat,a.lon,b.lat,b.lon FROM rides r
    JOIN samples a ON a.rowid=(SELECT rowid FROM samples
        WHERE ride=r.id AND lat IS NOT NULL AND lon IS NOT NULL ORDER BY time,rowid LIMIT 1)
    JOIN samples b ON b.rowid=(SELECT rowid FROM samples
        WHERE ride=r.id AND lat IS NOT NULL AND lon IS NOT NULL ORDER BY time DESC,rowid DESC LIMIT 1)
    WHERE r.state='saved' AND r.isSimulated=0 AND r.distance BETWEEN ? AND ? AND r.id<>?
"""

private fun Store.matchCandidates(source: Ride, group: RideMatchGroup, checkActive: () -> Unit): List<Pair<Long, Long>> {
    val range = group.range
    val args = arrayOf(range.start.toString(), range.endInclusive.toString(), source.id.toString())
    val candidates = mutableListOf<Pair<Long, Long>>()
    checkActive()
    readableDatabase.rawQuery(endpointsQuery, args).use { c ->
        while (c.moveToNext()) {
            checkActive()
            if (group.nearEndpoints(c.getDouble(2), c.getDouble(3), c.getDouble(4), c.getDouble(5))) {
                candidates.add(c.getLong(0) to c.getLong(1))
            }
        }
    }
    return candidates.sortedWith(compareByDescending<Pair<Long, Long>> { it.second }.thenByDescending { it.first })
}

/** On-demand, IO only. Do not persist route fingerprints, add to the road book library, or
 * write inferred results to the gate-based segment tables. */
internal fun Store.matchedRidePasses(
    ride: Ride, samples: List<Sample>, checkActive: () -> Unit
): List<CoursePass> {
    checkActive()
    val group = RideMatchGroup(ride)
    if (!group.candidate(ride) || !group.add(ride, samples.asSequence(), events(ride.id), checkActive)) return emptyList()
    val matches = mutableListOf(ride)
    for ((id, start) in matchCandidates(ride, group, checkActive)) {
        checkActive()
        val other = this.ride(id)?.takeIf { it.startMs == start && group.candidate(it) } ?: continue
        // Stream only the map projection. Power, weather and other training data are loaded
        // later by the existing comparison sheet for just the two rides the user selects.
        val events = events(other.id)
        val matched = readableDatabase.rawQuery(
            "SELECT $routeSampleColumns FROM samples WHERE ride=? AND (lat IS NOT NULL OR lon IS NOT NULL) ORDER BY time,rowid",
            arrayOf(other.id.toString())
        ).use { cursor ->
            val rows = sequence { while (cursor.moveToNext()) yield(cursor.routeSample()) }
            group.add(other, rows, events, checkActive)
        }
        if (matched) matches.add(other)
    }
    if (matches.size < 2) return emptyList()
    // Deleting a ride while matching may allow SQLite to reuse its id. Check its origin
    // again before publishing the rows, just as the comparison detail does on selection.
    val passes = matches.sortedByDescending { it.startMs }.mapNotNull { saved ->
        checkActive()
        val current = this.ride(saved.id)?.takeIf { it.status == "saved" && it.startMs == saved.startMs }
            ?: return@mapNotNull null
        val result = SegmentResult("matched", "常骑路线", current.startMs, current.endMs!!, current.timerMs)
        CoursePass(current.id, rideDisplayTitle(current), result, originMs = current.startMs,
            wholeRideSeconds = current.elapsedSec)
    }
    return passes.takeIf { it.size > 1 && it.any { row -> row.ride == ride.id } }.orEmpty()
}
