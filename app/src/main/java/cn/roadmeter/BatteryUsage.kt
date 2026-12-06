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
    val rateObservationMs: Long = 0L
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

/**
 * Integrates known adjacent observation intervals only. A discharge run uses net start/end loss,
 * rather than summing every downward step, so a 80→79→80→79 gauge wobble counts once.
 */
fun summarizeBattery(samples: List<BatterySample>): BatterySummary {
    var observed = 0L; var unplugged = 0L; var plugged = 0L; var charging = 0L; var screen = 0L
    var gaps = 0; var loss = 0; var rateTime = 0L
    var runStart: Int? = null; var runEnd: Int? = null; var runMs = 0L
    var recentLoss = 0; var recentMs = 0L
    fun finishRun() {
        if (runStart != null && runEnd != null) {
            val net = (runStart!! - runEnd!!).coerceAtLeast(0)
            loss += net; rateTime += runMs
            recentLoss = net; recentMs = runMs
        } else { recentLoss = 0; recentMs = 0L }
        runStart = null; runEnd = null; runMs = 0
    }
    for (i in 1 until samples.size) {
        val a = samples[i - 1]; val b = samples[i]
        if (!connectedBatterySamples(a, b)) {
            finishRun(); recentLoss = 0; recentMs = 0; gaps++; continue
        }
        val dt = b.monotonicMs - a.monotonicMs
        observed += dt
        // State transitions are observed at b; a is the state throughout the preceding interval.
        if (a.screenOn) screen += dt
        if (a.plugged == true) plugged += dt
        if (a.charging == true) charging += dt
        if (a.plugged == false) unplugged += dt
        val from = a.levelPercent?.takeIf { it in 0..100 }
        val to = b.levelPercent?.takeIf { it in 0..100 }
        // Coarse gauges can wobble by 1%; bigger jumps are excluded rather than turned into rates.
        val valid = a.plugged == false && b.plugged == false && a.charging == false && b.charging == false &&
            from != null && to != null && kotlin.math.abs(to - from) <= 2
        if (valid) {
            if (runStart == null) runStart = from
            runEnd = to; runMs += dt
        } else {
            finishRun(); recentLoss = 0; recentMs = 0
        }
    }
    // Only the run reaching the current sample can support a remaining-time estimate.
    if (runStart != null) finishRun() else { recentLoss = 0; recentMs = 0 }
    val rate = if (rateTime >= BATTERY_RATE_MIN_MS && loss >= 3) loss * 3_600_000.0 / rateTime else null
    val last = samples.lastOrNull()
    val current = last?.levelPercent?.takeIf { it in 0..100 }
    val remaining = if (last?.plugged == false && last.charging == false && current != null &&
        recentMs >= BATTERY_RATE_MIN_MS && recentLoss >= 3) {
        // Round down to 15-minute steps; coarse battery percentages cannot justify minute precision.
        ((current.toDouble() * recentMs / recentLoss / 60_000L).toLong() / 15L * 15L).takeIf { it in 15..1440 }
    } else null
    return BatterySummary(samples.size,
        samples.firstOrNull()?.levelPercent?.takeIf { it in 0..100 }, current,
        loss, observed, unplugged, plugged, charging, screen,
        samples.mapNotNull { it.temperatureC?.takeIf { t -> t.isFinite() && t in -20.0..80.0 } }.maxOrNull(),
        rate, remaining, gaps, rateTime)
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
