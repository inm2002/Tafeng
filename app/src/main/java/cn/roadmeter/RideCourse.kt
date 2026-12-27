package cn.roadmeter

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// BikeCourse owns the lazy distance and elevation caches for the whole track.
private fun BikeCourse.withTitle(title: String) = if (name == title) this else copy(name = title)

internal class ChosenCourse(val entry:CourseEntry,val course:BikeCourse,val navigator:CourseNavigator,
                            private val source:TemporaryRoute?=null) {
    val key get()=source?.key ?: entry.id
    val recorded get()=source as? RecordedRoute
    val returning get()=source as? ReturnRoute
    val diagnosticRevision by lazy { segmentReviewKey(entry,course) }
    fun withDetails(details:CourseEntry) =
        ChosenCourse(details.copy(distanceM=entry.distanceM),course.withTitle(details.name),navigator,source)
}

/** A route and a personal segment can have the same content ID in separate libraries. */
internal class CourseSelection(private val riding: Boolean, private val route: String?,
                               pendingChallenge: String?, activeChallenge: String?) {
    val target = if (riding) activeChallenge else pendingChallenge
    fun canRemove(id: String, segment: Boolean) = !riding || id != (if (segment) target else route)
}

/** One selection for the current outing. Loading and spatial-index construction stay off the recorder thread. */
internal class RideCourse(private val context:Context, recoveredRideId:Long?, private val store:Store) {
    val segments=RideSegments(context.applicationContext,store,recoveredRideId)
    val library=CourseLibrary(context.applicationContext)
    val routeCompletions = RouteCompletionIndex()
    private val diagnostics=Diagnostics.get(context.applicationContext)
    private val prefs=context.getSharedPreferences("course-navigation",Context.MODE_PRIVATE)
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private var revision=0
    private var loader:Job?=null
    private val selectionWrites=Mutex()
    private var removing:Pair<String,Boolean>?=null
    val removingSelection:Boolean get()=removing?.let { (id,segment) ->
        if(segment) segments.pendingChallenge==id else selectedValue.value?.entry?.id==id
    } ?: false
    private val selectedValue=MutableStateFlow<ChosenCourse?>(null)
    private val progressValue=MutableStateFlow(CourseProgress())
    private val turnPrompts=TurnPromptTracker()
    private val turnValue=MutableStateFlow<TurnPrompt?>(null)
    val turnPrompt=turnValue.asStateFlow()
    val selected=selectedValue.asStateFlow()
    val terrain=scope.rideTerrain(selected,TerrainElevationStore(context.applicationContext))
    val progress=progressValue.asStateFlow()
    val spoken=MutableStateFlow(prefs.getBoolean("spoken",true))
    val voiceStatus=MutableStateFlow("")
    var externalGuidance=false
        set(value) {
            if(field==value)return
            field=value
            if(value) nextStop.interrupt()
            if(diagnostics.enabled)routeEvent("external_guidance",mapOf("enabled" to value))
        }
    private var lastFixMs=0L
    private var rideId=recoveredRideId
    private var rideStart=recoveredRideId?.let(store::ride)?.startMs
    val nextStop = NextStopTracker { stop -> prefs.writeNextStop(rideId, stop) }

    /** A preview can stage a plan. During a ride only the currently followed course may arm it. */
    fun planStop(stop: NextStop, course: BikeCourse): Boolean {
        if (!stop.validFor(stop.routeKey, course) || stop.atM < NEXT_STOP_MIN_AHEAD_M) return false
        if (rideId != null) {
            val active = selectedValue.value ?: return false
            if (!stop.validFor(active.key, active.course)) return false
            val progress = progressValue.value
            if (progress.state == CourseState.ARRIVED ||
                progress.remainingM?.let { stop.atM - (stop.lengthM - it) < NEXT_STOP_MIN_AHEAD_M } == true) return false
        }
        nextStop.select(stop)
        return true
    }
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
    private fun restore(key:String,recoveredId:Long):ChosenCourse? {
        ReturnRoute.parse(key)?.let { return if(it.id==recoveredId) loadReturn(recoveredId,it) else null }
        val source=RecordedRoute.parse(key)
        if(source!=null) return source.resolve(store::ride) { ride ->
            derivedRecordedCourse(context,ride.recordedRouteTitle(),historyObservations(store.samples(ride.id)),
                replayPauses(ride,store.events(ride.id)))
        }
        val entry=library.get(key) ?: return null
        val course=library.loadForNavigation(context,key) ?: return null
        return ChosenCourse(entry.copy(distanceM=course.distanceM),course,CourseNavigator(course))
    }
    init {
        val previous=prefs.getLong("rideId",-1)
        val id=prefs.getString("course",null)
        if (id != null && recoveredRideId != null && previous == recoveredRideId) {
            val token=revision
            loader=scope.launch { selectionWrites.withLock {
                val restored=withContext(Dispatchers.IO) { runCatching { restore(id,recoveredRideId) }.getOrNull() }
                if(token==revision) {
                    if(restored==null || restored.returning?.belongsTo(rideId,rideStart)==false) clear()
                    else {
                        selectedValue.value=restored
                        nextStop.select(prefs.recoveredNextStop(recoveredRideId,restored))
                        captureSelection("route_restored")
                    }
                }
            } }
        } else if (recoveredRideId != null) {
            // A free ride still owns its recording. Keep the binding for a return
            // route or a course selected after resuming, even on the first launch.
            if (id != null || previous != recoveredRideId) {
                prefs.edit().remove("course").putLong("rideId", recoveredRideId).apply()
            }
            prefs.writeNextStop(recoveredRideId, null)
        } else if (id != null || previous >= 0) finish()
    }
    private fun applySelection(chosen:ChosenCourse) {
        nextStop.bind(chosen.key,chosen.course)
        turnPrompts.reset();turnValue.value=null
        lastFixMs=0;progressValue.value=CourseProgress()
        selectedValue.value=chosen
        prefs.edit().putString("course",chosen.key).apply()
        captureSelection("route_selected")
    }
    suspend fun select(entry:CourseEntry,course:BikeCourse) {
        val token=++revision
        loader?.cancel()
        val navigator=withContext(Dispatchers.Default) { CourseNavigator(course) }
        selectionWrites.withLock {
            val chosen = withContext(Dispatchers.IO) {
                val current = library.get(entry.id) ?: throw java.io.IOException("这条路书已移除。")
                val selected = course.withTitle(current.name)
                ChosenCourse(current.copy(distanceM = selected.distanceM), selected, navigator)
            }
            if(token!=revision)return
            applySelection(chosen)
        }
    }
    suspend fun selectRecorded(source:RecordedRoute,prepared:Lazy<BikeCourse>,stillHere:()->Boolean):Boolean {
        val token=revision
        fun valid()=token==revision && rideId==null && removing==null && stillHere()
        if(!valid())return false
        val chosen=withContext(Dispatchers.IO) {
            source.resolve(store::ride) { prepared.value }
        }
        return selectionWrites.withLock {
            if(!valid())return@withLock false
            if(chosen==null)throw java.io.IOException("这次骑行已无法提供路线。")
            revision++
            applySelection(chosen)
            true
        }
    }
    private fun loadReturn(id:Long,source:ReturnRoute?=null):ChosenCourse? {
        val ride=store.ride(id) ?: return null
        val samples=store.samples(id)
        val route=source ?: ReturnRoute.capture(ride,samples) ?: return null
        return route.resolve(ride,samples,store.events(id),localPauseRoadLookup(context))
    }
    suspend fun prepareReturn(id:Long):ChosenCourse? = withContext(Dispatchers.IO) { loadReturn(id) }
    suspend fun selectReturn(chosen:ChosenCourse,previous:ChosenCourse?):Boolean = selectionWrites.withLock {
        val source=chosen.returning ?: return@withLock false
        if(!source.belongsTo(rideId,rideStart) || selectedValue.value!==previous || removing!=null)
            return@withLock false
        revision++
        loader?.cancel()
        externalGuidance=false
        voiceStatus.value=""
        applySelection(chosen)
        true
    }
    fun recordedRideChanged(ride:Ride,removed:Boolean=false) {
        val source=RecordedRoute.from(ride) ?: return
        val current=selectedValue.value?.takeIf { it.recorded==source } ?: return
        if(removed)clear()
        else selectedValue.value=current.withDetails(current.entry.copy(name=ride.recordedRouteTitle()))
    }
    suspend fun updateDetails(id:String,name:String,category:String):CourseEntry = selectionWrites.withLock {
        withContext(NonCancellable + Dispatchers.Main.immediate) {
            val entry=withContext(Dispatchers.IO){library.updateDetails(id,name,category)}
            selectedValue.value?.takeIf {it.entry.id==id}?.let { active ->
                selectedValue.value=active.withDetails(entry)
            }
            entry
        }
    }
    suspend fun removeEntry(id: String, segment: Boolean): Boolean = selectionWrites.withLock {
        // After the rider confirms removal, finish clearing the same library's live state
        // even when the page closes or switches tabs while the file is being deleted.
        withContext(NonCancellable + Dispatchers.Main.immediate) {
            val current = CourseSelection(rideId != null, selectedValue.value?.entry?.id,
                segments.pendingChallenge, segments.activeChallenge)
            if (!current.canRemove(id, segment)) return@withContext false
            val target = if (segment) segments.library else library
            removing=id to segment
            try {
                if (!withContext(Dispatchers.IO) { target.remove(id) }) return@withContext false
                if (segment) {
                    if (segments.pendingChallenge == id) segments.pendingChallenge = null
                    segments.refresh()
                } else if (selectedValue.value?.entry?.id == id) clear()
                else if (nextStop.target.value?.routeKey == id) nextStop.select(null)
                true
            } finally { removing=null }
        }
    }
    fun bindRide(id:Long,startMs:Long?=null) {
        // Restart can reuse a library route, never a trace from the discarded outing.
        if(selectedValue.value?.returning!=null) clear()
        if (rideId != null || selectedValue.value?.key != nextStop.target.value?.routeKey) nextStop.select(null)
        rideId=id;rideStart=startMs ?: store.ride(id)?.startMs
        prefs.writeNextStop(id, nextStop.target.value)
        turnPrompts.reset();selectedValue.value?.navigator?.reset();prefs.edit().putLong("rideId",id).apply()
        resume();captureSelection("route_bound")
    }
    fun resume() {
        nextStop.interrupt()
        turnValue.value=null
        lastFixMs=0
        val navigator=selectedValue.value?.navigator
        navigator?.resume()
        progressValue.value=navigator?.progress ?: CourseProgress()
    }
    fun clear() {
        nextStop.select(null)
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
            val progress=navigator.update(lat,lon,accuracy,fixMs,speedKmh)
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
            nextStop.update(progress, navigator.matchedSegment, accuracy, fixMs, now, speedKmh,
                externalGuidance || turnValue.value != null)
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
    (state==CourseState.ON_ROUTE && !matchPending) || (state==CourseState.OFF_ROUTE && rejoinApproach)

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
            progress.upcomingTurn(speedKmh)?.hint ?: maneuver.detail ?: progress.landmark)
    }
}

internal fun advanceCueMeters(speedKmh: Double?): Double =
    ((speedKmh?.takeIf { it.isFinite() } ?: 15.0) / 3.6 * 15).coerceIn(55.0, 210.0)

internal class CourseAnnouncements {
    private val turns=TurnPromptTracker()
    private val spokenPreviews=mutableSetOf<String>()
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
             rideId:Long?=null,canSpeakConfirmation:Boolean=true,allowLinkedTurn:Boolean=true):String? {
        if(key!=selection || ride!=rideId) {
            turns.reset();key=selection;ride=rideId;offRoute=false;cue=null;stage=0
            entered=false;spokenPreviews.clear()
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
        if(state==CourseState.WAITING || progress.matchPending) {furtherSince=null;return null}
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
            if(imminent)cueSpeech(progress,speedKmh,false)?.let {pendingRejoin=false;return it}
            if(!canSpeakConfirmation)return null
            pendingRejoin=false;confirmationPlaying=true
            return "已回到原路线。"
        }
        if(confirmationPlaying && !canSpeakConfirmation && !imminent)return null
        confirmationPlaying=false
        val instruction=cueSpeech(progress,speedKmh,allowLinkedTurn)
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
    private fun cueSpeech(progress:CourseProgress,speedKmh:Double?,allowLinkedTurn:Boolean):String? {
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
            if(distance>ahead || !spokenPreviews.add(id))return null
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
            // Leave time before the next stage. A preview never consumes the next junction's own turn.
            val following=progress.upcomingTurn(speedKmh)
            val nextStageM=if(turn.stage==TurnStage.ADVANCE) 50.0 else TurnStage.nearMeters(speedKmh)
            if(allowLinkedTurn && following!=null && action.length<=8 &&
                distance-nextStageM>=metersPerSecond*5.5 && spokenPreviews.add(id)) {
                return "前方${rounded}米，${action}，随后${following.meters}米${following.turn.spoken}。"
            }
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
