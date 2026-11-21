package cn.roadmeter

import androidx.compose.animation.*
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp

internal object RoadMotion {
    const val feedback = 140
    const val exit = 105
    const val page = 180
    const val settle = 230
}

internal fun roadExpand() = expandVertically(tween(RoadMotion.page)) + fadeIn(tween(RoadMotion.feedback))
internal fun roadCollapse() = shrinkVertically(tween(RoadMotion.page)) + fadeOut(tween(RoadMotion.exit))

/** Keep only the destination mounted when it owns live data or a native map. */
@Composable internal fun Modifier.pageEntrance(destination: Any?, depth: Int = 0): Modifier {
    var previous by remember { mutableStateOf(destination) }
    var previousDepth by remember { mutableIntStateOf(depth) }
    val direction = remember(destination) { depth.compareTo(previousDepth) }
    val progress = remember(destination) { Animatable(if (previous == destination) 1f else 0f) }
    LaunchedEffect(progress) {
        previous = destination
        previousDepth = depth
        if (progress.value < 1f) progress.animateTo(1f, tween(RoadMotion.page))
    }
    val finished by remember(progress) { derivedStateOf { progress.value >= 1f } }
    if (finished) return this
    return graphicsLayer {
        alpha = progress.value
        translationX = direction * (1f - progress.value) * 16.dp.toPx()
    }
}

/** One short directional transition across hierarchy; Compose honors the system animation scale. */
internal fun hierarchyMotion(forward:Boolean):ContentTransform {
    val sign=if(forward)1 else -1
    return ((slideInHorizontally(tween(RoadMotion.page,easing=FastOutSlowInEasing)){it*sign/12} + fadeIn(tween(RoadMotion.feedback))) togetherWith
        (slideOutHorizontally(tween(RoadMotion.feedback,easing=FastOutSlowInEasing)){-it*sign/18}+fadeOut(tween(RoadMotion.exit))))
}
