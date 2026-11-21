package cn.roadmeter

import androidx.compose.foundation.shape.RoundedCornerShape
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
    val hero = Color(0xFF1B2B23)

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
