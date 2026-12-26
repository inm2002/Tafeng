package cn.roadmeter

import android.content.Context
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal enum class SegmentEvent(val phrase:String,val clip:String) {
    START("进入赛段，开始计时。","segment.start"), FINISH("赛段完成。","segment.finish"),
    INTERRUPTED("赛段计时已中断。","segment.interrupted")
}
internal data class SegmentNotice(val serial:Long,val id:String,val name:String,val event:SegmentEvent,
                                  val timeSec:Long,val createdMs:Long,val members:Set<String> = setOf(id)) {
    fun fresh(now:Long)=now-createdMs in 0 until 12_000L
}

internal class RideSegments(private val context:Context,private val store:Store,ride:Long?) {
    private val diagnostics=Diagnostics.get(context)
    val library=CourseLibrary(File(context.filesDir,"personal-segments"))
    private val preferences=context.getSharedPreferences("personal-segments",Context.MODE_PRIVATE)
    private val nextChallenge=MutableStateFlow(preferences.getString("next",null))
    val selectedChallenge=nextChallenge.asStateFlow()
    var pendingChallenge:String?
        get()=nextChallenge.value
        set(value){
            nextChallenge.value=value
            preferences.edit().putString("next",value).apply()
        }
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private var matchers=emptyList<SegmentMatcher>()
    private var load:Job?=null
    private val detailWrites=Mutex()
    private val reviews=Mutex()
    private var riding=ride
    private var rideStart=ride?.let(store::ride)?.startMs
    private var challenge=ride?.let(store::challenge)
    // begin() consumes the pending selection. An interrupted ride keeps its own stored target.
    val activeChallenge: String? get() = challenge.takeIf { riding != null }
    private val capturedLiveSegments=mutableSetOf<String>()
    private var warmed=ride?.let(store::warmupEnd)!=null
    private var noticeUntil=0L
    private var serial=android.os.SystemClock.elapsedRealtime()
    private var spokenThrough=0L
    val notices=MutableStateFlow<List<SegmentNotice>>(emptyList())
    private fun captureUsedSegment(m:SegmentMatcher) {
        val rideId=riding ?: return
        val start=rideStart ?: return
        if(!capturedLiveSegments.add(m.entry.id))return
        val revision=segmentReviewKey(m.entry,m.course)
        RouteDiagnosticGeometry.capture(context.filesDir,rideId,start,"segment",m.entry.id,revision,m.course) { reason ->
            diagnostics.eventForRide(rideId,"segment","geometry_unavailable",mapOf("reference" to m.entry.id,"reason" to reason),start)
        }
    }
    private fun watch(m:SegmentMatcher,id:Long,start:Long,source:String,target:String?,revision:String?=null) {
        val key by lazy {revision ?: segmentReviewKey(m.entry,m.course)}
        var requested=false
        m.diagnosticEvent={action,fields->
            if(diagnostics.enabled) {
                val reference=m.entry.id
                val identity=mapOf("reference" to reference,"revision" to key,"source" to source,"target" to (reference==target))
                diagnostics.eventForRide(id,"segment",action,identity+fields,start)
                if(!requested) {
                    requested=true
                    RouteDiagnosticGeometry.capture(context.filesDir,id,start,"segment",reference,key,m.course) { reason->
                        diagnostics.eventForRide(id,"segment","geometry_unavailable",identity+("reason" to reason),start)
                    }
                }
            }
        }
        if(m.entry.id==target)m.diagnosticEvent?.invoke("target_loaded",mapOf("courseLengthM" to m.entry.distanceM))
        if(source=="live")m.describeActive()
    }
    fun debugModeChanged(enabled:Boolean) {
        val id=riding
        val start=rideStart
        for(m in matchers) {
            if(m.entry.id==challenge)captureUsedSegment(m)
            if(enabled && id!=null && start!=null)watch(m,id,start,"live",challenge)
            else m.diagnosticEvent=null
        }
        if(enabled && id!=null && start!=null)
            diagnostics.eventForRide(id,"segment","monitoring",mapOf("libraryCount" to matchers.size,"targetRef" to challenge),start)
    }
    private fun clearNotices() {
        notices.value=emptyList()
        noticeUntil=0L
        status.value=""
    }
    fun interruptForRecovery() {
        // The writer may have failed. Reconstruct the attempt from committed rows after recovery.
        clearNotices()
        matchers.forEach {it.reset()}
    }
    // Matchers belong to the main thread. Immutable results travel with the checkpoint
    // so a rolled-back pause, sample or finish cannot leave a segment behind.
    fun transition(time: Long, to: String): List<SegmentResult> {
        clearNotices()
        return matchers.mapNotNull { matcher ->
            if (to == "recording") matcher.resume(time) else matcher.pause(time, to == "autoPaused")
            matcher.takeInterruption()
        }
    }

    fun finishAttempts(): List<SegmentResult> = matchers.mapNotNull { matcher ->
        matcher.interrupt("骑行结束")
        matcher.takeInterruption()
    }

    fun restoreWarmup(rideId: Long) {
        if (riding == rideId) warmed = store.warmupEnd(rideId) != null
    }

    fun resultsSaved() { resultsRevision.update { it + 1 } }

    fun reviewSavedRide(rideId:Long) = reviewHistory(rideId)

    private fun reviewHistory(onlyRide:Long?=null) {
        scope.launch(Dispatchers.IO) {
            reviews.withLock {
                val pending=linkedMapOf<Long,MutableList<ArchivedSegment>>()
                for(entry in library.list()) {
                    ensureActive()
                    try {
                        val legacy=if(entry.legacyGeometry)library.loadForNavigation(context,entry.id,segment=true) ?: continue else null
                        val key=segmentReviewKey(entry,legacy)
                        val rides=store.ridesNeedingSegmentReview(entry.id,key,onlyRide)
                        if(rides.isEmpty())continue
                        val course=legacy ?: library.loadForNavigation(context,entry.id,segment=true) ?: continue
                        val track=ArchivedSegment(SegmentMatcher(entry.copy(distanceM=course.distanceM),course),key)
                        for(id in rides)pending.getOrPut(id) { mutableListOf() }.add(track)
                    } catch(e:CancellationException) { throw e }
                      catch(e:Exception) { android.util.Log.w("RideSegments","无法读取待回查的赛段",e) }
                }
                for((id,tracks) in pending) {
                    ensureActive()
                    val start=if(diagnostics.enabled)store.ride(id)?.startMs else null
                    try {
                        if(start!=null) {
                            val target=store.challenge(id)
                            diagnostics.eventForRide(id,"segment","review_started",mapOf("definitionCount" to tracks.size),start)
                            for(track in tracks)watch(track.matcher,id,start,"history",target,track.revision)
                        }
                        val changed=store.reviewSavedSegments(id,tracks) { ensureActive() }
                        if(changed)resultsRevision.update {it+1}
                        if(start!=null && diagnostics.enabled)diagnostics.eventForRide(id,"segment","review_finished",
                            mapOf("definitionCount" to tracks.size,"resultsChanged" to changed),start)
                    } catch(e:CancellationException) { throw e }
                      catch(e:Exception) { android.util.Log.w("RideSegments","无法回查骑行赛段",e) }
                    finally { tracks.forEach { it.matcher.diagnosticEvent=null } }
                }
            }
        }
    }
    fun nextVoice(now:Long,enabled:Boolean,available:Boolean):SegmentNotice? {
        if(!enabled) {spokenThrough=serial;return null}
        if(!available) return null
        return notices.value.firstOrNull {it.serial>spokenThrough && it.fresh(now)}?.also {spokenThrough=it.serial}
    }
    private fun publish(entries:List<Pair<CourseEntry,Long>>,event:SegmentEvent,now:Long) {
        if(entries.isEmpty())return
        val ordered=entries.sortedBy {it.first.id!=challenge}
        val (entry,seconds)=ordered.first()
        val ids=ordered.map {it.first.id}.toSet()
        val title=ordered.take(2).joinToString("、"){it.first.name} + if(ordered.size>2)" 等" else ""
        val notice=SegmentNotice(++serial,entry.id,title,event,seconds,now,ids)
        notices.value=notices.value.filter {it.fresh(now) && !ids.containsAll(it.members)}+notice
    }
    val resultsRevision = MutableStateFlow(0L)
    val status=MutableStateFlow("")
    init { refresh() }
    fun refresh() {
        load?.cancel()
        load=scope.launch {
            val loaded=withContext(Dispatchers.IO) {
                library.list().mapNotNull { entry ->
                    runCatching {library.loadForNavigation(context,entry.id,segment=true)?.let {
                        SegmentMatcher(entry.copy(distanceM=it.distanceM),it)
                    }}.getOrNull()
                }
            }
            val previous=if(riding==null)emptyMap() else matchers.associateBy {it.entry.id}
            matchers=loaded.map { previous[it.entry.id] ?: it }
            debugModeChanged(diagnostics.enabled)
            reviewHistory()
        }
    }
    fun begin(rideId:Long,target:String?,startMs:Long?=null) {
        capturedLiveSegments.clear()
        clearNotices();matchers.forEach {it.reset()};riding=rideId; challenge=target; warmed=false; pendingChallenge=null; noticeUntil=0
        rideStart=startMs ?: store.ride(rideId)?.startMs
        debugModeChanged(diagnostics.enabled)
        status.value=if(target==null) "" else "前往目标赛段"
    }
    fun end() { clearNotices();riding=null;rideStart=null;status.value="";matchers.forEach { it.diagnosticEvent=null;it.reset() } }
    suspend fun updateDetails(id:String,name:String,category:String):CourseEntry = detailWrites.withLock {
        withContext(NonCancellable + Dispatchers.Main.immediate) {
            val entry=withContext(Dispatchers.IO) {library.updateDetails(id,name,category)}
            matchers.firstOrNull {it.entry.id==id}?.updateEntry(entry)
            if(load?.isActive==true)refresh()
            resultsRevision.update {it+1}
            entry
        }
    }
    fun sample(s:Sample,accuracy:Double?): List<SegmentResult> {
        if (riding == null) return emptyList()
        val results = mutableListOf<SegmentResult>()
        val point=if(s.lat!=null && s.lon!=null) RoutePoint(s.lat,s.lon) else null
        val now=android.os.SystemClock.elapsedRealtime()
        val starts=mutableListOf<Pair<CourseEntry,Long>>()
        val finishes=mutableListOf<Pair<CourseEntry,Long>>()
        val interrupted=mutableListOf<Pair<CourseEntry,Long>>()
        fun recordInterruption(matcher:SegmentMatcher) {
            matcher.takeInterruption()?.let {
                results.add(it)
                interrupted.add(matcher.entry to scoreSeconds(it.end-it.start))
            }
        }
        val observation=s.fixObservedMs ?: s.timeMs
        for(matcher in matchers) {
            matcher.expire(observation)
            recordInterruption(matcher)
            if(point==null || accuracy==null)continue
            val wasTiming=matcher.started!=null
            val result=matcher.update(point,observation,accuracy,true,s)
            recordInterruption(matcher)
            if(!wasTiming && matcher.started!=null) {
                captureUsedSegment(matcher)
                starts.add(matcher.entry to 0L)
            }
            if(result!=null) {
                results.add(result)
                finishes.add(matcher.entry to scoreSeconds(result.end-result.start))
                if(challenge==result.id)warmed=true
            }
        }
        publish(interrupted,SegmentEvent.INTERRUPTED,now)
        publish(starts,SegmentEvent.START,now)
        publish(finishes,SegmentEvent.FINISH,now)
        if(finishes.isNotEmpty()) {
            val (entry,seconds)=finishes.first()
            status.value=if(finishes.size==1)entry.name+" · "+clockText(seconds) else "${finishes.size} 个赛段已完成"
            noticeUntil=s.timeMs+3500
        } else if(s.timeMs>=noticeUntil) {
            val active=matchers.filter {it.started!=null}
            val main=active.firstOrNull {it.entry.id==challenge} ?: active.firstOrNull()
            status.value=when {
                active.size>1 -> "${active.size} 个赛段计时中"
                main!=null -> main.entry.name+" · "+clockText((s.timeMs-main.started!!)/1000)
                challenge!=null && !warmed -> "前往目标赛段"
                else -> ""
            }
        }
        return results
    }
    suspend fun save(course:BikeCourse):CourseEntry {
        require(reachesMinimumSegmentDistance(course.distanceM) && (1 until course.segments.size).all {course.validPauseJoin(it)!=null}) {
            "请选择同一连续路段内至少 60 米的轨迹。"
        }
        val entry=withContext(Dispatchers.IO){library.save(course)}
        refresh()
        return entry
    }
}
