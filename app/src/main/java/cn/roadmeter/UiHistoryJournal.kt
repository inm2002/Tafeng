package cn.roadmeter

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val weekdayFormat = DateTimeFormatter.ofPattern("EEE", Locale.CHINA)

@Composable internal fun HistoryScreen(rides: List<Ride>, open: (Long) -> Unit, onDemo: (() -> Unit)? = null, loaded: Boolean = true) {
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val days = remember(rides, zone) { homeDays(rides, zone).toSortedMap(reverseOrder()) }
    val months = remember(days) { days.values.groupBy { YearMonth.from(it.date) } }
    val weeks = remember(days, today) {
        val first = today.minusDays(today.dayOfWeek.value - 1L).minusWeeks(7)
        List(8) { week -> (0L..6L).sumOf { days[first.plusDays(week * 7L + it)]?.distanceM ?: 0.0 } }
    }
    val distance = remember(days) { days.values.sumOf { it.distanceM } }
    val seconds = remember(days) { days.values.sumOf { it.activeMs } / 1000 }
    val count = remember(days) { days.values.sumOf { it.rides.size } }

    val config = LocalConfiguration.current
    val wide = loaded && days.isNotEmpty() && config.screenWidthDp > config.screenHeightDp &&
        config.screenWidthDp / LocalDensity.current.fontScale >= 650f
    Row(Modifier.fillMaxSize().background(rc.surface)) {
        if (wide) Column(Modifier.fillMaxHeight().fillMaxWidth(.30f).padding(20.dp)) {
            Head("骑行日志")
            JournalTotals(distance, count, seconds, weeks, true)
        }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 18.dp)) {
            if (!wide) item("heading") { Head("骑行日志") }
            if (!loaded) item("loading") { Label("正在读取骑行记录…", Modifier.padding(vertical = 28.dp)) }
            else if (days.isEmpty()) item("empty") {
                Column(Modifier.fillMaxWidth().padding(vertical = 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    HorizontalDivider(color = rc.ink)
                    Text("还没有骑行记录", Modifier.padding(top = 12.dp), color = rc.ink, fontSize = 20.sp)
                    Label("保存骑行后，可以在这里按日期回看。")
                    if (onDemo != null) TextButton(onClick = onDemo) { Text("查看示例活动") }
                }
            } else {
                if (!wide) item("totals") { JournalTotals(distance, count, seconds, weeks, false) }
                months.forEach { (month, monthDays) ->
                    item("month-$month", contentType = "month") {
                        HorizontalDivider(color = rc.ink, thickness = 1.dp)
                        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("${month.year} 年 ${month.monthValue} 月", Modifier.weight(1f),
                                color = rc.green, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                            Text("${decimal(monthDays.sumOf { it.distanceM } / 1000)} km", color = rc.muted, fontSize = 13.sp)
                        }
                        HorizontalDivider(color = rc.line)
                    }
                    monthDays.forEach { day ->
                        itemsIndexed(day.rides, key = { _, ride -> ride.id }, contentType = { _, _ -> "entry" }) { index, ride ->
                            JournalEntry(day.date, index == 0, ride, open)
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun JournalTotals(distance: Double, count: Int, seconds: Long, weeks: List<Double>, wide: Boolean) {
    val values: @Composable () -> Unit = {
        Column {
            Label("累计里程")
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(decimal(distance / 1000), Modifier.weight(1f, fill = false), color = rc.ink,
                    fontFamily = RaceFont, fontSize = 49.sp, lineHeight = 54.sp)
                Text("km", Modifier.padding(bottom = 6.dp), color = rc.muted, fontSize = 14.sp)
            }
            Text("${count} 次骑行  ·  累计 ${clockText(seconds)}", color = rc.muted, fontSize = 12.sp)
        }
    }
    val chart: @Composable () -> Unit = {
        Column(Modifier.width(84.dp), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            WeeklyBars(weeks)
            Text("近 8 周里程", color = rc.muted, fontSize = 11.sp)
        }
    }
    if (wide) Column(Modifier.padding(top = 20.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        values()
        chart()
    } else Row(Modifier.fillMaxWidth().padding(vertical = 16.dp), verticalAlignment = Alignment.Bottom) {
        Box(Modifier.weight(1f)) { values() }
        chart()
    }
}

@Composable private fun WeeklyBars(weeks: List<Double>) {
    val regular = rc.green
    val floor = rc.line
    val peak = weeks.max().coerceAtLeast(1.0)
    val description = remember(weeks) { "近八周每周里程，从早到晚：" + weeks.joinToString("、") { decimal(it / 1000) } + " 公里" }
    Canvas(Modifier.fillMaxWidth().height(35.dp).semantics { contentDescription = description }) {
        val pitch = size.width / weeks.size
        weeks.forEachIndexed { index, meters ->
            val height = (size.height * meters / peak).toFloat().coerceAtLeast(2.dp.toPx())
            drawRect(if (meters <= 0) floor else if (index == weeks.lastIndex) ember else regular,
                Offset(index * pitch, size.height - height), Size(pitch * .65f, height))
        }
    }
}

@Composable private fun JournalEntry(day: LocalDate, first: Boolean, ride: Ride, open: (Long) -> Unit) {
    val dayName = day.format(weekdayFormat)
    val title = if (ride.title.isNullOrBlank()) rideDisplayTitle(ride).removePrefix(dayName) else rideDisplayTitle(ride)
    Column {
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "查看${day.monthValue}月${day.dayOfMonth}日骑行") { open(ride.id) }
            .heightIn(min = 68.dp).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.width(40.dp)) {
                if (first) {
                    Numeral(day.dayOfMonth.toString().padStart(2, '0'), 25f, rc.ink)
                    Caption(dayName, 11, rc.muted)
                }
            }
            Column(Modifier.weight(1f).padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, color = rc.ink, fontSize = 16.sp, fontWeight = FontWeight.Medium,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(dateText(ride.startMs, "HH:mm") + (ride.avgPower?.let { "  ·  ${decimal(it, 0)} W" } ?: ""),
                    color = rc.muted, fontSize = 12.sp)
            }
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(1.dp)) {
                val km = ride.recordedDistanceKm
                if (km != null) Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Numeral(decimal(km, 2), 27f, rc.ink)
                    Caption("km", 11, rc.muted, Modifier.padding(bottom = 3.dp))
                } else Caption("距离未记录", 12, rc.muted)
                Caption(clockText(ride.timerMs / 1000), 12, rc.muted)
            }
        }
        HorizontalDivider(color = rc.line, modifier = Modifier.padding(start = 40.dp))
    }
}
