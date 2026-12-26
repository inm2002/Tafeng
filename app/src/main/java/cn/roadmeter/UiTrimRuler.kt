package cn.roadmeter

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.material3.IconButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.*

/** A fixed physical pitch keeps fine adjustment independent of the ride's total length.
 * The ruler follows the finger, the stationary index shows the selected value. */
@Composable internal fun TrimRuler(
    value: Double, limit: Double, step: Double, onChange: (Double) -> Unit,
    onFinished: () -> Unit, description: String, modifier: Modifier = Modifier,
    enabled: Boolean = true, unitLabel: String = "m", minimum: Double = 0.0
) {
    val colors = rc
    val density = LocalDensity.current
    val pitch = with(density) { 13.dp.toPx() }
    val editable = enabled && limit > minimum
    val current by rememberUpdatedState(value)
    val update by rememberUpdatedState(onChange)
    val commit by rememberUpdatedState(onFinished)
    val seconds = unitLabel == "s"
    fun format(v: Double) = if (seconds) clockText(v.roundToLong()) else
        if (v < 1000) "${v.roundToLong()} m" else decimal(v / 1000, 2) + " km"
    fun jump(v: Double) {
        val next = v.coerceIn(minimum, limit)
        if (next != current) {
            update(next)
            commit()
        }
    }
    var position by remember { mutableDoubleStateOf(value) }
    val motion = rememberDraggableState { delta ->
        position = (position - delta / pitch * step).coerceIn(minimum, limit)
        val target = if (position == minimum || position == limit) position else round(position).coerceIn(minimum, limit)
        if (target != current) update(target)
    }
    val label = remember(colors, density) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = with(density) { 11.sp.toPx() }
            color = colors.muted.toArgb()
        }
    }
    @Composable fun StepButton(forward: Boolean) {
        val canMove = editable && if (forward) value < limit else value > minimum
        IconButton(enabled = canMove, onClick = { jump(value + if (forward) step else -step) }) {
            Box(Modifier.size(38.dp).background(colors.surface, RoadShape.control), contentAlignment = Alignment.Center) {
                val direction = if (forward) "增加" else "减少"
                RoadSymbol(if (forward) RoadIcon.ChevronRight else RoadIcon.ChevronLeft,
                    if (canMove) colors.ink else colors.muted.copy(alpha = .35f),
                    contentDescription = description + direction + step.roundToLong() + if (seconds) "秒" else "米")
            }
        }
    }
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        StepButton(false)
        Canvas(Modifier.weight(1f).height(58.dp)
            .semantics {
                contentDescription = description
                stateDescription = if (seconds) format(value) else "${value.roundToLong()} 米"
                progressBarRangeInfo = ProgressBarRangeInfo(value.toFloat(), minimum.toFloat()..limit.toFloat())
                if (editable) setProgress { jump(it.toDouble()); true } else disabled()
            }
            .draggable(motion, Orientation.Horizontal, enabled = editable,
                onDragStarted = { position = current }, onDragStopped = { commit() })
            .pointerInput(editable, step, minimum, limit) {
                if (editable) detectTapGestures { p ->
                    jump(round(current + (p.x - size.width / 2f) / pitch * step))
                }
            }
        ) {
            val cx = size.width / 2
            val reach = ceil(cx / pitch).toInt() + 1
            val centerTick = (value / step).roundToLong()
            val every = if (density.fontScale > 1.15f) 10 else 5
            for (i in (centerTick - reach)..(centerTick + reach)) {
                val n = i * step
                val x = cx + ((n - value) / step * pitch).toFloat()
                if (x !in 0f..size.width) continue
                val valid = n in minimum..limit
                val major = i % every == 0L
                val mark = if (!valid) colors.line.copy(alpha = .45f)
                    else if (major) colors.muted else colors.muted.copy(alpha = .48f)
                drawLine(mark, Offset(x, (if (major) 8 else 15).dp.toPx()), Offset(x, 28.dp.toPx()),
                    (if (major) 1.6f else 1.1f).dp.toPx(), StrokeCap.Round)
                if (valid && major) {
                    val s = format(n)
                    val half = label.measureText(s) / 2
                    if (x >= half && x + half <= size.width)
                        drawContext.canvas.nativeCanvas.drawText(s, x, 34.dp.toPx() - label.ascent(), label)
                }
            }
            drawLine(colors.accent, Offset(cx, 4.dp.toPx()), Offset(cx, 30.dp.toPx()), 3.dp.toPx(), StrokeCap.Round)
        }
        StepButton(true)
    }
}
