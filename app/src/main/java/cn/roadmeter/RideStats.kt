package cn.roadmeter

/** Updated from the same active samples that are written to storage. */
internal class RideTotals(
    private var powerSum: Long = 0,
    private var powerCount: Long = 0,
    private var heartSum: Long = 0,
    private var heartCount: Long = 0,
    maxPower: Int? = null,
    maxSpeed: Double? = null,
    private var estimateSum:Double=0.0, private var estimateCount:Long=0, estimateMax:Double?=null
) {
    var powerMax: Int? = maxPower
        private set
    var speedMax: Double? = maxSpeed
        private set
    val avgPower get() = if (powerCount == 0L) null else powerSum.toDouble() / powerCount
    val avgHr get() = if (heartCount == 0L) null else heartSum.toDouble() / heartCount
    val avgEstimate get() = if (estimateCount > 0) estimateSum / estimateCount else null
    var peakEstimate:Double?=estimateMax
        private set

    fun avgSpeedKmh(distanceM: Double, activeMs: Long): Double? {
        return rideAverageSpeed(distanceM, activeMs, speedMax)
    }
    fun add(power: Int?, hr: Int?, speed: Double?, estimate:Double?=null) {
        if (estimate!=null && estimate.isFinite() && estimate>=0) {
            estimateSum+=estimate
            estimateCount++
            peakEstimate=maxOf(peakEstimate ?: estimate,estimate)
        }
        if (power != null) {
            powerSum += power.toLong()
            powerCount++
            powerMax = maxOf(powerMax ?: power, power)
        }
        if (hr != null) {
            heartSum += hr.toLong()
            heartCount++
        }
        if (speed != null) speedMax = maxOf(speedMax ?: speed, speed)
    }
}

/** Each physical measurement can contribute to at most one recorded second. */
internal class ObservationGate {
    private var lastAt = 0L
    fun accept(stampMs: Long?, segmentStartMs: Long): Boolean {
        if (stampMs == null || stampMs <= lastAt || stampMs < segmentStartMs) return false
        lastAt = stampMs
        return true
    }
}

/** Map a monotonic sensor stamp into the ride's wall-time timeline, without following wall-clock adjustments. */
internal fun observationOnRideClock(wall:Long,now:Long,stamp:Long?):Long? =
    stamp?.takeIf {it>0 && it<=now}?.let {wall-(now-it)}

/** Fixed-width timeline keyed by elapsed ride seconds, including pauses. */
internal class RideTrends {
    private val powers = arrayOfNulls<Int>(60)
    private val estimates = arrayOfNulls<Double>(60)
    private val speeds = arrayOfNulls<Double>(60)
    private var latest = -1L
    private var breakSecond = -1L
    private var dirty = true
    private var powerSnapshot: List<Int?> = emptyList()
    private var estimateSnapshot: List<Double?> = emptyList()
    private var speedSnapshot: List<Double?> = emptyList()
    val powerSeries: List<Int?> get() { snapshot(); return powerSnapshot }
    val estimateSeries: List<Double?> get() { snapshot(); return estimateSnapshot }
    val speedSeries: List<Double?> get() { snapshot(); return speedSnapshot }

    fun advance(second: Long) {
        if (second <= latest) return
        val from = maxOf(latest + 1, second - 59)
        for (s in from..second) {
            val i = (s % 60).toInt()
            powers[i] = null
            estimates[i] = null
            speeds[i] = null
        }
        latest = second
        dirty = true
    }
    fun record(second: Long, power: Int?, speed: Double?, estimatedPower: Double?=null) {
        advance(second)
        if (second < 0 || second != latest || second == breakSecond) return
        val i = (second % 60).toInt()
        powers[i] = power
        estimates[i] = estimatedPower
        speeds[i] = speed
        dirty = true
    }
    fun pauseAt(second: Long) {
        if (second < latest || second < 0) return
        advance(second)
        breakSecond = second
        val i = (second % 60).toInt()
        powers[i] = null
        estimates[i] = null
        speeds[i] = null
        dirty = true
    }
    private fun snapshot() {
        if (!dirty) return
        val first = latest - 59
        powerSnapshot = List(60) { i -> if (first+i < 0) null else powers[((first+i)%60).toInt()] }
        estimateSnapshot = List(60) { i -> if (first+i < 0) null else estimates[((first+i)%60).toInt()] }
        speedSnapshot = List(60) { i -> if (first+i < 0) null else speeds[((first+i)%60).toInt()] }
        dirty = false
    }
}

internal fun rideAverageSpeed(distanceM: Double, activeMs: Long, maxSpeed: Double?): Double? {
    if (activeMs <= 0 || (distanceM == 0.0 && maxSpeed == null)) return null
    return distanceM * 3600.0 / activeMs
}

internal const val autoResumeDelayMs = 3000L
private const val autoResumeSpeedKmh = 4.0

/** Use the same GNSS speed as AutoPauseDetector, never the smoothed display speed. */
internal val Live.autoPauseHint: String?
    get() = when {
        state != "autoPaused" -> null
        gps == GpsSignal.Disabled -> "定位已关闭"
        gps.access == GpsAccess.NO_PERMISSION -> "需定位权限"
        gps == GpsSignal.Unsupported || gps == GpsSignal.Unavailable -> "定位不可用"
        !navigationFixReady -> "等待定位"
        (recordedSpeedKmh ?: 0.0) > autoResumeSpeedKmh -> "检测到移动"
        else -> "起步后继续"
    }

/** Confirm auto-pause/resume with distinct GNSS fixes; one retained reading cannot prove sustained motion. */
internal class AutoPauseDetector {
    private var lastFix=0L
    var conditionSinceMs: Long?=null
        private set
    fun reset() { lastFix=0; conditionSinceMs=null }
    fun transition(state: String, speedKmh: Double?, fixMs: Long): Boolean {
        if(speedKmh==null || (state!="recording" && state!="autoPaused")) { reset(); return false }
        if(fixMs<=lastFix) return false
        if(lastFix!=0L && fixMs-lastFix>5000) conditionSinceMs=null
        lastFix=fixMs
        val qualifies=if(state=="recording") speedKmh<2.0 else speedKmh>autoResumeSpeedKmh
        if(!qualifies) { conditionSinceMs=null; return false }
        val since=conditionSinceMs ?: fixMs.also { conditionSinceMs=it }
        return fixMs-since>=if(state=="recording") 8000L else autoResumeDelayMs
    }
}
