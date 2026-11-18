package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

class HomeSummaryTest {
    private fun ride(id: Long, at: String, distance: Double = 1000.0, state: String = "saved", activeMs: Long = 65_500) =
        Ride(id, Instant.parse(at).toEpochMilli(), Instant.parse(at).toEpochMilli()+activeMs,
            activeMs/1000,activeMs/1000,distance,0.0,null,null,null,null,null,state,activeMs)

    @Test fun localDatesUseThePhoneZoneAndOnlyCompletedActivities() {
        val rides=listOf(ride(1,"2026-11-14T16:05:00Z"),ride(2,"2026-11-14T15:59:00Z"),
            ride(3,"2026-11-14T16:10:00Z",state="recording"))
        val days=homeDays(rides,ZoneId.of("Asia/Shanghai"))
        assertEquals(listOf(1L),days.getValue(LocalDate.of(2026,11,15)).rides.map { it.id })
        assertEquals(listOf(2L),days.getValue(LocalDate.of(2026,11,14)).rides.map { it.id })
        assertEquals(2,homeDays(rides,ZoneId.of("UTC")).getValue(LocalDate.of(2026,11,14)).rides.size)
    }

    @Test fun weekStartsMondayAcrossDstAndDoesNotRoundAwayActiveMilliseconds() {
        val today=LocalDate.of(2026,11,1)
        val rows=listOf(ride(1,"2026-10-26T04:01:00Z"),ride(2,"2026-11-02T04:59:00Z"),
            ride(3,"2026-11-02T05:00:00Z"))
        val period=homeWeek(homeDays(rows,ZoneId.of("America/New_York")),today)
        assertEquals(LocalDate.of(2026,10,26),period.start)
        assertEquals(LocalDate.of(2026,11,2),period.endExclusive)
        assertEquals(2,period.count)
        assertEquals(131_000L,period.activeMs)
        assertEquals(7,period.days.size)
    }

    @Test fun monthGridHandlesLeapYearsAndMondayAlignment() {
        val feb=homeMonthCells(YearMonth.of(2024,2))
        assertEquals(35,feb.size)
        assertTrue(feb.take(3).all { it == null })
        assertEquals(LocalDate.of(2024,2,29),feb.filterNotNull().last())
        val four=homeMonthCells(YearMonth.of(2021,2))
        assertEquals(28,four.size)
        assertEquals(LocalDate.of(2021,2,1),four.first())
        assertEquals(42,homeMonthCells(YearMonth.of(2026,11)).size)
    }

    @Test fun energyKeepsPartialCoverageExplicitAndNeverInventsMissingCalories() {
        val day=LocalDate.of(2026,11,15)
        val rows=listOf(ride(1,"2026-11-15T01:00:00Z"),ride(2,"2026-11-15T02:00:00Z"),
            ride(3,"2026-11-15T03:00:00Z",distance=Double.NaN))
        val days=homeDays(rows,ZoneId.of("UTC"))
        assertNull(homeWeek(days,day).energyKcal)
        val period=homeWeek(days,day,mapOf(1L to 120.5,2L to Double.NaN,99L to 900.0))
        assertEquals(120.5,period.energyKcal!!,0.0)
        assertEquals(1,period.energyRideCount)
        assertEquals(3,period.count)
        assertEquals(2000.0,period.distanceM,0.0)
        assertNull(homeWeek(emptyMap(),day).energyKcal)
        assertEquals("北风",homeWindFrom(360.0))
        assertEquals("东北风",homeWindFrom(45.0))
        assertNull(homeWindFrom(Double.NaN))
    }
}
