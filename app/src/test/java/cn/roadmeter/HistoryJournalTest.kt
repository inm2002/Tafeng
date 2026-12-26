package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

class HistoryJournalTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private fun ride(id: Long, instant: String, title: String? = null): Ride {
        val ms = Instant.parse(instant).toEpochMilli()
        return Ride(id, ms, ms + 90_500, 90, 90, 1200.0, 0.0, null, null, null, null, null,
            "saved", exactActiveMs = 90_500, title = title)
    }
    private val january = ride(1, "2026-12-31T16:01:00Z", "湖畔 Tempo")
    private val december = ride(2, "2026-12-31T15:59:00Z", "湖畔晨骑")
    private val sameDay = ride(3, "2026-12-31T01:30:00Z", "城市通勤")
    private val journal = HistoryJournal(listOf(sameDay, january, december,
        january.copy(id = 4, isSimulated = true), january.copy(id = 5, status = "paused")), zone)
    private fun List<HomeDay>.ids() = flatMap { day -> day.rides.map { it.id } }

    @Test fun allFromHomeAndMonthlyViewsUseLocalStartAndSortNewestFirst() {
        assertEquals(listOf(1L, 2L, 3L), journal.entries(journal.month("all")).ids())
        assertEquals(YearMonth.of(2027, 1), journal.month(null))
        assertEquals(listOf(2L, 3L), journal.entries(journal.month("2026-12")).ids())
        assertEquals(journal.month(null), journal.month("2026-07"))
        val empty = HistoryJournal(emptyList(), zone)
        assertNull(empty.month("2026-12"))
        assertTrue(empty.entries(null).isEmpty())
    }

    @Test fun searchSpansMonthsFiltersWithinDaysAndRecalculatesTotals() {
        assertEquals(listOf(1L, 2L), journal.search("湖畔").ids())
        assertEquals(listOf(1L), journal.search("  tempo   2027/1/1 ").ids())
        assertEquals(listOf(2L), journal.search("湖畔 12月31日").ids())
        assertEquals(listOf(2L, 3L), journal.search("2026-12").ids())
        assertEquals(listOf(1L), journal.search("01/01").ids())
        assertEquals(listOf(1L, 2L, 3L), journal.search("   ").ids())
        assertTrue(journal.search("2/31").isEmpty())
        val totals = JournalTotals(journal.search("湖畔"))
        assertEquals(2, totals.count)
        assertEquals(181L, totals.seconds)
        assertEquals(2.4, totals.distanceKm!!, .0001)
    }

    @Test fun defaultRideNamesAreSearchableAndDatesUseWholeFields() {
        val unnamed = december.copy(title = null)
        val other = ride(6, "2026-11-22T00:00:00Z", "郊外")
        val entries = HistoryJournal(listOf(unnamed, other), zone)
        assertEquals(listOf(2L), entries.search(rideDisplayTitle(unnamed)).ids())
        assertTrue(entries.search("1/2").isEmpty())
        assertTrue(entries.search("11/2").isEmpty())
        assertEquals(listOf(6L), entries.search("11.22").ids())
    }

    @Test fun distinguishMissingDistanceFromAnObservedZeroAndPartialCoverage() {
        val noFix = december.copy(distanceM = 0.0)
        fun totals(vararg rides: Ride) = JournalTotals(HistoryJournal(rides.toList(), zone).entries(null))
        assertNull(totals(noFix).distanceKm)
        assertEquals(0.0, totals(noFix.copy(maxSpeedKmh = 0.0)).distanceKm!!, 0.0)
        val mixed = totals(noFix, sameDay)
        assertEquals(1, mixed.missing)
        assertEquals(2, mixed.count)
        assertEquals(1.2, mixed.distanceKm!!, .0001)
    }
}
