package cn.roadmeter

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import java.util.Locale

class RideService : Service() {
    internal companion object { const val REFRESH_TYPES="cn.roadmeter.REFRESH_TYPES" }
    private val engine by lazy { Engine.get(this) }
    private val manager by lazy { getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager }
    private val focus by lazy { RideFocus.get(this) }
    private val lock by lazy {
        (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"RoadMeter:RideRecorder")
            .apply { setReferenceCounted(false) }
    }
    private var renewAt=0L
    private var started=false
    private var activeTypes=0
    private var lastState=""
    private var displayedAt=0L
    private var lastVoiceInterval=0
    private val announcements=DistanceAnnouncementsV2()
    private val directions=CourseAnnouncements()
    private var navSpeaking=false
    private var milestoneSpeaking=false
    private var preparedCourse:String?=null
    private var displayedGuidance:Pair<CourseState,String?>?=null
    private val settings by lazy { getSharedPreferences("settings",MODE_PRIVATE) }
    private val sensorAlerts = RideSensorAlerts()
    private var voice:RideVoice?=null
    private val takeSpeaker: () -> RideVoice? = { voice.also { voice = null } }
    private val update: ()->Unit = {
        if(started) {
            val state=engine.live.state
            focus.syncRide(isFocusRideState(state))
            val now=SystemClock.elapsedRealtime()
            val interval=readVoiceDistanceMeters(settings)
            val guidance=engine.course
            val navEnabled=guidance.spoken.value && guidance.selected.value!=null && !guidance.externalGuidance
            val courseId=guidance.selected.value?.entry?.id.takeIf {navEnabled}
            if(courseId!=null && preparedCourse!=courseId) {
                val speaker=voice ?: RideVoice(this,"ride").also {voice=it}
                speaker.prepareNavigation()
            }
            preparedCourse=courseId
            if (lastState.isNotEmpty() && (state == "recording") != (lastState == "recording")) {
                voice?.stop(); navSpeaking=false; milestoneSpeaking=false
            }
            if(navSpeaking && (!navEnabled || state!="recording")) {voice?.stop();navSpeaking=false}
            if(milestoneSpeaking && interval==0 && lastVoiceInterval!=0) {voice?.stop();milestoneSpeaking=false}
            lastVoiceInterval=interval
            val message=announcements.next(engine.live,interval,settings.getBoolean(MILESTONE_CADENCE,false),
                settings.getBoolean(MILESTONE_DURATION,false))
            val direction=directions.next(guidance.selected.value?.entry?.id,guidance.progress.value,engine.live.recordedSpeedKmh,
                state=="recording",navEnabled,rideId=engine.live.rideId,
                canSpeakConfirmation=voice?.isBusy!=true && !engine.voiceEvents.hasPendingStart(now))
            val recording = state == "recording"
            val target = if (recording && settings.getBoolean("cadenceAlertEnabled", false))
                settings.getInt("cadenceAlertLow", 70)..settings.getInt("cadenceAlertHigh", 95) else null
            val limit = settings.getInt("peripheralBatteryLimit", 20)
            val obsoleteAlert = sensorAlerts.update(engine.live.rideId, recording,
                engine.ble.selectedAddress("power"), engine.ble.batteryPercent("power"),
                engine.ble.selectedAddress("hr"), engine.ble.batteryPercent("hr"), limit,
                engine.live.cadence, engine.live.cadencePacketMs, target)
            if (obsoleteAlert) voice?.stop()
            val segment=guidance.segments.nextVoice(now,
                recording && settings.getBoolean("segmentVoiceEnabled",true) && !guidance.externalGuidance,
                direction==null && voice?.isBusy!=true)
            val event = if (engine.live.rideId != null && state in setOf("recording","paused","autoPaused") &&
                direction == null && segment == null && voice?.isBusy != true)
                engine.voiceEvents.next(now, { settings.getBoolean(it.setting, true) }, engine.ble::stillDisconnected) else null
            val alertAttempt = if (direction == null && segment == null && event == null && voice?.isBusy != true)
                sensorAlerts.next(now) else null
            if(direction!=null) {
                milestoneSpeaking=false
                val speaker=voice ?: RideVoice(this,"ride").also { voice=it }
                val progress=guidance.progress.value
                val action=VoicePackComposer.navigationAction(direction)
                engine.diagnostics.event("navigation","announcement",mapOf("state" to progress.state.name,"offRouteM" to progress.offRouteM,
                    "action" to action,"cueDistanceM" to progress.nextCueM))
                speaker.sayNavigation(direction,onPlayback={outcome->
                    engine.diagnostics.event("navigation","playback",mapOf("state" to progress.state.name,"action" to action,"outcome" to outcome.toString()))
                }) {message->guidance.voiceStatus.value=message}
                navSpeaking=true
            } else if(segment!=null) {
                milestoneSpeaking=false
                val speaker=voice ?: RideVoice(this,"ride").also { voice=it }
                navSpeaking=false
                engine.diagnostics.event("segment","announcement",mapOf("event" to segment.event.clip))
                speaker.sayNavigation(segment.event.phrase,onPlayback={state ->
                    engine.diagnostics.event("segment","playback",mapOf("event" to segment.event.clip,"outcome" to state.toString()))
                }) { guidance.voiceStatus.value=it }
            } else if(event != null) {
                val speaker=voice ?: RideVoice(this,"ride").also { voice=it }
                navSpeaking=false;milestoneSpeaking=false
                speaker.sayRideEvent(event)
            } else if(alertAttempt != null) {
                milestoneSpeaking=false
                val speaker = voice ?: RideVoice(this,"ride").also { voice=it }
                navSpeaking = false
                val alert = alertAttempt.condition.alert
                val log = engine.diagnostics.voiceRequestSink()
                log.event("voice", "sensor_alert", mapOf("event" to alert.event))
                speaker.say(alert.phrase, onPlayback = { outcome ->
                    sensorAlerts.playback(alertAttempt, outcome, SystemClock.elapsedRealtime())
                    if (outcome == VoicePlayback.Finished || outcome == VoicePlayback.Stopped || outcome == VoicePlayback.Failed)
                        log.event("voice", "sensor_alert_playback", mapOf("event" to alert.event, "outcome" to outcome.name))
                })
            } else if(message!=null && !guidance.externalGuidance) {
                val speaker=voice ?: RideVoice(this,"ride").also { voice=it }
                if(!speaker.isBusy) {navSpeaking=false;milestoneSpeaking=true;speaker.say(message)}
                else Diagnostics.get(this).event("voice","milestone_skipped_busy",mapOf("intervalMeters" to interval))
            }
            updateLock(state,now)
            val guidanceKey=guidance.progress.value.takeIf {guidance.selected.value!=null}?.let {it.state to it.nextCueId}
            if(state in setOf("recording","paused","autoPaused") &&
                (lastState!=state || guidanceKey!=displayedGuidance || direction!=null || now-displayedAt>=15000)) {
                displayedGuidance=guidanceKey
                lastState=state; displayedAt=now
                manager.notify(501,notification())
            }
        }
    }
    override fun onCreate() {
        super.onCreate()
        Diagnostics.get(this).event("service","created")
        manager.createNotificationChannel(NotificationChannel("ride","骑行记录",NotificationManager.IMPORTANCE_LOW))
        engine.addListener(update)
        engine.takeServiceSpeaker = takeSpeaker
    }
    override fun onBind(intent:Intent?): IBinder?=null
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        Diagnostics.get(this).event("service","command",mapOf("action" to intent?.action,"flags" to flags,"id" to startId))
        if(engine.live.state !in setOf("recording","paused","autoPaused")) {
            focus.syncRide(false)
            stopSelf(startId); return START_NOT_STICKY
        }
        try {
            val mask=engine.serviceTypes()
            if(mask==0) throw SecurityException("missing source")
            if(Build.VERSION.SDK_INT>=29) startForeground(501,notification(),mask)
            else startForeground(501,notification())
            activeTypes=mask
            engine.serviceTypeResult(activeTypes,true)
            started=true
            when(intent?.action) {
                "cn.roadmeter.PAUSE" -> engine.pause()
                "cn.roadmeter.RESUME" -> if(engine.live.state in setOf("paused","autoPaused")) engine.resume()
            }
            update()
        } catch(e:RuntimeException) {
            Diagnostics.get(this).event("service","error",mapOf("error" to e.toString(),"types" to activeTypes))
            if(started && intent?.action==REFRESH_TYPES) {
                // A rejected type upgrade must leave the existing sensor recording active.
                engine.serviceTypeResult(activeTypes,false)
                return START_NOT_STICKY
            }
            started=false; focus.syncRide(false); engine.serviceFailed(); stopSelf(startId)
        }
        return START_NOT_STICKY
    }
    private fun updateLock(state:String,now:Long) {
        // Keep GNSS/BLE processing at 1 Hz with the display off. Auto-pause also needs wakeups to detect motion.
        if(state=="recording" || state=="autoPaused") {
            if(!lock.isHeld || now>=renewAt) {
                lock.acquire(20*60*1000L); renewAt=now+10*60*1000L
            }
        } else if(lock.isHeld) lock.release()
    }
    private fun notification():Notification {
        val live=engine.live
        val open=PendingIntent.getActivity(this,10,Intent(this,MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val control=RidePauseAction.forState(live.state)
        val actionName=if(control==RidePauseAction.Resume) "cn.roadmeter.RESUME" else "cn.roadmeter.PAUSE"
        val action=PendingIntent.getService(this,11,Intent(this,RideService::class.java).setAction(actionName),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val title=when(live.state) {"autoPaused"->"已自动暂停，起步后继续";"paused"->"骑行已暂停";else->"正在记录骑行"}
        val duration=String.format(Locale.ROOT,"%d:%02d:%02d",live.movingSec/3600,live.movingSec/60%60,live.movingSec%60)
        val text=String.format(Locale.CHINA,"%.1f 公里 · %s",live.distanceM/1000,duration)
        return Notification.Builder(this,"ride")
            .setSmallIcon(R.drawable.ic_meter).setContentTitle(if(live.state=="recording" && engine.course.selected.value!=null)
                courseStatusText(engine.course.progress.value) else title).setContentText(text)
            .setContentIntent(open).setOnlyAlertOnce(true).setOngoing(true).setShowWhen(false)
            .addAction(Notification.Action.Builder(null,control.label,action).build())
            .build()
    }
    override fun onDestroy() {
        Diagnostics.get(this).event("service","destroyed")
        started=false; engine.removeListener(update)
        if(engine.takeServiceSpeaker === takeSpeaker) engine.takeServiceSpeaker = null
        focus.syncRide(false)
        voice?.close();voice=null
        if(lock.isHeld) lock.release()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
