package cn.roadmeter

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

private fun splitDistance(meters: Double): String = if (meters < 1000) "${meters.roundToInt()} m"
    else decimal(meters / 1000, 2) + " km"

@Composable internal fun PassGapChart(curve: PassDistanceComparison?, a: CoursePass, b: CoursePass, baseline: String) {
    var selected by rememberSaveable { mutableIntStateOf(-1) }
    val index = selected.takeIf { curve != null && it in curve.splits.indices }
    val reading = if (index == null) PassSplit(a.durationMs, b.durationMs) else curve?.splits?.get(index)
    val at = if (curve == null || index == null) null else splitDistance(curve.meters(index))
    val leftSeconds = if (index == null) a.displaySeconds else reading?.let { scoreSeconds(it.leftMs) }
    val rightSeconds = if (index == null) b.displaySeconds else reading?.let { scoreSeconds(it.rightMs) }
    val left = leftSeconds?.let(::clockText) ?: "—"
    val right = rightSeconds?.let(::clockText) ?: "—"
    val headline = when {
        at == null -> passDifference(a.durationMs, b.durationMs, a.displaySeconds, b.displaySeconds, baseline)
        reading == null -> "$at · 暂无可比数据"
        else -> "$at · " + passDifference(reading.leftMs, reading.rightMs)
    }
    val tone = when {
        reading == null || reading.leadMs in -999L..999L || leftSeconds == rightSeconds -> rc.ink
        reading.leadMs > 0 -> rc.green
        else -> rc.accent
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(headline, Modifier.weight(1f), color = tone, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            if (index != null) TextButton(onClick = { selected = -1 }) { Text("全程") }
        }
        if (curve != null) {
            val limit = scoreSeconds(curve.maxGapMs).let { if (it < 60) "$it 秒" else clockText(it) }
            Row(Modifier.height(122.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.fillMaxHeight().clearAndSetSemantics {}, verticalArrangement = Arrangement.SpaceBetween) {
                    Caption("快 $limit", 11, rc.green)
                    Caption("持平", 11, rc.muted)
                    Caption("慢 $limit", 11, rc.accent)
                }
                val description = if (reading == null) headline else "$headline，左侧 $left，右侧 $right"
                GapPlot(curve, index, Modifier.weight(1f).fillMaxHeight()
                    .semantics {
                        contentDescription = "按距离对比用时，向上为左侧更快"
                        stateDescription = description
                        val max = curve.distanceM.toFloat()
                        progressBarRangeInfo = ProgressBarRangeInfo(index?.let { curve.meters(it).toFloat() } ?: 0f, 0f..max)
                        setProgress { value ->
                            if (!value.isFinite()) return@setProgress false
                            selected = curve.index(value / max)
                            true
                        }
                        if (index != null) customActions = listOf(
                            CustomAccessibilityAction("查看全程") { selected = -1; true })
                    }
                    .chartInspection(curve, retainSelection = true) { atDistance ->
                        if (atDistance != null) selected = curve.index(atDistance)
                    })
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Caption("同里程用时差", 12, rc.muted)
                Caption(splitDistance(curve.distanceM), 12, rc.muted)
            }
        }
    }
    PassMetricPair(if (index == null) "总用时" else "首次到达用时", left, right)
}

/** Cache only the curve geometry. Dragging moves the cursor without re-sampling two rides. */
@Composable private fun GapPlot(curve: PassDistanceComparison, index: Int?, modifier: Modifier) {
    val palette = rc
    val cursor = rememberUpdatedState(index)
    val drawing = remember(curve, palette) {
        Modifier.drawWithCache {
            val middle = size.height / 2f
            val dy = (middle - 7.dp.toPx()) / curve.maxGapMs
            fun x(i: Int) = size.width * i / curve.steps
            val line = Path()
            val area = Path()
            var connected = false
            var lastX = 0f
            fun endRun() {
                if (connected) {
                    area.lineTo(lastX, middle)
                    area.close()
                    connected = false
                }
            }
            for ((i, point) in curve.splits.withIndex()) {
                if (point == null) {
                    endRun()
                    continue
                }
                lastX = x(i)
                val y = middle - point.leadMs * dy
                if (connected) line.lineTo(lastX, y) else {
                    line.moveTo(lastX, y)
                    area.moveTo(lastX, middle)
                    connected = true
                }
                area.lineTo(lastX, y)
            }
            endRun()
            val stroke = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            onDrawBehind {
                drawRect(palette.green.copy(alpha = .035f), size = size.copy(height = middle))
                drawRect(palette.accent.copy(alpha = .025f), topLeft = Offset(0f, middle), size = size.copy(height = middle))
                for (i in 1..3) {
                    val gridX = size.width * i / 4
                    drawLine(palette.line, Offset(gridX, 0f), Offset(gridX, size.height), .7.dp.toPx())
                }
                drawLine(palette.muted.copy(alpha = .6f), Offset(0f, middle), Offset(size.width, middle), 1.dp.toPx())
                clipRect(bottom = middle) {
                    drawPath(area, palette.green.copy(alpha = TrainingFillAlpha))
                    drawPath(line, palette.green, style = stroke)
                }
                clipRect(top = middle) {
                    drawPath(area, palette.accent.copy(alpha = TrainingFillAlpha))
                    drawPath(line, palette.accent, style = stroke)
                }
                cursor.value?.let { i ->
                    val position = x(i)
                    drawLine(palette.ink, Offset(position, 0f), Offset(position, size.height), 1.dp.toPx())
                    curve.splits[i]?.let {
                        val center = Offset(position, middle - it.leadMs * dy)
                        drawCircle(palette.surface, 6.dp.toPx(), center)
                        drawCircle(palette.ink, 4.dp.toPx(), center)
                    }
                }
            }
        }
    }
    Spacer(modifier.then(drawing))
}
