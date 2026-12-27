package cn.roadmeter

/** Whole-phone observations. They must never be presented as per-app energy attribution. */
data class BatterySample(
    val timeMs: Long,
    val rideElapsedMs: Long,
    val monotonicMs: Long,
    val session: String,
    val levelPercent: Int?,
    val temperatureC: Double?,
    val plugged: Boolean?,
    val charging: Boolean?,
    val screenOn: Boolean,
    val powerSave: Boolean,
    val currentMa: Double? = null
)

data class BatterySummary(
    val sampleCount: Int,
    val startPercent: Int?,
    val endPercent: Int?,
    val dischargePercent: Int,
    val observedMs: Long,
    val dischargingMs: Long,
    val pluggedMs: Long,
    val chargingMs: Long,
    val screenOnMs: Long,
    val peakTemperatureC: Double?,
    val dropPerHour: Double?,
    val estimatedRemainingMinutes: Long?,
    val gapCount: Int,
    /** Time actually admitted to the rate calculation, excluding unknown/charging/gauge jumps. */
    val rateObservationMs: Long = 0L,
    val currentRunDropPerHour: Double? = null
)

internal const val BATTERY_SAMPLE_INTERVAL_MS = 60_000L
internal const val BATTERY_MAX_GAP_MS = 125_000L
private const val BATTERY_RATE_MIN_MS = 30 * 60_000L

/** A sampling session ends on process recovery; elapsedRealtime from different boots is never mixed. */
internal fun connectedBatterySamples(a: BatterySample, b: BatterySample): Boolean =
    a.session == b.session && b.monotonicMs - a.monotonicMs in 1..BATTERY_MAX_GAP_MS &&
        b.rideElapsedMs >= a.rideElapsedMs

/** Inspect a real observation without borrowing a level from the other side of a recording gap. */
internal fun batterySampleAt(samples:List<BatterySample>, elapsedMs:Long):BatterySample? {
    val index=samples.binarySearchBy(elapsedMs) {it.rideElapsedMs}
    if(index>=0)return samples[index]
    val next=-index-1
    val left=samples.getOrNull(next-1) ?: return null
    val right=samples.getOrNull(next) ?: return null
    if(!connectedBatterySamples(left,right))return null
    return if(elapsedMs-left.rideElapsedMs<=right.rideElapsedMs-elapsedMs) left else right
}

/** Both historical reports and live recording use exactly the same interval accounting. */
fun summarizeBattery(samples: List<BatterySample>): BatterySummary = BatteryAccumulator(samples).summary()

/**
 * Keep the last observation and the open discharge run. A summary is read-only, so
 * a gauge wobble 80→79→80→79 counts once even when the UI reads after each step.
 */
internal class BatteryAccumulator(samples: List<BatterySample> = emptyList()) {
    private var last: BatterySample? = null
    private var count = 0
    private var firstLevel: Int? = null
    private var peakTemperature: Double? = null
    private var observedMs = 0L
    private var unpluggedMs = 0L
    private var pluggedMs = 0L
    private var chargingMs = 0L
    private var screenMs = 0L
    private var gaps = 0
    private var completedLoss = 0
    private var completedMs = 0L
    private var runStart: Int? = null
    private var runMs = 0L

    init { samples.forEach(::add) }

    private val BatterySample.level get() = levelPercent?.takeIf { it in 0..100 }

    fun add(sample: BatterySample) {
        val prior = last
        if (prior == null) firstLevel = sample.level else interval(prior, sample)
        last = sample
        count++
        sample.temperatureC?.takeIf { it in -20.0..80.0 }?.let {
            peakTemperature = maxOf(peakTemperature ?: it, it)
        }
    }

    private fun interval(a: BatterySample, b: BatterySample) {
        if (!connectedBatterySamples(a, b)) {
            gaps++
            endRun(a.level)
            return
        }
        // A state change at b applies from b onwards, never to this interval.
        val dt = b.monotonicMs - a.monotonicMs
        observedMs += dt
        if (a.screenOn) screenMs += dt
        if (a.plugged == true) pluggedMs += dt
        if (a.plugged == false) unpluggedMs += dt
        if (a.charging == true) chargingMs += dt
        val from = a.level
        val to = b.level
        if (a.plugged == false && b.plugged == false && a.charging == false && b.charging == false &&
            from != null && to != null && kotlin.math.abs(to - from) <= 2) {
            if (runStart == null) runStart = from
            runMs += dt
        } else endRun(from)
    }

    private fun runLoss(level: Int?): Int {
        val start = runStart ?: return 0
        return (start - checkNotNull(level)).coerceAtLeast(0)
    }

    private fun endRun(level: Int?) {
        completedLoss += runLoss(level)
        completedMs += runMs
        runStart = null
        runMs = 0
    }

    private fun hourlyRate(loss: Int, ms: Long): Double? =
        if (ms >= BATTERY_RATE_MIN_MS && loss >= 3) loss * 3_600_000.0 / ms else null

    fun summary(): BatterySummary {
        val level = last?.level
        val recentLoss = runLoss(level)
        val loss = completedLoss + recentLoss
        val rateMs = completedMs + runMs
        val recentRate = hourlyRate(recentLoss, runMs)
        // Only the uninterrupted run reaching the current reading supports a forecast.
        val remaining = if (recentRate != null && level != null) {
            ((level.toDouble() * runMs / recentLoss / 60_000L).toLong() / 15L * 15L).takeIf { it in 15..1440 }
        } else null
        return BatterySummary(count, firstLevel, level, loss, observedMs, unpluggedMs, pluggedMs,
            chargingMs, screenMs, peakTemperature, hourlyRate(loss, rateMs), remaining, gaps, rateMs, recentRate)
    }
}

internal data class BatteryRideAnalysis(val ride:Ride,val summary:BatterySummary)
internal data class BatteryOverview(
    val rides:Int,val observedMs:Long,val screenOnMs:Long,val pluggedMs:Long,
    val qualifiedRides:Int,val rate:Double?,val peakTemperatureC:Double?,val gapRides:Int
)

/** Weight usable ride rates by their valid observation time, never average percentages by ride. */
internal fun batteryOverview(records:List<BatteryRideAnalysis>):BatteryOverview {
    val real=records.filter {it.ride.status=="saved" && !it.ride.isSimulated && it.summary.sampleCount>0}
    val usable=real.filter {it.summary.dropPerHour?.isFinite()==true && it.summary.rateObservationMs>0}
    val rateMs=usable.sumOf {it.summary.rateObservationMs}
    return BatteryOverview(real.size,real.sumOf {it.summary.observedMs},real.sumOf {it.summary.screenOnMs},
        real.sumOf {it.summary.pluggedMs},usable.size,
        if(rateMs>0)usable.sumOf {it.summary.dropPerHour!!*it.summary.rateObservationMs}/rateMs else null,
        real.mapNotNull {it.summary.peakTemperatureC}.maxOrNull(),real.count {it.summary.gapCount>0})
}

/** Pure scheduling policy used by the Android receiver and tests; no timers or wake locks. */
internal class BatterySamplingGate {
    private var active = false
    private var last: BatterySample? = null
    fun start() { active = true; last = null }
    fun stop() { active = false; last = null }
    fun accept(next: BatterySample, force: Boolean = false): Boolean {
        if (!active) return false
        val old = last
        val transition = old == null || old.levelPercent != next.levelPercent || old.plugged != next.plugged ||
            old.charging != next.charging || old.screenOn != next.screenOn || old.powerSave != next.powerSave
        if (!force && !transition && next.monotonicMs - old!!.monotonicMs < BATTERY_SAMPLE_INTERVAL_MS) return false
        if (old != null && next.monotonicMs <= old.monotonicMs) return false
        last = next
        return true
    }
}
