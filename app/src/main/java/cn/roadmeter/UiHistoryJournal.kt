package cn.roadmeter

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*
import java.time.YearMonth
import java.time.ZoneId

@Composable internal fun ScoreShortcut(label: String, onClick: () -> Unit) {
    Row(Modifier.clip(RoadShape.control).clickable(role = Role.Button, onClick = onClick)
        .heightIn(min = 48.dp).padding(start = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.background(rc.tint, RoadShape.control).padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            RoadSymbol(RoadIcon.History, rc.green, Modifier.size(18.dp))
            Text(label, color = rc.green, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
        }
    }
}

internal enum class JournalRead { Loading, Ready, Failed }

/** Empty results are trustworthy only after a successful read. Demo rows never count as cached rides. */
internal data class JournalSnapshot(
    val rides: List<Ride> = emptyList(),
    val read: JournalRead = JournalRead.Loading
) {
    val available = read == JournalRead.Ready || rides.any { it.status == "saved" && !it.isSimulated }

    fun without(ride: Ride) = JournalSnapshot(
        rides.filterNot { it.id == ride.id && it.startMs == ride.startMs }
    )
}

@Composable internal fun HistoryScreen(
    rides: List<Ride>, open: (Long) -> Unit, onDemo: (() -> Unit)? = null, loaded: Boolean = true,
    store: Store? = null, openAll: Boolean = false, onOpenAllHandled: () -> Unit = {},
    readFailed: Boolean = false, onScores: (() -> Unit)? = null
) {
    val zone = ZoneId.systemDefault()
    val journal = remember(rides, zone) { HistoryJournal(rides, zone) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var focusSearch by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    val results = rememberLazyListState()
    val focus = LocalFocusManager.current
    fun closeSearch() {
        focus.clearFocus()
        searching = false
        focusSearch = false
        query = ""
    }
    // Home's "全部" is a one-shot navigation request. Returning from a detail preserves the list.
    LaunchedEffect(openAll) {
        if (openAll) {
            closeSearch()
            selected = "all"
            list.requestScrollToItem(0)
            onOpenAllHandled()
        }
    }
    val empty = loaded && journal.months.isEmpty()
    LaunchedEffect(empty) { if (empty && searching) closeSearch() }
    val search = searching && loaded && !empty && !openAll
    BackHandler(search) { closeSearch() }
    val month = if (search || openAll) null else journal.month(selected)
    val visible = remember(journal, search, query, month) {
        if (search) journal.search(query) else journal.entries(month)
    }
    val groups = remember(visible) { visible.groupBy { YearMonth.from(it.date) } }
    val config = LocalConfiguration.current
    val wide = !search && journal.months.isNotEmpty() && config.screenWidthDp / LocalDensity.current.fontScale >= 650 &&
        config.screenWidthDp > config.screenHeightDp
    val header: @Composable () -> Unit = {
        JournalHeader(journal.months.keys, month, onMonth = {
            selected = it?.toString() ?: "all"
            list.requestScrollToItem(0)
        }, onSearch = {
            searching = true
            focusSearch = true
            results.requestScrollToItem(0)
        }, onScores = onScores)
    }
    Row(Modifier.fillMaxSize().background(rc.bg)) {
        if (wide) Column(Modifier.fillMaxHeight().fillMaxWidth(.40f).verticalScroll(rememberScrollState())
            .padding(start = 18.dp, top = 10.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            header()
            MonthStrip(visible, month)
        }
        Column(Modifier.weight(1f)) {
            if (!wide) Box(Modifier.padding(horizontal = 18.dp, vertical = 8.dp)) {
                if (search) {
                    val requester = remember { FocusRequester() }
                    LaunchedEffect(focusSearch) {
                        if (focusSearch) {
                            requester.requestFocus()
                            focusSearch = false
                        }
                    }
                    OutlinedTextField(query, { query = it.take(100); results.requestScrollToItem(0) },
                        Modifier.fillMaxWidth().focusRequester(requester), singleLine = true, shape = RoadShape.control,
                        placeholder = { Text("按骑行名称或日期搜索", maxLines = 1) },
                        leadingIcon = { IconButton(onClick = { closeSearch() }) {
                            RoadSymbol(RoadIcon.ChevronLeft, contentDescription = "退出搜索")
                        } },
                        trailingIcon = if (query.isEmpty()) null else ({ IconButton(onClick = {
                            query = ""; results.requestScrollToItem(0)
                        }) { RoadSymbol(RoadIcon.Close, rc.muted, Modifier.size(18.dp), "清除搜索") } }),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }))
                } else header()
            }
            if (empty) EmptyJournal(onDemo, Modifier.weight(1f).fillMaxWidth())
            else LazyColumn(state = if (search) results else list, modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = if (wide) 12.dp else 0.dp, bottom = 20.dp)) {
                if (!loaded) item {
                    Label(if (readFailed) "骑行日志加载失败" else "正在读取骑行记录…")
                }
                else if (visible.isEmpty()) item {
                    Column(Modifier.padding(vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Section("没有找到匹配的骑行")
                        Label("试试骑行名称或日期，如 11/25。")
                        TextButton(onClick = { query = ""; results.requestScrollToItem(0) }) { Text("清除搜索") }
                    }
                } else {
                    if (search && query.isNotBlank()) item("search") {
                        Label("找到 ${visible.sumOf { it.rides.size }} 次骑行",
                            Modifier.padding(vertical = 6.dp).semantics { liveRegion = LiveRegionMode.Polite })
                    }
                    else if (!search && !wide) item("summary") { MonthStrip(visible, month) }
                    groups.forEach { (m, entries) ->
                        item("entries-$m") {
                            Row(Modifier.fillMaxWidth().padding(top = if (wide && m == groups.keys.first()) 4.dp else 18.dp,
                                bottom = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(if (month == null) "${m.year} 年 ${m.monthValue} 月" else "活动记录",
                                    Modifier.weight(1f).semantics { heading() }, color = rc.ink, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                                if (month == null) Label("${entries.sumOf { it.rides.size }} 次")
                            }
                        }
                        entries.forEach { day ->
                            items(day.rides, key = { it.id }, contentType = { "ride" }) { ride ->
                                FieldRideRow(ride, store, open)
                                HorizontalDivider(color = rc.line)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun JournalHeader(months: Set<YearMonth>, month: YearMonth?, onMonth: (YearMonth?) -> Unit,
                                      onSearch: () -> Unit, onScores: (() -> Unit)?) {
    var menu by remember { mutableStateOf(false) }
    val controls: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onSearch) {
                RoadSymbol(RoadIcon.Search, rc.ink, Modifier.size(22.dp), "搜索骑行")
            }
            Box {
                Row(Modifier.clip(RoadShape.control).clickable(role = Role.Button, onClickLabel = "选择月份") { menu = true }
                    .heightIn(min = 48.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(month?.toString()?.replace('-', '.') ?: "全部", color = rc.green, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    RoadSymbol(RoadIcon.ChevronDown, rc.green, Modifier.size(16.dp))
                }
                DropdownMenu(menu, { menu = false }, modifier = Modifier.heightIn(max = 320.dp)) {
                    (listOf<YearMonth?>(null) + months).forEach { option ->
                        DropdownMenuItem(text = { Text(if (option == null) "全部记录" else "${option.year} 年 ${option.monthValue} 月") },
                            modifier = Modifier.semantics { selected = option == month },
                            trailingIcon = { if (option == month) RoadSymbol(RoadIcon.Check, rc.green, Modifier.size(18.dp)) },
                            onClick = { onMonth(option); menu = false })
                    }
                }
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val remaining = maxWidth - if (onScores == null) 0.dp else 84.dp * scale
        val compact = remaining < 234.dp * scale
        val titleWidth = if (compact || months.isEmpty()) remaining else remaining - 138.dp * scale
        val titleSize = if (titleWidth < 122.dp * scale) 23.sp else 29.sp
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("骑行日志", Modifier.weight(1f).semantics { heading() }, color = rc.ink,
                    fontSize = titleSize, fontWeight = FontWeight.Bold)
                if (months.isNotEmpty() && !compact) controls()
                if (onScores != null) ScoreShortcut("成绩", onScores)
            }
            if (months.isNotEmpty() && compact) controls()
        }
    }
}

@Composable private fun EmptyJournal(onDemo: (() -> Unit)?, modifier: Modifier) {
    BoxWithConstraints(modifier.padding(horizontal = 20.dp)) {
        val sideBySide = maxWidth > maxHeight && maxWidth >= 460.dp * LocalDensity.current.fontScale
        val artWidth = if (sideBySide) minOf(maxWidth * .4f, 244.dp, (maxHeight - 32.dp).coerceAtLeast(80.dp) * 1.5f)
            else (maxHeight * .44f).coerceIn(112.dp, 236.dp)
        val art: @Composable () -> Unit = {
            Image(painterResource(R.drawable.departure_cover), contentDescription = null,
                modifier = Modifier.width(artWidth).aspectRatio(1.5f))
        }
        val message: @Composable () -> Unit = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("还没有骑行记录", color = rc.ink, fontSize = 21.sp, fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center)
                Text("保存骑行后，在这里查看路线和数据。", color = rc.muted, fontSize = 14.sp,
                    lineHeight = 21.sp, textAlign = TextAlign.Center)
                if (onDemo != null) {
                    FilledTonalButton(onClick = onDemo, shape = RoadShape.control,
                        modifier = Modifier.padding(top = 8.dp).heightIn(min = 48.dp)) {
                        Text("查看示例活动", fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.width(8.dp))
                        RoadSymbol(RoadIcon.ArrowRight, rc.green, Modifier.size(17.dp))
                    }
                    Label("示例不会计入骑行统计")
                }
            }
        }
        // Keep the whole composition visible in landscape. Large fonts can still scroll.
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(top = 16.dp, bottom = if (sideBySide) 16.dp else 40.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally) {
            if (sideBySide) Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                art()
                message()
            } else {
                art()
                message()
            }
        }
    }
}

@Composable private fun MonthStrip(days: List<HomeDay>, month: YearMonth?) {
    val totals = remember(days) { JournalTotals(days) }
    val green = rc.green
    val ink = rc.ink
    Column(Modifier.fillMaxWidth().clip(RoadShape.inset).background(rc.tint).padding(horizontal = 16.dp, vertical = 14.dp)) {
        Text(if (month == null) "累计里程" else "${month.monthValue} 月里程", color = green, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val km = totals.distanceKm?.let { decimal(it) }
            val scale = LocalDensity.current.fontScale
            val compact = maxWidth < (242 + ((km?.length ?: 0) - 5).coerceAtLeast(0) * 21).dp * scale
            val numberSize = if (compact && km != null) {
                ((maxWidth.value / scale - 26f) / (km.length * .49f)).coerceIn(21f, 45f)
            } else 45f
            val distance: @Composable () -> Unit = {
                if (km == null) Text("距离未记录", color = ink, fontWeight = FontWeight.Bold, fontSize = 20.sp)
                else Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Numeral(km, numberSize, ink)
                    Text("km", Modifier.padding(bottom = 4.dp), color = green, fontSize = 13.sp)
                }
            }
            val frequency = "${days.size} 天 · ${totals.count} 次骑行"
            if (compact) Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                distance()
                Text("$frequency  ·  ${clockText(totals.seconds)}", color = ink, fontSize = 13.sp)
            } else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { distance() }
                Column(horizontalAlignment = Alignment.End) {
                    Text(frequency, color = ink, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    Text(clockText(totals.seconds), color = green, fontSize = 13.sp)
                }
            }
        }
        if (totals.missing in 1 until totals.count) {
            Text("其中 ${totals.missing} 次未记录距离", color = green, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
        }
        if (month != null && totals.distanceKm != null) DayDistances(days, month)
    }
}

@Composable private fun DayDistances(days: List<HomeDay>, month: YearMonth) {
    val bars = remember(days, month) {
        val distances = days.associate { it.date.dayOfMonth to JournalTotals(listOf(it)) }
        (1..month.lengthOfMonth()).map { distances[it] }
    }
    val peak = bars.maxOf { it?.distanceKm ?: 0.0 }.coerceAtLeast(.001)
    val green = rc.green
    val description = remember(bars) {
        bars.mapIndexedNotNull { i, total -> total?.let {
            "${i + 1}日 " + (it.distanceKm?.let { km -> "${decimal(km, 2)} 公里" } ?: "距离未记录")
        } }.joinToString("、")
    }
    var day by remember(month) { mutableStateOf<Int?>(null) }
    Box(Modifier.fillMaxWidth().height(48.dp).semantics { contentDescription = description }
        .chartInspection(month) { at -> day = at?.let { (it * bars.size).toInt().coerceIn(bars.indices) } }) {
        Canvas(Modifier.matchParentSize().padding(top = 6.dp, bottom = 3.dp)) {
            val step = size.width / bars.size
            bars.forEachIndexed { i, value ->
                val height = (size.height * (value?.distanceKm ?: 0.0) / peak).toFloat().coerceAtLeast(2.dp.toPx())
                val color = when {
                    i == day -> fieldOrange
                    value == null -> green.copy(alpha = .22f)
                    value.distanceKm == null -> green.copy(alpha = .55f)
                    else -> green
                }
                drawRect(color, Offset((i + .18f) * step, size.height - height), Size(step * .64f, height))
            }
        }
        day?.let { i ->
            val total = bars[i]
            val lines = if (total == null) listOf("当天没有骑行")
                else listOf(total.distanceKm?.let { "${decimal(it, 2)} km" } ?: "距离未记录", "${total.count} 次 · ${clockText(total.seconds)}")
            ChartReadout((i + .5f) / bars.size, "${month.monthValue} 月 ${i + 1} 日", lines)
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val showHint = maxWidth >= 170.dp * LocalDensity.current.fontScale
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("1 日", color = green, fontSize = 11.sp)
            if (showHint) Text("按住查看每日数据", color = green, fontSize = 11.sp)
            Text("${bars.size} 日", color = green, fontSize = 11.sp)
        }
    }
}
