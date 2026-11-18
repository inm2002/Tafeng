package cn.roadmeter

import android.os.SystemClock
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.ceil

private const val UnlockHoldMillis = 1200L
private const val NoHold = -1L

/** Returns on release, leaving the control, another finger, or an intercepted gesture. */
private suspend fun AwaitPointerEventScope.awaitInvalidHold(id: PointerId) {
    while (true) {
        val event = awaitPointerEvent()
        val finger = event.changes.singleOrNull() ?: return
        val point = finger.position
        if (finger.id != id || !finger.pressed || finger.isConsumed ||
            point.x < 0f || point.x >= size.width || point.y < 0f || point.y >= size.height
        ) return
        finger.consume()
    }
}

@Composable
internal fun RideLockControl(
    locked: Boolean,
    onLockedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false
) {
    val colors = rc
    val view = LocalView.current
    val hasFocus = LocalWindowInfo.current.isWindowFocused
    val change by rememberUpdatedState(onLockedChange)
    var holdStart by remember(locked) { mutableLongStateOf(NoHold) }
    var progress by remember(locked) { mutableFloatStateOf(0f) }
    val holding = locked && holdStart != NoHold
    val accent = colors.green
    val shape = RoadShape.control

    fun setLock(value: Boolean) {
        val feedback = if (value) HapticFeedbackConstants.KEYBOARD_TAP else HapticFeedbackConstants.LONG_PRESS
        view.performHapticFeedback(feedback)
        change(value)
    }

    // Keep progress tied to elapsed hold time even if Android animation scale is zero.
    LaunchedEffect(holdStart) {
        val start = holdStart
        if (start == NoHold) return@LaunchedEffect
        do {
            withFrameMillis {
                progress = ((SystemClock.uptimeMillis() - start).toFloat() / UnlockHoldMillis).coerceIn(0f, 1f)
            }
        } while (progress < 1f)
    }

    val interaction = if (locked) {
        Modifier.pointerInput(hasFocus) {
            if (!hasFocus) return@pointerInput
            awaitEachGesture {
                val down = awaitFirstDown()
                if (down.position.x !in 0f..size.width.toFloat() ||
                    down.position.y !in 0f..size.height.toFloat() || currentEvent.changes.size != 1
                ) return@awaitEachGesture
                down.consume()
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                progress = 0f
                holdStart = SystemClock.uptimeMillis()
                try {
                    // Unit means a cancellation occurred. A timeout means the same finger stayed down.
                    val cancelled = withTimeoutOrNull(UnlockHoldMillis) { awaitInvalidHold(down.id) }
                    if (cancelled == null) setLock(false)
                } finally {
                    holdStart = NoHold
                    progress = 0f
                }
            }
        }
    } else {
        Modifier.clickable(role = Role.Button, onClickLabel = "锁定触控") { setLock(true) }
    }

    BoxWithConstraints(
        modifier
            .defaultMinSize(minWidth = if(compact)48.dp else 92.dp, minHeight = 48.dp)
            .clip(shape)
            .background(colors.surface)
            .border(1.dp, if (locked) accent else colors.line, shape)
            .drawBehind {
                if (holding) {
                    val width = size.width * progress
                    val stroke = 3.dp.toPx()
                    drawRect(accent.copy(alpha = 0.17f), size = Size(width, size.height))
                    drawRect(accent, Offset(0f, size.height - stroke), Size(width, stroke))
                }
            }
            .clearAndSetSemantics {
                role = Role.Button
                contentDescription = "触控锁"
                stateDescription = if (locked) "已锁定" else "未锁定"
                // Accessibility clients use an explicit activation in place of the physical hold.
                onClick(label = if (locked) "解锁触控" else "锁定触控") {
                    setLock(!locked)
                    true
                }
            }
            .then(interaction)
            .padding(horizontal = 6.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center
    ) {
        val compactWidth = maxWidth < 140.dp
        val narrow = maxWidth < 76.dp
        val tenth = ceil(((1f - progress) * UnlockHoldMillis / 100).toDouble()).toInt().coerceIn(0, 12)
        val remaining = (tenth / 10).toString() + "." + (tenth % 10) + " 秒"
        val headline = when {
            holding && compactWidth -> remaining
            holding -> "继续按住  " + remaining
            locked -> "长按解锁"
            compact || narrow -> "锁定"
            else -> "锁触控"
        }
        if(compact && !locked) {
            val inline=maxWidth.value>=32f+28f*LocalDensity.current.fontScale
            if(inline)Row(horizontalArrangement=Arrangement.spacedBy(6.dp),verticalAlignment=Alignment.CenterVertically) {
                LockGlyph(false,colors.ink)
                Text("锁定",color=colors.ink,fontSize=14.sp,lineHeight=17.sp,fontWeight=FontWeight.Bold,maxLines=1)
            } else Column(horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(2.dp)) {
                RoadSymbol(RoadIcon.Lock,colors.ink,Modifier.size(16.dp))
                Text("锁定",color=colors.ink,fontSize=14.sp,lineHeight=17.sp,fontWeight=FontWeight.Bold,maxLines=1)
            }
        } else {
        Row(
            horizontalArrangement = Arrangement.spacedBy(if (narrow) 3.dp else 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (!narrow) LockGlyph(locked, if (locked) accent else colors.ink)
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    headline, color = colors.ink, fontSize = if (narrow) 13.sp else 15.sp,
                    lineHeight = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1
                )
                if (locked && !compactWidth) {
                    Text(
                        if (holding) "松开可取消" else "按住 1.2 秒",
                        color = colors.muted, fontSize = 11.sp, lineHeight = 14.sp, maxLines = 1
                    )
                }
            }
        }
        }
    }
}

@Composable
private fun LockGlyph(locked:Boolean,color:Color) {
    RoadSymbol(if(locked)RoadIcon.Lock else RoadIcon.Unlock,color,Modifier.size(18.dp))
}
