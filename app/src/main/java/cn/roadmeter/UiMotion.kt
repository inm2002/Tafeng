package cn.roadmeter

import androidx.compose.animation.*
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween

/** One short directional transition across hierarchy; Compose honors the system animation scale. */
internal fun hierarchyMotion(forward:Boolean):ContentTransform {
    val sign=if(forward)1 else -1
    return ((slideInHorizontally(tween(165,easing=FastOutSlowInEasing)){it*sign/12} + fadeIn(tween(140))) togetherWith
        (slideOutHorizontally(tween(120,easing=FastOutSlowInEasing)){-it*sign/18}+fadeOut(tween(105))))
}
