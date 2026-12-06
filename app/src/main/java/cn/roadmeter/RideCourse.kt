package cn.roadmeter

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class ChosenCourse(val entry:CourseEntry,val course:BikeCourse,val navigator:CourseNavigator) {
    val diagnosticRevision by lazy { segmentReviewKey(entry,course) }
}

/** One selection for the current outing. Loading and spatial-index construction stay off the recorder thread. */
internal class RideCourse(private val context:Context, recoveredRideId:Long?, private val store:Store) {
    val segments=RideSegments(context.applicationContext,store,recoveredRideId)
    val library=CourseLibrary(context.applicationContext)
    private val diagnostics=Diagnostics.get(context.applicationContext)
    private val prefs=context.getSharedPreferences("course-navigation",Context.MODE_PRIVATE)
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private var revision=0
    private var loader:Job?=null
    private val selectionWrites=Mutex()
    private val selectedValue=MutableStateFlow<ChosenCourse?>(null)
    private val progressValue=MutableStateFlow(CourseProgress())
    private val turnPrompts=TurnPromptTracker()
    private val turnValue=MutableStateFlow<TurnPrompt?>(null)
    val turnPrompt=turnValue.asStateFlow()
    val selected=selectedValue.asStateFlow()
    val progress=progressValue.asStateFlow()
    val spoken=MutableStateFlow(prefs.getBoolean("spoken",true))
    val voiceStatus=MutableStateFlow("")
    var externalGuidance=false
        set(value) {
            if(field==value)return
            field=value
            if(diagnostics.enabled)routeEvent("external_guidance",mapOf("enabled" to value))
        }
    private var lastFixMs=0L
    private var rideId=recoveredRideId
    private var rideStart=recoveredRideId?.let(store::ride)?.startMs
    private fun routeEvent(action:String,fields:Map<String,Any?>,chosen:ChosenCourse?=selectedValue.value) {
        val id=rideId ?: return
        val start=rideStart ?: return
        if(diagnostics.enabled && chosen!=null)diagnostics.eventForRide(id,"navigation",action,
            mapOf("reference" to chosen.entry.id,"revision" to chosen.diagnosticRevision)+fields,start)
    }
    private fun captureSelection(action:String) {
        val chosen=selectedValue.value ?: return
        val id=rideId ?: return
        val start=rideStart ?: return
        routeEvent(action,mapOf("courseLengthM" to chosen.entry.distanceM,"blocks" to chosen.course.segments.size,
            "cueCount" to chosen.course.cues.size,"state" to progressValue.value.state.name,"spoken" to spoken.value))
        val reference=chosen.entry.id
        val version=chosen.diagnosticRevision
        RouteDiagnosticGeometry.capture(context.filesDir,id,start,"route",reference,version,chosen.course) { reason->
            diagnostics.eventForRide(id,"navigation","geometry_unavailable",mapOf("reference" to reference,
                "revision" to version,"reason" to reason),start)
        }
    }
    fun debugModeChanged(enabled:Boolean) {
        segments.debugModeChanged(enabled)
        if(enabled)captureSelection("active_at_enable")
    }
    init {
        val previous=prefs.getLong("rideId",-1)
        val id=prefs.getString("course",null)
        if (id != null && recoveredRideId != null && previous == recoveredRideId) {
            val token=revision
            loader=scope.launch { selectionWrites.withLock {
                val restored=withContext(Dispatchers.IO) { runCatching {
                    library.get(id)?.let { entry->library.loadForNavigation(context,id)?.let {
                        ChosenCourse(entry.copy(distanceM=it.distanceM),it,CourseNavigator(it))
                    } }
                }.getOrNull() }
                if(token==revision) {if(restored==null)clear() else { selectedValue.value=restored;captureSelection("route_restored") }}
            } }
        } else if (id != null || previous >= 0) finish()
    }
    suspend fun select(entry:CourseEntry,course:BikeCourse) {
        val token=++revision
        loader?.cancel()
        val navigator=withContext(Dispatchers.Default) { CourseNavigator(course) }
        selectionWrites.withLock {
            val current = withContext(Dispatchers.IO) { library.get(entry.id) }
                ?: throw java.io.IOException("这条路书已移除。")
            if(token!=revision)return
            turnPrompts.reset();turnValue.value=null
            lastFixMs=0;progressValue.value=CourseProgress()
            selectedValue.value=ChosenCourse(current.copy(distanceM=course.distanceM),course.copy(name=current.name),navigator)
            prefs.edit().putString("course",entry.id).apply()
            captureSelection("route_selected")
        }
    }
    suspend fun updateDetails(id:String,name:String,category:String):CourseEntry = selectionWrites.withLock {
        withContext(NonCancellable + Dispatchers.Main.immediate) {
            val entry=withContext(Dispatchers.IO){library.updateDetails(id,name,category)}
            selectedValue.value?.takeIf {it.entry.id==id}?.let { active ->
                selectedValue.value=ChosenCourse(entry.copy(distanceM=active.course.distanceM),active.course.copy(name=entry.name),active.navigator)
            }
            entry
        }
    }
    fun bindRide(id:Long,startMs:Long?=null) {
        rideId=id;rideStart=startMs ?: store.ride(id)?.startMs
        turnPrompts.reset();selectedValue.value?.navigator?.reset();prefs.edit().putLong("rideId",id).apply()
        resume();captureSelection("route_bound")
    }
    fun resume() {
        turnValue.value=null
        lastFixMs=0
        val navigator=selectedValue.value?.navigator
        navigator?.resume()
        progressValue.value=navigator?.progress ?: CourseProgress()
    }
    fun clear() {
        if(diagnostics.enabled)routeEvent("route_cleared",mapOf("lastState" to progressValue.value.state.name))
        revision++;loader?.cancel();lastFixMs=0
        turnPrompts.reset();turnValue.value=null
        voiceStatus.value=""
        externalGuidance=false
        selectedValue.value=null;progressValue.value=CourseProgress()
        prefs.edit().remove("course").apply()
    }
    fun finish() {clear();rideId=null;rideStart=null;prefs.edit().remove("rideId").apply()}
    fun setSpoken(value:Boolean) {
        spoken.value=value;prefs.edit().putBoolean("spoken",value).apply()
        if(diagnostics.enabled)routeEvent("voice_setting",mapOf("enabled" to value))
    }
    fun tick(lat:Double?,lon:Double?,accuracy:Double?,fixMs:Long,now:Long,speedKmh:Double?) {
        val navigator=selectedValue.value?.navigator ?: return
        if(lat==null || lon==null || accuracy==null || now-fixMs !in 0..5_000L) {
            if(progressValue.value.state!=CourseState.ARRIVED && lastFixMs!=0L && now-lastFixMs>5_000L) {
                val fields=mapOf("previous" to progressValue.value.state.name,"ageMs" to now-lastFixMs)
                if(diagnostics.enabled && rideId!=null && rideStart!=null)routeEvent("fix_lost",fields+("lastFixElapsedMs" to lastFixMs))
                else diagnostics.event("navigation","fix_lost",fields)
                resume()
            }
        } else if(fixMs>lastFixMs) {
            lastFixMs=fixMs
            val progress=navigator.update(lat,lon,accuracy,fixMs)
            val previous=progressValue.value
            if(previous.state!=progress.state || previous.confirmingRejoin!=progress.confirmingRejoin ||
                previous.rejoinApproach!=progress.rejoinApproach) {
                val fields=mapOf("previous" to previous.state.name,"state" to progress.state.name,
                    "accuracyM" to accuracy,"fixAgeMs" to now-fixMs,"offRouteM" to progress.offRouteM,
                    "confirmingRejoin" to progress.confirmingRejoin,"rejoinApproach" to progress.rejoinApproach)
                if(diagnostics.enabled && rideId!=null && rideStart!=null)routeEvent("route_status",fields+
                    mapOf("fixElapsedMs" to fixMs,"remainingM" to progress.remainingM,"cueId" to progress.nextCueId,
                        "cueDistanceM" to progress.nextCueM,"deviationFixMs" to progress.deviationFixMs))
                else diagnostics.event("navigation","route_status",fields)
            }
            progressValue.value=progress
            val next=turnPrompts.next(progress,speedKmh,now)
            if(next!=null && diagnostics.enabled)routeEvent("turn_prompt",mapOf("stage" to next.stage.name,
                "maneuver" to next.turn.name,"cueId" to next.cueId,"cueDistanceM" to progress.nextCueM,
                "speedKmh" to speedKmh,"fixElapsedMs" to fixMs,"displayUntilElapsedMs" to next.untilMs))
            val active=turnValue.value
            if(next!=null || active?.isCurrent(progress,now)!=true) turnValue.value=next
        }
    }
}

internal enum class TurnStage(val durationMs: Long) {
    ADVANCE(3000), APPROACH(3000), IMMINENT(3500);

    companion object {
        fun nearMeters(speedKmh: Double?): Double =
            ((speedKmh?.takeIf { it.isFinite() } ?: 15.0) / 3.6 * 2.5).coerceIn(10.0, 24.0)

        fun at(meters: Double, speedKmh: Double?): TurnStage? = when {
            !meters.isFinite() || meters<0 -> null
            meters<=nearMeters(speedKmh) -> IMMINENT
            meters<=50 -> APPROACH
            meters<=100 -> ADVANCE
            else -> null
        }
    }
}

internal val CourseProgress.hasTurnGuidance get() =
    state==CourseState.ON_ROUTE || (state==CourseState.OFF_ROUTE && rejoinApproach)

internal data class TurnPrompt(val cueId: String, val turn: CourseTurn, val label: String,
                               val stage: TurnStage, val untilMs: Long, val detail:String?=null) {
    fun isCurrent(progress: CourseProgress, now: Long) =
        progress.hasTurnGuidance && progress.nextCueId==cueId && progress.maneuver?.turn==turn && now<untilMs
}

internal class TurnPromptTracker {
    private val reached=mutableMapOf<String,TurnStage>()
    private val rejoinCues=mutableSetOf<String>()
    fun endDeviation() = rejoinCues.clear()
    fun reset() {reached.clear();endDeviation()}
    fun next(progress: CourseProgress, speedKmh: Double?, now: Long): TurnPrompt? {
        if(progress.state==CourseState.ON_ROUTE)endDeviation()
        if(!progress.hasTurnGuidance) return null
        val id=progress.nextCueId ?: return null
        val maneuver=progress.maneuver ?: return null
        if(maneuver.turn==CourseTurn.STRAIGHT)return null
        val stage=if(progress.rejoinApproach) {
            if(!rejoinCues.add(id))return null
            TurnStage.IMMINENT
        } else {
            val next=TurnStage.at(progress.nextCueM ?: return null,speedKmh) ?: return null
            if(reached[id]?.let { it>=next }==true) return null
            reached[id]=next
            next
        }
        return TurnPrompt(id,maneuver.turn,maneuver.label,stage,now+stage.durationMs,
            maneuver.detail ?: progress.landmark)
    }
}

internal fun advanceCueMeters(speedKmh: Double?): Double =
    ((speedKmh?.takeIf { it.isFinite() } ?: 15.0) / 3.6 * 15).coerceIn(55.0, 210.0)

internal class CourseAnnouncements {
    private val turns=TurnPromptTracker()
    private val spokenStraights=mutableSetOf<String>()
    private var key:String?=null
    private var ride:Long?=null
    private var reachedDestination=false
    private var firstDeviation=0.0
    private var furtherSince:Long?=null
    private var repeated=false
    private var offRoute=false
    private var entered=false
    private var pendingRejoin=false
    private var confirmationPlaying=false
    private var cue:String?=null
    private var stage=0
    @JvmOverloads
    fun next(selection:String?,progress:CourseProgress,speedKmh:Double?,recording:Boolean,enabled:Boolean,
             rideId:Long?=null,canSpeakConfirmation:Boolean=true):String? {
        if(key!=selection || ride!=rideId) {
            turns.reset();key=selection;ride=rideId;offRoute=false;cue=null;stage=0
            entered=false;spokenStraights.clear()
            pendingRejoin=false;confirmationPlaying=false
            reachedDestination=false
        }
        val state=progress.state
        if(state!=CourseState.ON_ROUTE || !recording || !enabled) {
            pendingRejoin=false;confirmationPlaying=false
        }
        // ARRIVED stays on the dashboard after the rider sets off again. Consume the transition
        // while muted as well so enabling sound later does not announce an old destination.
        if(selection!=null && state==CourseState.ARRIVED) {
            offRoute=false
            val announce=recording && enabled && !reachedDestination
            reachedDestination=true
            return if(announce) "已到达终点。" else null
        }
        if(selection==null || !recording || !enabled) {
            furtherSince=null
            if(!enabled) {
                offRoute=false
                if(recording && state==CourseState.ON_ROUTE)entered=true
            }
            return null
        }
        if(state==CourseState.WAITING) {furtherSince=null;return null}
        if(state==CourseState.JOINING)return null
        if(state==CourseState.OFF_ROUTE) {
            val distance=progress.offRouteM ?: 0.0
            if(progress.rejoinApproach) {
                if(!offRoute) {offRoute=true;firstDeviation=distance;repeated=false}
                furtherSince=null
                return turns.next(progress,speedKmh,0)?.let { "${progress.maneuver!!.spoken}。" }
            }
            if(offRoute) {
                val fix=progress.deviationFixMs
                if(repeated || distance<firstDeviation+100 || fix==null) {furtherSince=null;return null}
                val since=furtherSince
                if(since==null || fix-since !in 0..5_000L) {furtherSince=fix;return null}
                if(fix-since<1_500L)return null
                repeated=true;return "请返回原路线。"
            }
            offRoute=true;firstDeviation=distance;repeated=false;furtherSince=null
            return "已偏离路线。"
        }
        if(offRoute) {
            offRoute=false;entered=true;turns.endDeviation()
            pendingRejoin=progress.rejoinedUntilMs>0
        }
        val imminent=progress.maneuver!=null && progress.nextCueM?.let { TurnStage.at(it,speedKmh) }==TurnStage.IMMINENT
        if(progress.rejoinedUntilMs==0L)pendingRejoin=false
        if(pendingRejoin) {
            if(imminent)cueSpeech(progress,speedKmh)?.let {pendingRejoin=false;return it}
            if(!canSpeakConfirmation)return null
            pendingRejoin=false;confirmationPlaying=true
            return "已回到原路线。"
        }
        if(confirmationPlaying && !canSpeakConfirmation && !imminent)return null
        confirmationPlaying=false
        val instruction=cueSpeech(progress,speedKmh)
        if(instruction!=null) {
            entered=true
            return instruction
        }
        if(entered || !canSpeakConfirmation)return null
        // A fast approach may leave too little time to speak even the distance to the junction.
        if(progress.maneuver!=null && progress.nextCueM?.let { TurnStage.at(it,speedKmh) }!=null)return null
        entered=true;confirmationPlaying=true
        return "已进入路线。"
    }
    private fun cueSpeech(progress:CourseProgress,speedKmh:Double?):String? {
        val name=progress.nextCueName?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val distance=progress.nextCueM ?: return null
        val id=progress.nextCueId ?: return null
        if(id!=cue) {cue=id;stage=0}
        val metersPerSecond=(speedKmh?.takeIf {it.isFinite()} ?: 15.0).coerceIn(0.0,75.0)/3.6
        val near=(metersPerSecond*4).coerceIn(15.0,45.0)
        val ahead=advanceCueMeters(speedKmh)
        val action=progress.maneuver?.spoken ?: name.take(40).trimEnd('。','！')
        // Only an explicit junction can have this instruction. Keep it in the compact banner
        // and say it once, even when the cyclist waits at the junction.
        if(progress.maneuver?.turn==CourseTurn.STRAIGHT) {
            if(distance>ahead || !spokenStraights.add(id))return null
            if(distance<=near)return "$action。"
            val rounded=(kotlin.math.round(distance/10.0).toInt()*10).coerceAtLeast(10)
            return "前方${rounded}米，${action}。"
        }
        if(progress.maneuver!=null) {
            val turn=turns.next(progress,speedKmh,0L) ?: return null
            if(turn.stage==TurnStage.IMMINENT) return "$action。"
            // At high speed a distance sentence could run into the final instruction.
            if(turn.stage==TurnStage.APPROACH && distance-TurnStage.nearMeters(speedKmh)<metersPerSecond*3) return null
            val rounded=(kotlin.math.round(distance/10.0).toInt()*10).coerceAtLeast(10)
            return "前方${rounded}米，${action}。"
        }
        if(distance<=near && stage<2) {stage=2;return "前方，$action。"}
        if(distance<=ahead && stage==0) {
            stage=1
            val rounded=(kotlin.math.round(distance/10.0).toInt()*10).coerceAtLeast(10)
            return "前方${rounded}米，${action}。"
        }
        return null
    }
}
