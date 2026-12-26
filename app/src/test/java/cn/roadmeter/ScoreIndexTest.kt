package cn.roadmeter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScoreIndexTest {
    @Test fun latestAttemptsFirstWithStableTiesThenOnlyCompletedRoutes() {
        fun course(id: String) = CourseEntry(id, id, 1500.0)
        val segments = listOf("z", "old", "b", "a", "y").map(::course)
        val routes = listOf("south", "north").map(::course)
        val summaries = mapOf(
            "old" to SegmentScoreSummary(8, 90_000L, 1_700_000_000_000L),
            "a" to SegmentScoreSummary(3, 95_000L, 1_710_000_000_000L),
            "b" to SegmentScoreSummary(1, 99_000L, 1_710_000_000_000L),
            "deleted" to SegmentScoreSummary(2, 92_000L, 1_720_000_000_000L)
        )
        val rows = rankedScoreEntries(segments, routes, summaries, setOf("north"), "  ")
        assertEquals(listOf("b", "a", "old", "north"), rows.map { it.entry.id })
    }

    @Test fun aSharedGeometryIdNeverGivesTheRoadBookSegmentResults() {
        val segment = CourseEntry("shared", "跨江大桥", 1600.0)
        val route = segment.copy(name = "跨江大桥路书")
        val best = SegmentScoreSummary(2, 178_503L, 1_710_000_000_000L)
        val summaries = mapOf(segment.id to best)
        assertEquals(
            listOf(ScoreEntry(segment, true, best), ScoreEntry(route, false, null)),
            rankedScoreEntries(listOf(segment), listOf(route), summaries, setOf(route.id), "跨江")
        )
        assertEquals(
            listOf(ScoreEntry(segment, true, best)),
            rankedScoreEntries(listOf(segment), listOf(route), summaries, emptySet(), "")
        )
    }

    @Test fun searchMatchesAllWordsAcrossNamesAndCategoriesInBothLibraries() {
        val city = CourseEntry("city", "滨江 Loop", 2500.0, "通勤")
        val hill = CourseEntry("hill", "滨江 Loop", 1400.0, "爬坡")
        val river = CourseEntry("river", "滨江东路", 850.0, "通勤")
        val route = CourseEntry("route", "滨江 Loop 北线", 5500.0, "通勤")
        val segments = listOf(hill, river, city)
        val routes = listOf(route, river)
        val best = SegmentScoreSummary(1, 99_000L, 1_710_000_000_000L)
        val results = segments.associate { it.id to best }
        val completed = routes.map { it.id }.toSet()
        val rows = rankedScoreEntries(segments, routes, results, completed, " 通勤　滨江 loop ")
        assertEquals(listOf(ScoreEntry(city, true, best), ScoreEntry(route, false, null)), rows)
        assertTrue(rankedScoreEntries(segments, routes, results, completed, "西山").isEmpty())
    }
}
