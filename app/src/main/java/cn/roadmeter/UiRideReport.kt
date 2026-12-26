package cn.roadmeter

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.roundToInt

@Composable internal fun ReportNumber(value: String, size: Int, color: Color = rc.ink, modifier: Modifier = Modifier) {
    Text(value, modifier, color = color, fontSize = size.sp, fontWeight = FontWeight.SemiBold,
        fontFamily = FontFamily.SansSerif, style = TextStyle(fontFeatureSettings = "tnum"),
        maxLines = 1, softWrap = false, letterSpacing = (-.5).sp)
}

@Composable internal fun ReportSummary(data: TrainingReview) {
    val ride = data.ride
    Panel {
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                Caption("骑行距离", 12, rc.muted)
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ReportNumber(decimal(ride.distanceM / 1000, 2), 38)
                    Caption("km", 14, rc.muted, Modifier.padding(bottom = 6.dp))
                }
            }
            Column(horizontalAlignment = Alignment.End) {
                Caption("骑行日期", 11, rc.muted)
                Caption(dateText(ride.startMs, "M月d日"), 15, rc.ink, bold = true)
            }
        }
        HorizontalDivider(color = rc.line)
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            SlimStat("计时时间", clockText(ride.movingSec), "", Modifier.weight(1f))
            SlimStat("平均速度", decimal(ride.avgSpeedKmh), "km/h", Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            SlimStat("累计爬升", decimal(ride.recordedAscent(TrainingMetric.ALTITUDE in data.metrics || TrainingMetric.GRADE in data.metrics), 0), "m", Modifier.weight(1f))
            SlimStat("总用时", clockText(ride.elapsedSec), "", Modifier.weight(1f))
        }
    }
}

@Composable internal fun rememberReportTotals(samples:List<Sample>,cache:ReportTraceCache?):ReportTotals? {
    val owner=cache ?: remember(samples) { ReportTraceCache(samples) }
    return key(owner) {
        produceState(owner.cachedTotals()) {
            value=withContext(Dispatchers.Default) { owner.totals() }
        }.value
    }
}

@Composable internal fun WorkSummary(samples: List<Sample>,cache:ReportTraceCache?=null) {
    val totals=rememberReportTotals(samples,cache)
    if(totals==null) {
        Panel { Caption("机械净做功",15,rc.ink,bold=true);Label("正在分析…") }
        return
    }
    val work = totals.work ?: return
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Caption("机械净做功", 15, rc.ink, bold = true)
                Caption("功率计净机械输出", 11, rc.muted)
            }
            ReportNumber(decimal(work.kilojoules, 1), 26)
            Caption(" kJ", 12, rc.muted)
        }
        Label("积分覆盖 " + clockText(work.coveredSeconds) + "；仅对相邻秒积分，负功率参与净值。")
    }
}

@Composable internal fun HeartDistributionCard(samples: List<Sample>,cache:ReportTraceCache?=null) {
    val totals=rememberReportTotals(samples,cache)
    if(totals==null) {
        Panel { Caption("心率分布",17,rc.ink,bold=true);Label("正在分析…") }
        return
    }
    val bands = totals.heartBands
    if (bands.isEmpty()) return
    val total = bands.sumOf { it.samples }
    val heart = trainingChartColor(TrainingMetric.HEART,rc.dark)
    Panel {
        Caption("心率分布", 17, rc.ink, bold = true)
        Caption("按实际 bpm 分组 · 有效样本占比", 11, rc.muted)
        bands.forEach { band ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Caption("${band.lower}–${band.upper}", 12, rc.muted, Modifier.width(61.dp))
                Box(Modifier.weight(1f).height(10.dp).clip(RoundedCornerShape(5.dp)).background(rc.bg)) {
                    Box(Modifier.fillMaxWidth(band.samples.toFloat() / total).fillMaxHeight()
                        .clip(RoundedCornerShape(5.dp)).background(heart))
                }
                Caption(decimal(100.0 * band.samples / total, 0) + "%", 12, rc.ink, Modifier.width(38.dp), bold = true)
            }
        }
    }
}

@Composable internal fun PowerDurationCard(data: TrainingReview, cache: ReportTraceCache, focus: (PowerEffort) -> Unit) {
    val coverage = data.powerCoverage
    val curve by produceState(initialValue = data.efforts, key1 = cache) {
        value = withContext(Dispatchers.Default) { cache.powerCurve() }
    }
    var duration by rememberSaveable(data.ride.id) { mutableIntStateOf(data.efforts.firstOrNull { it.seconds == 60 }?.seconds ?: 5) }
    var explain by remember { mutableStateOf(false) }
    val index = curve.indexOfFirst { it.seconds == duration }.coerceAtLeast(0)
    val effort = curve.getOrNull(index)
    Panel {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Caption("最佳持续功率", 17, rc.ink, Modifier.weight(1f), bold = true)
            IconButton(onClick = { explain = true }, modifier = Modifier.size(48.dp)) {
                RoadSymbol(RoadIcon.Info, rc.muted, Modifier.size(20.dp), contentDescription = "最佳持续功率计算说明")
            }
        }
        if (effort == null) {
            Label("所选时段缺少连续 5 秒的实测功率。")
        } else {
            val color = trainingChartColor(TrainingMetric.POWER, rc.dark)
            val choose: (Int) -> Unit = { duration = curve[it].seconds }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Caption(effortTitle(effort.seconds) + "最高平均功率", 13, rc.ink, bold = true)
                    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        ReportNumber(decimal(effort.watts, 0), 29)
                        Caption("W", 13, rc.muted, Modifier.padding(bottom = 4.dp))
                    }
                }
                if (curve.size > 1) {
                    IconButton(enabled = index > 0, onClick = { choose(index - 1) }) {
                        RoadSymbol(RoadIcon.ChevronLeft, if (index > 0) rc.ink else rc.line, contentDescription = "上一个持续时长")
                    }
                    IconButton(enabled = index < curve.lastIndex, onClick = { choose(index + 1) }) {
                        RoadSymbol(RoadIcon.ChevronRight, if (index < curve.lastIndex) rc.ink else rc.line, contentDescription = "下一个持续时长")
                    }
                }
            }
            if (curve.size > 1) PowerDurationPlot(curve, index, color, choose)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Caption("出现时段", 11, rc.muted)
                    Caption(clockText(effort.startSec) + " – " + clockText(effort.endSec), 13, rc.ink)
                }
                TextButton(onClick = { focus(effort) }, shape = RoadShape.control, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("查看这段记录", fontSize = 13.sp)
                    RoadSymbol(RoadIcon.ChevronRight, rc.green, Modifier.size(16.dp))
                }
            }
        }
        if (coverage.measuredSlots < coverage.recordedSlots) {
            HorizontalDivider(color = rc.line)
            Text("有效功率读数 ${coverage.measuredSlots} / ${coverage.recordedSlots} 秒",
                color = rc.muted, fontSize = 12.sp, lineHeight = 17.sp)
        }
    }
    if (explain) AlertDialog(onDismissRequest = { explain = false }, shape = RoadShape.sheet,
        title = { Text("最佳持续功率计算说明") },
        text = { Text("每个点代表所选范围内、对应时长的最高平均功率。按住曲线可查看读数，用箭头切换时长，点「查看这段记录」打开对应时段。\n\n" +
            "按秒统计功率计读数，0 W 也计入。暂停、缺测或采样间隔异常会打断连续时间。出现时段显示首末两个读数的时间。\n\n" +
            "最长连续实测时长为 ${effortTitle(coverage.longestRunSlots)}。已记录 ${coverage.recordedSlots} 秒，其中 ${coverage.measuredSlots} 秒有功率读数。",
            modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton(onClick = { explain = false }) { Text("知道了") } })
}

internal fun durationPositions(curve: List<PowerEffort>): List<Float> {
    if (curve.size <= 1) return curve.map { 0f }
    val first = ln(curve.first().seconds.toDouble())
    val span = ln(curve.last().seconds.toDouble()) - first
    return curve.map { ((ln(it.seconds.toDouble()) - first) / span).toFloat() }
}

internal fun nearestDurationIndex(positions: List<Float>, fraction: Float): Int =
    positions.indices.minBy { abs(positions[it] - fraction) }

@Composable private fun PowerDurationPlot(curve: List<PowerEffort>, index: Int, color: Color, choose: (Int) -> Unit) {
    val positions = remember(curve) { durationPositions(curve) }
    var inspected by remember(curve) { mutableStateOf<Int?>(null) }
    val bounds = remember(curve) {
        val low = minOf(0.0, curve.minOf { it.watts })
        val high = maxOf(0.0, curve.maxOf { it.watts })
        val step = if (high - low <= 100) 25.0 else if (high - low <= 200) 50.0 else 100.0
        val bottom = floor(low / step) * step
        ChartBounds(bottom, maxOf(bottom + step, ceil(high / step) * step))
    }
    val selected = curve[index]
    val grid = rc.line
    val surface = rc.surface
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.height(110.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Caption(decimal(bounds.ceiling, 0) + " W", 10, rc.muted)
            Caption(decimal((bounds.ceiling + bounds.floor) / 2, 0), 10, rc.muted)
            Caption(decimal(bounds.floor, 0), 10, rc.muted)
        }
        Column(Modifier.weight(1f)) {
            Box(Modifier.fillMaxWidth().height(110.dp).padding(5.dp)
                .semantics {
                    contentDescription = "最佳持续功率曲线，按住查看"
                    stateDescription = effortTitle(selected.seconds) + "，" + decimal(selected.watts, 0) + " W"
                    progressBarRangeInfo = ProgressBarRangeInfo(index.toFloat(), 0f..curve.lastIndex.toFloat(), curve.size - 2)
                    setProgress { choose(it.roundToInt().coerceIn(curve.indices)); true }
                }
                .chartInspection(positions) { fraction ->
                    inspected = fraction?.let { nearestDurationIndex(positions,it) }
                }) {
                Spacer(Modifier.matchParentSize().drawWithCache {
                    val points = curve.mapIndexed { i, effort -> Offset(size.width * positions[i],
                        size.height * ((bounds.ceiling - effort.watts) / (bounds.ceiling - bounds.floor)).toFloat()) }
                    val path = Path().apply {
                        moveTo(points.first().x, points.first().y)
                        points.drop(1).forEach { lineTo(it.x, it.y) }
                    }
                    onDrawBehind {
                        for (i in 0..2) drawLine(grid, Offset(0f, size.height * i / 2), Offset(size.width, size.height * i / 2), 1.dp.toPx())
                        val active = points[inspected ?: index]
                        drawPath(path, color, style = Stroke(TrainingLineWidth.dp.toPx(), cap = StrokeCap.Round))
                        points.forEach { drawCircle(color, 2.5.dp.toPx(), it) }
                        if (inspected != null) drawLine(color.copy(alpha=.65f), Offset(active.x,0f), Offset(active.x,size.height), 1.dp.toPx())
                        drawCircle(surface, 5.dp.toPx(), active)
                        drawCircle(color, 4.dp.toPx(), active, style = Stroke(2.dp.toPx()))
                    }
                })
                inspected?.let { i ->
                    val point = curve[i]
                    ChartReadout(positions[i],effortTitle(point.seconds),
                        listOf("最高平均功率 ${decimal(point.watts,0)} W",clockText(point.startSec)+" – "+clockText(point.endSec)),
                        Modifier.matchParentSize())
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Caption(effortTitle(curve.first().seconds), 11, rc.muted)
                Caption("时长 · 对数刻度", 10, rc.muted)
                Caption(effortTitle(curve.last().seconds), 11, rc.muted)
            }
        }
    }
}
