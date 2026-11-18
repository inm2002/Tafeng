package cn.roadmeter

import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class WeatherQuotaTest {
    private fun empty(at: String) =
        WeatherCounters(Long.MIN_VALUE, Long.MIN_VALUE, 0, 0).at(Instant.parse(at))

    @Test fun dailyAndMonthlyLimitsAreIndependentAndFailClosedExactlyAtTheLimit() {
        val time = "2026-11-18T01:00:00Z"
        var counts = empty(time)
        repeat(4) { counts = requireNotNull(counts.reserve(5, 10)) }
        assertFalse(counts.usage(5, 10).blocked)
        assertTrue(counts.usage(5, 10).notice!!.contains("今日剩 1 次"))
        counts = requireNotNull(counts.reserve(5, 10))
        assertTrue(counts.usage(5, 10).blocked)
        assertNull(counts.reserve(5, 10))
        val nextDay = counts.at(Instant.parse("2026-11-18T16:00:00Z"))
        assertEquals(0, nextDay.dayUsed)
        assertEquals(5, nextDay.monthUsed)
        assertNull(nextDay.reserve(20, 5))
    }

    @Test fun budgetsResetAtBeijingMidnightAndTimeRollbackDoesNotResetThem() {
        val old = empty("2026-11-30T15:59:59Z").copy(dayUsed = 9, monthUsed = 29)
        assertEquals(old, old.at(Instant.parse("2026-10-30T00:00:00Z")))
        val nextMonth = old.at(Instant.parse("2026-11-30T16:00:00Z"))
        assertEquals(0, nextMonth.monthUsed)
        assertEquals(0, nextMonth.dayUsed)
        assertTrue(nextMonth.month > old.month)
    }

    @Test fun combinedWarningAndChangedBudgetsKeepExistingUsage() {
        val c = empty("2026-11-18T04:00:00Z").copy(dayUsed = 8, monthUsed = 88)
        val warning = requireNotNull(c.usage(10, 100).notice)
        assertTrue(warning.contains("今日剩 2 次"))
        assertTrue(warning.contains("本月剩 12 次"))
        assertNull(c.usage(30, 200).notice)
        assertTrue(c.usage(5, 100).blocked)
        assertFalse(c.usage(30, 200).blocked)
    }

    @Test fun riderNoticeChangesOnlyAtDailyOrMonthlyThresholds() {
        fun notice(day: Int, month: Int) = WeatherQuotaUsage(day, month, 10, 100).rideNotice
        assertNull(notice(7, 79))
        assertEquals(notice(8, 50), notice(9, 55))
        assertEquals(notice(1, 80), notice(4, 99))
        assertEquals(notice(8, 80), notice(9, 99))
        assertEquals(6, listOf(notice(8, 50), notice(2, 80), notice(8, 80), notice(10, 80),
            notice(6, 100), notice(10, 100)).filterNotNull().distinct().size)
    }
}
