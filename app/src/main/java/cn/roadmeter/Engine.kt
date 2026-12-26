package cn.roadmeter

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.database.SQLException
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.ArrayDeque
import java.util.concurrent.Executors
import kotlin.math.roundToInt
import kotlinx.coroutines.*

@androidx.annotation.RequiresApi(29)
internal fun needsRideLocationType(riding:Boolean, visible:Boolean, requestedTypes:Int) =
    riding && visible && (requestedTypes and ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION) == 0

class Engine private constructor(private val app: Context) {
    companion object {
        private const val WRITE_ERROR="写入失败，已暂停。检查可用空间后再继续或保存。"
        private const val CREATE_ERROR="创建新记录失败，请检查手机剩余空间后重试。"
        @Volatile private var instance: Engine?=null
        fun get(context: Context): Engine = instance ?: synchronized(this) {
            instance ?: Engine(context.applicationContext).also { instance=it }
        }
    }
    val store=Store(app)
    internal val diagnostics=Diagnostics.get(app)
    private var placeJob:Job?=null
    private val listeners=linkedSetOf<()->Unit>()
    private val handler=Handler(Looper.getMainLooper())
    private val writer = RecordingWriteQueue(
        Executors.newSingleThreadExecutor { task -> Thread(task, "Ride-store") },
        { task -> handler.post(task) }
    )
    private var tickDeferred = false
    private var stoppingRecording = false
    private var serviceFailurePending = false
    private val settings=app.getSharedPreferences("settings",Context.MODE_PRIVATE)
    private var lastDebugConfiguration: Map<String,Any?>?=null
    private val debugSettingsListener=SharedPreferences.OnSharedPreferenceChangeListener { _,_ ->
        if(diagnostics.enabled && checkpoint!=null) logDebugConfiguration("settings_changed")
    }
    internal val voiceEvents = RideEventQueue()
    internal var takeServiceSpeaker: (() -> RideVoice?)? = null
    private var endingVoice: RideVoice? = null
    private val releaseEndingVoice = Runnable {
        val voice = endingVoice
        endingVoice = null
        voice?.close()
    }
    private val engineScope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val weatherRepository=WeatherRepository(app)
    private var weatherConfig=weatherRepository.settings.config()
    private var weatherQuotaNotice:String?=null
    private var weatherQuotaRideNotice:String?=null
    private fun updateWeatherQuota() {
        val usage=if(weatherConfig.configured) weatherRepository.settings.usage() else null
        weatherQuotaNotice=usage?.notice
        weatherQuotaRideNotice=usage?.rideNotice
    }
    private var checkWeatherSource=true
    // SharedPreferences holds listeners weakly. Keep the registration for this process-wide engine.
    private val weatherConfigRegistration=weatherRepository.settings.observeConfig {
        handler.post {
            weatherConfig=weatherRepository.settings.config()
            updateWeatherQuota()
            nextAutoWeatherMs=0;checkWeatherSource=true
            if(capturing) refreshWeather(false)
            publish()
        }
    }
    private var weatherSnapshot=weatherRepository.cached()
    private var weatherLoading=false
    private var weatherMessage=if(weatherSnapshot==null) "等待定位" else "已缓存天气 · 等待定位"
    private var nextAutoWeatherMs=0L
    var live=Live()
        private set
    val ble=Ble(app) { publish() }
    internal var lastSavedRideId: Long? = null
        private set
    private var checkpoint=store.interrupted()
    private var writes=RecordingWrites(checkpoint)
    internal val course=RideCourse(app,checkpoint?.id,store)
    private var rideProfile=checkpoint?.let { store.physicsProfile(it.id) }
    private var state=if(checkpoint==null) "idle" else "recovery"
    private var elapsed=checkpoint?.elapsedMs ?: 0L
    private var active=checkpoint?.activeMs ?: 0L
    private var distance=checkpoint?.distance ?: 0.0
    private var ascent=checkpoint?.ascent ?: 0.0
    private var segment=checkpoint?.segment ?: 1
    private var lastClock=SystemClock.elapsedRealtime()
    private var preview=false
    private var previewFull=false
    private var capturing=false
    private var appForeground=false
    internal var preparingRide=false
        private set
    private var preparationLinks:BlePreparationLease?=null
    internal val preparationError get()=error
    private val idleBackgroundStop=Runnable {
        if(!appForeground && !inRide()) {
            diagnostics.event("ble","background_idle_stop")
            preparationLinks?.cancel();preparationLinks=null
            ble.stop()
        }
    }
    private var uiUpdatePending=false
    private var immediateUiPending=false
    private val notifyUi=Runnable {
        uiUpdatePending=false;immediateUiPending=false
        listeners.toList().forEach { it() }
    }
    private var requestedServiceTypes=0
    private var checkLocationOnFix=false
    private var ticking=false
    private var error: String?=null
    private val autoPauseDetector=AutoPauseDetector()
    private var lapSums=checkpoint?.let { store.lapSums(it) } ?: LongArray(4)
    private var totals=checkpoint?.let { store.rideTotals(it.id) } ?: RideTotals()
    private var trends=checkpoint?.let { store.restoreTrends(it) } ?: RideTrends()
    private var powerModel=RidePowerEstimate(checkpoint?.let { store.factor(it.id) } ?: RidePowerEstimate.defaultFactor)
    private var climbData = checkpoint?.hasClimbData == true || ascent > 0.0
    private var preparedPower:Pair<RiderPhysicsProfile,Double>?=null
    private var calibrationJob:Job?=null
    private fun preparePowerModel() {
        val profile=riderProfile(settings) ?: return
        calibrationJob?.cancel()
        calibrationJob=engineScope.launch {
            val learned=withContext(Dispatchers.IO) { runCatching { store.previousPowerFactor(profile) }.getOrDefault(RidePowerEstimate.defaultFactor) }
            preparedPower=profile to learned
        }
    }
    private val recentPower=ArrayDeque<Pair<Long,Int>>()
    private var power3s: Int?=null
    private var segmentStartMs=0L
    private fun clearRecentPower() { recentPower.clear(); power3s=null }
    private val location=RideLocation(app,{if (stoppingRecording) "paused" else state},::onAcceptedFix,::publishDisplaySpeed,
        onGpsEnabled=::refreshLocationType) { step,gain,gap ->
        distance+=step; ascent+=gain; if(gap) {segment++; powerModel.reset()}
    }
    private val sampling = RideSampling(location, ble, diagnostics)
    private val batterySamples=mutableListOf<BatterySample>()
    private var batteryUsage:BatterySummary?=null
    private val batteryRecorder=BatteryRecorder(app) { sample ->
        val id=checkpoint?.id
        if(id!=null && inRide()) {
            batterySamples.add(sample)
            batteryUsage=summarizeBattery(batterySamples)
            writer.execute {
                try { store.saveBattery(id,sample) }
                catch(e:RuntimeException) { diagnostics.event("battery","write_failed",mapOf("rideId" to id,"type" to e.javaClass.simpleName)) }
            }
            diagnostics.event("battery","sample",mapOf("rideId" to id,"rideElapsedMs" to sample.rideElapsedMs,
                "sampleMonotonicMs" to sample.monotonicMs,"batterySession" to sample.session,
                "levelPercent" to sample.levelPercent,"temperatureC" to sample.temperatureC,
                "plugged" to sample.plugged,"charging" to sample.charging,"screenOn" to sample.screenOn,
                "powerSave" to sample.powerSave,"currentMa" to sample.currentMa,"scope" to "whole_phone"))
            publish()
        }
    }
    private fun beginBatteryRecording() {
        runCatching {
            batteryRecorder.start { elapsed+if(inRide()) (SystemClock.elapsedRealtime()-lastClock).coerceAtLeast(0L) else 0L }
        }.onFailure {
            batteryRecorder.stop(false)
            diagnostics.event("battery","unavailable",mapOf("type" to it.javaClass.simpleName))
        }
    }
    internal fun gnssDetail() = location.diagnostics()
    internal fun showSatelliteDetail(visible: Boolean) = location.showSatelliteDetail(visible)
    internal fun physicsProfile()=if(checkpoint!=null) rideProfile else riderProfile(settings)
    private fun enrichWeatherPlace(snapshot:WeatherSnapshot?) {
        if(snapshot==null || !snapshot.placeLabel.isNullOrBlank() || !has(Manifest.permission.ACCESS_FINE_LOCATION))return
        if(placeJob?.isActive==true)return
        // Publish the job before it can complete synchronously or notify listeners.
        val job=engineScope.launch(start=CoroutineStart.LAZY) {
            try {
                drainLatestWeatherPlace(
                    current={weatherSnapshot},
                    allowed={has(Manifest.permission.ACCESS_FINE_LOCATION)},
                    enrich={weatherRepository.enrichPlace(it)},
                    apply={enriched ->
                        weatherSnapshot=enriched
                        diagnostics.event("weather","place",mapOf("place" to enriched.placeLabel,"source" to enriched.placeSource,
                            "lat" to enriched.lat,"lon" to enriched.lon,"forecastAt" to enriched.current.timeMs))
                        publish()
                    },
                    failure={error -> diagnostics.event("weather","place-error",mapOf("type" to error.javaClass.simpleName))}
                )
            } finally {
                placeJob=null
            }
        }
        placeJob=job
        job.start()
    }
    private fun applicableWeather():WeatherHour? {
        if(!has(Manifest.permission.ACCESS_FINE_LOCATION))return null
        val lat=location.lat ?: return null
        val lon=location.lon ?: return null
        return weatherSnapshot?.takeIf { it.freshFor(lat,lon) }?.current
    }
    internal fun refreshWeather(force:Boolean=true) {
        if(weatherLoading)return
        if(!has(Manifest.permission.ACCESS_FINE_LOCATION)) {
            weatherMessage="需要精确定位以获取附近天气"
            if(force)publish()
            return
        }
        val lat=location.lat; val lon=location.lon
        if(lat==null || lon==null) {
            weatherMessage=if(weatherSnapshot==null) "等待精确定位" else "已缓存天气 · 等待定位"
            if(force)publish()
            return
        }
        val now=SystemClock.elapsedRealtime()
        if(!force && now<nextAutoWeatherMs)return
        val riding=inRide()
        val interval=if(riding && weatherConfig.configured) weatherConfig.intervalMinutes else 15
        if(!force && !checkWeatherSource && weatherSnapshot?.needsRefresh(lat,lon,intervalMinutes=interval,riding=riding)==false)return
        val revision=weatherConfig.revision
        checkWeatherSource=false
        nextAutoWeatherMs=maxOf(nextAutoWeatherMs,now+60_000L);weatherLoading=true;weatherMessage="正在更新天气"
        diagnostics.event("weather","refresh",mapOf("manual" to force,"lat" to lat,"lon" to lon))
        engineScope.launch {
            try {
                val result=weatherRepository.refresh(lat,lon,force,riding)
                if(weatherRepository.settings.config().revision!=revision || result.error=="config_changed") {
                    checkWeatherSource=true;nextAutoWeatherMs=0
                    return@launch
                }
                weatherSnapshot=result.snapshot
                updateWeatherQuota()
                if(result.status==WeatherStatus.STALE || result.status==WeatherStatus.UNAVAILABLE)
                    nextAutoWeatherMs=SystemClock.elapsedRealtime()+5*60_000L
                else if(riding && result.snapshot!=null && result.status!=WeatherStatus.RATE_LIMITED) {
                    val age=(System.currentTimeMillis()-result.snapshot.fetchedAtMs).coerceAtLeast(0)
                    nextAutoWeatherMs=SystemClock.elapsedRealtime()+(interval*60_000L-age).coerceIn(1_000L,interval*60_000L)
                }
                diagnostics.event("weather","result",mapOf("status" to result.status.name,"error" to result.error,
                    "source" to result.snapshot?.source,"fallback" to result.fallbackReason,
                    "forecastAt" to result.snapshot?.current?.timeMs,"fetchedAt" to result.snapshot?.fetchedAtMs))
                weatherMessage=if(result.fallbackReason!=null && result.status in setOf(WeatherStatus.FRESH,WeatherStatus.CACHED)) when(result.fallbackReason) {
                    "budget" -> "和风额度已用完 · 当前使用 Open-Meteo"
                    "http_401","http_403","invalid_key","credential_unavailable" -> "请检查和风配置 · 当前使用 Open-Meteo"
                    else -> "和风暂不可用 · 当前使用 Open-Meteo"
                } else when(result.status) {
                    WeatherStatus.FRESH -> if(result.snapshot?.source=="和风天气") "附近天气实况" else "附近天气预报"
                    WeatherStatus.CACHED -> "已保存的附近天气"
                    WeatherStatus.RATE_LIMITED -> "刚刚刷新过，请稍后再试"
                    WeatherStatus.STALE -> weatherUnavailableText(result.error, cached = true)
                    WeatherStatus.INVALID_LOCATION -> "等待精确定位"
                    WeatherStatus.UNAVAILABLE -> weatherUnavailableText(result.error, cached = false)
                }
            } catch(_:Exception) { weatherMessage="天气暂不可用 · 可稍后重试" }
            finally {
                weatherLoading=false;publish();enrichWeatherPlace(weatherSnapshot)
                if(checkWeatherSource && capturing) handler.post { refreshWeather(false) }
            }
        }
    }
    internal fun refreshActiveLocation() {
        if(!capturing) return
        location.start(full=inRide() || previewFull)
        refreshLocationType()
        publish()
    }
    private fun refreshLocationType() {
        if(Build.VERSION.SDK_INT < 29 || !needsRideLocationType(inRide(),appForeground,requestedServiceTypes)) return
        val mask=serviceTypes()
        checkLocationOnFix=(mask and ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)==0
        if(checkLocationOnFix) return
        try {
            app.startService(Intent(app,RideService::class.java).setAction(RideService.REFRESH_TYPES))
            requestedServiceTypes=mask
        } catch(_: RuntimeException) { error="后台定位未能启用，请重新进入骑行页" }
    }
    internal fun serviceTypeResult(mask: Int, success: Boolean) {
        diagnostics.event("service","types",mapOf("mask" to mask,"success" to success))
        requestedServiceTypes=mask
        // Do not retry a rejected upgrade on every GPS fix. The next foreground entry may retry.
        checkLocationOnFix=success && Build.VERSION.SDK_INT>=29 && (mask and ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)==0
        if(!success) error="后台定位未能启用，请重新进入骑行页"
        else if(error=="后台定位未能启用，请重新进入骑行页") error=null
    }
    private val recordingClock=RecordingClock()
    private val tick=object : Runnable {
        override fun run() {
            if(!ticking) return
            if (writer.pending) {
                tickDeferred = true
                return
            }
            val t=SystemClock.elapsedRealtime()
            updateClock(t)
            if(inRide()) batteryRecorder.tick(t)
            // Resolve a skipped moving fix before taking the checkpoint. onFix may change ride state.
            if(state=="recording" && recordingClock.due(elapsed))location.finishRecordingWindow(t)
            autoPause()
            if (writer.pending) {
                tickDeferred = true
                return
            }
            refreshWeather(false)
            val c=checkpoint
            if(c!=null && inRide()) {
                val next=updated()
                if(state=="recording" && t-location.fixAtMs>5000)course.tick(null,null,null,location.fixAtMs,t,null)
                val slot=if(state=="recording") recordingClock.take(elapsed) else null
                val sample = slot?.let {
                    sampling.capture(next, it, t, segmentStartMs, powerModel, rideProfile,
                        applicableWeather(), weatherSnapshot?.source)
                }
                trends.advance(next.elapsedMs/1000)
                val results = if (sample == null) emptyList() else course.segments.sample(sample,location.accuracyM)
                if(sample!=null) {
                    trends.record(sample.elapsedSec,sample.power,sample.speedKmh,sample.cyclingEstimateW)
                    totals.add(sample.power,sample.hr,sample.speedKmh,sample.cyclingEstimateW)
                    if(next.lapNumber==1 || sample.timeMs>next.lapStart) {
                        sample.power?.let { lapSums[0]+=it.toLong(); lapSums[1]++ }
                        sample.hr?.let { lapSums[2]+=it.toLong(); lapSums[3]++ }
                    }
                }
                checkpoint=next
                val pending=writes
                writer.execute {
                    if (!pending.save(next) { store.save(next, sample, null, null, results) }) {
                        handler.post {
                            if (pending === writes && pending.failure != null && !writer.pending)
                                afterWrites { /* deliver the first failure after queued samples */ }
                        }
                    } else if (results.isNotEmpty()) course.segments.resultsSaved()
                }
            }
            publish()
            diagnostics.event("ride","live",if(!diagnostics.enabled) emptyMap() else mapOf("state" to state,"elapsedSec" to live.elapsedSec,"movingSec" to live.movingSec,
                "speedKmh" to live.speedKmh,"gpsStatus" to live.gpsStatus,"power" to live.power,"power3s" to live.power3s,
                "hr" to live.hr,"cadence" to live.cadence,"powerStatus" to ble.powerStatus,"hrStatus" to ble.hrStatus,
                "powerAgeMs" to ble.powerAtMs?.let { t-it },"hrAgeMs" to ble.hrAtMs?.let { t-it },
                "fixAgeMs" to location.fixAtMs.takeIf { it>0 }?.let { t-it },"weatherApplicable" to live.weatherApplicable))
            if(ticking) {
                val current=elapsed+(SystemClock.elapsedRealtime()-lastClock).coerceAtLeast(0)
                val delay=if(state=="recording") recordingClock.delayMs(current)
                    else if(inRide()) 1000L-current%1000 else 1000L
                handler.postDelayed(this,delay)
            }
        }
    }

    init {
        ble.unexpectedDisconnect = { role, address ->
            if (inRide()) {
                val event = if (role == "power") RideVoiceEvent.PowerDisconnected else RideVoiceEvent.HeartDisconnected
                queueVoice(event, address)
            }
        }
        settings.registerOnSharedPreferenceChangeListener(debugSettingsListener)
        diagnostics.setRide(checkpoint?.id,checkpoint?.start)
        diagnostics.event("ride","engine_open",mapOf("state" to state,"recoveredId" to checkpoint?.id))
        if(checkpoint!=null) logDebugConfiguration("engine_recovered")
        engineScope.launch {
            val cached=weatherRepository.loadCached()
            if(weatherSnapshot==null && cached!=null) {
                weatherSnapshot=cached;weatherMessage="缓存天气 · 等待当前位置"
            }
            updateWeatherQuota()
            publish()
            enrichWeatherPlace(weatherSnapshot)
        }
        val c=checkpoint
        if(c!=null && c.state=="recording") {
            trends.pauseAt(c.elapsedMs/1000)
            persistInterruption()
        }
        publish()
    }
    fun addListener(cb: ()->Unit) { listeners.add(cb) }
    fun removeListener(cb: ()->Unit) { listeners.remove(cb) }
    /** Does not create a ride, start its timer or scan for unpaired devices. Survives rotation. */
    internal fun beginRidePreparation():Boolean {
        if(state!="idle" || preparingRide)return false
        preparePowerModel(); preparingRide=true;error=null
        diagnostics.event("operation","ride_preparation_open")
        refreshRidePreparation()
        return true
    }
    internal fun refreshRidePreparation() {
        if(!preparingRide || state!="idle")return
        val permitted=if(Build.VERSION.SDK_INT>=31)has(Manifest.permission.BLUETOOTH_CONNECT) && has(Manifest.permission.BLUETOOTH_SCAN)
            else has(Manifest.permission.ACCESS_FINE_LOCATION)
        if(permitted && preparationLinks==null)preparationLinks=ble.prepareScoped()
        publish()
    }
    internal fun endRidePreparation() {
        if(!preparingRide)return
        preparingRide=false
        preparationLinks?.cancel();preparationLinks=null
        diagnostics.event("operation","ride_preparation_close",mapOf("started" to inRide()))
        publish()
    }
    internal fun retryRidePreparation() {
        if(!preparingRide || state!="idle")return
        refreshRidePreparation()
        preparationLinks?.retry()
    }
    fun setAppForeground(visible:Boolean) {
        appForeground=visible
        handler.removeCallbacks(idleBackgroundStop)
        if(!visible && !inRide()) handler.postDelayed(idleBackgroundStop,30_000L)
    }
    fun startPreview(full:Boolean=false) {
        if(!preview && !inRide()) preparePowerModel()
        if(!preview)diagnostics.event("lifecycle","preview_start")
        preview=true
        previewFull=full
        beginCapture()
    }
    fun stopPreview() {
        if(preview)diagnostics.event("lifecycle","preview_stop")
        preview=false
        previewFull=false
        if(!inRide()) endCapture()
    }
    private fun beginCapture() {
        capturing=true
        if(inRide()) {handler.removeCallbacks(idleBackgroundStop);ble.start()}
        location.start(full=inRide() || previewFull)
        if(!ticking) { ticking=true; handler.postDelayed(tick,1000) }
        publish()
    }
    private fun endCapture() {
        ticking=false; handler.removeCallbacks(tick)
        if(capturing) { capturing=false; location.stop() }
        clearRecentPower()
        publish()
    }
    private fun inRide()=state=="recording" || state=="paused" || state=="autoPaused"
    internal fun displayActiveMs(now:Long):Long =
        if(state=="recording" && !stoppingRecording) active+(now-lastClock).coerceAtLeast(0L) else active

    internal fun nextSampleInMs(): Long? {
        if (state != "recording" || stoppingRecording) return null
        val now = elapsed + (SystemClock.elapsedRealtime() - lastClock).coerceAtLeast(0L)
        return recordingClock.delayMs(now)
    }

    private fun updateClock(t:Long=SystemClock.elapsedRealtime()) {
        val delta=(t-lastClock).coerceAtLeast(0)
        if(inRide()) elapsed+=delta
        if(state=="recording") active+=delta
        lastClock=t
    }
    private fun updated(): Checkpoint {
        val c=checkNotNull(checkpoint)
        return c.copy(last=c.start+elapsed,elapsedMs=elapsed,activeMs=active,distance=distance,
            ascent=ascent,segment=segment,state=state,hasClimbData=climbData)
    }
    /** Commands are serialized with samples. While a command is being committed the UI
     * keeps the previous confirmed state, and any due tick is resumed on acknowledgement. */
    private fun afterWrites(persist: () -> Unit = {}, committed: () -> Unit) {
        writer.boundary(writes, persist) { failure ->
            stoppingRecording = false
            if (failure != null) writeFailed(failure) else committed()
            if (serviceFailurePending && !writer.pending) {
                serviceFailurePending = false
                if (inRide()) serviceFailed()
            }
            if (!writer.pending && live.operationPending) publish()
            if (tickDeferred && !writer.pending) {
                tickDeferred = false
                if (ticking) {
                    handler.removeCallbacks(tick)
                    handler.post(tick)
                }
            }
        }
        live = live.copy(operationPending = true)
        notifyListeners(false)
    }

    private fun persistInterruption():Boolean {
        if(!writes.interrupt { c,event -> store.save(c,event=event) }) {
            val failure=writes.takeFailure()
            diagnostics.event("storage","recovery_write_failed",mapOf("rideId" to checkpoint?.id,
                "error" to failure.toString()))
            error=WRITE_ERROR
            return false
        }
        checkpoint=writes.committed
        return true
    }
    private fun saveBoundary(
        next: Checkpoint,
        event: RideEvent? = null,
        lap: Lap? = null,
        committed: () -> Unit
    ) {
        stoppingRecording = state == "recording" && next.state != "recording"
        // A fix can advance the odometer after the last periodic sample. Score it before
        // closing the attempt and commit it in the same transaction as the stop.
        val tail = if (stoppingRecording)
            sampling.boundaryFix(next, recordingClock.boundarySlot(elapsed), lastClock, segmentStartMs)
        else null
        val crossed = if (tail == null) emptyList() else course.segments.sample(tail,tail.horizontalAccuracyM)
        val segments = crossed + when {
            next.state == "saved" -> course.segments.finishAttempts()
            next.state == "recovery" -> { course.segments.interruptForRecovery(); emptyList() }
            state != next.state -> course.segments.transition(next.last,next.state)
            else -> emptyList()
        }
        val session = writes
        afterWrites(persist = {
            session.save(next) { store.save(next, tail, event, lap, segments) }
        }) {
            checkpoint = next
            if (tail != null) totals.add(null,null,tail.speedKmh)
            if (segments.isNotEmpty()) course.segments.resultsSaved()
            committed()
        }
    }

    private fun writeFailed(failure:RuntimeException) {
        val c=writes.committed ?: return
        diagnostics.event("storage","write_failed",mapOf("rideId" to c.id,"error" to failure.toString()))
        course.segments.interruptForRecovery()
        batteryRecorder.stop(false)
        checkpoint=c; state="recovery"; elapsed=c.elapsedMs; active=c.activeMs
        distance=c.distance; ascent=c.ascent; segment=c.segment; climbData=c.hasClimbData || ascent>0.0
        error=WRITE_ERROR
        persistInterruption()
        try {
            course.segments.restoreWarmup(c.id)
            totals=store.rideTotals(c.id)
            trends=store.restoreTrends(c)
            lapSums=store.lapSums(c)
        } catch(e:SQLException) {
            diagnostics.event("storage","summary_read_failed",mapOf("rideId" to c.id,"error" to e.toString()))
        }
        ble.stop()
        app.stopService(Intent(app,RideService::class.java)); if(!preview) endCapture()
        publish()
    }
    private fun has(permission:String)=app.checkSelfPermission(permission)==PackageManager.PERMISSION_GRANTED
    internal fun serviceTypes(): Int {
        val lm=app.getSystemService(LocationManager::class.java)
        val enabled=runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)
        var mask=0
        if(enabled && has(Manifest.permission.ACCESS_FINE_LOCATION)) {
            mask=mask or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        }
        if(Build.VERSION.SDK_INT<31 || has(Manifest.permission.BLUETOOTH_CONNECT)) {
            mask=mask or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        }
        return mask
    }
    private fun canLaunch(): Boolean {
        error=null
        if(serviceTypes()==0) {
            error="请开启精确定位或允许连接附近设备"; publish(); return false
        }
        return true
    }
    /** Only request a foreground service after the transaction and the recording state are visible.
     * Android can terminate the process if an aborted creation leaves the service unable to promote. */
    private fun launchRecordingService() {
        try {
            val mask=serviceTypes()
            if(mask==0) throw SecurityException("missing source")
            app.startForegroundService(Intent(app,RideService::class.java))
            requestedServiceTypes=mask
        } catch(_:RuntimeException) {
            serviceFailed()
        }
    }
    internal fun serviceFailed() {
        if (writer.pending) {
            serviceFailurePending = true
            return
        }
        diagnostics.event("service","start_failed",mapOf("state" to state))
        if(inRide()) {
            updateClock()
            batteryRecorder.stop()
            val event=if(state=="recording") RideEvent(updated().last,false,"interrupted") else null
            if(event!=null) trends.pauseAt(elapsed/1000)
            saveBoundary(updated().copy(state="recovery"), event) {
                state="recovery"
                ble.stop()
                if(!preview) endCapture()
                showServiceError()
            }
            return
        }
        showServiceError()
    }
    private fun showServiceError() {
        error="后台记录未能启动，请检查定位及附近设备权限"; publish()
    }
    fun start() = startRecord(null)
    private fun queueVoice(event: RideVoiceEvent, address: String? = null) {
        voiceEvents.offer(event, SystemClock.elapsedRealtime(), address, settings.getBoolean(event.setting, true))
    }
    private fun stopEndingVoice() {
        handler.removeCallbacks(releaseEndingVoice)
        releaseEndingVoice.run()
    }
    private fun speakAfterSave() {
        stopEndingVoice()
        if (!settings.getBoolean(RideVoiceEvent.Finish.setting, true)) return
        // Saving stops the recording service. Transfer its speaker for this last utterance.
        val speaker = takeServiceSpeaker?.invoke() ?: RideVoice(app, "ride")
        endingVoice = speaker
        handler.postDelayed(releaseEndingVoice, 20_000)
        speaker.sayRideEvent(RideVoiceEvent.Finish) { result ->
            if (result == VoicePlayback.Finished || result == VoicePlayback.Failed || result == VoicePlayback.Stopped)
                handler.post { if (endingVoice === speaker) stopEndingVoice() }
        }
    }
    fun restart() {
        if (writer.pending || state != "paused") return
        val id = checkpoint?.id ?: return
        batteryRecorder.stop(false)
        afterWrites {
            startRecord(id)
            if (state == "paused") beginBatteryRecording()
        }
    }
    private fun startRecord(replacing:Long?) {
        diagnostics.event("operation","start_ride",mapOf("state" to state))
        if (replacing==null && course.removingSelection) {
            error="正在移除本次路线，完成后请重新确认选择。"
            publish()
            return
        }
        if(replacing==null && (state!="idle" || !canLaunch())) return
        val startedAt=SystemClock.elapsedRealtime()
        val start=System.currentTimeMillis()
        val profile=riderProfile(settings)
        val factor=preparedPower?.takeIf { it.first==profile }?.second ?: RidePowerEstimate.defaultFactor
        val chosen:String?
        val id=try {
            chosen=if(replacing==null) course.segments.pendingChallenge else store.challenge(replacing)
            store.create(start,settings.getInt("ftp",0),replacing,chosen,factor,profile)
        } catch(e:SQLException) {error=CREATE_ERROR;publish();return}
        lastClock=startedAt
        error=null
        if(replacing!=null) {
            checkpoint?.takeIf { it.id==replacing }?.let { RouteDiagnosticGeometry.removeRide(app.filesDir,it.id,it.start) }
        }
        powerModel=RidePowerEstimate(factor); climbData=false
        diagnostics.setRide(id,start)
        course.segments.begin(id,chosen,start)
        course.bindRide(id,start)
        rideProfile=profile
        diagnostics.event("ride","started",mapOf("startMs" to start,"profileConfigured" to (rideProfile!=null)))
        segmentStartMs=lastClock
        recordingClock.resume(0L)
        lastSavedRideId = null
        state="recording"; elapsed=0; active=0; distance=0.0; ascent=0.0; segment=1
        checkpoint=Checkpoint(id,start,start,0,0,0.0,0.0,1,1,start,0,0,0.0,state)
        writes=RecordingWrites(checkpoint)
        logDebugConfiguration("ride_started")
        stopEndingVoice()
        voiceEvents.clear()
        queueVoice(RideVoiceEvent.Start)
        batterySamples.clear(); batteryUsage=null
        beginBatteryRecording()
        totals=RideTotals(); trends=RideTrends()
        lapSums=LongArray(4); clearRecentPower(); autoPauseDetector.reset()
        location.resetRide()
        beginCapture()
        endRidePreparation()
        if(replacing==null)launchRecordingService()
    }
    fun pause() {
        if (writer.pending) return
        diagnostics.event("operation","pause",mapOf("state" to state))
        if(state=="recording") changeRunning("paused")
        else if(state=="autoPaused") {
            updateClock()
            val c=updated().copy(state="paused")
            saveBoundary(c, RideEvent(c.last,false,"manual")) {
                state="paused"
                if(capturing)location.start(full=true)
                publish()
            }
        }
    }
    fun resume() {
        if (writer.pending) return
        diagnostics.event("operation","resume",mapOf("state" to state))
        if(state=="recording" || state=="idle") return
        val recovering=state=="recovery"
        if(recovering) {
            if(!persistInterruption()) { publish();return }
            val c=checkNotNull(checkpoint)
            val previous=try { store.batterySamples(c.id) }
                catch(e:SQLException) { error="无法读取上次记录，请检查手机存储后重试。";publish();return }
            if(!canLaunch()) return
            elapsed=c.elapsedMs+(System.currentTimeMillis()-c.last).coerceAtLeast(0L)
            lastClock=SystemClock.elapsedRealtime()
            batterySamples.clear(); batterySamples.addAll(previous)
            batteryUsage=summarizeBattery(batterySamples)
        }
        changeRunning("recording") {
            beginBatteryRecording()
            beginCapture()
            if(recovering) launchRecordingService()
        }
    }

    private fun changeRunning(to: String, onCommitted: () -> Unit = {}) {
        diagnostics.event("ride","state",mapOf("from" to state,"to" to to,"elapsedMs" to elapsed,"segment" to segment))
        updateClock()
        val continuingCapture = inRide() && capturing
        val next = updated().copy(state=to, segment=if(to=="recording") segment+1 else segment)
        val reason = when(to) { "autoPaused" -> "auto"; "paused" -> "manual"; else -> null }
        saveBoundary(next, RideEvent(next.last, to=="recording", reason)) {
            state = to
            if(error==CREATE_ERROR) error=null
            course.resume()
            if(to=="recording") {
                recordingClock.resume(elapsed)
                segmentStartMs=lastClock
                segment=next.segment
                trends.advance(elapsed/1000)
            } else trends.pauseAt(elapsed/1000)
            autoPauseDetector.reset()
            clearRecentPower()
            powerModel.reset()
            location.resetSegment(continuingCapture)
            if(capturing) location.start(full=true)
            queueVoice(if(to=="recording") RideVoiceEvent.Resume else RideVoiceEvent.Pause)
            publish()
            onCommitted()
        }
    }
    private fun onAcceptedFix() {
        // Provider callbacks normally do this as soon as GPS is enabled. Keep a fallback
        // for providers that deliver a fix without first reporting the state change.
        if(checkLocationOnFix && appForeground && inRide()) refreshLocationType()
        if (state == "recording" && location.hasTerrainFix) climbData = true
        if(inRide()) autoPause()
        if(!stoppingRecording && state=="recording" && location.fixAtMs>=segmentStartMs)
            course.tick(location.lat,location.lon,location.accuracyM,location.fixAtMs,SystemClock.elapsedRealtime(),location.speedKmh)
        publish()
    }
    private fun autoPause() {
        if (writer.pending) return
        if(!settings.getBoolean("autoPause",false)) {
            autoPauseDetector.reset()
            if(state=="autoPaused") changeRunning("recording")
            return
        }
        val since=autoPauseDetector.conditionSinceMs
        val speed=location.speedKmh
        val fix=location.fixAtMs
        val transition=autoPauseDetector.transition(state,speed,fix)
        val current=autoPauseDetector.conditionSinceMs
        if(diagnostics.enabled && inRide() && (transition || since!=current)) {
            diagnostics.event("ride","auto_pause_decision",mapOf("state" to state,
                "decision" to when { transition -> "confirmed"; current==null -> "cancelled"; else -> "candidate" },
                "sinceElapsedMs" to (current ?: since),"fixElapsedMs" to fix.takeIf { it>0 },
                "speedKmh" to speed,"horizontalAccuracyM" to location.accuracyM))
        }
        if(transition)
            changeRunning(if(state=="recording") "autoPaused" else "recording")
    }

    fun setDebugMode(enabled:Boolean) {
        if(diagnostics.enabled==enabled)return
        diagnostics.enabled=enabled
        location.onDiagnosticsChanged()
        lastDebugConfiguration=null
        if(enabled && checkpoint!=null)logDebugConfiguration("enabled_during_ride")
        course.debugModeChanged(enabled)
    }

    private fun logDebugConfiguration(reason:String) {
        if(!diagnostics.enabled || checkpoint==null)return
        val display=NavigationDisplay.read(settings)
        val fields=mapOf("autoPause" to settings.getBoolean("autoPause",false),
            "turnPopup" to display.turns.name,"deviationPopup" to display.deviation.name,"segmentPopup" to display.segment,
            "navigationVoice" to course.spoken.value,"segmentVoice" to settings.getBoolean("segmentVoiceEnabled",true),
            "voiceBackend" to settings.getString("voiceBackend","system"),"milestoneMeters" to readVoiceDistanceMeters(settings),
            "cadenceAlert" to settings.getBoolean("cadenceAlertEnabled",false),
            "cadenceLowRpm" to settings.getInt("cadenceAlertLow",70),"cadenceHighRpm" to settings.getInt("cadenceAlertHigh",95),
            "peripheralBatteryLimit" to settings.getInt("peripheralBatteryLimit",20),
            "powerModelFactor" to powerModel.factor,"physicsProfileConfigured" to (rideProfile!=null))
        if(reason=="settings_changed" && lastDebugConfiguration==fields)return
        lastDebugConfiguration=fields
        diagnostics.event("ride","debug_configuration",fields+mapOf("reason" to reason,"state" to state))
    }

    private fun currentLap(c:Checkpoint)=Lap(c.lapNumber,c.lapStart,c.last,c.distance-c.lapDistance,
        c.elapsedMs/1000-c.lapElapsed/1000,c.activeMs/1000-c.lapActive/1000)
    fun lap() {
        if (writer.pending) return
        diagnostics.event("operation","lap",mapOf("state" to state,"number" to checkpoint?.lapNumber))
        if(state!="recording") return
        updateClock()
        val c=updated()
        if(c.activeMs-c.lapActive<1000L) return
        val completed=currentLap(c)
        val next=c.copy(lapNumber=c.lapNumber+1,lapStart=c.last,lapDistance=c.distance,
            lapActive=c.activeMs,lapElapsed=c.elapsedMs)
        saveBoundary(next, lap=completed) {
            lapSums=LongArray(4)
            queueVoice(RideVoiceEvent.Lap)
            publish()
        }
    }

    fun finish(onSaved: () -> Unit = {}) {
        if (writer.pending) return
        diagnostics.event("operation","finish",mapOf("state" to state))
        if(checkpoint==null) return
        updateClock(); batteryRecorder.stop()
        if(state=="recovery" && !persistInterruption()) { publish();return }
        val c=updated()
        val event=if(state=="recording") RideEvent(c.last,false,"finish") else null
        val lap=if(c.elapsedMs>c.lapElapsed || c.lapNumber==1) currentLap(c) else null
        saveBoundary(c.copy(state="saved"), event, lap) {
            afterSave(c)
            onSaved()
        }
    }

    private fun afterSave(c: Checkpoint) {
        // A power loss right after saving can otherwise leave the previous paused state.
        // Never stall the recording queue, repeat the transaction or undo a committed save.
        engineScope.launch(Dispatchers.IO) {
            try {
                repeat(3) { attempt ->
                    if(attempt>0) delay(150L*attempt)
                    if(store.checkpointFinishedRide()) return@launch
                }
                diagnostics.event("storage","checkpoint_busy",mapOf("rideId" to c.id))
            } catch (e: RuntimeException) {
                if(e is CancellationException) throw e
                diagnostics.event("storage","checkpoint_failed",mapOf("rideId" to c.id,"error" to e.javaClass.simpleName))
            }
        }
        course.segments.reviewSavedRide(c.id)
        // A long saved ride may have hours of readings. Never put that scan in front of
        // a new ride's samples, or make its pause/finish wait for the previous ride.
        engineScope.launch(Dispatchers.IO) { runCatching { store.energyForSavedRide(c.id) }.onFailure {
            diagnostics.event("ride","energy_summary_deferred",mapOf("type" to it.javaClass.simpleName))
        } }
        diagnostics.event("ride","saved",mapOf("elapsedMs" to c.elapsedMs,"activeMs" to c.activeMs,"distanceM" to c.distance))
        try { speakAfterSave() } catch (e: RuntimeException) {
            stopEndingVoice()
            diagnostics.event("voice","end_announcement_failed",mapOf("type" to e.javaClass.simpleName))
        } finally {
            lastSavedRideId = c.id
            reset()
        }
    }
    fun discard() {
        if (writer.pending || (state != "paused" && state != "recovery")) return
        diagnostics.event("operation","discard",mapOf("state" to state))
        val c = checkpoint ?: return
        batteryRecorder.stop(false)
        var removed = false
        afterWrites(persist = { removed = store.discard(c) }) {
            if (removed) {
                reset()
            } else {
                if (inRide()) beginBatteryRecording()
                error = "未找到本次未保存的记录。"
                publish()
            }
        }
    }
    private fun reset() {
        voiceEvents.clear()
        course.segments.end();course.finish()
        batteryRecorder.stop(false); batterySamples.clear(); batteryUsage=null
        diagnostics.setRide(null)
        writes=RecordingWrites(null)
        checkpoint=null; rideProfile=null; state="idle"; elapsed=0; active=0; distance=0.0; ascent=0.0
        autoPauseDetector.reset(); lapSums=LongArray(4); segment=1; error=null; clearRecentPower()
        totals=RideTotals(); trends=RideTrends()
        handler.removeCallbacks(idleBackgroundStop)
        ble.stop()
        location.resetSegment()
        app.stopService(Intent(app,RideService::class.java))
        if(!preview) endCapture() else beginCapture()
    }
    /** A status change must reach the navigation overlay even when speed is unchanged. */
    private fun publishDisplaySpeed() {
        val now=SystemClock.elapsedRealtime()
        val observed=location.displayObservedMs
        val speed=location.displaySpeedKmh(now)
        val speedChanged = observed != live.speedObservedMs || speed != live.speedKmh
        val gps = location.status
        if (!speedChanged && gps == live.gps) return
        live=live.copy(gps=gps,speedKmh=speed,speedObservedMs=observed,speedReceivedMs=location.displayReceivedMs,
            speedPublishedMs=if (speedChanged) now else live.speedPublishedMs,publishedMs=now)
        notifyListeners(true)
    }
    private fun publish() {
        val c=checkpoint
        val now=SystemClock.elapsedRealtime()
        while(recentPower.isNotEmpty() && now-recentPower.first.first>=3000) recentPower.removeFirst()
        val stamp=ble.powerAtMs
        val watts=ble.power
        if(stamp!=null && watts!=null && (!inRide() || stamp>=segmentStartMs) &&
            now-stamp in 0L until 3000L && recentPower.peekLast()?.first!=stamp)
            recentPower.addLast(stamp to watts)
        power3s=if(recentPower.isEmpty()) null else (recentPower.sumOf {it.second.toDouble()}/recentPower.size).roundToInt()
        val weather=applicableWeather()
        val wind=windComponents(location.speedKmh,location.headingDegrees,weather?.windSpeedMps,weather?.windFromDegrees)
        val profile=physicsProfile()
        val estimate=sampling.resistance(weather,profile)
        val displaySpeed=location.displaySpeedKmh(now)
        // A GPS fix can arrive between recorder ticks. Pair its distance with the current
        // active clock without advancing the persistent checkpoint or counting pauses.
        val displayActive=displayActiveMs(now)
        val short=powerModel.short.takeIf { state=="recording" }
        val generated=sampling.lastEstimateGeneratedMs.takeIf { short!=null }
        val speedChanged=live.speedObservedMs!=location.displayObservedMs || live.speedKmh!=displaySpeed
        val newReading=speedChanged || generated!=live.estimateGeneratedMs || live.fixMeasurementMs!=location.fixAtMs || live.powerPacketMs!=ble.powerAtMs ||
            live.cadencePacketMs!=ble.cadenceAtMs || live.hr!=ble.hr
        live=Live(state,c?.id,c?.start ?: 0L,elapsed/1000,active/1000,distance,ascent,
            displaySpeed,location.grade,location.altitude,ble.power,
            power3s.takeIf { ble.power!=null },
            ble.cadence,ble.hr,c?.lapNumber ?: 1,location.status,location.altitudeSource,
            active/1000-(c?.lapActive ?: 0L)/1000,distance-(c?.lapDistance ?: 0.0),
            if(lapSums[1]>0) lapSums[0].toDouble()/lapSums[1] else null,
            if(lapSums[3]>0) lapSums[2].toDouble()/lapSums[3] else null,location.terrain.profile,
            lapMovingMs=c?.let { displayActive-it.lapActive },
            rideAvgSpeedKmh=totals.avgSpeedKmh(distance,displayActive),rideAvgPower=totals.avgPower,rideAvgHr=totals.avgHr,
            powerMax=totals.powerMax,speedMax=totals.speedMax,
            recentPowerSeries=if(c==null) emptyList() else trends.powerSeries,
            recentEstimateSeries=if(c==null) emptyList() else trends.estimateSeries,
            rideAvgEstimate=totals.avgEstimate,ridePeakEstimate=totals.peakEstimate,
            recentSpeedSeries=if(c==null) emptyList() else trends.speedSeries,
            pressureHpa=location.pressureHpa,hasBarometer=location.hasBarometer,headingDeg=location.headingDegrees,
            weather=weatherSnapshot,weatherStatus=weatherMessage,
            weatherRefreshing=weatherLoading,headwindMps=wind?.headwindMps,estimatedPowerW=estimate?.steadyPowerWatts,weatherApplicable=weather!=null,
            estimate3=short, estimate30=powerModel.long.takeIf { state=="recording" },hasClimbData=climbData,personalFactor=powerModel.factor!=RidePowerEstimate.defaultFactor,
            estimatedWithStandardDensity=estimate?.usedStandardDensity==true,
            battery=batteryRecorder.latest.takeIf { inRide() },batteryUsage=batteryUsage,weatherQuotaNotice=weatherQuotaNotice,
            weatherQuotaRideNotice=weatherQuotaRideNotice,
            cadencePacketMs=ble.cadenceAtMs,powerPacketMs=ble.powerAtMs,fixMeasurementMs=location.fixAtMs,
            fixReceivedMs=location.fixReceivedMs,publishedMs=now,
            fixPublishedMs=if(live.fixMeasurementMs==location.fixAtMs)live.fixPublishedMs else now,
            cadencePublishedMs=if(live.cadencePacketMs==ble.cadenceAtMs)live.cadencePublishedMs else now,
            powerPublishedMs=if(live.powerPacketMs==ble.powerAtMs)live.powerPublishedMs else now,
            powerBatteryPercent=ble.batteryPercent("power"),heartBatteryPercent=ble.batteryPercent("hr"),
            preferPowerEstimate=inRide() && (ble.selectedAddress("power")==null || (ble.power==null && rideProfile!=null)),
            estimateGeneratedMs=generated,estimatePublishedMs=if(generated!=null && generated!=live.estimateGeneratedMs)now else live.estimatePublishedMs,
            estimateMissing=if(profile==null)"profile_missing" else powerModel.missingReason ?: location.gradeMissingReason.takeIf {powerModel.instant==null},
            heightMissing=location.heightMissingReason.takeUnless {location.hasTerrainFix},
            operationPending=writer.pending,
            recordingError=error.takeIf { c!=null },recordedSpeedKmh=location.speedKmh,speedObservedMs=location.displayObservedMs,
            speedReceivedMs=location.displayReceivedMs,speedPublishedMs=if(speedChanged)now else live.speedPublishedMs)
        notifyListeners(newReading)
    }
    private fun notifyListeners(newReading:Boolean) {
        if(newReading && appForeground && inRide() && !immediateUiPending) {
            if(uiUpdatePending)handler.removeCallbacks(notifyUi)
            uiUpdatePending=true;immediateUiPending=true;handler.post(notifyUi)
        } else if(!uiUpdatePending) {
            uiUpdatePending=true;handler.postDelayed(notifyUi,if(appForeground && inRide())80L else 250L)
        }
    }
}
