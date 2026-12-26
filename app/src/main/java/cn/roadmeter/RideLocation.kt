package cn.roadmeter

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.GnssStatus
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.Executor
import java.util.concurrent.Executors

internal data class SatelliteReading(
    val system: Int, val svid: Int, val cn0: Float, val azimuth: Float,
    val elevation: Float, val used: Boolean
)

/** Some chipsets report multiple frequencies for the same spacecraft. */
internal fun uniqueSatellites(signals: List<SatelliteReading>): List<SatelliteReading> =
    signals.groupBy { it.system to it.svid }.values.map { band ->
        band.maxBy { it.cn0 }.copy(used = band.any { it.used })
    }.sortedWith(compareByDescending<SatelliteReading> { it.used }.thenByDescending { it.cn0 })

/** Only the serial worker touches the platform listener. Main invalidates stale callbacks immediately,
 * even while a vendor GNSS service is blocking registration or removal in Binder. */
internal class GnssStatusSubscription<T:Any>(
    private val worker:Executor,
    private val main:Executor,
    private val register:(T)->Boolean,
    private val unregister:(T)->Unit,
    private val failed:(permissionDenied:Boolean)->Unit
) {
    @Volatile var current:T?=null
        private set
    private var installed:T?=null

    fun start(callback:T) {
        if(current!=null) return
        current=callback
        worker.execute {
            if(current!==callback) return@execute
            var denied=false
            val ok=try { register(callback) }
                catch(_:SecurityException) { denied=true; false }
                catch(_:RuntimeException) { false }
            if(ok) {
                // A stop issued during register is already queued on this same worker.
                installed=callback
            } else main.execute {
                if(current===callback) {
                    current=null
                    failed(denied)
                }
            }
        }
    }

    fun stop() {
        val old=current ?: return
        current=null
        worker.execute {
            if(installed===old) {
                installed=null
                try { unregister(old) } catch(_:RuntimeException) { /* Already revoked or unavailable. */ }
            }
        }
    }
}

// The satellite sky plot is independent of GPS fixes. Toggling a GNSS status
// callback at every traffic light can stall the Android 15 GNSS service.
internal fun needsSatelliteStatus(detailVisible:Boolean, detailedLog:Boolean, fullCapture:Boolean) =
    detailVisible || (detailedLog && fullCapture)

/** A pause starts a new odometer segment even when the receiver continues feeding the dashboard. */
internal class RideMotionTracks<T>(meters:(T,T)->Double) {
    val recorder = GnssMotion(meters)
    val window = RecordFixWindow<RecordingFix<T>>()
    val clock get() = window.clock
    val display = GnssMotion(meters)
    val speed = DashboardSpeed()

    fun resetSegment(keepReceiver:Boolean) {
        recorder.reset(keepReceiver)
        window.reset()
        if (!keepReceiver) {
            display.reset()
            speed.reset()
        }
    }
}

internal data class GnssFixInfo(
    val atMs: Long, val lat: Double, val lon: Double, val accuracy: Float?,
    val verticalAccuracy: Float?, val mock: Boolean, val rejection: String?
)

internal data class RecordingFix<T>(
    val observed: TrackFix<T>, val info: GnssFixInfo, val receivedMs: Long,
    val pressure: Float?, val pressureTime: Long
)

internal data class GnssDetail(
    val access: GpsAccess, val nowMs: Long, val fix: GnssFixInfo?,
    val satellites: List<SatelliteReading>?, val skyAtMs: Long?, val firstFixMs: Int?,
    val statusSupported: Boolean
) {
    val fixAgeSeconds get() = fix?.let { (nowMs - it.atMs).coerceAtLeast(0L) / 1000 }
    val freshFix get() = fix != null && nowMs - fix.atMs in 0L..5_000L
    val freshSky get() = skyAtMs != null && nowMs - skyAtMs in 0L..10_000L
}

/** Android reports ellipsoidal and mean-sea-level heights with separate error estimates. */
internal data class GnssHeightReading(val meters:Double?, val accuracy:Double?) {
    val rejection get()=when {
        meters==null -> "altitude_missing"
        !meters.isFinite() -> "altitude_invalid"
        accuracy==null -> "vertical_accuracy_missing"
        !accuracy.isFinite() || accuracy<0.0 -> "vertical_accuracy_invalid"
        accuracy>12.0 -> "vertical_accuracy_poor"
        else -> null
    }
}

internal data class AscentObservation(val gainM:Double, val decision:String, val resetReason:String?,
    val acceptedHeight:Double?, val heightRejection:String?=null)
/** Keep elapsed-time continuity separate from the distance-domain height fit. */
internal class RideHeightContinuity(val terrain:Terrain=Terrain()) {
    var heightAt:Long?=null
        private set
    private var stoppedAt:Long?=null
    private var distance=0.0
    private var pendingReason:String?=null
    fun clear(reason:String) {
        heightAt=null;stoppedAt=null;distance=0.0;pendingReason=reason
        if(terrain.hasHeight) terrain.reset()
    }
    fun record(time:Long,meters:Double,mps:Double?,gap:Boolean,height:Double?,source:String,accuracy:Double,
               missingReason:String?=null):AscentObservation {
        val lastHeight=heightAt
        val stationaryStart=stoppedAt
        val moving=meters>0.0 || mps!=null && mps>0.0
        val reason=when {
            gap -> "track_gap"
            lastHeight!=null && time-lastHeight>5_000 -> "height_gap"
            moving && lastHeight!=null && stationaryStart!=null && time-stationaryStart>=8_000 -> "long_stop"
            else -> null
        }
        if (reason!=null) {
            heightAt=null
            if(terrain.hasHeight) terrain.reset()
        }
        if (gap || moving) stoppedAt=null
        else if (mps==0.0 && stoppedAt==null) stoppedAt=time
        if(gap)distance=0.0
        distance+=meters
        val externalReset=pendingReason ?: reason
        pendingReason=null
        if(height==null)return AscentObservation(0.0,"height_rejected",externalReset,null,missingReason ?: "altitude_missing")
        val gain=terrain.push(distance,height,source,accuracy)
        val resetReason=externalReset ?: terrain.lastResetReason
        if(terrain.ascentDecision=="height_outlier")
            return AscentObservation(gain,terrain.ascentDecision,resetReason,null,"height_outlier")
        heightAt=time
        return AscentObservation(gain,terrain.ascentDecision,resetReason,height)
    }
}

internal class RideLocation(
    private val app: Context,
    private val rideState: ()->String,
    private val onFix: ()->Unit,
    private val onDisplaySpeed: ()->Unit,
    private val onGpsEnabled: ()->Unit,
    private val onDistance: (meters: Double, ascent: Double, gap: Boolean)->Unit
): LocationListener, SensorEventListener {
    private fun isRecording()=rideState()=="recording"
    private val locations=app.getSystemService(LocationManager::class.java)
    private val sensors=app.getSystemService(SensorManager::class.java)
    private val diagnosticLog=Diagnostics.get(app)
    private var lastPressureLog=0L
    private var lastSkyLog=0L
    private val heightContinuity=RideHeightContinuity()
    val terrain get()=heightContinuity.terrain
    private val tracks=RideMotionTracks<Location> { a,b -> a.distanceTo(b).toDouble() }
    private val dashboardSpeed get()=tracks.speed
    private var displayPoint:Location?=null
    private var eastM=0.0
    private var northM=0.0
    private var lastInputMs=0L
    private var speedReceivedMs=0L
    private val handler=Handler(Looper.getMainLooper())
    private val expireSpeed=Runnable { onDisplaySpeed() }
    private var hasAbsoluteAltitude=false
    private var segmentStartMs=0L
    private var gnssDatum: String?=null
    private var lastFixTime=0L
    private var lastHeightRejection:String?=null
    private var previousCallbackMs:Long?=null
    private var pressure: Float?=null
    private var pressureTime=0L
    private val pressureFilter=RidePressureFilter()
    private val pressureHealth=RidePressureHealth()
    private var pressureAnchor: Double?=null
    private var altitudeAnchor: Double?=null
    private var referenceKnown=false
    private var position: Location?=null
    private var measuredSpeed: Double?=null
    private var measuredAltitude: Double?=null
    private var attachedIntervalMs:Long?=null
    private val attached get()=attachedIntervalMs!=null
    private var signal: GpsSignal=GpsSignal.Waiting
    private val gpsAccess get()=signal.access
    private var detailVisible=false
    private var skyReadings: List<SatelliteReading>?=null
    private var skyAtMs: Long?=null
    private var firstFixMs: Int?=null
    private var detailFix: GnssFixInfo?=null
    private var skySupported=true
    @SuppressLint("MissingPermission")
    private val sky=GnssStatusSubscription<GnssStatus.Callback>(
        Executors.newSingleThreadExecutor { Thread(it,"Ride-gnss-status") },
        Executor { handler.post(it) },
        register={ locations.registerGnssStatusCallback(it,handler) },
        unregister={ locations.unregisterGnssStatusCallback(it) },
        failed={ denied ->
            clearSky()
            skySupported=false
            if(denied && app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)!=PackageManager.PERMISSION_GRANTED) {
                signal=GpsSignal.PermissionRevoked
            }
        }
    )
    private var pressureAttached=false
    private var capturePolicy:LocationCapturePolicy?=null
    private var captureRequested=false
    private var requestedFull=false
    private var announcedGap=false
    private var source="无海拔数据"
    private fun fresh()=gpsAccess==GpsAccess.READY && lastFixTime>0 &&
        SystemClock.elapsedRealtime()-lastFixTime <= (capturePolicy?.freshnessMs ?: 5000L)
    internal var fixReceivedMs=0L
        private set
    internal val fixAtMs get()=lastFixTime
    internal val accuracyM get()=position?.accuracy?.toDouble()?.takeIf {fresh()}
    val speedKmh get()=measuredSpeed.takeIf { fresh() }
    private val useDashboardSpeed get()=capturePolicy?.pressure==true
    fun displaySpeedKmh(now:Long)=if(useDashboardSpeed)dashboardSpeed.speedMps(now)?.times(3.6) else speedKmh
    val displayObservedMs get()=if(useDashboardSpeed)dashboardSpeed.observedMs else fixAtMs
    val displayReceivedMs get()=if(useDashboardSpeed)speedReceivedMs else fixReceivedMs
    val lat get()=position?.latitude.takeIf { fresh() }
    val lon get()=position?.longitude.takeIf { fresh() }
    val altitude get()=measuredAltitude.takeIf { fresh() }
    val absoluteAltitude get()=altitude.takeIf { hasAbsoluteAltitude }
    val pressureHpa get()=pressure?.toDouble()?.takeIf { SystemClock.elapsedRealtime()-pressureTime in 0L..3500L }
    val hasBarometer get()=sensors.getDefaultSensor(Sensor.TYPE_PRESSURE)!=null
    val headingDegrees get()=position?.let { fix ->
        fix.bearing.toDouble().takeIf { fresh() && (speedKmh ?: 0.0)>=5.0 && fix.hasBearing() &&
            it.isFinite() && (!fix.hasBearingAccuracy() || fix.bearingAccuracyDegrees in 0f..30f) }
    }
    val altitudeSource get()=if(altitude!=null) source else "无海拔数据"
    val hasTerrainFix get() = heightContinuity.heightAt == lastFixTime && terrain.hasHeight
    val heightMissingReason get() = when {
        gpsAccess==GpsAccess.NO_PERMISSION -> "gps_permission"
        gpsAccess==GpsAccess.DISABLED -> "gps_disabled"
        gpsAccess==GpsAccess.NO_PROVIDER || gpsAccess==GpsAccess.UNAVAILABLE -> "gps_unavailable"
        !fresh() || position==null -> "no_fresh_fix"
        else -> lastHeightRejection ?: "no_reliable_height"
    }
    val grade get()=terrain.grade.takeIf { hasTerrainFix && fresh() && (speedKmh ?: 0.0)>2.0 && altitude!=null }
    val gradeMissingReason get()=when {
        !fresh()->"no_fresh_fix"
        !hasTerrainFix || altitude==null->"no_reliable_height"
        (speedKmh ?: 0.0)<=2.0->"too_slow"
        terrain.grade==null->"height_baseline"
        else->null
    }
    val status get()=if(gpsAccess==GpsAccess.READY && lastFixTime>0 && !fresh()) GpsSignal.Interrupted else signal

    fun diagnostics() = GnssDetail(gpsAccess, SystemClock.elapsedRealtime(), detailFix,
        skyReadings, skyAtMs, firstFixMs, skySupported)

    fun showSatelliteDetail(visible: Boolean) {
        if(detailVisible==visible)return
        detailVisible=visible
        if(captureRequested)start(requestedFull)
    }

    fun onDiagnosticsChanged() {
        if(captureRequested)updateSky()
    }

    private fun clearSky() {
        skyReadings=null
        skyAtMs=null
        firstFixMs=null
    }

    private fun updateSky() {
        if(!captureRequested || !attached || gpsAccess!=GpsAccess.READY) return removeSky()
        if(!needsSatelliteStatus(detailVisible,diagnosticLog.enabled,requestedFull)) return removeSky()
        if(sky.current!=null) return
        skySupported=true
        val callback=object : GnssStatus.Callback() {
            override fun onStarted() { if(sky.current===this) clearSky() }
            override fun onStopped() { if(sky.current===this) clearSky() }
            override fun onFirstFix(ttffMillis: Int) {
                if(sky.current!==this)return
                firstFixMs=ttffMillis.takeIf { it>=0 }
                diagnosticLog.event("location","first_fix",mapOf("ttffMs" to ttffMillis))
            }
            override fun onSatelliteStatusChanged(status: GnssStatus) {
                if(sky.current!==this) return
                val signals=List(status.satelliteCount) { index ->
                    SatelliteReading(status.getConstellationType(index), status.getSvid(index),
                        status.getCn0DbHz(index), status.getAzimuthDegrees(index),
                        status.getElevationDegrees(index), status.usedInFix(index))
                }
                skyReadings=uniqueSatellites(signals)
                skyAtMs=SystemClock.elapsedRealtime()
                if(skyAtMs!!-lastSkyLog>=10_000) {
                    lastSkyLog=skyAtMs!!
                    val available=skyReadings.orEmpty()
                    val logged=available.take(16)
                    diagnosticLog.event("location","satellites",mapOf("visible" to available.size,
                        "used" to available.count { it.used },"signalsTotalCount" to available.size,
                        "signalsLoggedCount" to logged.size,"signalsTruncated" to (logged.size<available.size),"signals" to logged.map {
                            mapOf("system" to it.system,"svid" to it.svid,"cn0" to it.cn0,"used" to it.used)
                        }))
                }
            }
        }
        sky.start(callback)
    }

    private fun removeSky() {
        sky.stop()
        clearSky()
        skySupported=true
    }

    fun resetSegment(continuingCapture:Boolean=false) = resetSegment("segment_start", continuingCapture)
    private fun resetSegment(reason:String, continuingCapture:Boolean=false) {
        val keepReceiver=continuingCapture && attached && gpsAccess==GpsAccess.READY
        tracks.resetSegment(keepReceiver)
        announcedGap=false
        pressureHealth.breakContinuity()
        if(!keepReceiver) {
            handler.removeCallbacks(expireSpeed)
            displayPoint=null; eastM=0.0; northM=0.0
            lastInputMs=0L; speedReceivedMs=0L; previousCallbackMs=null
            lastFixTime=0L; fixReceivedMs=0L; detailFix=null
            if(gpsAccess==GpsAccess.READY) signal=GpsSignal.Searching
        }
        heightContinuity.clear(reason); lastHeightRejection=null
        segmentStartMs=SystemClock.elapsedRealtime()
        measuredSpeed=null; measuredAltitude=null; position=null
    }
    fun resetRide() {
        pressureHealth.reset()
        pressureAnchor=null; altitudeAnchor=null; referenceKnown=false; gnssDatum=null
        resetSegment("ride_start")
    }
    @SuppressLint("MissingPermission")
    fun start(full:Boolean=true) {
        captureRequested=true
        requestedFull=full
        val desired=locationCapturePolicy(full || detailVisible,rideState())
        val priorStatus=signal.takeIf { attached }
        capturePolicy=desired
        diagnosticLog.event("location","start",mapOf("permission" to (app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED),
            "hasBarometer" to hasBarometer,"alreadyAttached" to attached,"intervalMs" to desired.intervalMs,
            "pressureEnabled" to desired.pressure,"captureMode" to if(desired.pressure) "full" else "home_preview"))
        if(!desired.pressure && pressureAttached) {
            sensors.unregisterListener(this)
            pressureAttached=false;pressure=null;pressureTime=0;pressureFilter.reset()
            pressureHealth.breakContinuity()
            pressureAnchor=null;altitudeAnchor=null;referenceKnown=false
        }
        if(desired.pressure && !pressureAttached) {
            val sensor=sensors.getDefaultSensor(Sensor.TYPE_PRESSURE)
            if(sensor!=null) pressureAttached=sensors.registerListener(this,sensor,250000)
        }
        try {
            if(!attached && !locations.allProviders.contains(LocationManager.GPS_PROVIDER)) {
                signal=GpsSignal.Unsupported; return
            }
            if(app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)!=PackageManager.PERMISSION_GRANTED) {
                signal=GpsSignal.PermissionRequired; return
            }
            val enabled=(attached && gpsAccess==GpsAccess.READY) || locations.isProviderEnabled(LocationManager.GPS_PROVIDER)
            if(attachedIntervalMs!=desired.intervalMs) {
                // Same listener + provider replaces the interval. Do not stop/restart GNSS on pause.
                locations.requestLocationUpdates(LocationManager.GPS_PROVIDER,desired.intervalMs,0f,this,Looper.getMainLooper())
                attachedIntervalMs=desired.intervalMs
            }
            signal=gnssSubscriptionStatus(enabled,priorStatus)
        } catch(e:SecurityException) { signal=GpsSignal.PermissionRevoked }
        catch(e:RuntimeException) { signal=GpsSignal.Unavailable }
        finally { updateSky() }
    }
    fun stop() {
        diagnosticLog.event("location","stop")
        captureRequested=false;requestedFull=false;capturePolicy=null
        detailFix=null
        signal=GpsSignal.Waiting
        if(attached) runCatching { locations.removeUpdates(this) }
        attachedIntervalMs=null
        removeSky()
        if(pressureAttached) sensors.unregisterListener(this)
        pressureAttached=false; pressure=null;pressureFilter.reset(); pressureAnchor=null; altitudeAnchor=null; referenceKnown=false
        pressureHealth.reset()
        resetSegment()
    }
    override fun onSensorChanged(event: SensorEvent) {
        if(!pressureAttached)return
        val raw=event.values.firstOrNull() ?: return
        if(raw !in 280f..1100f) return
        val now=event.timestamp/1000000
        pressure=pressureFilter.add(raw,now,(speedKmh ?: 0.0)>2.0) ?: return
        pressureTime=now
        if(now-lastPressureLog>=1000) {
            lastPressureLog=now
            diagnosticLog.event("sensor","pressure",if(!diagnosticLog.enabled) emptyMap() else mapOf("rawHpa" to raw,"filteredHpa" to pressure,"accuracy" to event.accuracy,"sensorElapsedMs" to now))
        }
    }
    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        diagnosticLog.event("sensor","accuracy",mapOf("type" to sensor?.type,"accuracy" to accuracy))
    }
    override fun onLocationChanged(received: Location) {
        if(!captureRequested || !attached) return
        val receivedAt=SystemClock.elapsedRealtimeNanos()
        val stamp=fixElapsedNanos(received.elapsedRealtimeNanos,received.time,receivedAt,System.currentTimeMillis())
        if(gpsAccess!=GpsAccess.READY) {
            if(stamp==null || stamp/1_000_000L<segmentStartMs) return
            restoreProvider()
            if(gpsAccess!=GpsAccess.READY) return
        }
        val callbackMs=receivedAt/1_000_000
        val interval=previousCallbackMs?.let {callbackMs-it}
        previousCallbackMs=callbackMs
        @Suppress("DEPRECATION")
        val inputs=if(!diagnosticLog.enabled) emptyMap() else mapOf("lat" to received.latitude,"lon" to received.longitude,"wallTimeMs" to received.time,
            "fixElapsedNanos" to received.elapsedRealtimeNanos,"receivedElapsedNanos" to receivedAt,
            "accuracyM" to received.accuracy.takeIf { received.hasAccuracy() },
            "verticalAccuracyM" to received.verticalAccuracyMeters.takeIf { received.hasVerticalAccuracy() },
            "altitudeM" to received.altitude.takeIf { received.hasAltitude() },
            "speedMps" to received.speed.takeIf { received.hasSpeed() },
            "speedAccuracyMps" to received.speedAccuracyMetersPerSecond.takeIf { received.hasSpeedAccuracy() },
            "bearingDeg" to received.bearing.takeIf { received.hasBearing() },"mock" to received.isFromMockProvider,
            "requestedIntervalMs" to capturePolicy?.intervalMs,"callbackIntervalMs" to interval,
            "mslAltitudeM" to if(Build.VERSION.SDK_INT>=34 && received.hasMslAltitude())received.mslAltitudeMeters else null,
            "mslAccuracyM" to if(Build.VERSION.SDK_INT>=34 && received.hasMslAltitudeAccuracy())received.mslAltitudeAccuracyMeters else null)
        diagnosticLog.event("location","fix_received",inputs)
        if(stamp==null) {
            diagnosticLog.event("location","fix_rejected",mapOf("reason" to "invalid_or_stale_clock"));return
        }
        val now=receivedAt/1000000
        val t=stamp/1000000
        if(t<=lastInputMs || t<segmentStartMs) {
            diagnosticLog.event("location","fix_rejected",mapOf("reason" to "duplicate_or_previous_segment","fixAt" to t));return
        }
        val fix=Location(received).apply { elapsedRealtimeNanos=stamp }
        if(fix.latitude !in -90.0..90.0 || fix.longitude !in -180.0..180.0) {
            diagnosticLog.event("location","fix_rejected",mapOf("reason" to "invalid_coordinates"));return
        }
        @Suppress("DEPRECATION")
        val rawFix=GnssFixInfo(t,fix.latitude,fix.longitude,fix.accuracy.takeIf { fix.hasAccuracy() && it.isFinite() && it>=0 },
            fix.verticalAccuracyMeters.takeIf { fix.hasVerticalAccuracy() && it.isFinite() && it>=0 },
            fix.isFromMockProvider, null)
        if(!fix.hasAccuracy() || fix.accuracy !in 0f..30f) {
            detailFix=rawFix.copy(rejection="精度不足")
            diagnosticLog.event("location","fix_rejected",mapOf("reason" to "accuracy","accuracyM" to fix.accuracy))
            signal=GpsSignal.Inaccurate; return
        }
        val observed=TrackFix(fix,t,fix.accuracy.toDouble(),
            fix.speed.toDouble().takeIf { fix.hasSpeed() },
            fix.speedAccuracyMetersPerSecond.toDouble().takeIf { fix.hasSpeedAccuracy() })
        lastInputMs=t
        val displayUpdated=useDashboardSpeed && updateDisplaySpeed(observed,now)
        // Feed only raw, time-selected fixes to the recorder. The display tracker's
        // accept/reject and gap decisions must never select or reset recorder inputs.
        if(useDashboardSpeed && !tracks.window.select(t,observed.reliableMotionForTiming,lastFixTime,isRecording()) {
            RecordingFix(observed,rawFix,now,pressure,pressureTime)
        }) {
            if(displayUpdated) {
                compareSpeeds(now,t)
                onDisplaySpeed()
            }
            return
        }
        processFix(observed,rawFix,now,pressure,pressureTime,displayUpdated,deferred=false)
    }

    fun finishRecordingWindow(now:Long) {
        val candidate=tracks.window.finish(now) ?: return
        if(!isRecording() || !attached || gpsAccess!=GpsAccess.READY ||
            candidate.observed.timeMs<segmentStartMs || candidate.observed.timeMs<=lastFixTime)return
        processFix(candidate.observed,candidate.info,candidate.receivedMs,candidate.pressure,
            candidate.pressureTime,displayUpdated=false,deferred=true)
    }

    private fun processFix(observed:TrackFix<Location>,rawFix:GnssFixInfo,now:Long,
                           pressure:Float?,pressureTime:Long,displayUpdated:Boolean,deferred:Boolean) {
        val fix=observed.point
        val t=observed.timeMs
        val movement=tracks.recorder.update(observed) ?: run {
            if(tracks.recorder.repeatedMovingFix) {
                diagnosticLog.event("location","fix_rejected",mapOf("reason" to "repeated_moving_fix",
                    "fixElapsedMs" to t,"deferred" to deferred))
                if(displayUpdated) onDisplaySpeed()
                return
            }
            detailFix=rawFix.copy(rejection="过滤定位跳点")
            diagnosticLog.event("location","fix_rejected",mapOf("reason" to "motion_outlier",
                "fixElapsedMs" to t,"deferred" to deferred))
            signal=GpsSignal.Outlier
            if(displayUpdated) {
                compareSpeeds(now,t)
                onDisplaySpeed()
            }
            return
        }
        if(deferred)tracks.clock.acceptedDeferred(t)
        detailFix=rawFix
        val step=movement.meters
        val recording=isRecording()
        val gap=movement.gap || (recording && announcedGap)
        measuredSpeed=movement.mps?.times(3.6)
        fixReceivedMs=now
        lastFixTime=t; position=fix
        signal=gnssFixSignal(fix.accuracy)
        val msl=if(Build.VERSION.SDK_INT>=34) GnssHeightReading(
            if(fix.hasMslAltitude())fix.mslAltitudeMeters else null,
            if(fix.hasMslAltitudeAccuracy())fix.mslAltitudeAccuracyMeters.toDouble() else null)
        else GnssHeightReading(null,null)
        val ellipsoid=GnssHeightReading(fix.altitude.takeIf {fix.hasAltitude()},
            fix.verticalAccuracyMeters.toDouble().takeIf { fix.hasVerticalAccuracy() })
        // Retain one GNSS vertical datum throughout a ride. Switching between them can mimic a climb.
        if(gnssDatum==null) gnssDatum=when {msl.rejection==null->"平均海平面";ellipsoid.rejection==null->"椭球高";else->null}
        val consideredDatum=gnssDatum ?: if(msl.meters!=null)"平均海平面" else "椭球高"
        val reading=if(consideredDatum=="平均海平面")msl else ellipsoid
        val other=if(consideredDatum=="平均海平面")ellipsoid else msl
        val gnssRejection=if(gnssDatum!=null && reading.meters==null && other.rejection==null)
            "selected_datum_unavailable" else reading.rejection
        val reliableAlt=reading.meters.takeIf {gnssRejection==null}
        val pressureAge=pressure?.let {now-pressureTime}
        val freshPressureHeight=pressure?.takeIf { pressureAge!=null && pressureAge in 0L..3500L }?.let {
            SensorManager.getAltitude(SensorManager.PRESSURE_STANDARD_ATMOSPHERE,it).toDouble()
        }
        val wasStuck=pressureHealth.stuck
        pressureHealth.observe(t,step,gap,freshPressureHeight?.takeIf { kotlin.math.abs(t-pressureTime)<=3500 },
            reliableAlt,reading.accuracy)
        if(wasStuck!=pressureHealth.stuck) {
            pressureAnchor=null; altitudeAnchor=null; referenceKnown=false
        }
        val pressureHeight=freshPressureHeight.takeUnless { pressureHealth.stuck }
        val candidateHeight=if(pressureHeight!=null) {
            if(pressureAnchor==null || (!referenceKnown && reliableAlt!=null)) {
                pressureAnchor=pressureHeight; altitudeAnchor=reliableAlt ?: 0.0; referenceKnown=reliableAlt!=null
            }
            source=if(referenceKnown) "气压·"+gnssDatum else "气压·相对高度"
            altitudeAnchor!!+pressureHeight-pressureAnchor!!
        } else { source=if(reliableAlt!=null)"卫星·$consideredDatum" else "无海拔数据"; reliableAlt }
        val unavailable=gnssRejection.takeIf {candidateHeight==null}
        val ascent=if(recording) {
            announcedGap=false
            heightContinuity.record(t,step,movement.mps,gap,candidateHeight,source,
                if(pressureHeight==null)reading.accuracy ?: Double.NaN else Double.NaN,unavailable)
        } else AscentObservation(0.0,"not_recording",null,candidateHeight,unavailable)
        lastHeightRejection=ascent.heightRejection
        measuredAltitude=ascent.acceptedHeight
        hasAbsoluteAltitude=ascent.acceptedHeight!=null && (if(pressureHeight!=null) referenceKnown else reliableAlt!=null)
        diagnosticLog.event("location","fix_accepted",mapOf("meters" to step,"speedKmh" to measuredSpeed,"deferred" to deferred,
            "gap" to gap,"recording" to recording,"fixElapsedMs" to t,"altitudeM" to ascent.acceptedHeight,"altitudeSource" to source,
            "outlierAltitudeM" to candidateHeight.takeIf { ascent.heightRejection=="height_outlier" },
            "absolute" to hasAbsoluteAltitude,"accuracyM" to fix.accuracy,"gnssDatum" to consideredDatum,
            "verticalAccuracyM" to reading.accuracy,"ellipsoidAccuracyM" to ellipsoid.accuracy,"mslAccuracyM" to msl.accuracy,
            "gnssHeightRejection" to gnssRejection,"pressureAgeMs" to pressureAge,
            "pressureStatus" to when { freshPressureHeight==null -> "unavailable"; pressureHealth.stuck -> "stuck"; else -> "available" },
            "heightRejection" to ascent.heightRejection,"ascentResetReason" to ascent.resetReason,
            "ascentDecision" to ascent.decision,"ascentDeltaM" to ascent.gainM))
        if(recording) onDistance(step,ascent.gainM,gap)
        if(displayUpdated)compareSpeeds(now,t)
        onFix()
    }

    private fun updateDisplaySpeed(fix:TrackFix<Location>,now:Long):Boolean {
        val accepted=tracks.display.update(fix) ?: return false
        val previous=displayPoint
        val previousObserved=dashboardSpeed.observedMs
        if(previous==null || accepted.gap) {
            dashboardSpeed.reset()
            eastM=0.0; northM=0.0
        } else {
            val distance=previous.distanceTo(fix.point).toDouble()
            val bearing=Math.toRadians(previous.bearingTo(fix.point).toDouble())
            eastM+=distance*kotlin.math.sin(bearing)
            northM+=distance*kotlin.math.cos(bearing)
        }
        displayPoint=fix.point
        dashboardSpeed.update(fix.timeMs,eastM,northM,fix.accuracyM,fix.speedMps,fix.speedErrorMps)
        if(dashboardSpeed.observedMs!=previousObserved)speedReceivedMs=now
        handler.removeCallbacks(expireSpeed)
        if(dashboardSpeed.speedMps(now)!=null)
            handler.postDelayed(expireSpeed,(dashboardSpeed.validUntilMs-now+1).coerceAtLeast(1))
        return true
    }

    private fun compareSpeeds(now:Long,observed:Long) {
        if(!isRecording() || !diagnosticLog.enabled)return
        diagnosticLog.event("location","speed_compare",mapOf(
            "displayKmh" to displaySpeedKmh(now),"displaySource" to dashboardSpeed.source,
            "inputObservedMs" to observed,"receivedMs" to now,"displayObservedMs" to displayObservedMs,
            "ageMs" to displayObservedMs.takeIf {it>0}?.let {now-it},
            "recordKmh" to speedKmh,"recordObservedMs" to fixAtMs.takeIf {it>0 && position!=null}))
    }
    private fun restoreProvider() {
        val restored=signal.recheckReceiver(
            hasPermission={ app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED },
            providerEnabled={ locations.isProviderEnabled(LocationManager.GPS_PROVIDER) }
        )
        if(restored===signal) return
        signal=restored
        if(gpsAccess==GpsAccess.READY) {
            onGpsEnabled()
            updateSky()
        }
    }

    override fun onProviderEnabled(provider: String) {
        if(!captureRequested || !attached || provider!=LocationManager.GPS_PROVIDER) return
        diagnosticLog.event("location","provider_enabled",mapOf("provider" to provider))
        restoreProvider()
    }
    override fun onProviderDisabled(provider: String) {
        if(!captureRequested || !attached || provider!=LocationManager.GPS_PROVIDER) return
        diagnosticLog.event("location","provider_disabled",mapOf("provider" to provider))
        signal=GpsSignal.Disabled; detailFix=null; removeSky()
        resetSegment("provider_disabled")
        announcedGap=true
        onDisplaySpeed()
    }
    @Deprecated("Legacy platform callback") override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
}
