package cn.roadmeter

import kotlin.math.abs

/** Reserve an actual scroll viewport below the handle, even in the map-heavy position. */
internal fun replayPanelMinimumFraction(availableHeight:Float,minimumPanelHeight:Float):Float {
    if(!availableHeight.isFinite() || availableHeight<=0f || !minimumPanelHeight.isFinite())return 1f
    return (minimumPanelHeight.coerceAtLeast(0f)/availableHeight).coerceIn(.25f,1f)
}

/** Fraction belongs to the data pane. Negative vertical velocity reveals more data.
 * Returns a named anchor, while distance/velocity decisions use its reachable position.
 */
internal fun replayPanelAnchor(fraction:Float,velocityPerHeight:Float,minimumFraction:Float=.25f):Float {
    val minimum=minimumFraction.coerceIn(.25f,1f)
    val value=fraction.coerceIn(minimum,1f)
    val anchors=listOf(.25f,.68f,1f)
    return when {
        velocityPerHeight < -.65f -> anchors.firstOrNull {it.coerceAtLeast(minimum)>value+.05f} ?: 1f
        velocityPerHeight > .65f -> anchors.lastOrNull {it.coerceAtLeast(minimum)<value-.05f} ?: .25f
        else -> anchors.minBy {abs(it.coerceAtLeast(minimum)-value)}
    }
}
