package cn.roadmeter

import kotlin.math.*

internal data class SegmentResult(val id:String,val name:String,val start:Long,val end:Long,
    val ridingMs:Long=end-start,val interruption:String?=null) {
    val eligible get()=interruption==null && end>start
}

/** Resolve current titles by ID; the recorded title survives removal of the segment. */
internal fun CourseLibrary.withCurrentNames(results: List<SegmentResult>): List<SegmentResult> {
    val names = results.map { it.id }.distinct().associateWith { id ->
        try { get(id)?.name } catch (_: java.io.IOException) { null }
    }
    return results.map { result ->
        val name = names[result.id]
        if (name == null || name == result.name) result else result.copy(name = name)
    }
}

/** Follow the trace in order. Crossing an endpoint alone cannot complete an attempt. */
internal class SegmentMatcher(entry:CourseEntry, val course:BikeCourse) {
    var entry=entry
        private set
    fun updateEntry(updated:CourseEntry) {
        require(updated.id==entry.id)
        entry=updated
    }
    private val index = CourseIndex(course)
    private val continuous=(1 until course.segments.size).all { course.validPauseJoin(it)!=null }
    private val pauseSeams=buildList {
        for(i in 1 until index.edges.size) {
            val left=index.edges[i-1]
            val right=index.edges[i]
            if(right.segment!=left.segment+1 || course.validPauseJoin(right.segment)==null)continue
            val seam=CourseEdge(left.b,right.a,left.end,left.segment)
            if(seam.length>.02)add(seam)
        }
    }
    private val length = index.length
    private val startGate=gate(true)
    private val finishGate=gate(false)
    // A coarse GPX may represent a curved road with long chords. Only consider the final
    // gently aligned chords, after most of the segment has already been matched normally.
    private val sparseFinishFrom=run {
        val last=index.edges.lastOrNull() ?: return@run Double.POSITIVE_INFINITY
        if((last.b-index.edges.first().a).length()<80.0)return@run Double.POSITIVE_INFINITY
        var from=length
        val limit=length-min(250.0,length*.15)
        for(edge in index.edges.asReversed()) {
            if(edge.segment!=last.segment || edge.length<60.0 ||
                edge.delta.dot(last.delta)<.94*edge.delta.length()*last.delta.length())break
            from=edge.start
            if(from<=limit)break
        }
        max(from,limit)
    }
    private var entered:Long?=null
    var started:Long?=null
        private set
    private var along=0.0
    private var previous:EarthVector?=null
    private var previousTime=0L
    private var observations=0
    private var stoppedAt:Long?=null
    private var resumedAt:Long?=null
    private var pausedMs=0L
    private var unobservedProgressM=0.0
    private var interrupted:SegmentResult?=null
    private var previousAccuracy:Double?=null
    private val previousPrecise get()=previousAccuracy?.let {it<=15.0}==true
    private val previousAccuracyKnown get()=previousAccuracy!=null
    private var previousSample:Sample?=null
    private var outsideSince:Long?=null
    private var outsideFromM=0.0
    private var closelyAligned=false
    private enum class SparseApproach { NONE, ALIGNED, EXTENDED }
    private var sparseApproach=SparseApproach.NONE
    private data class FinishCrossing(val time:Long,val fraction:Double,val width:Double)
    private var pendingFinish:FinishCrossing?=null
    private var wideStart=false
    var diagnosticEvent:((String,Map<String,Any?>)->Unit)?=null
    private var lastCandidateTrace:Long?=null
    private var lastFinishMiss:Long?=null
    private var candidateTraced=false
    private inline fun trace(action:String,time:Long,details:()->Map<String,Any?> = { emptyMap() }) {
        val emit=diagnosticEvent ?: return
        emit(action,mapOf("decisionMs" to time,"lastFixMs" to previousTime,"attemptStartMs" to entered,
            "courseProgressM" to along,"courseLengthM" to length,"pausedMs" to pausedMs,
            "accuracyKnown" to previousAccuracyKnown,"priorAccuracyM" to previousAccuracy)+details())
    }
    fun describeActive() {
        if(entered!=null)trace("active_at_enable",previousTime) { mapOf("confirmed" to (started!=null),
            "pauseMs" to stoppedAt,"resumeMs" to resumedAt,"outerSinceMs" to outsideSince) }
    }

    private fun gate(start:Boolean):SegmentGate? {
        val track=index.edges
        if(track.isEmpty())return null
        val edge=if(start)track.first() else track.last()
        val center=if(start)edge.a else edge.b
        // A tiny first/last GPS step can point sideways. Use a short stretch of the actual course.
        val offset=if(start)min(12.0,length) else max(0.0,length-12.0)
        val nearby=if(start)track.asSequence().takeWhile {it.segment==edge.segment}.takeWhile {it.start<offset}.last()
            else track.asReversed().asSequence().takeWhile {it.segment==edge.segment}.takeWhile {it.end>offset}.last()
        val interior=nearby.pointAt(offset)
        val direction=if(start)interior-center else center-interior
        return SegmentGate(center,if(direction.length()>=3.0)direction else edge.delta)
    }

    private fun clearAttempt() {
        entered=null;started=null;along=0.0;observations=0
        stoppedAt=null;resumedAt=null;pausedMs=0L;unobservedProgressM=0.0;outsideSince=null;lastFinishMiss=null
        closelyAligned=false;wideStart=false
        sparseApproach=SparseApproach.NONE;pendingFinish=null
    }
    fun reset() {clearAttempt();previous=null;previousTime=0L;previousSample=null;previousAccuracy=null;interrupted=null;lastCandidateTrace=null;candidateTraced=false}
    fun interrupt(reason:String,lastObserved:Long=outsideSince ?: previousTime,detectedMs:Long=previousTime) {
        val start=started
        if(start!=null && lastObserved>start)interrupted=SegmentResult(entry.id,entry.name,start,
            lastObserved,(lastObserved-start-pausedMs).coerceAtLeast(0L),reason)
        if(start!=null || entered!=null && candidateTraced)trace(if(start!=null)"attempt_interrupted" else "candidate_rejected",detectedMs) {
            mapOf("reason" to reason,"lastReliableMs" to lastObserved,"ridingMs" to interrupted?.ridingMs,
                "outerSinceMs" to outsideSince,"stopMs" to stoppedAt,"resumeMs" to resumedAt) }
        candidateTraced=false
        clearAttempt();previous=null;previousTime=0L;previousSample=null;previousAccuracy=null
    }
    fun takeInterruption():SegmentResult?=interrupted.also {interrupted=null}

    /** Called only when replaying a saved road book, never for a timed segment. */
    internal fun completeStoppedRoute(approach: List<RoutePoint>, stopped: RoutePoint,
                                      arrival: Long, last: Sample): SegmentResult? {
        val gate = finishGate ?: return null
        val start = started ?: return null
        if (previousSample !== last || outsideSince != null || pendingFinish != null || resumedAt != null ||
            length - along > 1.0 || arrival <= start + pausedMs) return null
        // At walking pace the last moving fix can be centimetres from the line.
        // Find the last full approach step and verify every smaller step after it.
        val points = approach.map { it.earthPoint() }
        val index = points.indexOfLast { gate.signed(it) in -25.0..-3.0 }
        if (index < 1) return null
        val a = points[index-1]
        val b = points[index]
        val c = stopped.earthPoint()
        if ((c - gate.center).length() > 1.0 || ((previous ?: return null) - gate.center).length() > 1.0 ||
            gate.lateral(a) > 3.0 || gate.lateral(b) > 3.0) return null
        fun forward(from: EarthVector, to: EarthVector) = gate.signed(to) - gate.signed(from) >= max(1.0, .8 * (to - from).length())
        if (!forward(a,b) || !forward(b,c)) return null
        var previousPoint = b
        for (i in index+1..points.size) {
            val point = points.getOrNull(i) ?: c
            val step = (point-previousPoint).length()
            if (gate.lateral(point)>1.0 || gate.signed(point)-gate.signed(previousPoint)<.8*step-.2) return null
            previousPoint = point
        }
        // Timestamp the first observed stationary fix, never extrapolate a quicker crossing.
        val result = SegmentResult(entry.id, entry.name, start, arrival, arrival - start - pausedMs)
        clearAttempt()
        return result
    }

    fun pause(time:Long,automatic:Boolean) {
        if(automatic && entered!=null && stoppedAt==null && outsideSince==null &&
            (previousPrecise || !previousAccuracyKnown && recordedStop()) && time-previousTime in 0L..6000L) {
            stoppedAt=time;resumedAt=null
            trace("pause_anchored",time) { mapOf("stopSpeedKmh" to previousSample?.speedKmh,"priorPrecise" to previousPrecise) }
        } else interrupt(if(automatic)"暂停前定位不足" else "手动暂停",detectedMs=time)
    }
    fun resume(time:Long):Boolean {
        val stop=stoppedAt ?: return false
        if(time<stop || resumedAt!=null) {interrupt("暂停记录不连续",detectedMs=time);return false}
        resumedAt=time
        trace("resume_pending",time) { mapOf("stopDurationMs" to time-stop) }
        return true
    }
    fun expire(time:Long) {
        val stop=stoppedAt
        if(stop!=null) {
            if(resumedAt?.let {time-it>6000}==true)
                interrupt("未确认恢复位置",detectedMs=time)
        } else if(previous!=null && time-previousTime>6000)interrupt("定位中断",detectedMs=time)
    }

    private fun recordedStop():Boolean {
        val sample=previousSample ?: return false
        val speed=sample.speedKmh ?: return false
        return speed in 0.0..5.0 && sample.distanceM.isFinite() && sample.timeMs-previousTime in -1000L..5000L
    }

    private fun resumePosition(q:EarthVector,time:Long,precise:Boolean,accuracyKnown:Boolean,sample:Sample?,
                               duration:Long,tolerance:Double):EdgeMatch? {
        val anchor=previous ?: return null
        val gap=(q-anchor).length()
        val before=previousSample
        val stationary=recordedStop() && sample!=null && sample.timeMs-time in -1000L..5000L
        fun reject(reason:String):EdgeMatch? {
            trace("resume_rejected",time) { mapOf("reason" to reason,"anchorGapM" to gap,"stopDurationMs" to duration,
                "stopSpeedKmh" to before?.speedKmh,"restartAccuracyKnown" to accuracyKnown,
                "restartAccuracyM" to sample?.horizontalAccuracyM,"gateToleranceM" to tolerance,
                "odometerDeltaM" to if(before!=null && sample!=null) sample.distanceM-before.distanceM else null,
                "pressureDeltaHpa" to before?.pressureHpa?.let {a->sample?.pressureHpa?.minus(a)}) }
            return null
        }
        if(accuracyKnown && !precise)return reject("restart_accuracy")
        // An old ride may have no accuracy column. The pause event alone is insufficient:
        // require an observed stop, a fresh restart and a continuous odometer at both ends.
        if(!(previousPrecise && precise) && !stationary)return reject("stop_unconfirmed")
        if(before!=null && (before.timeMs-previousTime !in -1000L..5000L ||
                before.speedKmh?.let { it !in 0.0..5.0 }==true))return reject("stop_motion_or_age")
        if(sample!=null && sample.timeMs-time !in -1000L..5000L)return reject("restart_fix_age")
        if(before!=null && sample!=null) {
            val odometer=sample.distanceM-before.distanceM
            if(odometer !in -3.0..min(32.0,gap+12.0))return reject("odometer_jump")
            val a=before.pressureHpa
            val b=sample.pressureHpa
            if(duration<=600_000 && a!=null && b!=null && a in 300.0..1100.0 && b in 300.0..1100.0 &&
                abs(8434.5*ln(a/b))>max(12.0,gap*.45+6)+duration/60_000.0)return reject("pressure_jump")
        }
        // A long traffic light is legitimate when both fixes describe the same place.
        // Moving farther during a short automatic stop needs corroborating recorded data.
        if(duration>600_000 && !stationary)return reject("long_stop_unconfirmed")
        val maxGap=when {duration>600_000 -> 5.0; duration>90_000 -> 10.0; stationary -> 26.0; else -> 20.0}
        if(gap>maxGap)return reject("restart_displaced")
        val reach=min(50.0,gap*1.65+8.0)
        val hit=index.nearest(q,max(0.0,along-tolerance),min(length,along+reach),along,
            within=tolerance) ?: return reject("restart_outside_corridor")
        if(length-along<=reach && finishGate?.crossing(anchor,q,tolerance)!=null)return reject("finish_during_pause")
        if(unobservedProgressM+max(0.0,hit.along-along)>length*.20)return reject("missing_coverage")
        if(!followsPath(along,hit.along,anchor,q,tolerance))return reject("restart_shortcut")
        trace("resume_confirmed",time) { mapOf("stopDurationMs" to duration,"anchorGapM" to gap,
            "resumeAlongM" to hit.along,"lateralM" to hit.distance,"stopObserved" to stationary) }
        return hit
    }

    /** Check the section between fixes too. At a crossing, two on-line fixes can skip a bend. */
    private fun followsPath(from:Double,to:Double,a:EarthVector,b:EarthVector,tolerance:Double):Boolean {
        if(to-from<=tolerance)return true
        val chord=b-a
        val squaredLength=chord.dot(chord)
        var distance=from+5.0
        while(distance<to) {
            val point=index.pointAt(distance)
            val fraction=if(squaredLength>0) ((point-a).dot(chord)/squaredLength).coerceIn(0.0,1.0) else 0.0
            if((point-(a+chord*fraction)).length()>tolerance)return false
            distance+=5.0
        }
        return true
    }

    // On the last/first few metres traces may cross at a lateral offset. Widen only the
    // position check; the shape and length of the intervening course must still match.
    private fun followsGateLeg(from:Double,to:Double,a:EarthVector,b:EarthVector,inner:Double,width:Double):Boolean =
        to-from<=(b-a).length()*1.35+3.0 && followsPath(from,to,a,b,width) &&
            followsPath(from,to,index.pointAt(from),index.pointAt(to),inner)

    private fun maxOuterProgress(aligned:Boolean)=if(aligned) min(220.0,length*.30) else min(150.0,length*.25)
    private fun outerLimit(since:Long,startM:Double,time:Long,progress:Double,aligned:Boolean):String? = when {
        time-since>(if(aligned)45_000L else 25_000L) -> "outer_time"
        progress-startM>maxOuterProgress(aligned)+.02 -> "outer_distance"
        else -> null
    }

    private fun complete(start:Long,crossing:FinishCrossing,time:Long):SegmentResult {
        val end=crossing.time
        val riding=(end-start-pausedMs).coerceAtLeast(0)
        trace("attempt_complete",time) {mapOf("endMs" to end,"ridingMs" to riding,"elapsedMs" to end-start,
            "finishFraction" to crossing.fraction,"gateToleranceM" to crossing.width,
            "confirmedAfterGate" to (pendingFinish!=null))}
        candidateTraced=false
        clearAttempt()
        if((finishGate!!.center-startGate!!.center).length()<=3.0)entered=end
        return SegmentResult(entry.id,entry.name,start,end,riding)
    }

    private fun tracksSparseLeg(hit:EdgeMatch,prior:EarthVector,q:EarthVector,step:Double,tolerance:Double,width:Double):Boolean {
        val advance=hit.along-along
        val lateralShift=(q-hit.position)-(prior-index.pointAt(along))
        return advance>=max(0.0,step*.72-.8) && advance<=step*1.25+1 &&
            lateralShift.length()<=step*.35+1.2 && followsGateLeg(along,hit.along,prior,q,tolerance,width)
    }

    fun update(point:RoutePoint,time:Long,accuracy:Double,accuracyVerified:Boolean=true,sample:Sample?=null):SegmentResult? {
        if(!continuous || length<59.99 || startGate==null || finishGate==null || (previous!=null && time<=previousTime))return null
        expire(time)
        if(accuracy !in 0.0..25.0 || point.lat !in -90.0..90.0 || !point.lon.isFinite())return null
        val q=point.earthPoint()
        val tolerance=accuracy.coerceIn(8.0,18.0)
        val precise=accuracyVerified && accuracy<=15.0
        val goodFix=accuracyVerified && accuracy<=8.0
        val endpointWidth=if(goodFix)14.0 else tolerance
        val stop=stoppedAt
        if(stop!=null) {
            val resume=resumedAt ?: return null
            if(time<resume)return null
            val hit=resumePosition(q,time,precise,accuracyVerified,sample,resume-stop,tolerance)
            if(hit!=null) {
                pausedMs+=resume-stop
                stoppedAt=null;resumedAt=null
                unobservedProgressM+=max(0.0,hit.along-along)
                along=max(along,hit.along)
                previous=q;previousTime=time;previousAccuracy=accuracy.takeIf {accuracyVerified};previousSample=sample
                return null
            }
            interrupt("恢复位置不符",detectedMs=time)
        }
        val previousFix=previous
        val interval=time-previousTime
        val step=previousFix?.let {(q-it).length()} ?: 0.0
        val prior=previousFix?.takeIf {step<=interval*.035+tolerance}
        if(prior==null && previousFix!=null)interrupt("定位跳变",detectedMs=time)
        val oldTime=previousTime
        val goodPair=prior!=null && goodFix && previousAccuracy?.let {it<=8.0}==true
        previous=q
        previousTime=time
        previousAccuracy=accuracy.takeIf {accuracyVerified}
        previousSample=sample
        // Once the normal corridor was exceeded, a weaker fix must not widen it
        // and turn the provisional approach into a confirmed one.
        val needsSparseConfirmation=sparseApproach==SparseApproach.EXTENDED
        if(needsSparseConfirmation && (!goodPair || interval !in 1L..2500L)) {
            trace("corridor_rejected",time) {mapOf("reason" to "sparse_approach_lost")}
            interrupt("偏离赛段或折返",detectedMs=time)
            return null
        }
        pendingFinish?.let {crossed->
            // A forward crossing at the usual gate width is necessary. To distinguish a
            // parallel road, wait for two good fixes back within the narrow forward line.
            val forward=finishGate.signed(q)
            if(goodPair && prior!=null && interval in 1L..2500L && time-crossed.time<=12_000 &&
                forward in 0.0..85.0 && finishGate.lateral(q)<=16.0 && step<=interval*.020+2) {
                val previousForward=finishGate.signed(prior)
                val advance=forward-previousForward
                if(advance>=max(-.3,step*.7-.6)) {
                    // The first confirming fix must be inside the window. The following
                    // fix may cross its boundary between two normal GNSS observations.
                    if(previousForward in 0.0..65.0 && forward>=3 && advance>=.75 &&
                        finishGate.lateral(prior)<=tolerance && finishGate.lateral(q)<=tolerance)
                        return complete(checkNotNull(started),crossed,time)
                    if(forward<=65.0)return null
                }
            }
            interrupt("偏离赛段或折返",detectedMs=time)
            return null
        }
        val narrowCrossing=prior?.let {startGate.crossing(it,q,tolerance)}
        val crossing=narrowCrossing ?: prior?.takeIf {goodPair}?.let {startGate.crossing(it,q,endpointWidth,.75)}
        if(diagnosticEvent!=null && prior!=null && entered==null && crossing==null &&
            (q-startGate.center).length()<45 && lastCandidateTrace?.let {time-it>=10_000}!=false) {
            startGate.crossing(prior,q,tolerance+15)?.let { fraction ->
                lastCandidateTrace=time
                trace("start_gate_missed",time) { mapOf("gateToleranceM" to endpointWidth,
                    "gateDistanceM" to (prior+(q-prior)*fraction-startGate.center).length()) }
            }
        }
        val offset=abs(startGate.signed(q))
        val atLine=(q-startGate.center).length()<=tolerance && offset<=3.0
        val waitingAtLine=offset<.6 && step<1.0
        if(started==null && (crossing!=null || atLine && (entered==null || waitingAtLine))) {
            if(entered==null && diagnosticEvent!=null && (lastCandidateTrace?.let {time-it>=10_000}!=false)) {
                lastCandidateTrace=time;candidateTraced=true
                trace("start_candidate",time) { mapOf("gateToleranceM" to if(crossing!=null && narrowCrossing==null)endpointWidth else tolerance,"lineOffsetM" to offset,
                    "gateCrossed" to (crossing!=null),"interpolation" to crossing) }
            }
            entered=crossing?.let {oldTime+(interval*it).roundToLong()} ?: time
            wideStart=crossing!=null && narrowCrossing==null
            along=0.0
            observations=0
        }
        val start=entered ?: return null
        // Limit progression by both measured displacement and feasible speed. A nearby return
        // branch or overpass must not skip a distant portion of the route at an intersection.
        val reach=minOf(65.0,interval.coerceAtLeast(0)*.035+tolerance,step*1.5+tolerance)
        val pending=outsideSince
        val sparseStep=started!=null && goodPair && interval in 1L..2500L && step<=interval*.020+2 &&
            (pending==null || sparseApproach!=SparseApproach.NONE && time-pending<=45_000) &&
            (if(pending==null)along else outsideFromM)>=sparseFinishFrom
        // A short final offset after recent inner-course fixes can confirm immediately.
        // A longer offset along sparse geometry also needs independent fixes after the line.
        val nearFinishApproach=pending==null || !needsSparseConfirmation && goodPair && time-pending<=6000 &&
            length-outsideFromM<=min(32.0,length*.20)
        if(started!=null && (nearFinishApproach || sparseStep) && length-along<=reach && prior!=null) {
            val narrow=finishGate.crossing(prior,q,tolerance,if(pending==null).45 else .75)
            val finish=narrow ?: if(goodPair)finishGate.crossing(prior,q,endpointWidth,.75) else null
            val finishPoint=finish?.let {prior+(q-prior)*it}
            val follows=finishPoint!=null && if(narrow!=null && pending==null)
                followsPath(along,length,prior,finishPoint,tolerance)
                else followsGateLeg(along,length,prior,finishPoint,tolerance,endpointWidth)
            if(finish!=null && follows) {
                val end=oldTime+(interval*finish).roundToLong()
                if(end>start) {
                    val crossed=FinishCrossing(end,finish,if(narrow!=null)tolerance else endpointWidth)
                    if(nearFinishApproach)return complete(start,crossed,time)
                    pendingFinish=crossed
                    trace("finish_gate_pending",time) {mapOf("endMs" to end,"finishFraction" to finish,
                        "gateToleranceM" to if(narrow!=null)tolerance else endpointWidth)}
                    return null
                }
            }
        }
        if(diagnosticEvent!=null && started!=null && length-along<=reach && prior!=null && lastFinishMiss?.let {time-it>=10_000}!=false) {
            finishGate.crossing(prior,q,tolerance+15)?.let { fraction ->
                lastFinishMiss=time
                trace("finish_gate_missed",time) { mapOf("gateToleranceM" to endpointWidth,"outerSinceMs" to outsideSince,
                    "gateDistanceM" to (prior+(q-prior)*fraction-finishGate.center).length()) }
            }
        }
        val from=max(0.0,along-tolerance)
        val to=min(length,along+reach)
        val outer=min(22.0,tolerance+6)
        if(wideStart) {
            val candidate=index.nearest(q,from,to,along,within=endpointWidth)
            if(!goodPair || prior==null || candidate==null || time-start>6000 ||
                candidate.along>min(32.0,length*.20) || candidate.along<along-2 ||
                !followsGateLeg(along,candidate.along,prior,q,tolerance,endpointWidth)) {
                interrupt("起点后未进入赛段",detectedMs=time)
                return null
            }
            along=max(along,candidate.along)
            if(candidate.distance>tolerance)return null
            wideStart=false
        }
        val hit=index.nearest(q,from,to,along,within=tolerance) {_,candidate->
            prior==null || !needsSparseConfirmation && followsPath(along,candidate.along,prior,q,if(pending==null)tolerance else outer) ||
                sparseStep && tracksSparseLeg(candidate,prior,q,step,tolerance,16.0)
        }
        var boundaryRejoin=false
        if(pending!=null && hit!=null && hit.distance<=tolerance-1.0) {
            val limit=if(hit.along<along-4) "outer_backtrack" else outerLimit(pending,outsideFromM,time,hit.along,closelyAligned)
            if(limit!=null) {
                // Limits apply while outside. A normal next sample can be just inside the
                // course after crossing that limit between the two observed positions.
                val advance=hit.along-along
                boundaryRejoin=goodPair && prior!=null &&
                    outerLimit(pending,outsideFromM,oldTime,along,closelyAligned)==null &&
                    interval in 1L..2000L && step<=min(20.0,interval*.012+2.0) &&
                    advance>=max(.5,step*.60-1.2) && advance<=step*1.35+1.5 &&
                    followsGateLeg(along,hit.along,prior,q,tolerance,outer)
                val sparseRejoin=sparseStep && prior!=null &&
                    tracksSparseLeg(hit,prior,q,step,tolerance,16.0)
                if(!boundaryRejoin && !sparseRejoin) {
                    trace("corridor_rejected",time) { mapOf("reason" to limit,"outerMs" to time-pending,
                        "outerProgressM" to hit.along-outsideFromM,"innerM" to tolerance,"outerM" to outer,
                        "maxOuterProgressM" to maxOuterProgress(closelyAligned),"closelyAligned" to closelyAligned) }
                    interrupt("偏离赛段或折返",pending)
                    return null
                }
            }
        }
        if(hit==null || pending!=null && hit.distance>tolerance-1.0) {
            // Permit an observed position within a verified short pause gap, at zero course
            // distance. Retain the last measured progress until the next recorded line.
            val at=pauseSeams.binarySearchBy(along-tolerance) {it.start}
            var i=if(at>=0)at else -at-1
            while(i<pauseSeams.size && pauseSeams[i].start<=along+reach) {
                val seam=pauseSeams[i++]
                if(pending==null && seam.nearest(q).distance<=tolerance){along=max(along,seam.start);return null}
            }
            // Two GPS traces may run a few metres apart through the same bend. Keep an
            // already confirmed attempt provisional. Ordinary excursions must rejoin the
            // inner corridor. A qualified sparse finish can instead confirm after crossing.
            var rejection="outside_ordered_corridor"
            if(started!=null && prior!=null) {
                val since=pending ?: oldTime
                val startM=if(pending==null)along else outsideFromM
                val width=if(sparseStep)max(16.0,outer) else outer
                val nearby=hit ?: index.nearest(q,from,to,along,within=width) {_,candidate->
                    candidate.distance>tolerance && followsPath(along,candidate.along,prior,q,width)
                }
                // The extra allowance is only for successive good fixes a few metres beyond
                // the inner line, advancing with the ridden displacement on this exact branch.
                val advance=nearby?.let {it.along-along}
                val aligned=(pending==null || closelyAligned) && goodPair && nearby!=null &&
                    nearby.distance<=11.0 && advance!=null && advance>=max(-1.5,step*.60-1.2) &&
                    advance<=step*1.35+1.5
                val limit=nearby?.let {outerLimit(since,startM,time,it.along,aligned)}
                val sparseAligned=sparseStep && nearby!=null && tracksSparseLeg(nearby,prior,q,step,tolerance,width)
                val regular=nearby!=null && limit==null && nearby.distance<=outer &&
                    (width==outer || followsPath(along,nearby.along,prior,q,outer))
                if(nearby!=null && nearby.along>=along-4 && (sparseAligned || !needsSparseConfirmation && regular)) {
                    if(pending==null)trace("corridor_pending",time) { mapOf("lateralM" to nearby.distance,
                        "innerM" to tolerance,"outerM" to outer,"maxOuterProgressM" to maxOuterProgress(aligned),"closelyAligned" to aligned) }
                    closelyAligned=aligned
                    sparseApproach=when {
                        !regular || needsSparseConfirmation -> SparseApproach.EXTENDED
                        sparseAligned -> SparseApproach.ALIGNED
                        else -> SparseApproach.NONE
                    }
                    outsideSince=since;outsideFromM=startM;along=max(along,nearby.along)
                    return null
                }
                rejection=when {
                    nearby!=null && nearby.along<along-4 -> "outer_backtrack"
                    limit!=null -> limit
                    diagnosticEvent!=null && index.nearest(q,from,to,along,within=outer)!=null -> "path_discontinuous"
                    else -> rejection
                }
            }
            if(started!=null)trace("corridor_rejected",time) { mapOf("reason" to rejection,
                "innerM" to tolerance,"outerM" to outer,"stepM" to step,"reachM" to reach) }
            interrupt("偏离赛段或折返",pending ?: oldTime)
            return null
        }
        if(pending!=null)trace("corridor_rejoined",time) { mapOf("outerMs" to time-pending,
            "outerProgressM" to hit.along-outsideFromM,"lateralM" to hit.distance,"boundaryRejoin" to boundaryRejoin) }
        outsideSince=null;sparseApproach=SparseApproach.NONE
        if(hit.along>along+1)observations++
        along=max(along,hit.along)
        if(started==null && observations>=2 && along>=min(25.0,length*.32)) {
            started=start
            trace("attempt_started",time) { mapOf("observations" to observations,"lateralM" to hit.distance,"gateToleranceM" to tolerance) }
        }
        return null
    }
}
