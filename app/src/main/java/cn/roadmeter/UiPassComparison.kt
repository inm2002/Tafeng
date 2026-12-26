package cn.roadmeter

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs

internal fun passDifference(leftMs:Long, rightMs:Long): String {
    val deltaMs=leftMs-rightMs
    if (deltaMs == 0L) return "用时相同"
    val value = abs(scoreSeconds(leftMs) - scoreSeconds(rightMs))
    val gap = when {
        value == 0L -> "不到 1 秒"
        value < 60 -> "$value 秒"
        else -> clockText(value)
    }
    return (if (deltaMs < 0) "快了 " else "慢了 ") + gap
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun ComparePasses(store: Store, standings: CourseStandings, dismiss: () -> Unit) {
    val rows = standings.ranked
    val reference = standings.reference ?: return
    var first by rememberSaveable(rows) { mutableIntStateOf(0) }
    var second by rememberSaveable(rows) { mutableIntStateOf(rows.indexOf(reference)) }
    var picking by rememberSaveable { mutableIntStateOf(0) }
    val a = rows.getOrNull(first) ?: return
    val b = rows.getOrNull(second) ?: return
    val delta = a.durationMs - b.durationMs
    ModalBottomSheet(onDismissRequest = dismiss, containerColor = rc.bg, shape = RoadShape.sheet,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        val close = { if (picking == 0) dismiss() else picking = 0 }
        Row(Modifier.padding(start = 20.dp, end = 8.dp),verticalAlignment = Alignment.CenterVertically) {
            Text(if(picking == 0) "对比成绩" else if(picking == 1) "选择成绩" else "选择参照",
                Modifier.weight(1f), color = rc.ink, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            IconButton(onClick = close) { RoadSymbol(RoadIcon.Close, contentDescription = "关闭") }
        }
        if (picking != 0) {
            val excluded = if(picking == 1) b else a
            LazyColumn(contentPadding = PaddingValues(12.dp)) {
                items(rows.filterNot { it == excluded }) { row ->
                    CourseScoreRow(row, standings.best?.durationMs,"选择这趟") {
                        if (picking == 1) first = rows.indexOf(row) else second = rows.indexOf(row)
                        picking = 0
                    }
                }
            }
        } else {
            LazyColumn(contentPadding = PaddingValues(start=16.dp,end=16.dp,bottom=26.dp,top=8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(a,b).forEachIndexed { index, row ->
                            val label = when (row) {
                                standings.best -> "个人最佳"
                                standings.latest -> "最近成绩"
                                reference -> if (standings.best == standings.latest) "此前最佳" else "参照成绩"
                                else -> if(index == 0) "所选成绩" else "参照成绩"
                            }
                            Surface(shape=RoadShape.card,color=if(index==0) rc.tint else rc.surface,
                                modifier=Modifier.weight(1f)) {
                                val select=if(rows.size>2) Modifier.clickable(role=Role.Button) {picking=index+1} else Modifier
                                Column(select.padding(14.dp)) {
                                    Row(verticalAlignment=Alignment.CenterVertically) {
                                        if(row==standings.best) {
                                            RoadSymbol(RoadIcon.Trophy,rc.award,Modifier.size(17.dp))
                                            Spacer(Modifier.width(5.dp))
                                        }
                                        Text(label,Modifier.weight(1f),fontSize=14.sp,color=rc.ink,fontWeight=FontWeight.SemiBold)
                                        if(rows.size>2) RoadSymbol(RoadIcon.ChevronDown,rc.muted,Modifier.size(16.dp))
                                    }
                                    Spacer(Modifier.height(6.dp))
                                    Caption(dateText(row.result.start,"yy/MM/dd HH:mm"),13,rc.muted)
                                    row.number?.let { Caption("第 $it 趟",12,rc.muted) }
                                }
                            }
                        }
                    }
                }
                item {
                    Surface(color=rc.surface,shape=RoadShape.card) {
                        Column(Modifier.fillMaxWidth().padding(16.dp),verticalArrangement=Arrangement.spacedBy(13.dp)) {
                            val baseline=when {
                                b==standings.best -> "个人最佳"
                                b==reference && a==standings.latest -> "此前最佳"
                                else -> dateText(b.result.start,"M月d日 HH:mm")
                            }
                            Text(if (delta == 0L) "用时相同" else "比$baseline" + passDifference(a.durationMs,b.durationMs),
                                color=if(delta<0) rc.green else rc.ink,fontSize=19.sp,fontWeight=FontWeight.Bold)
                            HorizontalDivider(color=rc.line)
                            MetricPair("总用时",scoreTime(a.durationMs),scoreTime(b.durationMs))
                            PassDetails(store, a, b)
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun PassDetails(store: Store, a: CoursePass, b: CoursePass) = key(a,b) {
    var error by remember { mutableStateOf(false) }
    val metrics by produceState<Pair<Ride, Ride>?>(null,a,b) {
        try {
            value = withContext(Dispatchers.IO) {
                val left = store.passMetrics(a) ?: return@withContext null
                val right = store.passMetrics(b) ?: return@withContext null
                left to right
            }
            error = value == null
        } catch (_: android.database.SQLException) { error=true }
    }
    val data = metrics
    if (data == null) Label(if(error) "骑行数据不可用" else "正在读取骑行数据…")
    else {
        val (left,right)=data
        if (left.timerMs != a.durationMs || right.timerMs != b.durationMs)
            MetricPair("骑行计时",scoreTime(left.timerMs),scoreTime(right.timerMs))
        if (left.avgSpeedKmh != null || right.avgSpeedKmh != null)
            MetricPair("均速 km/h",decimal(left.avgSpeedKmh),decimal(right.avgSpeedKmh))
        if (left.avgPower != null || right.avgPower != null)
            MetricPair("均功率 W",decimal(left.avgPower,0),decimal(right.avgPower,0))
        if (left.avgHr != null || right.avgHr != null)
            MetricPair("均心率 bpm",decimal(left.avgHr,0),decimal(right.avgHr,0))
    }
}

@Composable private fun MetricPair(label: String, left: String, right: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.weight(1f)) { ReportNumber(left, 18) }
        Box(Modifier.weight(1.05f),contentAlignment=Alignment.Center) { Caption(label,13,rc.muted) }
        Box(Modifier.weight(1f),contentAlignment=Alignment.CenterEnd) { ReportNumber(right, 18) }
    }
}
