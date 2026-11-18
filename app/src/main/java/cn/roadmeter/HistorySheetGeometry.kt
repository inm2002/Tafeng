package cn.roadmeter

import kotlin.math.abs

internal enum class HistorySheetAnchor(val title:String) { MAP("地图"), OVERVIEW("概览"), DATA("数据") }

/** Offsets are measured downward from the map's top, below the native page toolbar. */
internal data class HistorySheetGeometry(val height:Float,val peek:Float) {
    init {require(height.isFinite() && height>0f && peek.isFinite() && peek>=0f)}
    val maximumOffset=(height-peek.coerceAtMost(height)).coerceAtLeast(0f)
    fun offset(anchor:HistorySheetAnchor):Float=when(anchor) {
        HistorySheetAnchor.DATA->0f
        HistorySheetAnchor.OVERVIEW->minOf(height*.45f,maximumOffset)
        HistorySheetAnchor.MAP->maximumOffset
    }
    fun clamp(offset:Float)=offset.coerceIn(0f,maximumOffset)
    fun obscuredFraction(anchor:HistorySheetAnchor)=1f-offset(anchor)/height
    fun consume(offset:Float,delta:Float)=clamp(offset+delta)-clamp(offset)
    fun target(offset:Float,velocity:Float,flingThreshold:Float):HistorySheetAnchor {
        val value=clamp(offset)
        val anchors=listOf(HistorySheetAnchor.DATA,HistorySheetAnchor.OVERVIEW,HistorySheetAnchor.MAP)
        return when {
            velocity>flingThreshold->anchors.firstOrNull {this.offset(it)>value+1f} ?: HistorySheetAnchor.MAP
            velocity< -flingThreshold->anchors.lastOrNull {this.offset(it)<value-1f} ?: HistorySheetAnchor.DATA
            else->anchors.minBy {abs(this.offset(it)-value)}
        }
    }
}
