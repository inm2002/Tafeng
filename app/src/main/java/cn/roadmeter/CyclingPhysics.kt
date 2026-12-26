package cn.roadmeter

import kotlin.math.*

/** Effective parameters, not individual aerodynamic measurements. UI requires user-entered masses. */
data class RiderPhysicsProfile(
    val riderMassKg: Double = 70.0,
    val bikeMassKg: Double = 10.0,
    val cdaM2: Double = .32,
    val rollingCoefficient: Double = .004,
    val driveEfficiency: Double = .97
)

data class WindComponents(val headwindMps: Double, val crosswindMps: Double, val relativeWindMps: Double)
data class ResistanceEstimate(
    val steadyPowerWatts: Double,
    val aeroWatts: Double,
    val rollingWatts: Double,
    val climbingWatts: Double,
    val windDeltaWatts: Double,
    val headwindMps: Double,
    val crosswindMps: Double,
    val relativeWindMps: Double,
    val airDensity: Double,
    val usedStandardDensity: Boolean
)

/** Positive headwind opposes travel; positive crosswind comes from the rider's right. */
fun windComponents(speedKmh: Double?, headingDegrees: Double?, windSpeedMps: Double?, windFromDegrees: Double?): WindComponents? {
    val speed=speedKmh?.takeIf { it.isFinite() && it in 3.6..200.0 }?.div(3.6) ?: return null
    val wind=windSpeedMps?.takeIf { it.isFinite() && it in 0.0..100.0 } ?: return null
    if(wind==0.0) return WindComponents(0.0,0.0,speed)
    val heading=headingDegrees?.takeIf { it.isFinite() && it in 0.0..360.0 } ?: return null
    val from=windFromDegrees?.takeIf { it.isFinite() && it in 0.0..360.0 } ?: return null
    val angle=Math.toRadians(from-heading)
    val along=wind*cos(angle)
    val across=wind*sin(angle)
    return WindComponents(along,across,hypot(speed+along,across))
}

/** Steady-state reference at the crank: no acceleration, drafting, gust or yaw-dependent CdA model. */
fun estimateResistancePower(
    speedKmh: Double?, gradePercent: Double?, headingDegrees: Double?, windSpeedMps: Double?,
    windFromDegrees: Double?, profile: RiderPhysicsProfile,
    temperatureC: Double? = null, pressureHpa: Double? = null
): ResistanceEstimate? {
    val wind=windComponents(speedKmh,headingDegrees,windSpeedMps,windFromDegrees) ?: return null
    val grade=gradePercent?.takeIf { it.isFinite() && it in -40.0..40.0 } ?: return null
    if(!profile.riderMassKg.isFinite() || profile.riderMassKg !in 20.0..250.0 ||
        !profile.bikeMassKg.isFinite() || profile.bikeMassKg !in 2.0..100.0 ||
        !profile.cdaM2.isFinite() || profile.cdaM2 !in .1..1.2 ||
        !profile.rollingCoefficient.isFinite() || profile.rollingCoefficient !in .001..0.03 ||
        !profile.driveEfficiency.isFinite() || profile.driveEfficiency !in .8..1.0) return null
    val useWeather=temperatureC!=null && temperatureC.isFinite() && temperatureC in -80.0..60.0 &&
        pressureHpa!=null && pressureHpa.isFinite() && pressureHpa in 250.0..1100.0
    // Dry ideal gas. Humidity and wind-dependent posture remain unmodelled.
    val density=if(useWeather) pressureHpa!!*100/(287.05*(temperatureC!!+273.15)) else 1.225
    val speed=speedKmh!!/3.6
    val angle=atan(grade/100)
    val weight=(profile.riderMassKg+profile.bikeMassKg)*9.80665
    val aero=.5*density*profile.cdaM2*wind.relativeWindMps*(speed+wind.headwindMps)*speed/profile.driveEfficiency
    val rolling=weight*cos(angle)*profile.rollingCoefficient*speed/profile.driveEfficiency
    val climbing=weight*sin(angle)*speed/profile.driveEfficiency
    val calm=.5*density*profile.cdaM2*speed.pow(3)/profile.driveEfficiency
    return ResistanceEstimate((aero+rolling+climbing).coerceAtLeast(0.0),aero,rolling,climbing,aero-calm,
        wind.headwindMps,wind.crosswindMps,wind.relativeWindMps,density,!useWeather)
}

/** Sensitivity range for an ASSUMED 20–25% gross efficiency, not a personal confidence interval. */
data class EnergyEstimate(
    val kcal: Double,
    val lowKcal: Double,
    val highKcal: Double,
    val coveredSeconds: Long,
    val positiveWorkKj: Double,
    val coverageMillis: Long,
    val assumedEfficiency: Double = .22
)

/** Positive part of a linearly varying mechanical power, including exact zero crossings. */
private fun positiveMean(a: Double,b: Double): Double = when {
    a>=0 && b>=0 -> (a+b)/2
    a<=0 && b<=0 -> 0.0
    a>0 -> a*a/(2*(a-b))
    else -> b*b/(2*(b-a))
}

/** Only adjacent measured samples in one recording segment; no interpolation through missing slots. */
fun energyFromPower(samples: List<Sample>): EnergyEstimate? =
    measuredPowerIntegral(samples)?.energyEstimate()

internal fun measuredPowerIntegral(samples:List<Sample>):MeasuredPowerIntegral? =
    integratePower(samples.asSequence().filterIndexed { index, _ -> !samples.supplementalPosition(index) }
        .map { PowerObservation(it.timeMs,it.elapsedSec,it.segment,it.power) })

internal data class MeasuredPowerIntegral(val netKj:Double,val positiveKj:Double,val coverageMs:Long) {
    fun energyEstimate()=EnergyEstimate(positiveKj/(4.184*.22),positiveKj/(4.184*.25),positiveKj/(4.184*.20),
        coverageMs/1000,positiveKj,coverageMs)
    fun recordedWork()=RecordedWork(netKj,coverageMs/1000)
}

internal data class PowerObservation(val timeMs:Long,val elapsedSec:Long,val segment:Int,val power:Int?)

internal fun energyFromObservations(readings:Sequence<PowerObservation>)=integratePower(readings)?.energyEstimate()

private fun integratePower(readings:Sequence<PowerObservation>):MeasuredPowerIntegral? {
    var previous:PowerObservation?=null
    var pending:PowerObservation?=null
    var positiveJoules=0.0
    var netJoules=0.0
    var coveredMs=0L
    fun integrate(current:PowerObservation) {
        val last=previous
        val millis=last?.let { current.timeMs-it.timeMs } ?: 0L
        if(last!=null && last.power!=null && current.power!=null &&
            consecutiveRecordedSlots(last.timeMs,last.elapsedSec,last.segment,current.timeMs,current.elapsedSec,current.segment)) {
            val before=last.power.toDouble()
            val after=current.power.toDouble()
            positiveJoules+=positiveMean(before,after)*millis/1000.0
            netJoules+=(before+after)*0.5*millis/1000.0
            coveredMs+=millis
        }
        previous=current
    }
    for (reading in readings) {
        val last=pending
        if(last!=null && last.elapsedSec!=reading.elapsedSec) integrate(last)
        pending=reading
    }
    pending?.let(::integrate)
    if(coveredMs==0L) return null
    return MeasuredPowerIntegral(netJoules/1000.0,positiveJoules/1000.0,coveredMs)
}
