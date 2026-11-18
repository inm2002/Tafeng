package cn.roadmeter

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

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
