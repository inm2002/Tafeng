package cn.roadmeter

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlin.math.abs
import kotlin.math.roundToInt

/** Transient readouts start on down. Sticky selections wait for a tap or horizontal drag
 * so scrolling a report or dismissing its sheet never moves the distance cursor. */
internal fun Modifier.chartInspection(
    key: Any?,
    consumeHorizontalDrag: Boolean = true,
    retainSelection: Boolean = false,
    onFraction: (Float?) -> Unit
): Modifier = composed {
    val report by rememberUpdatedState(onFraction)
    pointerInput(key, consumeHorizontalDrag, retainSelection) {
        awaitEachGesture {
            val down = awaitFirstDown(pass = PointerEventPass.Initial)
            if (currentEvent.changes.size != 1) return@awaitEachGesture
            fun fraction(x: Float) = (x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
            var horizontalDrag = false
            try {
                if (!retainSelection) report(fraction(down.position.x))
                while (true) {
                    val finger = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull() ?: break
                    if (finger.id != down.id || finger.isConsumed) break
                    if (!finger.pressed) {
                        if (retainSelection) report(fraction(finger.position.x))
                        break
                    }
                    if (!horizontalDrag) {
                        val delta = finger.position - down.position
                        if (delta.getDistance() > viewConfiguration.touchSlop) {
                            if (abs(delta.y) >= abs(delta.x)) break
                            horizontalDrag = true
                        }
                    }
                    if (horizontalDrag && consumeHorizontalDrag) finger.consume()
                    if (!retainSelection || horizontalDrag) report(fraction(finger.position.x))
                }
            } finally {
                if (!retainSelection) report(null)
            }
        }
    }
}

internal fun chartReadoutOffset(anchor: IntRect, fraction: Float, window: IntSize, label: IntSize, gap: Int): IntOffset {
    val x = anchor.left + (anchor.width * fraction.coerceIn(0f, 1f)).roundToInt()
    val left = x - gap - label.width
    val right = x + gap
    val preferRight = right + label.width <= window.width - gap
    val marginX = gap.coerceAtMost(((window.width - label.width) / 2).coerceAtLeast(0))
    val marginY = gap.coerceAtMost(((window.height - label.height) / 2).coerceAtLeast(0))
    return IntOffset(
        (if (preferRight) right else left).coerceIn(marginX, (window.width-label.width-marginX).coerceAtLeast(marginX)),
        (anchor.top + gap).coerceIn(marginY, (window.height-label.height-marginY).coerceAtLeast(marginY))
    )
}

/** Anchor to the plot, allowing short sparklines to show all readings without resizing a card. */
@Composable internal fun ChartReadout(fraction: Float, title: String, lines: List<String>, modifier: Modifier = Modifier) {
    val gap = with(LocalDensity.current) { 7.dp.roundToPx() }
    val placement = remember(fraction, gap) {
        object : PopupPositionProvider {
            override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize,
                layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset =
                chartReadoutOffset(anchorBounds, fraction, windowSize, popupContentSize, gap)
        }
    }
    Box(modifier.fillMaxSize()) {
        Popup(popupPositionProvider = placement, properties = PopupProperties(focusable = false,
            dismissOnBackPress = false, dismissOnClickOutside = false)) {
            val shape = RoundedCornerShape(8.dp)
            Column(Modifier.widthIn(max = 220.dp).shadow(3.dp, shape).background(rc.surface, shape)
                .border(1.dp, rc.line, shape).padding(horizontal = 9.dp, vertical = 5.dp)) {
                if (title.isNotEmpty()) Text(title, fontSize = 12.sp, lineHeight = 16.sp,
                    color = rc.ink, fontWeight = FontWeight.SemiBold)
                lines.forEach { Text(it, fontSize = 12.sp, lineHeight = 16.sp, color = rc.ink) }
            }
        }
    }
}
