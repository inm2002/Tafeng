package cn.roadmeter

internal data class RecordedWork(val kilojoules: Double, val coveredSeconds: Long)

/** Signed trapezoidal power integral across adjacent seconds in the same recording segment. */
internal fun recordedWork(samples: List<Sample>): RecordedWork? =
    measuredPowerIntegral(samples)?.recordedWork()

internal data class HeartBand(val lower: Int, val upper: Int, val samples: Int)

internal data class ChartBounds(val floor: Double, val ceiling: Double)

/** Keep nearly flat readings legible without turning sensor noise into a large apparent climb. */
internal fun chartBounds(metric: TrainingMetric, low: Double, high: Double): ChartBounds {
    val minimumSpan = when (metric) {
        TrainingMetric.ALTITUDE, TrainingMetric.SPEED -> 10.0
        TrainingMetric.GRADE -> 4.0
        TrainingMetric.POWER, TrainingMetric.RESISTANCE_POWER, TrainingMetric.CYCLING_ESTIMATE -> 50.0
        TrainingMetric.HEART, TrainingMetric.CADENCE -> 20.0
        TrainingMetric.PRESSURE, TrainingMetric.WEATHER_PRESSURE -> 6.0
        TrainingMetric.TEMPERATURE -> 4.0
        TrainingMetric.WIND, TrainingMetric.HEADWIND -> 2.0
    }
    val span = maxOf(high - low, minimumSpan)
    val center = (high + low) / 2
    val signed = metric == TrainingMetric.ALTITUDE || metric == TrainingMetric.GRADE ||
        metric == TrainingMetric.HEADWIND || metric == TrainingMetric.TEMPERATURE || low < 0
    val floor = (center - span * .6).let { if (signed) it else it.coerceAtLeast(0.0) }
    return ChartBounds(floor, maxOf(center + span * .7, floor + minimumSpan))
}

internal data class WeatherPeriod(
    val startSec: Long, val endSec: Long, val segment: Int, val forecastTimeMs: Long?,
    val windDirection: String, val weather: String, val windSpeedMps: Double?, val count: Int
)

/** Directions are circular categories, never a 359-to-1 degree line or arithmetic average.
 * Repeated model values describe recorded-slot coverage, not independent measurements. */
internal fun weatherPeriods(samples: List<Sample>, start: Long, end: Long): List<WeatherPeriod> {
    val periods = mutableListOf<WeatherPeriod>()
    samples.forEachIndexed { index, s ->
        if (s.elapsedSec !in start..end ||
            (index < samples.lastIndex && samples[index + 1].elapsedSec == s.elapsedSec)) return@forEachIndexed
        val wind = s.windSpeedMps?.takeIf { it.isFinite() && it >= 0 }
        val direction = if (wind == 0.0) "静风" else windDirectionText(s.windFromDegrees)
        if (wind == null && s.weatherCode == null && s.weatherText == null && direction == "—") return@forEachIndexed
        val weather = s.weatherText ?: weatherDescription(s.weatherCode)
        val previous = periods.lastOrNull()
        if (previous != null && previous.endSec + 1 == s.elapsedSec && previous.segment == s.segment &&
            previous.forecastTimeMs == s.weatherTimeMs && previous.windDirection == direction &&
            previous.weather == weather && previous.windSpeedMps == wind) {
            periods[periods.lastIndex] = previous.copy(endSec = s.elapsedSec, count = previous.count + 1)
        } else periods += WeatherPeriod(s.elapsedSec, s.elapsedSec, s.segment, s.weatherTimeMs,
            direction, weather, wind, 1)
    }
    return periods
}

/** Actual recorded slots only; paused wall-clock seconds are not sensor dropouts. */
internal fun recordedSecondCount(samples: List<Sample>, start: Long, end: Long): Int =
    samples.indices.count { index -> samples[index].elapsedSec in start..end &&
        (index == samples.lastIndex || samples[index + 1].elapsedSec != samples[index].elapsedSec) }

/** Absolute 20 bpm bands describe the observations without inferring a personal maximum heart rate. */
internal fun heartDistribution(samples: List<Sample>): List<HeartBand> {
    val counts = sortedMapOf<Int, Int>()
    samples.forEachIndexed { index, sample ->
        if (index < samples.lastIndex && samples[index + 1].elapsedSec == sample.elapsedSec) return@forEachIndexed
        val heart = sample.hr?.takeIf { it > 0 } ?: return@forEachIndexed
        val lower = heart / 20 * 20
        counts[lower] = (counts[lower] ?: 0) + 1
    }
    return counts.map { (lower, count) -> HeartBand(lower, lower + 19, count) }
}
