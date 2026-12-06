package cn.roadmeter

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import java.util.Locale

/** One metric palette for reports, comparison and replay; route speed gradients retain their meaning. */
internal const val TrainingLineWidth=1.55f
internal const val TrainingFillAlpha=.14f
internal fun trainingChartColor(metric:TrainingMetric,dark:Boolean):Color = Color(when(metric) {
    TrainingMetric.POWER -> if(dark)0xFFB69AF2 else 0xFF7955CF
    TrainingMetric.HEART -> if(dark)0xFFEF8FA5 else 0xFFC44967
    TrainingMetric.SPEED -> if(dark)0xFF7CBDED else 0xFF1C79BD
    TrainingMetric.CADENCE -> if(dark)0xFFE6C16B else 0xFF966B0E
    TrainingMetric.ALTITUDE -> if(dark)0xFF8CCAA7 else 0xFF337E59
    TrainingMetric.GRADE -> if(dark)0xFF92BDB0 else 0xFF527E70
    TrainingMetric.PRESSURE -> if(dark)0xFFA4B8E3 else 0xFF586FA4
    TrainingMetric.WEATHER_PRESSURE -> if(dark)0xFF9BBFCE else 0xFF547A89
    TrainingMetric.TEMPERATURE -> if(dark)0xFFEDB182 else 0xFFAD622D
    TrainingMetric.WIND -> if(dark)0xFF7ECDD8 else 0xFF087D91
    TrainingMetric.HEADWIND -> if(dark)0xFFBFC993 else 0xFF70783A
    TrainingMetric.CYCLING_ESTIMATE -> if(dark)0xFF95CFCB else 0xFF397D78
    TrainingMetric.RESISTANCE_POWER -> if(dark)0xFFC9A5D1 else 0xFF91669A
})

/** Ordered training intensity is a separate encoding from the identity of a sensor metric. */
internal fun trainingZoneColor(index:Int,dark:Boolean):Color = Color(
    if(dark)when(index.coerceIn(0,6)) {
        0->0xFFA7B6C1;1->0xFF79B9ED;2->0xFF80C8A0;3->0xFFE2C46E
        4->0xFFF1AD77;5->0xFFED8E98;else->0xFFB69AF2
    } else when(index.coerceIn(0,6)) {
        0->0xFF71828E;1->0xFF287FBE;2->0xFF3B8A61;3->0xFF9D7A1B
        4->0xFFC16B30;5->0xFFC95467;else->0xFF7955CF
    })

/** Use the history chart swatches for climb identity. Green is reserved for the whole route. */
private val climbSwatches = listOf(TrainingMetric.TEMPERATURE, TrainingMetric.SPEED, TrainingMetric.POWER,
    TrainingMetric.HEART, TrainingMetric.CADENCE)

internal fun climbColor(index: Int, dark: Boolean): Color =
    trainingChartColor(climbSwatches[index.coerceAtLeast(0) % climbSwatches.size], dark)

internal fun climbColorHex(index: Int, dark: Boolean): String =
    String.format(Locale.ROOT, "#%06X", climbColor(index, dark).toArgb() and 0xffffff)
