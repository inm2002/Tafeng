package cn.roadmeter

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

/** Geometrically centred controls do not depend on a font's baseline or fallback glyph. */
@Composable internal fun RoadChevron(color:Color,modifier:Modifier=Modifier,up:Boolean=false) {
    RoadSymbol(if(up) RoadIcon.ChevronUp else RoadIcon.ChevronDown,color,
        modifier.size(RoadIconStyle.compact))
}
