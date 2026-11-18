package cn.roadmeter

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

internal data class HomeDay(val date: LocalDate, val rides: List<Ride>) {
    val distanceM = rides.sumOf { it.distanceM.takeIf { n -> n.isFinite() && n >= 0 } ?: 0.0 }
    val activeMs = rides.sumOf { it.timerMs.coerceAtLeast(0) }
}

internal data class HomePeriod(
    val start: LocalDate, val endExclusive: LocalDate, val days: List<HomeDay>,
    val distanceM: Double, val activeMs: Long, val count: Int, val activeDays: Int,
    val energyKcal: Double?, val energyRideCount: Int
)

/** An activity belongs to its local start date, including rides crossing midnight. */
internal fun homeDays(rides: List<Ride>, zone: ZoneId): Map<LocalDate, HomeDay> =
    rides.asSequence().filter { it.status == "saved" && !it.isSimulated }
        .groupBy { Instant.ofEpochMilli(it.startMs).atZone(zone).toLocalDate() }
        .mapValues { (date, entries) -> HomeDay(date, entries.sortedByDescending { it.startMs }) }

internal fun homePeriod(
    days: Map<LocalDate, HomeDay>, start: LocalDate, endExclusive: LocalDate,
    energyKcal: Map<Long, Double> = emptyMap()
): HomePeriod {
    require(endExclusive >= start)
    val selected = generateSequence(start) { it.plusDays(1) }.takeWhile { it < endExclusive }
        .map { days[it] ?: HomeDay(it, emptyList()) }.toList()
    val rides = selected.flatMap { it.rides }
    val energies = rides.mapNotNull { energyKcal[it.id]?.takeIf { value -> value.isFinite() && value >= 0 } }
    return HomePeriod(start, endExclusive, selected, selected.sumOf { it.distanceM }, selected.sumOf { it.activeMs },
        rides.size, selected.count { it.rides.isNotEmpty() }, energies.takeIf { it.isNotEmpty() }?.sum(), energies.size)
}

internal fun homeWeek(days: Map<LocalDate, HomeDay>, today: LocalDate, energyKcal: Map<Long, Double> = emptyMap()): HomePeriod {
    val monday = today.minusDays((today.dayOfWeek.value - DayOfWeek.MONDAY.value).toLong())
    return homePeriod(days, monday, monday.plusWeeks(1), energyKcal)
}

/** Monday-first rows; a month uses exactly 4, 5 or 6 rows, including its trailing blanks. */
internal fun homeMonthCells(month: YearMonth): List<LocalDate?> {
    val leading = month.atDay(1).dayOfWeek.value - 1
    val size = ((leading + month.lengthOfMonth() + 6) / 7) * 7
    return List(size) { index -> (index - leading + 1).takeIf { it in 1..month.lengthOfMonth() }?.let(month::atDay) }
}

internal fun homeWindFrom(degrees: Double?): String? {
    if (degrees == null || !degrees.isFinite() || degrees !in 0.0..360.0) return null
    val directions = listOf("北风", "东北风", "东风", "东南风", "南风", "西南风", "西风", "西北风")
    return directions[((degrees + 22.5) / 45).toInt() % 8]
}
