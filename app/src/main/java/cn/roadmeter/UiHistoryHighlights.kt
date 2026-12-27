package cn.roadmeter

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class RideHighlights(val climbs: List<RideClimb>, val gaps: List<RecordedGap>) {
    val longest = climbs.maxByOrNull { it.distanceM }
}

@Composable internal fun rememberRideHighlights(data: TrainingReview): RideHighlights? {
    val results by produceState<RideHighlights?>(null, data.samples, data.pauses) {
        value = withContext(Dispatchers.Default) {
            RideHighlights(recordedClimbs(data.samples, data.pauses), recordedGaps(data.samples, data.pauses))
        }
    }
    return results
}

@Composable private fun ClimbProfile(heights: List<Float>, modifier: Modifier) {
    val color = climbColor(0, rc.dark)
    Canvas(modifier) {
        val low = heights.minOrNull() ?: return@Canvas
        val range = (heights.maxOrNull()!! - low).coerceAtLeast(1f)
        val path = Path()
        heights.forEachIndexed { index, h ->
            val x = size.width * index / heights.lastIndex
            val y = size.height * (1 - (h - low) / range)
            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, color, style = Stroke(width = 2.dp.toPx()))
        path.lineTo(size.width, size.height)
        path.lineTo(0f, size.height)
        path.close()
        drawPath(path, color.copy(alpha = .14f))
    }
}

private fun RideClimb.description(): String {
    val gain = if (ascentM == null) "净升 " + decimal(netRiseM, 0) else "爬升 " + decimal(ascentM, 0)
    return decimal(distanceM / 1000, 2) + " km  ·  " + gain + " m  ·  " + clockText(durationSec)
}

@Composable private fun ClimbRow(climb: RideClimb, title: String, modifier: Modifier, open: () -> Unit) {
    Row(modifier.clip(RoadShape.control).clickable(role = Role.Button, onClickLabel = "分析坡段", onClick = open)
        .heightIn(min = 56.dp).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        ClimbProfile(climb.profile, Modifier.size(44.dp, 26.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = rc.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(climb.description(), color = rc.muted, fontSize = 13.sp, lineHeight = 19.sp)
        }
        RoadSymbol(RoadIcon.ChevronRight, rc.green, Modifier.size(18.dp))
    }
}

private enum class HighlightsSheet { Climbs, Gaps }

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun RideHighlightRows(highlights: RideHighlights, showClimb: (RideClimb) -> Unit,
                                          showGap: (RecordedGap) -> Unit) {
    val gaps = highlights.gaps
    val climbs = highlights.climbs
    var sheet by rememberSaveable { mutableStateOf<HighlightsSheet?>(null) }
    highlights.longest?.let { longest ->
        HorizontalDivider(color = rc.line)
        Row(verticalAlignment = Alignment.CenterVertically) {
            ClimbRow(longest, "最长坡", Modifier.weight(1f)) { showClimb(longest) }
            if (climbs.size > 1) {
                TextButton(onClick = { sheet = HighlightsSheet.Climbs },
                    contentPadding = PaddingValues(horizontal = 8.dp), modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("共 ${climbs.size} 段", color = rc.green)
                }
            }
        }
    }
    if (gaps.isNotEmpty()) {
        Row(Modifier.fillMaxWidth().clip(RoadShape.control).clickable(role = Role.Button, onClickLabel = "查看轨迹缺口") {
            if (gaps.size == 1) showGap(gaps.first()) else sheet = HighlightsSheet.Gaps
        }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            RoadSymbol(RoadIcon.Info, rc.warning, Modifier.size(18.dp))
            val detail = gaps.singleOrNull()?.let { clockText(it.fromSec) + " – " + clockText(it.toSec) }
                ?: "共 ${gaps.size} 处"
            Text("轨迹缺失  ·  $detail", Modifier.weight(1f), color = rc.warning, fontSize = 14.sp)
            RoadSymbol(RoadIcon.ChevronRight, rc.warning, Modifier.size(18.dp))
        }
    }
    val current = sheet ?: return
    ModalBottomSheet(onDismissRequest = { sheet = null }, containerColor = rc.bg, contentColor = rc.ink,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (current == HighlightsSheet.Climbs) "本次爬坡" else "轨迹缺失", Modifier.weight(1f),
                color = rc.ink, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            IconButton(onClick = { sheet = null }) { RoadSymbol(RoadIcon.Close, contentDescription = "关闭") }
        }
        LazyColumn(contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 16.dp)) {
            if (current == HighlightsSheet.Climbs) itemsIndexed(climbs) { index, climb ->
                ClimbRow(climb, "坡段 ${index + 1}  ·  " + clockText(climb.fromSec), Modifier.fillMaxWidth()) {
                    sheet = null
                    showClimb(climb)
                }
            } else items(gaps) { gap ->
                SettingLink(clockText(gap.fromSec) + " – " + clockText(gap.toSec),
                    "间隔 " + clockText(gap.durationSec) + " · 查看回放", {
                        sheet = null
                        showGap(gap)
                    }, RoadIcon.Location)
            }
        }
    }
}

@Composable internal fun RecordedClimbSummary(samples: List<Sample>, cache: ReportTraceCache,
                                             start: Long, end: Long, replayAt: (Long) -> Unit) {
    val stats = key(start, end, cache) {
        produceState<List<OverviewValue>?>(null) {
            value = withContext(Dispatchers.Default) {
                val climb = recordedClimbWindow(samples) ?: return@withContext emptyList()
                buildList {
                    add(OverviewValue("距离", decimal(climb.distanceM / 1000, 2), "km"))
                    add(OverviewValue(if (climb.ascentM == null) "净升高" else "累计爬升",
                        decimal(climb.ascentM ?: climb.netRiseM, 0), "m"))
                    add(OverviewValue("用时", clockText(climb.durationSec), "", duration = true))
                    add(OverviewValue("平均坡度", decimal(climb.gradePct), "%"))
                    add(OverviewValue("平均速度", decimal(climb.speedKmh), "km/h"))
                    for (metric in listOf(TrainingMetric.POWER, TrainingMetric.HEART)) {
                        val data = cache.metric(samples, metric, start, end)
                        if (data.trace.count == 0) continue
                        val coverage = if (data.trace.count < data.recordedSlots)
                            "有效时长 " + clockText(data.trace.count.toLong()) else null
                        add(OverviewValue("平均" + metric.label, decimal(data.trace.average, 0), metric.unit, note = coverage))
                    }
                }
            }
        }.value
    }
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            RoadSymbol(RoadIcon.Mountain, climbColor(0, rc.dark), Modifier.size(22.dp))
            Spacer(Modifier.width(8.dp))
            Text("坡段数据", Modifier.weight(1f), color = rc.ink, fontWeight = FontWeight.SemiBold)
            TextButton(onClick = { replayAt(start) }) { Text("地图回看") }
        }
        when {
            stats == null -> Label("正在分析…")
            stats.isEmpty() -> Label("请选择海拔连续的上坡时段")
            else -> HistoryOverviewGrid(stats)
        }
    }
}
