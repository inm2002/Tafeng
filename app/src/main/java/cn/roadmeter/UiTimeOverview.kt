package cn.roadmeter

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToLong

/** The overview covers the full elapsed clock, including pauses beyond the selectable FTP window. */
internal class TimeOverview(val axis: LongRange, val metric: TrainingMetric, val trace: TrainingTrace) {
    fun secondAt(x: Float, width: Int): Long {
        val fraction = (x.toDouble() / width.coerceAtLeast(1)).coerceIn(0.0, 1.0)
        return axis.first + (fraction * (axis.last - axis.first)).roundToLong()
    }
}

internal fun timeOverview(samples: List<Sample>, axis: LongRange, powerOnly: Boolean = false): TimeOverview? {
    if (axis.last <= axis.first || samples.size < 2) return null
    fun plot(metric: TrainingMetric): TimeOverview? {
        val trace = trainingTrace(samples, metric, axis.first, axis.last, bins = 240)
        return if (trace.count >= 2) TimeOverview(axis, metric, trace) else null
    }
    if (!powerOnly) plot(TrainingMetric.SPEED)?.let { return it }
    return plot(TrainingMetric.POWER)
}

@Composable internal fun rememberTimeOverview(
    samples: List<Sample>, axis: LongRange, powerOnly: Boolean = false
): TimeOverview? {
    val result = remember(samples, axis, powerOnly) { mutableStateOf<TimeOverview?>(null) }
    LaunchedEffect(result) {
        result.value = withContext(Dispatchers.Default) { timeOverview(samples, axis, powerOnly) }
    }
    return result.value
}

@Composable internal fun TimeOverviewChart(
    overview: TimeOverview, range: LongRange, editEnd: Boolean, fixed: Boolean, limits: LongRange,
    enabled: Boolean, change: (Long) -> Unit, finish: () -> Unit, cancel: () -> Unit
) {
    val colors = rc
    val current by rememberUpdatedState(range)
    val activeEnd by rememberUpdatedState(editEnd)
    val adjust by rememberUpdatedState(change)
    val settle by rememberUpdatedState(finish)
    val reset by rememberUpdatedState(cancel)
    val axis = overview.axis
    val metric = overview.metric
    val time = if (editEnd) range.last else range.first
    val gesture = if (!enabled) Modifier else Modifier
        .pointerInput(overview, editEnd, fixed) {
            detectTapGestures { point ->
                adjust(overview.secondAt(point.x, size.width))
                settle()
            }
        }
        .pointerInput(overview, editEnd, fixed) {
            var offset = 0L
            detectHorizontalDragGestures(
                onDragStart = { point ->
                    // Grabbing the middle of a fixed window should not jump either edge to the finger.
                    val grabbed = overview.secondAt(point.x, size.width)
                    offset = if (fixed && grabbed in current)
                        (if (editEnd) current.last else current.first) - grabbed else 0L
                },
                onDragEnd = { settle() }, onDragCancel = { reset() }
            ) { pointer, _ ->
                pointer.consume()
                adjust(overview.secondAt(pointer.position.x, size.width) + offset)
            }
        }
    // Cache the measured paths once per chart size. Moving a cursor only changes the clip and markers.
    val plot = remember(overview, colors) {
        Modifier.fillMaxWidth().height(40.dp).drawWithCache {
            val trace = overview.trace
            val scale = chartBounds(metric, trace.low, trace.high)
            val stroke = Stroke(TrainingLineWidth.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            val line = Path()
            val dots = ArrayList<Offset>()
            val pixelsPerSecond = size.width.toDouble() / (axis.last - axis.first)
            fun x(second: Long) = ((second - axis.first) * pixelsPerSecond).toFloat()
            trace.points.forEachIndexed { index, point ->
                val px = x(point.sec)
                val py = ((scale.ceiling - point.value) / (scale.ceiling - scale.floor) * size.height).toFloat()
                if (trace.points.getOrNull(index - 1)?.run == point.run) line.lineTo(px, py)
                else {
                    line.moveTo(px, py)
                    if (trace.points.getOrNull(index + 1)?.run != point.run) dots.add(Offset(px, py))
                }
            }
            onDrawBehind {
                val left = x(current.first).coerceIn(0f, size.width)
                val right = x(current.last).coerceIn(left, size.width)
                val muted = colors.muted.copy(alpha = .48f)
                drawRect(colors.bg)
                drawRect(colors.tint, Offset(left, 0f), Size(right - left, size.height))
                drawPath(line, muted, style = stroke)
                if (dots.isNotEmpty()) drawPoints(dots, PointMode.Points, muted, stroke.width, StrokeCap.Round)
                clipRect(left = left, right = right) {
                    drawPath(line, colors.green, style = stroke)
                    if (dots.isNotEmpty()) drawPoints(dots, PointMode.Points, colors.green, stroke.width, StrokeCap.Round)
                }
                val inset = minOf(size.width / 2, 1.dp.toPx())
                fun marker(end: Boolean) {
                    val center = (if (end) right else left).coerceIn(inset, size.width - inset)
                    val color = if (end) colors.accent else colors.green
                    val active = end == activeEnd
                    drawLine(color, Offset(center, 0f), Offset(center, size.height),
                        (if (active) 2f else 1f).dp.toPx())
                    if (active) drawCircle(color, 3.dp.toPx(), Offset(center, 3.dp.toPx()))
                }
                marker(!activeEnd)
                marker(activeEnd)
            }
        }
    }
    Column(Modifier.fillMaxWidth().then(gesture).semantics(mergeDescendants = true) {
        contentDescription = metric.label + "全程曲线，调整" + if (editEnd) "终点" else "起点"
        stateDescription = clockText(range.first) + " 至 " + clockText(range.last)
        if (enabled) {
            progressBarRangeInfo = ProgressBarRangeInfo(time.toFloat(), limits.first.toFloat()..limits.last.toFloat())
            setProgress { value -> adjust(value.roundToLong()); settle(); true }
        }
    }, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Canvas(plot) {}
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Caption(clockText(axis.first), 11, colors.muted)
            Caption(metric.label, 11, colors.muted)
            Caption(clockText(axis.last), 11, colors.muted)
        }
    }
}
