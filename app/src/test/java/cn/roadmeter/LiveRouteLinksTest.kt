package cn.roadmeter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LiveRouteLinksTest {
    private fun fix(ms: Long, segment: Int) = Sample(
        ms, ms / 1000, 125.0, 0.0, null, null, null, null, null,
        31.2, 121.45 + segment * .00001, segment, fixObservedMs = ms, horizontalAccuracyM = 4.0
    )

    private val stops = replayPauses(0L, listOf(
        RideEvent(3_200, false, "manual"), RideEvent(20_000, true),
        RideEvent(23_200, false, "auto"), RideEvent(40_000, true)
    ))

    @Test fun ordinaryRowsAndEmptySlotsDoNotRequestMoreData() {
        val batch = LiveRouteLinks({ error("unnecessary lookbehind") }) { error("unnecessary event read") }
        repeat(1200) { assertNull(batch.append(it + 1L, fix(it * 1000L, 1))) }
        val empty = LiveRouteLinks({ error("no fix") }) { error("no boundary") }
        assertNull(empty.append(1201L, fix(1_200_000, 2).copy(lat = null, lon = null)))
    }

    @Test fun bothTypesOfStopUseTheExactLastFixAndShareOneEventRead() {
        var reads = 0
        val batch = LiveRouteLinks { reads++; stops }
        assertNull(batch.append(71, fix(2_000, 1)))
        assertNull(batch.append(72, fix(3_000, 1)))
        assertNull(batch.append(73, fix(20_100, 2).copy(lat = null, lon = null)))
        assertEquals(72L, batch.append(74, fix(21_000, 2)))
        assertNull(batch.append(75, fix(23_000, 2)))
        assertEquals(75L, batch.append(76, fix(41_000, 3)))
        assertEquals(1, reads)
    }

    @Test fun firstValidPointAfterPaginationCanLookPastEmptySlots() {
        var reads = 0
        val previous = 4_000_001_200L
        val batch = LiveRouteLinks({ reads++; previous to fix(3_000, 1) }) { stops }
        assertNull(batch.append(previous + 2, fix(20_100, 2).copy(lat = null, lon = null)))
        assertEquals(previous, batch.append(previous + 3, fix(21_000, 2)))
        assertNull(batch.append(previous + 4, fix(22_000, 2)))
        assertEquals(1, reads)
    }

    @Test fun invalidPointsBreakLinksOnEitherSideOfThePageBoundary() {
        val left = fix(3_000, 1)
        val right = fix(21_000, 2)
        for (bad in listOf(left.copy(lon = null), left.copy(lat = 91.0), left.copy(lon = Double.NaN))) {
            val batch = LiveRouteLinks { error("invalid boundary") }
            assertNull(batch.append(1, left))
            assertNull(batch.append(2, bad))
            assertNull(batch.append(3, right))
            val page = LiveRouteLinks({ 2L to bad }) { error("invalid predecessor") }
            assertNull(page.append(3, right))
        }
    }

    @Test fun noLinksAcrossMissingEventsOrRelocation() {
        val previous = { 1L to fix(3_000, 1) }
        assertNull(LiveRouteLinks(previous) { emptyList() }.append(2, fix(21_000, 2)))
        assertNull(LiveRouteLinks(previous) { stops }.append(2, fix(21_000, 2).copy(lat = 31.3)))
    }
}
