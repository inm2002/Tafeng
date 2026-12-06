package cn.roadmeter

import android.content.Context
import android.content.SharedPreferences
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import kotlinx.coroutines.*
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt

/** Start at the current odometer on recovery, so reopening a ride never replays old milestones. */
internal class DistanceAnnouncements {
    private var rideId: Long? = null
    private var lastBucket = 0
    private var configured = 0
    fun next(live: Live, interval: Int): String? {
        val bucket = if (interval in listOf(5,10)) (live.distanceM / (interval * 1000)).toInt() else 0
        if (live.rideId != rideId || interval != configured) {
            rideId=live.rideId; configured=interval; lastBucket=bucket; return null
        }
        if (rideId==null || live.state!="recording" || bucket<=lastBucket) return null
        lastBucket=bucket
        return buildString {
            append("已骑行${bucket*interval}公里。")
            live.rideAvgSpeedKmh?.let { append("平均时速${it.roundToInt()}公里。") }
            live.power3s?.let { append("功率${it}瓦。") }
            live.hr?.let { append("心率每分钟${it}次。") }
        }
    }
}

internal fun voicePreferences(p:SharedPreferences)=VoicePreferences(
    p.getString("voiceEngine",null),p.getString("voiceName",null),
    p.getFloat("voiceRate",1f),p.getFloat("voicePitch",1f)).bounded()

/** Uses the installed system engine. Automatic selection is offline; network voices require a choice. */
internal class SystemRideVoice(context: Context,private val source:String="preview") {
    private val app=context.applicationContext
    private val handler=Handler(Looper.getMainLooper())
    private val audio=app.getSystemService(AudioManager::class.java)
    private val attrs=AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focus=AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attrs).setOnAudioFocusChangeListener({ change ->
            if(change==AudioManager.AUDIOFOCUS_LOSS || change==AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) stop()
        },handler).build()
    private var tts: TextToSpeech?=null
    private val settings=app.getSharedPreferences("settings",Context.MODE_PRIVATE)
    private var initialized=false
    private var initializing=false
    private var engineGeneration=0L
    private var initTimeout:Runnable?=null
    private val pending=mutableListOf<(VoiceCatalog)->Unit>()
    private var catalog=VoiceCatalog()
    val hasLocalNavigationVoice get()="zh" in catalog.localLanguages
    private var engineVoices=emptyMap<String,Voice>()
    private var closed=false
    private val speechGate=VoiceRequestGate()
    private var utterance:String?=null
    private var playback:((VoicePlayback)->Unit)?=null
    private var feedback:((String)->Unit)?=null
    private var speechTimeout:Runnable?=null
    private var ownsFocus=false
    val isBusy:Boolean get()=playback!=null || utterance!=null
    private val telemetry=VoiceTelemetry(app)
    private var trace:VoiceTrace?=null
    private var failureReason="engine_unavailable"
    @Volatile private var firstAudioId:String?=null

    fun loadCatalog(done:(VoiceCatalog)->Unit) {
        if(closed) return
        if(initialized) { done(catalog);return }
        pending+=done
        if(initializing)return
        initializing=true
        val generation=++engineGeneration
        initTimeout=Runnable {
            if(!closed && generation==engineGeneration && initializing) {
                failureReason="timeout";finishInitialization(generation,TextToSpeech.ERROR)
            }
        }.also { handler.postDelayed(it,8000) }
        try {
            tts=TextToSpeech(app) { status -> handler.post { finishInitialization(generation,status) } }
        } catch(_:RuntimeException) { finishInitialization(generation,TextToSpeech.ERROR) }
    }

    private fun finishInitialization(generation:Long,status:Int) {
        if(closed || generation!=engineGeneration || !initializing)return
        initTimeout?.let(handler::removeCallbacks);initTimeout=null
        initializing=false
        val engine=tts
        val result=runCatching {
            check(status==TextToSpeech.SUCCESS && engine!=null)
            engineVoices=engine.voices.orEmpty().associateBy { it.name }
            val voices=sortedChineseVoices(engineVoices.values.map { v ->
                VoiceChoice(v.name,v.locale.toLanguageTag(),v.isNetworkConnectionRequired,
                    TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in v.features.orEmpty(),v.quality,v.latency)
            })
            val engineId=engine.defaultEngine.orEmpty()
            val engineLabel=engine.engines.firstOrNull { it.name==engineId }?.label ?: "系统语音引擎"
            engine.setAudioAttributes(attrs)
            engine.setOnUtteranceProgressListener(object:UtteranceProgressListener() {
                override fun onStart(id:String?) { handler.post {
                    if(id!=null && id==utterance && !closed) {trace?.stage("play_start");playback?.invoke(VoicePlayback.Speaking)}
                } }
                override fun onBeginSynthesis(id:String?,sampleRateInHz:Int,audioFormat:Int,channelCount:Int) {handler.post {
                    if(id!=null && id==utterance)trace?.stage("synthesis_start",mapOf("sampleRateHz" to sampleRateInHz,"channels" to channelCount))
                }}
                override fun onAudioAvailable(id:String?,audio:ByteArray?) {
                    if(id!=null && firstAudioId!=id) {
                        firstAudioId=id
                        handler.post {if(id==utterance)trace?.stage("first_audio")}
                    }
                }
                override fun onDone(id:String?) { complete(id,VoicePlayback.Finished) }
                override fun onStop(id:String?,interrupted:Boolean) { complete(id,VoicePlayback.Stopped) }
                @Deprecated("Legacy callback") override fun onError(id:String?) { complete(id,VoicePlayback.Failed) }
                override fun onError(id:String?,errorCode:Int) { complete(id,VoicePlayback.Failed,
                    if(errorCode==TextToSpeech.ERROR_NETWORK_TIMEOUT) "timeout" else "engine_unavailable") }
            })
            initialized=true
            VoiceCatalog(engineId,engineLabel,voices,localLanguages=engineVoices.values.filter { !it.isNetworkConnectionRequired && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty() }.map { it.locale.language }.toSet())
        }.getOrElse {
            runCatching { engine?.shutdown() };tts=null;engineVoices=emptyMap();initialized=false
            VoiceCatalog(error="语音引擎未能启动，可在系统设置中检查或重试。")
        }
        catalog=result
        val callbacks=pending.toList();pending.clear()
        callbacks.forEach { it(result) }
    }

    fun refreshCatalog(done:(VoiceCatalog)->Unit) {
        if(closed)return
        resetEngine();loadCatalog(done)
    }

    private fun applyVoice(localVoice:Voice?=null):Boolean {
        val engine=tts ?: return false
        val preferences=voicePreferences(settings)
        val selected=localVoice ?: engineVoices[catalog.selected(preferences)?.name] ?: return false
        return runCatching {
            engine.setVoice(selected)==TextToSpeech.SUCCESS &&
                engine.setSpeechRate(preferences.rate)==TextToSpeech.SUCCESS &&
                engine.setPitch(preferences.pitch)==TextToSpeech.SUCCESS
        }.getOrDefault(false)
    }

    private fun checkDefaultEngine() {
        if(initialized && runCatching { tts?.defaultEngine }.getOrNull()!=catalog.engine) resetEngine()
    }

    fun prepare(done:(Boolean)->Unit) {
        checkDefaultEngine()
        loadCatalog { done(it.error==null && applyVoice()) }
    }

    fun say(text:String,feedback:(String)->Unit={},onPlayback:(VoicePlayback)->Unit={},parentRequestId:String?=null,
            packLocale:String?=null,navigation:Boolean=false,log:DiagnosticSink=Diagnostics.get(app).voiceRequestSink()) {
        if(closed)return
        checkDefaultEngine()
        stop()
        val token=speechGate.next()
        val requestedAt=android.os.SystemClock.elapsedRealtime()
        failureReason="engine_unavailable"
        trace=telemetry.begin("system",source,text.length,voiceId=voicePreferences(settings).name,parentRequestId=parentRequestId,sink=log)
        trace?.stage(if(!initialized) "load_start" else "model_reused")
        this.feedback=feedback;playback=onPlayback
        onPlayback(VoicePlayback.Preparing)
        loadCatalog { result ->
            if(closed || !speechGate.current(token))return@loadCatalog
            if(navigation && android.os.SystemClock.elapsedRealtime()-requestedAt>4_000L) {
                finishPlayback(VoicePlayback.Stopped);return@loadCatalog
            }
            trace?.stage("load_end")
            val target=packLocale?.let(java.util.Locale::forLanguageTag)?.takeIf {it.language!="zh"}
            val localized=target?.let { VoicePackComposer.systemText(text,it.toLanguageTag()) }
            val preferred=if(navigation)voicePreferences(settings).name else null
            fun activateOffline(locale:java.util.Locale):Boolean = engineVoices.values
                .filter { it.locale.language==locale.language && !it.isNetworkConnectionRequired &&
                    TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty() }
                .sortedWith(compareByDescending<Voice> {it.name==preferred}.thenByDescending {it.locale.country==locale.country}
                    .thenByDescending {it.quality}.thenBy {it.name})
                .any {applyVoice(it)}
            val localizedReady=target!=null && localized!=null && activateOffline(target)
            val ready=localizedReady || if(navigation)activateOffline(java.util.Locale.SIMPLIFIED_CHINESE) else applyVoice()
            if(result.error!=null || !ready) {
                feedback(result.error ?: "暂无可用的中文声线，请选择已安装的声音，或在系统设置中添加。")
                finishPlayback(VoicePlayback.Failed);return@loadCatalog
            }
            if(runCatching { audio.requestAudioFocus(focus) }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
                !=AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                failureReason="audio_focus_denied"
                feedback("当前音频被占用，请稍后重试。")
                finishPlayback(VoicePlayback.Failed);return@loadCatalog
            }
            ownsFocus=true
            val id="ride-$token";utterance=id
            val spoken=when {
                localizedReady && localized!=null -> localized
                navigation -> ChineseVoiceText.forNavigation(text)
                else -> ChineseVoiceText.forSynthesis(text)
            }
            val status=runCatching { tts?.speak(spoken,TextToSpeech.QUEUE_FLUSH,null,id) }.getOrNull()
            if(status!=TextToSpeech.SUCCESS) {
                failureReason="playback_failed"
                feedback("语音引擎暂时无法播报。")
                finishPlayback(VoicePlayback.Failed)
            } else {
                feedback(if(target!=null && !localizedReady)"本次改用中文播报" else "")
                // A broken engine must not retain ducking focus or a stuck preview indefinitely.
                speechTimeout=Runnable {
                    if(utterance==id) {
                        failureReason="timeout"
                        this.feedback?.invoke("播报等待超时，请检查语音引擎或网络。")
                        runCatching { tts?.stop() };finishPlayback(VoicePlayback.Failed)
                    }
                }.also { handler.postDelayed(it,60_000) }
            }
        }
    }

    private fun complete(id:String?,state:VoicePlayback,reason:String?=null) { handler.post {
        if(id!=null && id==utterance && !closed) {
            if(reason!=null)failureReason=reason
            if(state==VoicePlayback.Failed) feedback?.invoke("这条声线暂时无法播报，请检查语音包或网络。")
            finishPlayback(state)
        }
    } }
    private fun finishPlayback(state:VoicePlayback) {
        trace?.finish(when(state) {
            VoicePlayback.Finished -> "completed"
            VoicePlayback.Stopped -> "cancelled"
            else -> "failed"
        },when(state) {VoicePlayback.Finished -> null;VoicePlayback.Stopped -> "user_stop";else -> failureReason})
        trace=null
        utterance=null;speechTimeout?.let(handler::removeCallbacks);speechTimeout=null
        abandon()
        val listener=playback;playback=null;feedback=null
        listener?.invoke(state)
    }
    private fun abandon() {
        if(ownsFocus) { ownsFocus=false;runCatching { audio.abandonAudioFocusRequest(focus) } }
    }
    fun stop() {
        speechGate.cancel();utterance=null
        runCatching { tts?.stop() }
        finishPlayback(VoicePlayback.Stopped)
    }
    /** Settings previews release the engine on background; the ride service keeps its own instance. */
    fun releaseEngine() { if(!closed) resetEngine() }
    private fun resetEngine() {
        stop();engineGeneration++
        initTimeout?.let(handler::removeCallbacks);initTimeout=null
        pending.clear();initializing=false;initialized=false
        runCatching { tts?.shutdown() };tts=null;engineVoices=emptyMap();catalog=VoiceCatalog()
    }
    fun close() {
        if(closed)return
        closed=true;resetEngine()
    }
}

/** Plays the selected system voice or an imported offline pack. */
internal class RideVoice(context:Context,private val source:String="preview") {
    private val app=context.applicationContext
    private val prefs=app.getSharedPreferences("settings",Context.MODE_PRIVATE)
    private val system=SystemRideVoice(app,source)
    private val packs=VoicePackStore(app)
    private val player=VoiceAudioPlayer(app)
    private val telemetry=VoiceTelemetry(app)
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private var job:Job?=null
    private var trace:VoiceTrace?=null
    private var callback:((VoicePlayback)->Unit)?=null
    private var pendingMilestoneVoice:Pair<String,String?>?=null
    private val selectionListener=SharedPreferences.OnSharedPreferenceChangeListener { _,key ->
        if(key=="voiceBackend" || key=="customVoiceId" || key=="voicePackId") {
            pendingMilestoneVoice?.let { if(it!=RideVoiceSelection.active(prefs))stop() }
        }
    }
    init {
        if(source=="ride")prefs.registerOnSharedPreferenceChangeListener(selectionListener)
    }
    @Volatile private var generation=0L
    @Volatile private var closed=false
    val isBusy:Boolean get()=system.isBusy || callback!=null || job?.isActive==true

    fun refreshCatalog(done:(VoiceCatalog)->Unit)=system.refreshCatalog(done)
    fun loadCatalog(done:(VoiceCatalog)->Unit)=system.loadCatalog(done)
    fun prepare(done:(Boolean)->Unit) {
        val token=generation
        val backend=RideVoiceSelection.active(prefs).first
        if(backend=="pack") {
            scope.launch {val valid=packs.selected()!=null;if(!closed && token==generation)done(valid)}
            return
        }
        system.prepare(done)
    }
    fun say(text:String,feedback:(String)->Unit={},onPlayback:(VoicePlayback)->Unit={}) {
        val (backend,id)=RideVoiceSelection.active(prefs)
        sayUsing(backend,id,text,feedback,onPlayback)
    }
    fun sayRideEvent(event: RideVoiceEvent, onPlayback: (VoicePlayback) -> Unit = {}) {
        val log = Diagnostics.get(app).voiceRequestSink()
        log.event("voice", "ride_event", mapOf("event" to event.clip))
        val (backend,id) = RideVoiceSelection.active(prefs)
        sayUsing(backend,id,event.phrase,{},onPlayback = { state ->
            log.event("voice", "ride_event_playback", mapOf("event" to event.clip, "outcome" to state.name))
            onPlayback(state)
        },log=log)
    }
    fun saySystemPreview(text:String,feedback:(String)->Unit={},onPlayback:(VoicePlayback)->Unit={}) {
        sayUsing("system",null,text,feedback,onPlayback)
    }
    /** Preview a saved pack without changing the voice selected for the next ride. */
    fun sayPack(packId:String,text:String=VOICE_PACK_PREVIEW,feedback:(String)->Unit={},onPlayback:(VoicePlayback)->Unit={}) {
        sayUsing("pack",packId,text,feedback,onPlayback,packPreview=true)
    }
    fun auditionFeature(packId:String?,text:String,navigation:Boolean,feedback:(String)->Unit,onPlayback:(VoicePlayback)->Unit) {
        sayUsing(if(packId==null) "system" else "pack",packId,text,feedback,onPlayback,
            navigation=navigation,allowFallback=true)
    }
    fun prepareNavigation() {
        if(RideVoiceSelection.active(prefs).first=="pack") system.loadCatalog {}
        prepare {}
    }
    fun sayNavigation(text:String,onPlayback:(VoicePlayback)->Unit={},feedback:(String)->Unit) {
        if(closed)return
        val (backend, id) = RideVoiceSelection.active(prefs)
        sayUsing(backend, id, text, feedback, onPlayback, navigation = true)
    }
    private fun sayUsing(backend:String,voiceId:String?,text:String,feedback:(String)->Unit,onPlayback:(VoicePlayback)->Unit,
        packPreview:Boolean=false,navigation:Boolean=false,allowFallback:Boolean=false,log:DiagnosticSink=Diagnostics.get(app).voiceRequestSink()) {
        if(closed)return
        stop()
        if(source=="ride" && !navigation)pendingMilestoneVoice=backend to voiceId
        val packText=when {
            backend!="pack" -> null
            !navigation || VoicePackComposer.supportsNavigationText(text) -> text
            !system.hasLocalNavigationVoice -> VoicePackComposer.namedTurnWithoutRoad(text)
            else -> null
        }
        if (packText==null) {
            system.say(text, feedback, onPlayback, navigation=navigation, log=log)
            return
        }
        val token=++generation;callback=onPlayback
        onPlayback(VoicePlayback.Preparing)
        job=scope.launch {
            val request=telemetry.begin(backend,source,text.length,
                "tafeng.voicepack.v1",
                voiceId,sink=log)
            trace=request
            val output=File(app.cacheDir,"voice-play-${UUID.randomUUID()}.wav")
            fun unavailable(reason:String,notice:String,locale:String?=null) {
                val riding=source=="ride" || navigation || allowFallback
                request.finish(if(riding)"fallback" else "failed",reason)
                if(token!=generation || closed)return
                trace=null;callback=null
                if(riding) {
                    system.say(text,feedback={detail ->
                        val switch="$notice，本次使用系统声音"
                        feedback(if(detail.isEmpty())switch else "$switch。$detail")
                    },onPlayback=onPlayback,parentRequestId=request.requestId,packLocale=locale,navigation=navigation,log=log)
                } else {
                    feedback(notice)
                    onPlayback(VoicePlayback.Failed)
                }
            }
            try {
                request.stage("load_start")
                val result=withTimeout(if(source=="ride") 3_000L else 15_000L) {
                    packs.render(requireNotNull(voiceId),packText,output,preview=packPreview)
                }
                ensureActive();if(token!=generation)return@launch
                request.stage("load_end",mapOf("packBytes" to result.packBytes,"clipCount" to result.clipCount))
                request.stage("first_audio",mapOf("audioDurationMs" to result.frames*1000L/VOICE_PACK_RATE,
                    "sampleRateHz" to VOICE_PACK_RATE,"audioBytes" to result.frames*2))
                if(token!=generation) {disposeOutput(output);return@launch}
                player.play(output,onStart={request.stage("play_start");onPlayback(VoicePlayback.Speaking)},onEnd={outcome ->
                    request.finish(if(outcome=="completed")"completed" else if(outcome=="cancelled")"cancelled" else "failed",
                        if(outcome=="completed")null else if(outcome=="cancelled")"user_stop" else "playback_failed")
                    if(trace===request)trace=null
                    disposeOutput(output)
                    if(token==generation) {
                        callback=null
                        if(outcome!="completed" && outcome!="cancelled")feedback(when(outcome) {
                            "audio_focus_denied" -> "当前音频被占用，请稍后试听"
                            else -> "声音未能播放，请重试"
                        })
                        onPlayback(when(outcome) {"completed"->VoicePlayback.Finished;"cancelled"->VoicePlayback.Stopped;else->VoicePlayback.Failed})
                    }
                })
            } catch(e:TimeoutCancellationException) {
                disposeOutput(output);unavailable("timeout","声音准备超时")
            } catch(e:CancellationException) {disposeOutput(output);request.finish("cancelled","user_stop");throw e}
            catch(e:Exception) {
                disposeOutput(output)
                val reason=(e as? VoicePackException)?.reason ?: "pack_invalid"
                val message=if(reason=="pack_unsupported")"语音包未覆盖这条播报" else "语音包暂时不可用"
                unavailable(reason,message,(e as? VoicePackException)?.locale)
            }
        }
    }
    private fun disposeOutput(output:File) {scope.launch(NonCancellable+Dispatchers.IO) {output.delete()}}
    fun stop() {
        pendingMilestoneVoice=null
        generation++;job?.cancel();job=null
        player.stop();system.stop()
        trace?.finish("cancelled","user_stop");trace=null
        val old=callback;callback=null;old?.invoke(VoicePlayback.Stopped)
    }
    fun releaseEngine() {stop();system.releaseEngine()}
    fun close() {if(!closed) {
        if(source=="ride")prefs.unregisterOnSharedPreferenceChangeListener(selectionListener)
        closed=true;stop();system.close();scope.cancel()
    }}
}
