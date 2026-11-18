package cn.roadmeter

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import kotlin.math.ceil

/** The grid uses tabular figures, so a digit change within one format needs no new measurement. */
internal fun gridNumeralSample(value: String): String {
    val sample = buildString(value.length) {
        for (char in value) append(if (char in '0'..'9') '8' else char)
    }
    val signLength = if (sample.startsWith('+') || sample.startsWith('-') || sample.startsWith('−')) 1 else 0
    val magnitude = sample.drop(signLength)
    val integerPart = magnitude.substringBefore('.')
    if (integerPart.isEmpty() || integerPart.any { it != '8' }) return sample

    val minimumDigits = if ('.' in magnitude) 2 else 3
    val padding = minimumDigits - integerPart.length
    return if (padding > 0) sample.take(signLength) + "8".repeat(padding) + magnitude else sample
}

@Composable
internal fun rememberGridNumeralSize(values: List<String>, widthPx: Int, heightPx: Int): Float {
    val samples = remember(values) {
        values.map(::gridNumeralSample).distinct().sortedByDescending { it.length }
    }
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer(cacheSize = 0)
    return remember(samples, widthPx, heightPx, density, measurer) {
        val texts = samples.map(::AnnotatedString)
        fun fits(size: Int): Boolean {
            val fontSize = size.sp
            // The italic 7 extends 24/1000 em beyond its tabular advance in RaceFont.
            val overhang = with(density) { ceil(fontSize.toPx() * .025f).toInt() }
            val style = TextStyle(fontFamily = RaceFont, fontSize = fontSize, lineHeight = (size * 1.06f).sp,
                fontFeatureSettings = "tnum", letterSpacing = 0.sp)
            return texts.all { text ->
                val bounds = measurer.measure(text, style, maxLines = 1, softWrap = false).size
                bounds.width + overhang <= widthPx && bounds.height <= heightPx
            }
        }

        // Measure candidate sp sizes at the current system scaling, including Android 14 nonlinear scaling.
        var low = 1
        var high = 112
        while (low < high) {
            val middle = (low + high + 1) / 2
            if (fits(middle)) low = middle else high = middle - 1
        }
        low.toFloat()
    }
}
