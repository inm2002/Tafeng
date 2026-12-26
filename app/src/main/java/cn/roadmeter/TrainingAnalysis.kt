package cn.roadmeter

import kotlin.math.roundToInt

internal enum class TrainingMetric(val label: String, val unit: String, val decimals: Int) {
    POWER("实测功率", "W", 0), HEART("心率", "bpm", 0), SPEED("速度", "km/h", 1),
    CADENCE("踏频", "rpm", 0), ALTITUDE("海拔", "m", 0), GRADE("坡度", "%", 1),
    PRESSURE("实测气压", "hPa", 1), TEMPERATURE("气温", "°C", 1),
    WEATHER_PRESSURE("地面气压", "hPa", 1), WIND("风速", "m/s", 1),
    HEADWIND("迎风分量估算", "m/s", 1), RESISTANCE_POWER("阻力功率估算", "W", 0), CYCLING_ESTIMATE("骑行功率估算", "W", 0);

    val isForecast get() = this == TEMPERATURE || this == WEATHER_PRESSURE || this == WIND
    val legendLabel get() = if (isForecast) "$label · 沿途天气" else label
    val isModelPower get() = this == CYCLING_ESTIMATE || this == RESISTANCE_POWER
    val isEstimate get() = this == HEADWIND || isModelPower
    val isEnvironment get() = this == PRESSURE || isForecast || this == HEADWIND

    fun measurement(s: Sample): Double? = when (this) {
        POWER -> s.power?.toDouble()
        HEART -> s.hr?.takeIf { it > 0 }?.toDouble()
        SPEED -> s.speedKmh
        CADENCE -> s.cadence?.toDouble()
        ALTITUDE -> s.altitudeM
        GRADE -> s.grade
        PRESSURE -> s.pressureHpa
        TEMPERATURE -> s.temperatureC
        WEATHER_PRESSURE -> s.weatherPressureHpa
        WIND -> s.windSpeedMps
        HEADWIND -> s.headwindMps
        RESISTANCE_POWER -> s.estimatedPowerW
        CYCLING_ESTIMATE -> s.cyclingEstimateW
    }?.takeIf { it.isFinite() }
}

internal data class PowerEffort(val seconds: Int, val watts: Double, val startSec: Long) {
    val endSec get() = startSec + seconds - 1
}

/** The recorder targets 1 Hz. A boundary, skipped second or timestamp discontinuity ends a run. */
internal fun consecutiveRecordedSlots(previous: Sample, current: Sample): Boolean =
    consecutiveRecordedSlots(previous.timeMs, previous.elapsedSec, previous.segment,
        current.timeMs, current.elapsedSec, current.segment)

internal fun consecutiveRecordedSlots(lastTimeMs: Long, lastElapsedSec: Long, lastSegment: Int,
                                     timeMs: Long, elapsedSec: Long, segment: Int): Boolean =
    segment == lastSegment && elapsedSec - lastElapsedSec == 1L && timeMs - lastTimeMs in 500L..1500L

internal data class PowerCoverage(
    val recordedSlots: Int, val measuredSlots: Int, val longestRunSlots: Int, val coveredMs: Long
) {
    val missingSlots get() = recordedSlots - measuredSlots
}

private val overviewPowerDurations = listOf(5, 60, 300, 1200)
private data class RecordedPower(val efforts: List<PowerEffort>, val coverage: PowerCoverage, val zones: List<Int>)

/** Every measured slot has equal weight, including coasting. Ties keep the earliest window. */
private fun analyzePower(samples: List<Sample>, durations: List<Int>, ftp: Int): RecordedPower {
    require(durations.all { it > 0 })
    val widths = durations.distinct().sorted().filter { it <= samples.size }
    // Store cumulative sums for the last longest window. Shorter durations share the same history.
    val prefix = LongArray((widths.lastOrNull() ?: 0) + 1)
    val bestSums = LongArray(widths.size) { Long.MIN_VALUE }
    val bestStarts = LongArray(widths.size)
    val zones = IntArray(7)
    var recorded = 0
    var measured = 0
    var coveredMs = 0L
    var longest = 0
    var run = 0
    var cursor = 0
    var previous: Sample? = null
    for ((index, sample) in samples.withIndex()) {
        if (!samples.sensorSlot(index)) continue
        recorded++
        val watts = sample.power
        if (watts == null) {
            previous = null
            continue
        }
        val last = previous
        if (last != null && consecutiveRecordedSlots(last, sample)) {
            coveredMs += sample.timeMs - last.timeMs
        } else {
            run = 0
            cursor = 0
            prefix[0] = 0L
        }
        previous = sample
        measured++
        run++
        longest = maxOf(longest, run)
        if (ftp > 0) zones[powerZone(watts * 100.0 / ftp) - 1]++

        val endSum = prefix[cursor] + watts
        cursor = (cursor + 1) % prefix.size
        prefix[cursor] = endSum
        for (j in widths.indices) {
            val width = widths[j]
            if (width > run) break
            val start = if (cursor >= width) cursor - width else prefix.size - (width - cursor)
            val sum = endSum - prefix[start]
            if (sum > bestSums[j]) {
                bestSums[j] = sum
                bestStarts[j] = sample.elapsedSec - width + 1
            }
        }
    }
    val efforts = widths.mapIndexedNotNull { i, width ->
        if (bestSums[i] == Long.MIN_VALUE) null else PowerEffort(width, bestSums[i].toDouble() / width, bestStarts[i])
    }
    return RecordedPower(efforts, PowerCoverage(recorded, measured, longest, coveredMs), zones.toList())
}

internal fun bestPowerEfforts(samples: List<Sample>, durations: List<Int> = overviewPowerDurations): List<PowerEffort> =
    analyzePower(samples, durations, ftp = 0).efforts

internal const val ftpTestSeconds = 20 * 60

internal fun ftpFromTestAverage(watts: Double): Int? =
    watts.takeIf { it.isFinite() && it > 0 && it <= 2500 }
        ?.let { (it * .95).roundToInt() }?.takeIf { it > 0 }

/** Both endpoints are included, matching the recorder and the history range selector. */
internal fun selectedFtpEffort(samples: List<Sample>, start: Long, end: Long, simulated: Boolean): PowerEffort? {
    if (simulated || end - start + 1 != ftpTestSeconds.toLong()) return null
    val selected = analysisSamplesInRange(samples, start, end)
    if (selected.any { (it.power ?: 0) < 0 }) return null
    return bestPowerEfforts(selected, listOf(ftpTestSeconds)).singleOrNull()
        ?.takeIf { it.startSec == start && ftpFromTestAverage(it.watts) != null }
}

internal data class TracePoint(val sec: Long, val value: Double, val run: Int)
internal data class TrainingTrace(
    val points: List<TracePoint>, val low: Double, val high: Double, val average: Double, val count: Int
)

/** Keep the first, low, high and last observation in each horizontal bin, in time order. */
internal fun trainingTrace(
    samples: List<Sample>, metric: TrainingMetric, startSec: Long, endSec: Long, bins: Int = 320
): TrainingTrace {
    require(bins > 0)
    val points = ArrayList<TracePoint>(bins * 4)
    val span = (endSec - startSec).coerceAtLeast(1)
    var rangeLow = Double.POSITIVE_INFINITY
    var rangeHigh = Double.NEGATIVE_INFINITY
    var sum = 0.0
    var count = 0
    var bin = -1
    var first: TracePoint? = null
    var low: TracePoint? = null
    var high: TracePoint? = null
    var last: TracePoint? = null
    fun flush() {
        points.addAll(listOfNotNull(first, low, high, last).distinct().sortedBy { it.sec })
    }
    var previous: Sample? = null
    var run = 0
    for ((index, s) in samples.withIndex()) {
        if (s.elapsedSec < startSec) continue
        if (s.elapsedSec > endSec) break
        if (!samples.sensorSlot(index)) continue
        val v = metric.measurement(s)
        if (v == null) {
            previous = null
            continue
        }
        if (previous == null || !consecutiveRecordedSlots(previous, s)) run++
        previous = s
        val p = TracePoint(s.elapsedSec, v, run)
        val nextBin = ((s.elapsedSec - startSec).toDouble() / span * bins).toInt().coerceAtMost(bins - 1)
        if (bin != nextBin) {
            flush()
            first = p
            low = p
            high = p
            bin = nextBin
        }
        if (v < checkNotNull(low).value) low = p
        if (v > checkNotNull(high).value) high = p
        last = p
        rangeLow = minOf(rangeLow, v)
        rangeHigh = maxOf(rangeHigh, v)
        sum += v
        count++
    }
    flush()
    return TrainingTrace(points, rangeLow, rangeHigh, if (count == 0) 0.0 else sum / count, count)
}

internal data class TrainingLap(val lap: Lap, val power: Double?, val heart: Double?,
                               val firstSample: Int, val afterLastSample: Int)
internal fun trainingLaps(laps: List<Lap>, samples: List<Sample>): List<TrainingLap> {
    var index = 0
    return laps.map { lap ->
        var watts = 0L
        var powerCount = 0
        var heart = 0L
        var heartCount = 0
        // A boundary sample belongs to the lap ending there, as in the recorder and FIT exporter.
        while (index < samples.size && samples[index].timeMs < lap.startMs) index++
        val first = index
        while (index < samples.size && samples[index].timeMs <= lap.endMs) {
            val s = samples[index++]
            if (index < samples.size && samples[index].timeMs <= lap.endMs && !samples.sensorSlot(index-1)) continue
            s.power?.let { watts += it; powerCount++ }
            s.hr?.takeIf { it > 0 }?.let { heart += it; heartCount++ }
        }
        TrainingLap(lap, if (powerCount > 0) watts.toDouble() / powerCount else null,
            if (heartCount > 0) heart.toDouble() / heartCount else null, first, index)
    }
}

internal data class TrainingReview(
    val ride: Ride, val samples: List<Sample>, val route: List<List<RoutePoint>>,
    val laps: List<TrainingLap>, val metrics: List<TrainingMetric>, val efforts: List<PowerEffort>,
    val zoneCounts: List<Int>, val ftp: Int, val powerCoverage: PowerCoverage, val physicsProfile: RiderPhysicsProfile? = null,
    val pauses:List<ReplayPause> = emptyList(), val powerEstimate: HistoryPowerEstimate? = null
) {
    val endSec = maxOf(ride.elapsedSec, samples.lastOrNull()?.elapsedSec ?: 0L)
    val powerModels = listOf(TrainingMetric.CYCLING_ESTIMATE, TrainingMetric.RESISTANCE_POWER).filter { it in metrics }
}

internal data class HistoryPowerEstimate(val metric:TrainingMetric,val meanW:Double,val peakW:Double,val count:Int)

private fun historyPowerEstimate(metrics:List<TrainingMetric>,samples:List<Sample>): HistoryPowerEstimate? {
    // Keep the entire summary on one model, including when individual seconds lack dynamic power.
    val metric = when {
        TrainingMetric.CYCLING_ESTIMATE in metrics -> TrainingMetric.CYCLING_ESTIMATE
        TrainingMetric.RESISTANCE_POWER in metrics -> TrainingMetric.RESISTANCE_POWER
        else -> return null
    }
    var sum = 0.0
    var peak = Double.NEGATIVE_INFINITY
    var count = 0
    for (sample in samples) {
        val watts = metric.measurement(sample) ?: continue
        sum += watts
        peak = maxOf(peak, watts)
        count++
    }
    return if (count > 0) HistoryPowerEstimate(metric,sum / count,peak,count) else null
}

/** Keep unmerged stop positions. Ordinary duplicate slots still use the final reading. */
internal fun historyObservations(samples: List<Sample>) =
    samples.filterIndexed { index, _ ->
        samples.sensorSlot(index) || samples.supplementalPosition(index)
    }

internal fun trainingReview(ride: Ride, samples: List<Sample>, laps: List<Lap>, ftp: Int,
                            physicsProfile: RiderPhysicsProfile? = null): TrainingReview {
    val observations = historyObservations(samples)
    val metrics = TrainingMetric.entries.filter { metric -> observations.any { metric.measurement(it) != null } }
    val power = analyzePower(observations, overviewPowerDurations, ftp)
    return TrainingReview(ride, observations, routeSegments(observations), trainingLaps(laps, observations), metrics,
        power.efforts, power.zones, ftp, power.coverage, physicsProfile,
        powerEstimate=historyPowerEstimate(metrics,observations))
}
