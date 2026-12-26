package cn.roadmeter

import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/** The same local start date and real, saved rides as the home calendar. */
internal class HistoryJournal(rides: List<Ride>, zone: ZoneId) {
    private val days = homeDays(rides, zone).values.sortedByDescending { it.date }
    val months = days.groupBy { YearMonth.from(it.date) }
    // No date formatting during subsequent keystrokes, and no search index for readers who never search.
    private val titles by lazy {
        days.asSequence().flatMap { it.rides.asSequence() }.associate { it.id to rideDisplayTitle(it) }
    }

    fun month(selection: String?): YearMonth? = if (selection == "all") null
        else months.keys.firstOrNull { it.toString() == selection } ?: months.keys.firstOrNull()

    fun entries(month: YearMonth?): List<HomeDay> = if (month == null) days else months[month].orEmpty()

    /** An explicit search spans the entire journal without replacing the previous month selection. */
    fun search(query: String): List<HomeDay> {
        if (query.isBlank()) return days
        val terms = query.trim().split(Regex("\\s+")).map(::JournalTerm)
        return days.mapNotNull { day ->
            val names = terms.filterNot { it.matches(day.date) }
            if (names.isEmpty()) return@mapNotNull day
            val matches = day.rides.filter { ride ->
                val title = titles.getValue(ride.id)
                names.all { title.contains(it.value, ignoreCase = true) }
            }
            if (matches.isEmpty()) null else HomeDay(day.date, matches)
        }
    }
}

private class JournalTerm(val value: String) {
    private val parts = value.trimEnd('日', '号', '月', '年').split('-', '/', '.', '年', '月').map { it.toIntOrNull() }
    fun matches(date: LocalDate): Boolean = when (parts.size) {
        1 -> if (value.endsWith('月')) parts[0] == date.monthValue else parts[0] == date.year
        2 -> if (value.length > 4 && value[4] in "-/.年") parts[0] == date.year && parts[1] == date.monthValue
            else parts[0] == date.monthValue && parts[1] == date.dayOfMonth
        3 -> parts[0] == date.year && parts[1] == date.monthValue && parts[2] == date.dayOfMonth
        else -> false
    }
}

/** Count rides without speed fixes, but never display an unmeasured distance as a recorded zero. */
internal class JournalTotals(days: List<HomeDay>) {
    val count = days.sumOf { it.rides.size }
    val seconds = days.sumOf { it.activeMs } / 1000
    val missing = days.sumOf { day -> day.rides.count { it.recordedDistanceKm?.isFinite() != true } }
    val distanceKm = if (missing == count) null else days.sumOf { it.distanceM } / 1000
}
