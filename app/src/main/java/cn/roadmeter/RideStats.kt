package cn.roadmeter

/** Updated from the same active samples that are written to storage. */
internal class RideTotals(
    private var powerSum: Long = 0,
    private var powerCount: Long = 0,
    private var heartSum: Long = 0,
    private var heartCount: Long = 0,
    maxPower: Int? = null,
    maxSpeed: Double? = null
) {
    var powerMax: Int? = maxPower
        private set
    var speedMax: Double? = maxSpeed
        private set
    val avgPower get() = if (powerCount == 0L) null else powerSum.toDouble() / powerCount
    val avgHr get() = if (heartCount == 0L) null else heartSum.toDouble() / heartCount

    fun avgSpeedKmh(distanceM: Double, activeMs: Long): Double? {
        return rideAverageSpeed(distanceM, activeMs, speedMax)
    }
    fun add(power: Int?, hr: Int?, speed: Double?) {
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

/** Fixed-width timeline keyed by elapsed ride seconds, including pauses. */
internal class RideTrends {
    private val powers = arrayOfNulls<Int>(60)
    private val speeds = arrayOfNulls<Double>(60)
    private var latest = -1L
    private var breakSecond = -1L
    private var dirty = true
    private var powerSnapshot: List<Int?> = emptyList()
    private var speedSnapshot: List<Double?> = emptyList()
    val powerSeries: List<Int?> get() { snapshot(); return powerSnapshot }
    val speedSeries: List<Double?> get() { snapshot(); return speedSnapshot }

    fun advance(second: Long) {
        if (second <= latest) return
        val from = maxOf(latest + 1, second - 59)
        for (s in from..second) {
            val i = (s % 60).toInt()
            powers[i] = null
            speeds[i] = null
        }
        latest = second
        dirty = true
    }
    fun record(second: Long, power: Int?, speed: Double?) {
        advance(second)
        if (second < 0 || second != latest || second == breakSecond) return
        val i = (second % 60).toInt()
        powers[i] = power
        speeds[i] = speed
        dirty = true
    }
    fun pauseAt(second: Long) {
        if (second < latest || second < 0) return
        advance(second)
        breakSecond = second
        val i = (second % 60).toInt()
        powers[i] = null
        speeds[i] = null
        dirty = true
    }
    private fun snapshot() {
        if (!dirty) return
        val first = latest - 59
        powerSnapshot = List(60) { i -> if (first+i < 0) null else powers[((first+i)%60).toInt()] }
        speedSnapshot = List(60) { i -> if (first+i < 0) null else speeds[((first+i)%60).toInt()] }
        dirty = false
    }
}

internal fun rideAverageSpeed(distanceM: Double, activeMs: Long, maxSpeed: Double?): Double? {
    if (activeMs <= 0 || (distanceM == 0.0 && maxSpeed == null)) return null
    return distanceM * 3600.0 / activeMs
}

/** Confirm auto-pause/resume with distinct GNSS fixes; one retained reading cannot prove sustained motion. */
internal class AutoPauseDetector {
    private var lastFix=0L
    private var conditionSince: Long?=null
    fun reset() { lastFix=0; conditionSince=null }
    fun transition(state: String, speedKmh: Double?, fixMs: Long): Boolean {
        if(speedKmh==null || (state!="recording" && state!="autoPaused")) { reset(); return false }
        if(fixMs<=lastFix) return false
        if(lastFix!=0L && fixMs-lastFix>5000) conditionSince=null
        lastFix=fixMs
        val qualifies=if(state=="recording") speedKmh<2.0 else speedKmh>4.0
        if(!qualifies) { conditionSince=null; return false }
        val since=conditionSince ?: fixMs.also { conditionSince=it }
        return fixMs-since>=if(state=="recording") 8000L else 3000L
    }
}
