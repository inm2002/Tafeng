package cn.roadmeter

import kotlin.math.abs
import kotlin.math.roundToInt

internal const val threeSecondPowerEstimateLabel = "3 秒功率估算"
internal const val thirtySecondPowerEstimateLabel = "30 秒功率估算"

internal val Live.usingEstimatedPower get() = power3s == null && (estimate3 != null || preferPowerEstimate)
internal val Live.displayPower3s get() = power3s ?: estimate3?.roundToInt()
internal fun Live.measuredFtpPercent(ftp:Int):Double? =
    power3s?.takeIf {ftp>0}?.let {it*100.0/ftp}
internal val Live.power3sLabel get() = if (usingEstimatedPower) threeSecondPowerEstimateLabel else "3 秒功率"

internal fun readoutReasonText(reason:String?, seconds:Int=3):String = when(reason) {
    "profile_missing" -> "需设置骑手与车重"
    "paused" -> "骑行已暂停"
    "not_recording" -> "开始骑行后估算"
    "gps_permission" -> "需开启定位权限"
    "gps_disabled" -> "手机定位已关闭"
    "gps_unavailable" -> "卫星定位不可用"
    "no_new_fix","no_fresh_fix" -> "等待新定位"
    "speed_unavailable" -> "等待有效速度"
    "too_slow" -> "车速过低"
    "vertical_accuracy_poor","vertical_accuracy_invalid" -> "高度精度不足"
    "vertical_accuracy_missing" -> "缺少高度精度"
    "height_outlier" -> "高度读数波动"
    "selected_datum_unavailable","no_reliable_height","altitude_invalid","altitude_missing" -> "等待有效高度"
    "height_baseline" -> "正在测量坡度"
    "model_input_range" -> "超出估算范围"
    null,"estimate_window" -> "正在累计 ${seconds} 秒"
    else -> "等待有效数据"
}

internal fun Live.estimateNote(seconds:Int):String = when {
    (if(seconds==3)estimate3 else estimate30)!=null -> "模型估算"
    state=="paused" || state=="autoPaused" -> readoutReasonText("paused")
    state!="recording" -> readoutReasonText("not_recording")
    else -> readoutReasonText(estimateMissing,seconds)
}

internal val Live.powerNote get() = if(usingEstimatedPower)estimateNote(3) else if(power3s==null)"等待功率计" else ""
internal val Live.resistanceNote get() = when {
    estimatedPowerW!=null -> "按附近风况估算"
    estimateMissing=="profile_missing" -> readoutReasonText(estimateMissing)
    recordedSpeedKmh==null -> "等待有效速度"
    recordedSpeedKmh<3.6 -> "车速过低"
    grade==null -> readoutReasonText(heightMissing ?: "height_baseline")
    !weatherApplicable || weather?.current?.windSpeedMps==null -> "等待附近风况"
    weather.current.windSpeedMps!=0.0 && headingDeg==null -> "等待行进方向"
    weather.current.windSpeedMps!=0.0 && weather.current.windFromDegrees==null -> "等待风向"
    else -> "超出估算范围"
}
internal val Live.ascentNote get() = when {
    hasClimbData -> ""
    state=="idle" -> "开始骑行后累计"
    state=="paused" || state=="autoPaused" -> "骑行已暂停"
    else -> readoutReasonText(heightMissing ?: "no_reliable_height")
}

/** Keep the same baseline in live readings and historical calibration when wind cannot be projected. */
internal fun cyclingResistance(
    speed: Double?, grade: Double?, heading: Double?, windSpeed: Double?, windFrom: Double?,
    profile: RiderPhysicsProfile, temperature: Double?, pressure: Double?
): ResistanceEstimate? {
    val canProject = windComponents(speed, heading, windSpeed, windFrom) != null
    return estimateResistancePower(speed, grade, heading, if (canProject) windSpeed else 0.0,
        windFrom, profile, temperature, pressure)
}


/** GPS acceleration helps most on flat roads. Preserve steady resistance on distinct slopes. */
internal class RidePowerEstimate(val factor: Double = defaultFactor) {
    companion object { const val defaultFactor = 0.78 }
    private val speeds = ArrayDeque<Pair<Long, Double>>()
    private val watts = ArrayDeque<Double>()
    private var lastTime = 0L
    var instant: Double? = null
        private set
    var missingReason:String?=null
        private set
    val short get() = average(3)
    val long get() = average(30)
    private fun average(n: Int) = if (watts.size < n) null else watts.takeLast(n).average()
    fun reset() { speeds.clear(); watts.clear(); lastTime = 0; instant = null; missingReason=null }
    fun add(time: Long, speedKmh: Double?, grade: Double?, resistance: ResistanceEstimate?, profile: RiderPhysicsProfile?,
            missingSpeed:String="speed_unavailable",missingGrade:String="height_baseline",cadenceRpm:Int?=null) {
        if (time - lastTime !in 750L..1250L) reset()
        lastTime = time
        if (speedKmh == null || !speedKmh.isFinite()) speeds.clear() else {
            speeds.addLast(time to speedKmh / 3.6)
            if (speeds.size > 3) speeds.removeFirst()
        }
        // A fresh crank observation can confirm freewheeling. GPS alone cannot.
        val noPedalWork = speedKmh == 0.0 || (speedKmh != null && speedKmh > 0 && cadenceRpm == 0)
        instant = if(noPedalWork && profile!=null) 0.0 else if (speedKmh==null || grade == null || resistance == null || profile == null) null else {
            val weight = ((3.0 - abs(grade)) / 2.0).coerceIn(0.0, 1.0)
            val inertia = if (speeds.size == 3) {
                val (t0, v0) = speeds.first()
                val (t1, v1) = speeds.last()
                (profile.riderMassKg + profile.bikeMassKg) * (v1 * v1 - v0 * v0) * 500.0 /
                    ((t1 - t0) * profile.driveEfficiency)
            } else 0.0
            (resistance.aeroWatts + resistance.rollingWatts + resistance.climbingWatts + factor * weight * inertia).coerceAtLeast(0.0)
        }
        val current = instant
        missingReason = when {
            profile==null -> "profile_missing"
            speedKmh==null -> missingSpeed
            current!=null -> null
            speedKmh>0 && speedKmh<3.6 -> "too_slow"
            grade==null -> missingGrade
            else -> "model_input_range"
        }
        if (current == null) watts.clear() else {
            watts.addLast(current)
            if (watts.size > 30) watts.removeFirst()
        }
    }
}

internal val calibrationFactors = listOf(0.0, 0.25, 0.5, RidePowerEstimate.defaultFactor, 1.0)
internal fun powerCalibrationErrors(samples: Sequence<Sample>, profile: RiderPhysicsProfile): Pair<Int,List<Double>> {
    val models = calibrationFactors.map(::RidePowerEstimate)
    val errors = DoubleArray(models.size)
    val measured = ArrayDeque<Int>()
    var lastTime = 0L
    var lastSegment = -1
    var count = 0
    for (s in samples) {
        if (s.segment != lastSegment || s.timeMs - lastTime !in 750L..1250L) {
            models.forEach { it.reset() }; measured.clear()
        }
        lastTime = s.timeMs; lastSegment = s.segment
        val base = cyclingResistance(s.speedKmh,s.grade,s.headingDeg,s.windSpeedMps,s.windFromDegrees,
            profile,s.temperatureC,s.pressureHpa ?: s.weatherPressureHpa)
        val power=s.power
        if (power == null) measured.clear() else {
            measured.addLast(power); if (measured.size > 3) measured.removeFirst()
        }
        models.forEachIndexed { i, model ->
            model.add(s.timeMs,s.speedKmh,s.grade,base,profile,cadenceRpm=s.cadence)
            val watts = model.short
            if (watts != null && measured.size == 3) {
                errors[i] += abs(watts - measured.average())
                if (i == 0) count++
            }
        }
    }
    return count to errors.map { if (count == 0) Double.POSITIVE_INFINITY else it/count }
}

internal fun choosePowerFactor(scores: List<Pair<Int,List<Double>>>): Double {
    val useful = scores.filter { it.first >= 120 }
    val fallback = RidePowerEstimate.defaultFactor
    if (useful.size < 4) return fallback
    val train = useful.dropLast(2)
    val baseline = calibrationFactors.indexOf(fallback)
    val best = calibrationFactors.indices.minBy { index -> train.sumOf { it.second[index] } }
    return if (useful.takeLast(2).all { it.second[best] + 1.0 < it.second[baseline] }) calibrationFactors[best] else fallback
}
