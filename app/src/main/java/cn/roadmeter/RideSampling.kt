package cn.roadmeter

import android.os.SystemClock

/** Only a position already accepted by the recorder may close a block. Never drain
 * the display/deferred queue, resample BLE packets or advance the power model. */
internal fun ObservationGate.boundaryFix(
    next: Checkpoint, slot: Long, now: Long, segmentStartMs: Long, fixAtMs: Long,
    lat: Double?, lon: Double?, accuracy: Double?, speed: Double?, grade: Double? = null,
    altitude: Double? = null, pressure: Double? = null, heading: Double? = null, hasTerrain: Boolean = false
): Sample? {
    if (lat == null || lon == null || accuracy == null ||
        lat !in -90.0..90.0 || lon !in -180.0..180.0 || accuracy !in 0.0..30.0) return null
    val observed = observationOnRideClock(next.last,now,fixAtMs) ?: return null
    if (observed < next.start || !accept(fixAtMs,segmentStartMs)) return null
    return Sample(next.last,slot,next.distance,speed,grade,altitude,null,null,null,lat,lon,next.segment,
        pressureHpa=pressure,headingDeg=heading,cumulativeAscentM=next.ascent.takeIf { hasTerrain },
        fixObservedMs=observed,horizontalAccuracyM=accuracy)
}

/** Converts the latest readings into one time-aligned, non-duplicated sample.
 * Main-thread only. The engine owns the clock and decides whether a slot is due. */
internal class RideSampling(
    private val location: RideLocation,
    private val ble: Ble,
    private val diagnostics: DiagnosticSink
) {
    private val powerGate=ObservationGate()
    private val heartGate=ObservationGate()
    private val cadenceGate=ObservationGate()
    private val speedGate=ObservationGate()
    var lastEstimateGeneratedMs: Long? = null
        private set

    fun boundaryFix(next: Checkpoint, slot: Long, now: Long, segmentStartMs: Long) =
        speedGate.boundaryFix(next,slot,now,segmentStartMs,location.fixAtMs,location.lat,location.lon,
            location.accuracyM,location.speedKmh,location.grade,location.absoluteAltitude,
            location.pressureHpa,location.headingDegrees,location.hasTerrainFix)

    fun resistance(w:WeatherHour?,profile:RiderPhysicsProfile?)=profile?.let {
        estimateResistancePower(location.speedKmh,location.grade,location.headingDegrees,w?.windSpeedMps,
            w?.windFromDegrees,it,w?.temperatureC,location.pressureHpa ?: w?.pressureHpa)
    }

    fun capture(
        next: Checkpoint,
        slot: Long,
        t: Long,
        segmentStartMs: Long,
        powerModel: RidePowerEstimate,
        rideProfile: RiderPhysicsProfile?,
        weather: WeatherHour?,
        source: String?
    ): Sample {
        val powerAt = ble.powerAtMs
        // Display readings can remain fresh between packets; each observation is recorded once.
        val newFix=speedGate.accept(location.fixAtMs,segmentStartMs)
        val speed=location.speedKmh.takeIf { newFix }
        val newPower=powerGate.accept(powerAt,segmentStartMs)
        val newCrank=cadenceGate.accept(ble.cadenceAtMs,segmentStartMs)
        val watts=ble.power.takeIf { newPower }
        val rpm=ble.cadence.takeIf { newCrank }
        val heart=ble.hr.takeIf { heartGate.accept(ble.hrAtMs,segmentStartMs) }
        val estimate=resistance(weather, rideProfile)
        val modelResistance = estimate ?: rideProfile?.let { profile ->
            cyclingResistance(speed, location.grade, location.headingDegrees, weather?.windSpeedMps,
                weather?.windFromDegrees, profile, weather?.temperatureC, location.pressureHpa ?: weather?.pressureHpa)
        }
        val missingGrade=location.gradeMissingReason
        powerModel.add(next.last,speed,location.grade,modelResistance.takeIf { newFix },rideProfile,
            missingSpeed=if(newFix)"speed_unavailable" else if(location.lat==null)location.heightMissingReason else "no_new_fix",
            missingGrade=if(missingGrade=="no_reliable_height")location.heightMissingReason else missingGrade ?: "height_baseline",
            cadenceRpm=rpm)
        lastEstimateGeneratedMs=if(powerModel.short!=null)SystemClock.elapsedRealtime() else null

        val wind=windComponents(location.speedKmh,location.headingDegrees,weather?.windSpeedMps,weather?.windFromDegrees)
        val sample = Sample(next.last,slot,next.distance,speed,location.grade.takeIf { newFix },location.absoluteAltitude.takeIf { newFix },watts,rpm,heart,
            location.lat.takeIf { newFix },location.lon.takeIf { newFix },next.segment,
            pressureHpa=location.pressureHpa,temperatureC=weather?.temperatureC,weatherPressureHpa=weather?.pressureHpa,
            windSpeedMps=weather?.windSpeedMps,windFromDegrees=weather?.windFromDegrees,weatherCode=weather?.weatherCode,
            weatherTimeMs=weather?.timeMs,weatherSource=source.takeIf { weather!=null },
            weatherText=weather?.weatherText,
            headingDeg=location.headingDegrees.takeIf { newFix },
            headwindMps=wind?.headwindMps.takeIf { newFix },estimatedPowerW=estimate?.steadyPowerWatts.takeIf { newFix },cyclingEstimateW=powerModel.instant,
            cumulativeAscentM=next.ascent.takeIf { newFix && location.hasTerrainFix },
            fixObservedMs=observationOnRideClock(next.last,t,location.fixAtMs).takeIf {newFix && location.lat!=null},
            powerReceivedMs=observationOnRideClock(next.last,t,powerAt).takeIf {newPower},
            cadenceReceivedMs=observationOnRideClock(next.last,t,ble.cadenceAtMs).takeIf {newCrank},
            horizontalAccuracyM=location.accuracyM.takeIf {newFix})
        if (diagnostics.captureDetails) log(sample, next, t, segmentStartMs, powerModel, powerAt)
        return sample
    }

    private fun log(sample: Sample, next: Checkpoint, t: Long, segmentStartMs: Long,
                    powerModel: RidePowerEstimate, powerAt: Long?) {
        diagnostics.event("ride","sample_sources",mapOf(
            "sampleTimeMs" to sample.timeMs,"fixObservedMs" to sample.fixObservedMs,
            "cadenceReceivedMs" to sample.cadenceReceivedMs,"powerReceivedMs" to sample.powerReceivedMs,
            "heartPacketAgeMs" to ble.hrAtMs?.let { t-it },"powerPacketAgeMs" to powerAt?.let { t-it },
            "cadencePacketAgeMs" to ble.cadenceAtMs?.let { t-it },
            "slotOffsetMs" to (next.elapsedMs-sample.elapsedSec*1000),
            "horizontalAccuracyM" to sample.horizontalAccuracyM,
            "powerMissing" to packetMissing(segmentStartMs,sample.power,powerAt,ble.power),
            "heartMissing" to packetMissing(segmentStartMs,sample.hr,ble.hrAtMs,ble.hr),
            "speedMissing" to if(sample.speedKmh!=null)null else if(sample.fixObservedMs==null)"no_new_fix" else "speed_unavailable",
            "gradeMissing" to if(sample.grade!=null)null else location.gradeMissingReason ?: "no_new_fix",
            "estimate3sMissing" to if(powerModel.short==null)powerModel.missingReason ?: "estimate_window" else null,
            "cadenceMissing" to if(sample.cadence!=null)null else when {
                sample.cadenceReceivedMs!=null->"awaiting_crank_interval"
                ble.power==null->"no_fresh_power_packet"
                ble.cadenceAtMs==null->"no_crank_data"
                else->"no_new_crank_packet"
            }))
        diagnostics.event("ride","sample",mapOf("sampleTimeMs" to sample.timeMs,"elapsedSec" to sample.elapsedSec,"segment" to sample.segment,
            "distanceM" to sample.distanceM,"speedKmh" to sample.speedKmh,"grade" to sample.grade,
            "altitudeM" to sample.altitudeM,"altitudeSource" to location.altitudeSource,
            "power" to sample.power,"cadence" to sample.cadence,"hr" to sample.hr,
            "lat" to sample.lat,"lon" to sample.lon,"pressureHpa" to sample.pressureHpa,
            "weatherTimeMs" to sample.weatherTimeMs,"weatherSource" to sample.weatherSource,
            "temperatureC" to sample.temperatureC,"windSpeedMps" to sample.windSpeedMps,
            "headingDeg" to sample.headingDeg,"headwindMps" to sample.headwindMps,"estimatedPowerW" to sample.estimatedPowerW))
    }

    private fun packetMissing(segmentStartMs:Long, recorded:Int?,stamp:Long?,freshValue:Int?)=when {
        recorded!=null -> null
        stamp==null -> "no_packet"
        stamp<segmentStartMs -> "before_recording_block"
        freshValue==null -> "no_fresh_value"
        else -> "no_new_packet"
    }
}
