package cn.roadmeter

import kotlin.math.abs
import kotlin.math.ceil

/** Minutes are a coarse range, never a promise that the phone will make it to the finish. */
data class PhoneEndurance(val minutes: Int, val fromHistory: Boolean) {
    val durationLabel: String get() = when {
        minutes < 15 -> "不足 15 分钟"
        minutes < 60 -> "约 $minutes 分钟"
        minutes % 60 == 0 -> "约 ${minutes/60} 小时"
        else -> "约 ${minutes/60} 小时 ${minutes%60} 分"
    }
}

internal enum class FinishMargin(val label: String) {
    SHORT("电量可能撑不到终点"), TIGHT("到终点电量可能偏低"), ENOUGH("预计可骑到终点")
}

internal fun PhoneEndurance.margin(etaMinutes: Int?): FinishMargin? = when {
    etaMinutes == null || etaMinutes <= 0 -> null
    // Do not flag a shortfall inside the 15-minute display bucket.
    etaMinutes >= minutes + 15 -> FinishMargin.SHORT
    minutes - etaMinutes < maxOf(30, ceil(minutes * .2).toInt()) -> FinishMargin.TIGHT
    else -> FinishMargin.ENOUGH
}

// Bound I/O to recent activities and never mix the previous handset's battery with the new one.
internal fun Store.recentBatteryHistory(afterMs: Long): List<BatterySummary> {
    val ids = readableDatabase.rawQuery(
        """SELECT id FROM rides WHERE state='saved' AND isSimulated=0 AND start>?
           ORDER BY start DESC LIMIT 12""", arrayOf(afterMs.toString())
    ).use { cursor -> buildList { while(cursor.moveToNext()) add(cursor.getLong(0)) } }
    return ids.map { summarizeBattery(batterySamples(it)) }
}

private val BatterySummary.screenFraction: Double
    get() = screenOnMs.toDouble() / observedMs.coerceAtLeast(1)

internal fun phoneEndurance(
    last: BatterySample?, current: BatterySummary?, history: List<BatterySummary>
): PhoneEndurance? {
    if (current == null || last?.plugged != false || last.charging != false) return null
    val remaining = last.levelPercent?.takeIf { it in 1..100 } ?: return null
    if (remaining != current.endPercent) return null
    val measured = current.currentRunDropPerHour
    val rate = if (measured != null) measured else {
        // Only use comparable, uninterrupted records. No extrapolation through a charger,
        // recovery gap or discontinuity in the phone's current battery gauge.
        if (current.observedMs < 5 * 60_000L || current.rateObservationMs != current.observedMs ||
            current.gapCount != 0 || current.pluggedMs != 0L || current.chargingMs != 0L) return null
        val comparable = history.filter {
            it.dropPerHour != null && it.dropPerHour in 1.0..60.0 && it.gapCount == 0 &&
                it.rateObservationMs == it.observedMs && abs(current.screenFraction - it.screenFraction) <= .2
        }
        val duration = comparable.sumOf { it.rateObservationMs }
        if (comparable.size < 2 || duration < 90 * 60_000L) return null
        val mean = comparable.sumOf { it.rateObservationMs * requireNotNull(it.dropPerHour) } / duration
        if (comparable.any { abs(requireNotNull(it.dropPerHour) - mean) > .35 * mean }) return null
        // Suppress a historical estimate if the live gauge already contradicts it.
        if (abs(current.dischargePercent - mean * current.observedMs / 3_600_000.0) > 2) return null
        mean
    }
    if (rate !in 1.0..60.0) return null
    val minutes = (60 * remaining / rate).toInt() / 15 * 15
    if (minutes > 1440) return null
    return PhoneEndurance(minutes, measured == null)
}

internal fun Live.finishMinutes(progress: CourseProgress?): Int? =
    if (state == "recording" && movingSec >= 180 && !operationPending)
        rideDestination(this, progress)?.etaMinutes else null

/** Only warn on a sustained shortfall with a measured rate. No automatic power changes. */
internal class EnduranceWarning {
    private var owner: Long? = null
    private var course: String? = null
    private var since: Long? = null
    private var warned = false
    private var visibleUntil = 0L

    fun update(live: Live, key: String?, progress: CourseProgress?, now: Long, clear: Boolean): Boolean {
        if (live.rideId != owner || key != course) {
            owner = live.rideId
            course = key
            since = null
            warned = false
            visibleUntil = 0
        }
        val forecast = live.endurance
        val measured = forecast != null && !forecast.fromHistory
        if (!measured || key == null || live.rideId == null ||
            forecast?.margin(live.finishMinutes(progress)) != FinishMargin.SHORT) {
            since = null
            visibleUntil = 0
            return false
        }
        val start = since ?: now.also { since = it }
        if (!clear) return false
        if (!warned && now - start >= 60_000L) {
            warned = true
            visibleUntil = now + 8_000L
        }
        return now < visibleUntil
    }
}
