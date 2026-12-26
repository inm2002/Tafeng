package cn.roadmeter

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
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

/** Reserve a two-decimal distance for ordinary cells. A long timer only scales its own cell. */
internal fun gridNumeralSizes(samples: List<String>, fits: (String, Int) -> Boolean): List<Int> {
    fun largestSize(sample: String, limit: Int): Int {
        if (fits(sample, limit)) return limit
        var low = 1
        var high = limit - 1
        while (low < high) {
            val middle = (low + high + 1) / 2
            if (fits(sample, middle)) low = middle else high = middle - 1
        }
        return low
    }

    val standard = "88.88"
    val commonSize = largestSize(standard, 112)
    val byFormat = hashMapOf(standard to commonSize)
    return samples.map { sample -> byFormat.getOrPut(sample) { largestSize(sample, commonSize) } }
}

@Composable
internal fun rememberGridNumeralSizes(values: List<String>, widthPx: Int, heightPx: Int): List<Int> {
    val samples = remember(values) { values.map(::gridNumeralSample) }
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer(cacheSize = 0)
    return remember(samples, widthPx, heightPx, density, measurer) {
        // Measure actual sp sizes including Android 14 nonlinear scaling.
        gridNumeralSizes(samples) { sample, size ->
            val fontSize = size.sp
            // The italic 7 extends 24/1000 em beyond its tabular advance in RaceFont.
            val overhang = with(density) { ceil(fontSize.toPx() * .025f).toInt() }
            val style = TextStyle(fontFamily = RaceFont, fontSize = fontSize, lineHeight = (size * 1.06f).sp,
                fontFeatureSettings = "tnum", letterSpacing = 0.sp)
            val bounds = measurer.measure(sample, style, maxLines = 1, softWrap = false).size
            bounds.width + overhang <= widthPx && bounds.height <= heightPx
        }
    }
}
