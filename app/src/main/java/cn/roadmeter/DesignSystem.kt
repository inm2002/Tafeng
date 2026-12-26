package cn.roadmeter

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.sp
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

internal val fieldOrange = Color(0xFFFF8052)
internal val onFieldOrange = Color(0xFF201D16)

internal class RoadColors(val dark: Boolean) {
    val bg = if (dark) Color(0xFF18211F) else Color(0xFFFAF9F5)
    val surface = if (dark) Color(0xFF222E28) else Color(0xFFF4F3EC)
    val ink = if (dark) Color(0xFFF4F2E6) else Color(0xFF202B27)
    val muted = if (dark) Color(0xFFAFB8AA) else Color(0xFF626C61)
    val line = if (dark) Color(0xFF39463C) else Color(0xFFDEDFD5)
    val green = if (dark) Color(0xFFB6D0A9) else Color(0xFF3D6049)
    val onGreen = if (dark) Color(0xFF203225) else Color.White
    val tint = if (dark) Color(0xFF344338) else Color(0xFFE6ECDE)
    val warning = if (dark) Color(0xFFFFC080) else Color(0xFF8B4918)
    // Large reading surfaces follow the app's theme, even when independent of Android.
    val hero = if (dark) instrument else surface
    // Orange foreground on cards. Filled action buttons use fieldOrange and onFieldOrange.
    val accent = if (dark) fieldOrange else Color(0xFFB43A11)
    val award = if (dark) Color(0xFFF3CC83) else Color(0xFF754B0C)
    val awardBackground = if (dark) Color(0xFF443B27) else Color(0xFFF4E4BA)

    fun materialScheme(): ColorScheme {
        val base = if (dark) darkColorScheme() else lightColorScheme()
        return base.copy(primary = green, onPrimary = onGreen, primaryContainer = tint, onPrimaryContainer = ink,
            secondary = green, onSecondary = onGreen, secondaryContainer = tint, onSecondaryContainer = ink,
            tertiary = warning, tertiaryContainer = tint, onTertiaryContainer = ink,
            background = bg, onBackground = ink, surface = surface, onSurface = ink,
            surfaceVariant = tint, onSurfaceVariant = muted, surfaceTint = green,
            surfaceContainerLowest = bg, surfaceContainerLow = surface, surfaceContainer = surface,
            surfaceContainerHigh = surface, surfaceContainerHighest = tint, outline = muted, outlineVariant = line,
            inverseSurface = ink, inverseOnSurface = bg,
            inversePrimary = if (dark) Color(0xFF3D6049) else Color(0xFFB6D0A9))
    }
}

@Composable internal fun RoadSwitch(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, enabled: Boolean = true) {
    Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled, colors = SwitchDefaults.colors(
        checkedTrackColor = rc.ink, checkedThumbColor = rc.bg,
        uncheckedTrackColor = rc.bg, uncheckedBorderColor = rc.muted, uncheckedThumbColor = rc.muted))
}

/** One hierarchy for surfaces and controls; circles are reserved for circular affordances. */
internal object RoadShape {
    val small = RoundedCornerShape(8.dp)
    val control = RoundedCornerShape(12.dp)
    val inset = RoundedCornerShape(16.dp)
    val card = RoundedCornerShape(20.dp)
    val sheet = RoundedCornerShape(24.dp)
    val material = Shapes(extraSmall=small,small=control,medium=inset,large=card,extraLarge=sheet)
}

/** The same grid and rounded stroke apply to navigation, actions and metric symbols. */
internal object RoadIconStyle {
    val standard = 24.dp
    val compact = 20.dp
    const val stroke = 1.75f
}


@Composable internal fun RoadSectionTabs(items: List<String>, current: Int, modifier: Modifier = Modifier,
    select: (Int) -> Unit) {
    BoxWithConstraints(modifier.fillMaxWidth().selectableGroup()) {
        val tabWidth = maxWidth / items.size
        val offset by animateDpAsState(tabWidth * current, tween(RoadMotion.page), label = "分类位置")
        HorizontalDivider(Modifier.align(Alignment.BottomCenter), thickness = Dp.Hairline, color = rc.line)
        Row {
            items.forEachIndexed { index, title ->
                val selected = index == current
                Box(Modifier.weight(1f).selectable(selected, role = Role.Tab, onClick = { select(index) })
                    .heightIn(min = 48.dp).padding(horizontal = 4.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center) {
                    Text(title, color = if (selected) rc.green else rc.muted, fontSize = 15.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
                }
            }
        }
        Box(Modifier.align(Alignment.BottomStart).offset { IntOffset(offset.roundToPx(), 0) }.width(tabWidth),
            contentAlignment = Alignment.Center) {
            Spacer(Modifier.width(26.dp).height(3.dp).background(rc.green, RoadShape.small))
        }
    }
}

@Composable internal fun LibraryItemMenu(description:String, enabled:Boolean=true, items:@Composable ColumnScope.(() -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(enabled=enabled,onClick={open=true}) {
            RoadSymbol(RoadIcon.More,rc.muted,Modifier.size(20.dp),description)
        }
        DropdownMenu(open,{open=false}) { items {open=false} }
    }
}
