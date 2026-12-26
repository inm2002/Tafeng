package cn.roadmeter

internal data class SegmentScoreSummary(val count: Int, val bestMs: Long, val lastStart: Long)

/** Match CourseStandings eligibility and elapsed time without loading individual passes. */
internal fun Store.segmentScoreIndex(): Map<String, SegmentScoreSummary> {
    val sql = """SELECT s.course, COUNT(*), MIN(s.end - s.start), MAX(s.start)
        FROM segment_results s JOIN rides r ON r.id = s.ride
        WHERE r.state = 'saved' AND r.isSimulated = 0 AND s.course IS NOT NULL
            AND s.interruption IS NULL AND s.end > s.start
        GROUP BY s.course"""
    return readableDatabase.rawQuery(sql, null).use { cursor ->
        buildMap {
            while (cursor.moveToNext()) {
                put(cursor.getString(0), SegmentScoreSummary(cursor.getInt(1), cursor.getLong(2), cursor.getLong(3)))
            }
        }
    }
}

internal data class ScoreEntry(val entry: CourseEntry, val segment: Boolean, val summary: SegmentScoreSummary?)

internal fun rankedScoreEntries(
    segments: List<CourseEntry>,
    routes: List<CourseEntry>,
    summaries: Map<String, SegmentScoreSummary>,
    completedRoutes: Set<String>,
    query: String
): List<ScoreEntry> {
    val ranked = filterLibraryEntries(segments, query, category = null).mapNotNull { entry ->
        summaries[entry.id]?.let { ScoreEntry(entry, segment = true, summary = it) }
    }
    return buildList {
        addAll(ranked.sortedByDescending { it.summary?.lastStart })
        // Identical road book and segment IDs do not imply identical completion rules.
        filterLibraryEntries(routes, query, category = null).forEach {
            if (it.id in completedRoutes) add(ScoreEntry(it, segment = false, summary = null))
        }
    }
}
