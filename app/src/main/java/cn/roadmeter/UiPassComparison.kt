package cn.roadmeter

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun ComparePasses(store: Store, standings: CourseStandings,
    initialRide: Long? = null, dismiss: () -> Unit) {
    val rows = standings.ranked
    val initial = remember(rows, initialRide) { standings.comparison(initialRide) } ?: return
    var first by rememberSaveable(rows, initialRide) { mutableIntStateOf(rows.indexOf(initial.first)) }
    var second by rememberSaveable(rows, initialRide) { mutableIntStateOf(rows.indexOf(initial.second)) }
    var picking by rememberSaveable(rows, initialRide) { mutableIntStateOf(0) }
    val a = rows.getOrNull(first) ?: return
    val b = rows.getOrNull(second) ?: return
    val title = if (initialRide == null) "对比成绩" else "同路线对比"
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val close: () -> Unit = {
        if (picking == 0) dismiss() else {
            picking = 0
            // Some platform back gestures hide the modal before onDismissRequest is sent.
            if (!state.isVisible) scope.launch { state.show() }
        }
    }
    ModalBottomSheet(onDismissRequest = close, containerColor = rc.bg, shape = RoadShape.sheet, sheetState = state) {
        BackHandler(enabled = picking != 0, onBack = close)
        // Constrain the content, never the modal window itself. Keep one anchor through
        // loading and selection changes. In landscape the remaining space scrolls.
        val limit = 584.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        Column(Modifier.fillMaxWidth().heightIn(max = limit).fillMaxHeight(.94f)) {
            Row(Modifier.padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (picking == 0) title else if (picking == 1) "选择成绩" else "选择参照",
                    Modifier.weight(1f), color = rc.ink, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                IconButton(onClick = close) {
                    if (picking == 0) RoadSymbol(RoadIcon.Close, contentDescription = "关闭")
                    else RoadSymbol(RoadIcon.ChevronUp, contentDescription = "收起选择")
                }
            }
            val list = key(picking) { rememberLazyListState() }
            LazyColumn(Modifier.weight(1f), state = list,
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 20.dp, top = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PassSelector(standings, a, initialRide, true, picking == 1) { picking = if (picking == 1) 0 else 1 }
                        PassSelector(standings, b, initialRide, false, picking == 2) { picking = if (picking == 2) 0 else 2 }
                    }
                }
                if (picking != 0) {
                    val excluded = if (picking == 1) b else a
                    items(rows.filterNot { it == excluded }) { row ->
                        CourseScoreRow(row, standings.best?.durationMs, "选择这趟") {
                            if (picking == 1) first = rows.indexOf(row) else second = rows.indexOf(row)
                            picking = 0
                        }
                    }
                } else item {
                    Panel {
                        val baseline = when {
                            b == standings.best -> "个人最佳"
                            b == standings.reference && a == standings.latest -> "此前最佳"
                            b.ride == initialRide -> "本次骑行"
                            else -> dateText(b.result.start, "M月d日 HH:mm")
                        }
                        PassDetails(store, a, b, baseline)
                    }
                }
            }
        }
    }
}

@Composable private fun RowScope.PassSelector(
    standings: CourseStandings, row: CoursePass, initialRide: Long?, left: Boolean, picking: Boolean, onClick: () -> Unit
) {
    val label = when {
        row.ride == initialRide -> "本次骑行"
        row == standings.best -> "个人最佳"
        row == standings.latest -> "最近成绩"
        row == standings.reference && standings.best == standings.latest -> "此前最佳"
        else -> if (left) "所选成绩" else "参照成绩"
    }
    val color = if (left) rc.green else rc.accent
    val selectable = standings.ranked.size > 2
    val action = if (picking) "收起选择" else if (left) "选择成绩" else "选择参照"
    Surface(shape = RoadShape.card, color = if (left) rc.tint else rc.surface, modifier = Modifier.weight(1f),
        border = if (picking) BorderStroke(1.dp, color) else null) {
        val select = if (selectable) Modifier.clickable(role = Role.Button, onClickLabel = action, onClick = onClick) else Modifier
        Column(select.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.size(7.dp).background(color, CircleShape))
                Spacer(Modifier.width(6.dp))
                if (row == standings.best) {
                    RoadSymbol(RoadIcon.Trophy, rc.award, Modifier.size(17.dp),
                        contentDescription = if (row.ride == initialRide) "个人最佳" else null)
                    Spacer(Modifier.width(5.dp))
                }
                Text(label, Modifier.weight(1f), fontSize = 14.sp, color = rc.ink, fontWeight = FontWeight.SemiBold)
                if (selectable) RoadSymbol(if (picking) RoadIcon.ChevronUp else RoadIcon.ChevronDown,
                    rc.muted, Modifier.size(16.dp))
            }
            Spacer(Modifier.height(6.dp))
            Caption(dateText(row.result.start, "yy/MM/dd HH:mm"), 13, rc.muted)
            row.number?.let { Caption("第 $it 趟", 12, rc.muted) }
        }
    }
}

@Composable private fun PassDetails(store: Store, a: CoursePass, b: CoursePass, baseline: String) = key(a,b) {
    var error by remember { mutableStateOf(false) }
    val metrics by produceState<PassComparison?>(null,store,a,b) {
        try {
            value = withContext(Dispatchers.IO) { store.comparePasses(a, b) }
            error = value == null
        } catch (_: android.database.SQLException) { error=true }
    }
    val data = metrics
    PassGapChart(data?.curve, a, b, baseline)
    if (data == null) Label(if(error) "骑行数据不可用" else "正在读取骑行数据…")
    else {
        val (left,right)=data
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            HorizontalDivider(Modifier.weight(1f), color = rc.line)
            Caption(if (a.wholeRideSeconds != null) "全程数据" else "本段数据", 12, rc.muted)
            HorizontalDivider(Modifier.weight(1f), color = rc.line)
        }
        if (left.timerMs != a.durationMs || right.timerMs != b.durationMs)
            PassMetricPair("骑行计时",if(a.wholeRideSeconds == null) scoreTime(left.timerMs) else clockText(left.movingSec),
                if (b.wholeRideSeconds == null) scoreTime(right.timerMs) else clockText(right.movingSec))
        if (left.avgSpeedKmh != null || right.avgSpeedKmh != null)
            PassMetricPair("均速 km/h",decimal(left.avgSpeedKmh),decimal(right.avgSpeedKmh))
        if (left.avgPower != null || right.avgPower != null)
            PassMetricPair("均功率 W",decimal(left.avgPower,0),decimal(right.avgPower,0))
        if (left.avgHr != null || right.avgHr != null)
            PassMetricPair("均心率 bpm",decimal(left.avgHr,0),decimal(right.avgHr,0))
    }
}

@Composable internal fun PassMetricPair(label: String, left: String, right: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.weight(1f)) { ReportNumber(left, 18, color = rc.green) }
        Box(Modifier.weight(1.05f),contentAlignment=Alignment.Center) { Caption(label,13,rc.muted) }
        Box(Modifier.weight(1f),contentAlignment=Alignment.CenterEnd) { ReportNumber(right, 18, color = rc.accent) }
    }
}
