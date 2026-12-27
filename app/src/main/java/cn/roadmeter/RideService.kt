package cn.roadmeter

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import java.util.Locale

internal data class RideNotificationContent(val text:String, val chronometerStartMs:Long?)

internal fun rideNotificationTitle(live:Live, progress:CourseProgress?):String {
    live.autoPauseHint?.let { return "自动暂停 · $it" }
    if(live.state=="paused")return if(live.pausedMotion)"仍在暂停 · 未记录这段骑行" else "骑行已暂停"
    return if(live.state=="recording" && progress!=null)courseStatusText(progress) else "正在记录骑行"
}

internal fun rideNotificationContent(live:Live, activeMs:Long, wallMs:Long):RideNotificationContent {
    val distance=live.recordedDistanceKm?.let { String.format(Locale.CHINA,"%.1f 公里",it) } ?: "距离未记录"
    // SystemUI ticks between updates. Rebuild its base from active time to exclude every pause.
    if(live.state=="recording") return RideNotificationContent(distance,wallMs-activeMs)
    val seconds=activeMs/1000
    val duration=String.format(Locale.ROOT,"%d:%02d:%02d",seconds/3600,seconds/60%60,seconds%60)
    return RideNotificationContent("$distance · $duration",null)
}

internal class RideNotificationRefresh {
    private var displayedAt=0L
    private var displayed:CourseProgress?=null
    private var retryAt:Long?=null

    // Match the cases where courseStatusText actually includes a distance.
    private fun CourseProgress?.visibleMeters():Double? = when {
        this==null -> null
        state==CourseState.ON_ROUTE && !matchPending && nextCueName!=null -> nextCueM
        state==CourseState.OFF_ROUTE && rejoinApproach && maneuver!=null -> nextCueM
        else -> null
    }

    private fun due(now:Long, progress:CourseProgress?, direction:Boolean):Boolean {
        retryAt?.let { return now>=it }
        val age=now-displayedAt
        if(direction || age>=15_000 || progress?.state!=displayed?.state) return true
        val meters=progress.visibleMeters()
        val previous=displayed.visibleMeters()
        if(meters==null || previous==null) return meters!=previous
        if(progress?.nextCueId!=displayed?.nextCueId || progress?.nextCueName!=displayed?.nextCueName) return true
        return age>=2_000 && meters<=250 && kotlin.math.abs(meters-previous)>=5
    }

    // Retry on an engine tick even while paused. A new pause/resume action takes precedence.
    fun update(now:Long, stateChanged:Boolean, progress:CourseProgress?, direction:Boolean,
               post:()->Unit):RuntimeException? {
        if(!stateChanged && !due(now,progress,direction)) return null
        try {
            post()
        } catch (e:RuntimeException) {
            retryAt=now+2_000
            return e
        }
        retryAt=null
        displayed=progress
        displayedAt=now
        return null
    }
}

internal object RideNotificationCommand {
    const val PAUSE = "cn.roadmeter.PAUSE"
    const val RESUME = "cn.roadmeter.RESUME"

    fun isControl(action:String?) = action == PAUSE || action == RESUME

    // A control on a running service must work even when GPS has temporarily been switched off.
    fun needsPromotion(started:Boolean, action:String?) = !started || !isControl(action)

    // Intent extras alone are ignored when PendingIntent identities are compared.
    fun target(live:Live) = live.rideId?.let { "roadmeter://ride/$it/${live.startMs}" }

    fun resolve(action:String?, data:String?, live:Live):RidePauseAction? {
        if(data == null || data != target(live)) return null
        return when {
            action == PAUSE && live.state == "recording" -> RidePauseAction.Pause
            action == PAUSE && live.state == "autoPaused" -> RidePauseAction.KeepPaused
            action == RESUME && live.state == "paused" -> RidePauseAction.Resume
            else -> null
        }
    }
}

class RideService : Service() {
    internal companion object { const val REFRESH_TYPES="cn.roadmeter.REFRESH_TYPES" }
    private val engine by lazy { Engine.get(this) }
    private val blockedByRepair by lazy { BackupTransfers.needsRepair(this) }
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
    private var lastPauseHint:String?=null
    private val notificationRefresh=RideNotificationRefresh()
    private var lastVoiceInterval=0
    private val announcements=DistanceAnnouncements()
    private val directions=CourseAnnouncements()
    private var navSpeaking=false
    private var milestoneSpeaking=false
    private var preparedCourse:String?=null
    private val settings by lazy { getSharedPreferences("settings",MODE_PRIVATE) }
    private val sensorAlerts = RideSensorAlerts()
    private val riderNotices = RiderNotices()
    private var speakingNotice: RiderNotice? = null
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
            val currentProgress=guidance.progress.value
            val direction=directions.next(guidance.selected.value?.entry?.id,currentProgress,engine.live.recordedSpeedKmh,
                state=="recording",navEnabled,rideId=engine.live.rideId,
                canSpeakConfirmation=voice?.isBusy!=true && !engine.voiceEvents.hasPendingStart(now),
                // Recorded packs lack a "then" clip. Retain their primary cue and visual preview.
                allowLinkedTurn=currentProgress.followingTurn!=null && engine.live.navigationFixReady &&
                    RideVoiceSelection.active(settings).first=="system")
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
            val previousNotice = engine.riderNotice.value
            val selected = guidance.selected.value
            val notice = riderNotices.update(engine.live,selected?.key,currentProgress,
                guidance.nextStop.notice.value,now,direction!=null || segment!=null || guidance.externalGuidance ||
                    guidance.segments.notices.value.any { it.fresh(now) },
                guidance.terrain.value?.forCourse(selected?.course), selected?.navigator?.matchedSegment)
            engine.riderNotice.value = notice
            if (notice?.type==RiderNoticeType.Stop) guidance.nextStop.markDelivered(now)
            if (speakingNotice != null && (speakingNotice != notice || !recording && state!="paused" ||
                speakingNotice?.type==RiderNoticeType.Stop && !navEnabled || !enabledForNotice(speakingNotice))) {
                voice?.stop()
                speakingNotice=null
            }
            val riderSpeech = if (direction==null && segment==null && event==null && alertAttempt==null &&
                voice?.isBusy!=true && !guidance.externalGuidance) {
                riderNotices.takeVoice(notice,engine.live.rideId,settings.getBoolean(rideEventVoiceKey,true),navEnabled) {
                    guidance.nextStop.takeVoice(now)
                }
            } else null
            if(direction!=null) {
                speakingNotice=null
                milestoneSpeaking=false
                val speaker=voice ?: RideVoice(this,"ride").also { voice=it }
                val progress=guidance.progress.value
                val action=VoicePackComposer.navigationAction(direction)
                engine.diagnostics.event("navigation","announcement",mapOf("state" to progress.state.name,"offRouteM" to progress.offRouteM,
                    "action" to action,"cueDistanceM" to progress.nextCueM))
                speaker.sayNavigation(direction,onPlayback={outcome->
                    engine.diagnostics.event("navigation","playback",mapOf("state" to progress.state.name,"action" to action,"outcome" to outcome.toString()))
                }) { guidance.voiceStatus.value=it }
                navSpeaking=true
            } else if(segment!=null) {
                milestoneSpeaking=false
                val speaker=voice ?: RideVoice(this,"ride").also { voice=it }
                navSpeaking=false
                engine.diagnostics.event("segment","announcement",mapOf("event" to segment.event.clip))
                speaker.sayNavigation(segment.event.phrase,onPlayback={outcome ->
                    engine.diagnostics.event("segment","playback",mapOf("event" to segment.event.clip,"outcome" to outcome.toString()))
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
            } else if(riderSpeech!=null) {
                val speaker=voice ?: RideVoice(this,"ride").also {voice=it}
                navSpeaking=false
                milestoneSpeaking=false
                speakingNotice=notice
                speaker.say(riderSpeech,onPlayback={ outcome ->
                    if(outcome in setOf(VoicePlayback.Stopped,VoicePlayback.Failed,VoicePlayback.Finished) &&
                        speakingNotice==notice) speakingNotice=null
                })
            } else if(message!=null && !guidance.externalGuidance) {
                val speaker=voice ?: RideVoice(this,"ride").also { voice=it }
                if(!speaker.isBusy) {navSpeaking=false;milestoneSpeaking=true;speaker.say(message)}
                else Diagnostics.get(this).event("voice","milestone_skipped_busy",mapOf("intervalMeters" to interval))
            }
            updateLock(state,now)
            if(state in setOf("recording","paused","autoPaused")) {
                val progress=guidance.progress.value.takeIf {recording && guidance.selected.value!=null}
                val pauseHint=engine.live.autoPauseHint
                val changed=lastState!=state || lastPauseHint!=pauseHint ||
                    notice?.notificationTitle!=previousNotice?.notificationTitle
                lastState=state
                lastPauseHint=pauseHint
                notificationRefresh.update(now,changed,progress,direction!=null) {
                    manager.notify(501,notification())
                }?.let { failure ->
                    engine.diagnostics.event("service","notification_update_failed",mapOf("type" to failure.javaClass.simpleName))
                }
            }
        }
    }
    private fun enabledForNotice(notice:RiderNotice?) =
        notice?.type==RiderNoticeType.Stop || settings.getBoolean(rideEventVoiceKey,true)

    override fun onCreate() {
        super.onCreate()
        if(blockedByRepair)return
        Diagnostics.get(this).event("service","created")
        manager.createNotificationChannel(NotificationChannel("ride","骑行记录",NotificationManager.IMPORTANCE_LOW))
        engine.addListener(update)
        engine.takeServiceSpeaker = takeSpeaker
    }
    override fun onBind(intent:Intent?): IBinder?=null
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        if(blockedByRepair) { stopSelf(startId);return START_NOT_STICKY }
        Diagnostics.get(this).event("service","command",mapOf("action" to intent?.action,"flags" to flags,"id" to startId))
        if(engine.live.state !in setOf("recording","paused","autoPaused")) {
            focus.syncRide(false)
            stopSelf(startId); return START_NOT_STICKY
        }
        try {
            val action=intent?.action
            if(RideNotificationCommand.needsPromotion(started,action)) {
                val mask=engine.serviceTypes()
                if(!engine.canStartService(mask)) throw SecurityException("missing source")
                if(Build.VERSION.SDK_INT>=29) startForeground(501,notification(),mask)
                else startForeground(501,notification())
                activeTypes=mask
                engine.serviceTypeResult(activeTypes,true)
                started=true
            }
            if(RideNotificationCommand.isControl(action)) {
                when(RideNotificationCommand.resolve(action,intent?.dataString,engine.live)) {
                    RidePauseAction.Pause, RidePauseAction.KeepPaused -> engine.pause()
                    RidePauseAction.Resume -> engine.resume()
                    null -> lastState="" // Replace an obsolete or unscoped control without changing the ride.
                }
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
        val actionName=if(control==RidePauseAction.Resume) RideNotificationCommand.RESUME else RideNotificationCommand.PAUSE
        val controlIntent=Intent(this,RideService::class.java).setAction(actionName)
        RideNotificationCommand.target(live)?.let { controlIntent.data=Uri.parse(it) }
        val action=PendingIntent.getService(this,11,controlIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val title=engine.riderNotice.value?.takeIf {live.state=="recording"}?.notificationTitle ?:
            rideNotificationTitle(live,engine.course.progress.value.takeIf { engine.course.selected.value!=null })
        val content=rideNotificationContent(live,engine.displayActiveMs(SystemClock.elapsedRealtime()),System.currentTimeMillis())
        return Notification.Builder(this,"ride")
            .setSmallIcon(R.drawable.ic_meter).setContentTitle(title).setContentText(content.text)
            .setContentIntent(open).setOnlyAlertOnce(true).setOngoing(true)
            .setShowWhen(content.chronometerStartMs!=null)
            .apply { content.chronometerStartMs?.let { setWhen(it).setUsesChronometer(true) } }
            .addAction(Notification.Action.Builder(null,control.label,action).build())
            .build()
    }
    override fun onDestroy() {
        if(blockedByRepair) { super.onDestroy();return }
        Diagnostics.get(this).event("service","destroyed")
        started=false; engine.removeListener(update)
        engine.riderNotice.value=null
        if(engine.takeServiceSpeaker === takeSpeaker) engine.takeServiceSpeaker = null
        focus.syncRide(false)
        voice?.close();voice=null
        if(lock.isHeld) lock.release()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
