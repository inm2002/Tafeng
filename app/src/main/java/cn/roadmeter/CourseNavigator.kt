package cn.roadmeter

import kotlin.math.*

internal enum class CourseState { WAITING, JOINING, ON_ROUTE, OFF_ROUTE, ARRIVED }
internal enum class DeviationPhase { OFF_ROUTE, CONFIRMING, REJOINED }
internal data class CourseProgress(
    val state:CourseState=CourseState.WAITING, val remainingM:Double?=null, val offRouteM:Double?=null,
    val nextCueName:String?=null, val nextCueM:Double?=null, val nextCueId:String?=null, val rejoinPoint:RoutePoint?=null,val cuePoint:RoutePoint?=null,
    val rejoinedUntilMs:Long=0, val confirmingRejoin:Boolean=false, val deviationFixMs:Long?=null,
    val landmark:String?=null
) {
    val maneuver=CourseManeuver.parse(nextCueName)
    fun deviationNotice(guiding:Boolean, turnVisible:Boolean, now:Long):DeviationPhase? = when {
        !guiding -> null
        state==CourseState.OFF_ROUTE -> if(confirmingRejoin) DeviationPhase.CONFIRMING else DeviationPhase.OFF_ROUTE
        state==CourseState.ON_ROUTE && !turnVisible && now<rejoinedUntilMs -> DeviationPhase.REJOINED
        else -> null
    }
}

private const val earthM=6_371_000.0
private fun arcM(chord:Double)=2*earthM*asin((chord/(2*earthM)).coerceIn(0.0,1.0))
private data class V3(val x:Double,val y:Double,val z:Double) {
    fun dot(p:V3)=x*p.x+y*p.y+z*p.z
    fun length()=sqrt(dot(this))
    operator fun minus(p:V3)=V3(x-p.x,y-p.y,z-p.z)
    operator fun plus(p:V3)=V3(x+p.x,y+p.y,z+p.z)
    operator fun times(v:Double)=V3(x*v,y*v,z*v)
    fun cross(p:V3)=V3(y*p.z-z*p.y,z*p.x-x*p.z,x*p.y-y*p.x)
    fun coordinates()=RoutePoint(Math.toDegrees(atan2(z,hypot(x,y))),Math.toDegrees(atan2(y,x)))
}
private fun RoutePoint.earthPoint():V3 {
    val latRad=Math.toRadians(lat)
    val lonRad=Math.toRadians(lon)
    return V3(earthM*cos(latRad)*cos(lonRad),earthM*cos(latRad)*sin(lonRad),earthM*sin(latRad))
}
private data class Match(val distance:Double,val along:Double,val segment:Int,val position:V3)
private class CourseEdge(val a:V3,val b:V3,val start:Double,val segment:Int) {
    val delta=b-a
    private val chord=delta.length()
    val length=arcM(chord)
    val end=start+length
    // An arc may extend outside its endpoints' Cartesian bounding box by at most its sagitta.
    val sag=2*earthM*sin(length/(4*earthM)).pow(2)
    private val mid=(a+b)*.5

    fun point(fraction:Double):V3 {
        val p=a+delta*fraction
        return p*(earthM/p.length())
    }
    fun nearest(q:V3):Match {
        val projection=q.dot(mid)
        val fraction=if(projection<=0) {
            if(q.dot(delta)>0)1.0 else 0.0
        } else (.5+q.dot(delta)*mid.dot(mid)/(projection*chord*chord)).coerceIn(0.0,1.0)
        val p=when(fraction) {0.0->a; 1.0->b; else->point(fraction)}
        val along=when(fraction) {0.0->start; 1.0->end; else->start+arcM((p-a).length())}
        return Match(arcM((q-p).length()),along,segment,p)
    }
}

/** Bounding hierarchy over groups of adjacent route edges. Cartesian bounds work across the dateline. */
private class EdgeIndex(val edges:List<CourseEdge>) {
    private inner class Node(val first:Int,val until:Int) {
        var xmin=Double.POSITIVE_INFINITY
        var ymin=Double.POSITIVE_INFINITY
        var zmin=Double.POSITIVE_INFINITY
        var xmax=Double.NEGATIVE_INFINITY
        var ymax=Double.NEGATIVE_INFINITY
        var zmax=Double.NEGATIVE_INFINITY
        val left:Node?
        val right:Node?
        init {
            if(until-first<=12) {
                left=null
                right=null
                for(i in first until until) {
                    val e=edges[i]
                    xmin=min(xmin,min(e.a.x,e.b.x)-e.sag); xmax=max(xmax,max(e.a.x,e.b.x)+e.sag)
                    ymin=min(ymin,min(e.a.y,e.b.y)-e.sag); ymax=max(ymax,max(e.a.y,e.b.y)+e.sag)
                    zmin=min(zmin,min(e.a.z,e.b.z)-e.sag); zmax=max(zmax,max(e.a.z,e.b.z)+e.sag)
                }
            } else {
                val split=first+(until-first)/2
                left=Node(first,split)
                right=Node(split,until)
                xmin=min(left.xmin,right.xmin); xmax=max(left.xmax,right.xmax)
                ymin=min(left.ymin,right.ymin); ymax=max(left.ymax,right.ymax)
                zmin=min(left.zmin,right.zmin); zmax=max(left.zmax,right.zmax)
            }
        }
        fun bound(q:V3):Double {
            val x=maxOf(xmin-q.x,0.0,q.x-xmax)
            val y=maxOf(ymin-q.y,0.0,q.y-ymax)
            val z=maxOf(zmin-q.z,0.0,q.z-zmax)
            return x*x+y*y+z*z
        }
    }
    private val root=if(edges.isEmpty())null else Node(0,edges.size)
    fun nearest(q:V3,from:Double=0.0,to:Double=Double.POSITIVE_INFINITY,anchor:Double?=null,
                within:Double=Double.POSITIVE_INFINITY,accept:((CourseEdge,Match)->Boolean)?=null):Match? {
        var best:Match?=null
        fun breaksTie(hit:Match,old:Match):Boolean {
            if(anchor==null)return hit.along<old.along
            val forward=hit.along>=anchor-1
            val oldForward=old.along>=anchor-1
            return if(forward!=oldForward)forward else abs(hit.along-anchor)<abs(old.along-anchor)
        }
        fun visit(n:Node,bound:Double) {
            if(edges[n.first].start>to || edges[n.until-1].end<from) return
            val limit=min(within,best?.distance ?: Double.POSITIVE_INFINITY)+.02
            if(bound>limit*limit)return
            val left=n.left
            val right=n.right
            if(left!=null && right!=null) {
                val l=left.bound(q)
                val r=right.bound(q)
                if(l<=r) {visit(left,l);visit(right,r)} else {visit(right,r);visit(left,l)}
            } else for(i in n.first until n.until) {
                val e=edges[i]
                if(e.start>to || e.end<from)continue
                val hit=e.nearest(q)
                if(hit.along !in from..to || hit.distance>within || accept?.invoke(e,hit)==false)continue
                val old=best
                if(old==null || hit.distance<old.distance-.02 ||
                    (abs(hit.distance-old.distance)<=.02 && breaksTie(hit,old))) best=hit
            }
        }
        root?.let {visit(it,it.bound(q))}
        return best
    }
}

private data class LocatedCue(val position:Double,val segment:Int,val name:String,val id:String,val point:RoutePoint,
                              val landmark:String?=null) {
    val maneuver=CourseManeuver.parse(name)
    val isDirection get()=maneuver!=null
}
private fun edgeList(course:BikeCourse):List<CourseEdge> {
    val edges=ArrayList<CourseEdge>()
    var total=0.0
    course.segments.forEachIndexed { segment,points ->
        var previous:V3?=null
        for(point in points) {
            val current=if(point.lat in -90.0..90.0 && point.lon.isFinite())point.earthPoint() else null
            val prior=previous
            if(prior!=null && current!=null) {
                val edge=CourseEdge(prior,current,total,segment)
                if(edge.length>.02 && edge.length<PI*earthM-1) {
                    edges.add(edge)
                    total=edge.end
                }
            }
            previous=current
        }
    }
    return edges
}

private fun signedTurn(first:V3,second:V3,up:V3):Double =
    Math.toDegrees(atan2(up.dot(first.cross(second))/earthM,first.dot(second)))

private fun buildCourseCues(course:BikeCourse,index:EdgeIndex):List<LocatedCue> {
    val earlierVisits=HashMap<RoutePoint,Double>()
    val explicit=course.cues.mapIndexedNotNull { n,cue ->
        val position=cue.point.earthPoint()
        val nearest=index.nearest(position) ?: return@mapIndexedNotNull null
        if(nearest.distance>65 || cue.name.isBlank())return@mapIndexedNotNull null
        // GPX routes may name the same junction on more than one visit to a circuit.
        val later=earlierVisits[cue.point]?.let { previous->index.nearest(position,from=previous+12) }
        val match=later?.takeIf { it.distance<=nearest.distance+3 } ?: nearest
        earlierVisits[cue.point]=match.along
        LocatedCue(match.along,match.segment,cue.name,"point-$n",match.position.coordinates())
    }.sortedBy { it.position }
    val result=explicit.toMutableList()
    val namedBySegment=explicit.filter { it.isDirection }.groupBy { it.segment }
    val edges=index.edges
    // Sample approach/departure headings at two distance scales so dense GPS noise and gentle arcs stay quiet.
    fun at(distance:Double,first:Int,after:Int):V3 {
        var lo=first
        var hi=after-1
        while(lo<hi) {
            val mid=lo+(hi-lo)/2
            if(edges[mid].end<distance)lo=mid+1 else hi=mid
        }
        val e=edges[lo]
        return e.point(((distance-e.start)/e.length).coerceIn(0.0,1.0))
    }
    var first=0
    while(first<edges.size) {
        val segment=edges[first].segment
        var after=first+1
        while(after<edges.size && edges[after].segment==segment)after++
        val named=namedBySegment[segment].orEmpty()
        var firstExplicit=0
        var nextTest=edges[first].start+32
        for(i in first+1 until after) {
            val e=edges[i]
            val pos=e.start
            if(pos<nextTest || pos+32>edges[after-1].end)continue
            nextTest=pos+3
            while(firstExplicit<named.size && named[firstExplicit].position<pos-25)firstExplicit++
            if(firstExplicit<named.size && named[firstExplicit].position<=pos+25)continue
            val before=at(pos-8,first,after)
            val beyond=at(pos+8,first,after)
            val entering=e.a-before
            val leaving=beyond-e.a
            val turn=signedTurn(entering,leaving,e.a)
            if(abs(turn) !in 50.0..150.0)continue
            val beforeHeading=before-at(pos-32,first,after)
            val afterHeading=at(pos+32,first,after)-beyond
            if(abs(signedTurn(beforeHeading,entering,e.a))>18 || abs(signedTurn(leaving,afterHeading,e.a))>18)continue
            result.add(LocatedCue(pos,segment,if(turn>0)"路线向左弯" else "路线向右弯","bend-$i",e.a.coordinates()))
            nextTest=pos+45
        }
        first=after
    }
    // A GPX waypoint can describe the same junction ("过桥"). Keep it on the direction card
    // instead of issuing two competing prompts. Distances are along one continuous track only.
    return result.sortedBy { it.position }.groupBy { it.segment }.toSortedMap().values.flatMap { section ->
        val turns=section.filter { it.maneuver!=null }
        val labels=mutableMapOf<String,LocatedCue>()
        var nearest=0
        for(poi in section) {
            if(poi.isDirection || turns.isEmpty())continue
            while(nearest<turns.lastIndex && abs(turns[nearest+1].position-poi.position) <
                abs(turns[nearest].position-poi.position))nearest++
            val turn=turns[nearest]
            val offset=abs(turn.position-poi.position)
            val old=labels[turn.id]
            if(offset<=18 && (old==null || offset<abs(turn.position-old.position))) labels[turn.id]=poi
        }
        val attached=labels.values.mapTo(mutableSetOf()) { it.id }
        section.filter {it.id !in attached}.map { cue -> labels[cue.id]?.let { cue.copy(landmark=it.name) } ?: cue }
    }
}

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

/** A directed line across the track. Interpolation puts the time at the line between GPS fixes. */
private class SegmentGate(val center:V3, heading:V3) {
    private val forward=heading*(1.0/heading.length())
    fun signed(p:V3)=(p-center).dot(forward)
    fun crossing(from:V3,to:V3,tolerance:Double):Double? {
        val before=signed(from)
        val after=signed(to)
        val delta=to-from
        if(before>0.02 || after<-.02 || after-before<max(.5,delta.length()*.45))return null
        val fraction=(-before/(after-before)).coerceIn(0.0,1.0)
        return fraction.takeIf { (from+delta*it-center).length()<=tolerance }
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
    private val edges=EdgeIndex(edgeList(course))
    private val continuous=(1 until course.segments.size).all { course.validPauseJoin(it)!=null }
    private val pauseSeams=buildList {
        for(i in 1 until edges.edges.size) {
            val left=edges.edges[i-1]
            val right=edges.edges[i]
            if(right.segment!=left.segment+1 || course.validPauseJoin(right.segment)==null)continue
            val seam=CourseEdge(left.b,right.a,left.end,left.segment)
            if(seam.length>.02)add(seam)
        }
    }
    private val length=edges.edges.lastOrNull()?.end ?: 0.0
    private val startGate=gate(true)
    private val finishGate=gate(false)
    private var entered:Long?=null
    var started:Long?=null
        private set
    private var along=0.0
    private var previous:V3?=null
    private var previousTime=0L
    private var observations=0
    private var stoppedAt:Long?=null
    private var resumedAt:Long?=null
    private var pausedMs=0L
    private var unobservedProgressM=0.0
    private var interrupted:SegmentResult?=null
    private var previousPrecise=false
    private var previousAccuracyKnown=false
    private var previousSample:Sample?=null
    private var outsideSince:Long?=null
    private var outsideFromM=0.0
    var diagnosticEvent:((String,Map<String,Any?>)->Unit)?=null
    private var lastCandidateTrace:Long?=null
    private var lastFinishMiss:Long?=null
    private var candidateTraced=false
    private inline fun trace(action:String,time:Long,details:()->Map<String,Any?> = { emptyMap() }) {
        val emit=diagnosticEvent ?: return
        emit(action,mapOf("decisionMs" to time,"lastFixMs" to previousTime,"attemptStartMs" to entered,
            "courseProgressM" to along,"courseLengthM" to length,"pausedMs" to pausedMs,
            "accuracyKnown" to previousAccuracyKnown,"priorAccuracyM" to previousSample?.horizontalAccuracyM)+details())
    }
    fun describeActive() {
        if(entered!=null)trace("active_at_enable",previousTime) { mapOf("confirmed" to (started!=null),
            "pauseMs" to stoppedAt,"resumeMs" to resumedAt,"outerSinceMs" to outsideSince) }
    }

    private fun gate(start:Boolean):SegmentGate? {
        val track=edges.edges
        if(track.isEmpty())return null
        val edge=if(start)track.first() else track.last()
        val center=if(start)edge.a else edge.b
        // A tiny first/last GPS step can point sideways. Use a short stretch of the actual course.
        val offset=if(start)min(12.0,length) else max(0.0,length-12.0)
        val nearby=if(start)track.asSequence().takeWhile {it.segment==edge.segment}.takeWhile {it.start<offset}.last()
            else track.asReversed().asSequence().takeWhile {it.segment==edge.segment}.takeWhile {it.end>offset}.last()
        val interior=nearby.point(((offset-nearby.start)/nearby.length).coerceIn(0.0,1.0))
        val direction=if(start)interior-center else center-interior
        return SegmentGate(center,if(direction.length()>=3.0)direction else edge.delta)
    }

    private fun clearAttempt() {
        entered=null;started=null;along=0.0;observations=0
        stoppedAt=null;resumedAt=null;pausedMs=0L;unobservedProgressM=0.0;outsideSince=null;lastFinishMiss=null
    }
    fun reset() {clearAttempt();previous=null;previousTime=0L;previousSample=null;interrupted=null;lastCandidateTrace=null;candidateTraced=false}
    fun interrupt(reason:String,lastObserved:Long=outsideSince ?: previousTime,detectedMs:Long=previousTime) {
        val start=started
        if(start!=null && lastObserved>start)interrupted=SegmentResult(entry.id,entry.name,start,
            lastObserved,(lastObserved-start-pausedMs).coerceAtLeast(0L),reason)
        if(start!=null || entered!=null && candidateTraced)trace(if(start!=null)"attempt_interrupted" else "candidate_rejected",detectedMs) {
            mapOf("reason" to reason,"lastReliableMs" to lastObserved,"ridingMs" to interrupted?.ridingMs,
                "outerSinceMs" to outsideSince,"stopMs" to stoppedAt,"resumeMs" to resumedAt) }
        candidateTraced=false
        clearAttempt();previous=null;previousTime=0L;previousSample=null
    }
    fun takeInterruption():SegmentResult?=interrupted.also {interrupted=null}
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

    private fun resumePosition(q:V3,time:Long,precise:Boolean,accuracyKnown:Boolean,sample:Sample?,
                               duration:Long,tolerance:Double):Match? {
        val anchor=previous ?: return null
        val gap=(q-anchor).length()
        val before=previousSample
        val stationary=recordedStop() && sample!=null && sample.timeMs-time in -1000L..5000L
        fun reject(reason:String):Match? {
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
        val hit=edges.nearest(q,max(0.0,along-tolerance),min(length,along+reach),along,
            within=tolerance) ?: return reject("restart_outside_corridor")
        if(length-along<=reach && finishGate?.crossing(anchor,q,tolerance)!=null)return reject("finish_during_pause")
        if(unobservedProgressM+max(0.0,hit.along-along)>length*.20)return reject("missing_coverage")
        if(!followsPath(along,hit.along,anchor,q,tolerance))return reject("restart_shortcut")
        trace("resume_confirmed",time) { mapOf("stopDurationMs" to duration,"anchorGapM" to gap,
            "resumeAlongM" to hit.along,"lateralM" to hit.distance,"stopObserved" to stationary) }
        return hit
    }

    /** Check the section between fixes too. At a crossing, two on-line fixes can skip a bend. */
    private fun followsPath(from:Double,to:Double,a:V3,b:V3,tolerance:Double):Boolean {
        if(to-from<=tolerance)return true
        val chord=b-a
        val squaredLength=chord.dot(chord)
        var distance=from+5.0
        while(distance<to) {
            val track=edges.edges
            val index=track.binarySearchBy(distance) { it.end }
            val edge=track[if(index<0)(-index-1).coerceAtMost(track.lastIndex) else index]
            val point=edge.point(((distance-edge.start)/edge.length).coerceIn(0.0,1.0))
            val fraction=if(squaredLength>0) ((point-a).dot(chord)/squaredLength).coerceIn(0.0,1.0) else 0.0
            if((point-(a+chord*fraction)).length()>tolerance)return false
            distance+=5.0
        }
        return true
    }

    fun update(point:RoutePoint,time:Long,accuracy:Double,accuracyVerified:Boolean=true,sample:Sample?=null):SegmentResult? {
        if(!continuous || length<59.99 || startGate==null || finishGate==null || (previous!=null && time<=previousTime))return null
        expire(time)
        if(accuracy !in 0.0..25.0 || point.lat !in -90.0..90.0 || !point.lon.isFinite())return null
        val q=point.earthPoint()
        val tolerance=accuracy.coerceIn(8.0,18.0)
        val precise=accuracyVerified && accuracy<=15.0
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
                previous=q;previousTime=time;previousPrecise=precise;previousAccuracyKnown=accuracyVerified;previousSample=sample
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
        previous=q
        previousTime=time
        previousPrecise=precise
        previousAccuracyKnown=accuracyVerified
        previousSample=sample
        val crossing=prior?.let {startGate.crossing(it,q,tolerance)}
        if(diagnosticEvent!=null && prior!=null && entered==null && crossing==null &&
            (q-startGate.center).length()<45 && lastCandidateTrace?.let {time-it>=10_000}!=false) {
            startGate.crossing(prior,q,tolerance+15)?.let { fraction ->
                lastCandidateTrace=time
                trace("start_gate_missed",time) { mapOf("gateToleranceM" to tolerance,
                    "gateDistanceM" to (prior+(q-prior)*fraction-startGate.center).length()) }
            }
        }
        val offset=abs(startGate.signed(q))
        val atLine=(q-startGate.center).length()<=tolerance && offset<=3.0
        val waitingAtLine=offset<.6 && step<1.0
        if(started==null && (crossing!=null || atLine && (entered==null || waitingAtLine))) {
            if(entered==null && diagnosticEvent!=null && (lastCandidateTrace?.let {time-it>=10_000}!=false)) {
                lastCandidateTrace=time;candidateTraced=true
                trace("start_candidate",time) { mapOf("gateToleranceM" to tolerance,"lineOffsetM" to offset,
                    "gateCrossed" to (crossing!=null),"interpolation" to crossing) }
            }
            entered=crossing?.let {oldTime+(interval*it).roundToLong()} ?: time
            along=0.0
            observations=0
        }
        val start=entered ?: return null
        // Limit progression by both measured displacement and feasible speed. A nearby return
        // branch or overpass must not skip a distant portion of the route at an intersection.
        val reach=minOf(65.0,interval.coerceAtLeast(0)*.035+tolerance,step*1.5+tolerance)
        if(diagnosticEvent!=null && started!=null && length-along<=reach && prior!=null && lastFinishMiss?.let {time-it>=10_000}!=false &&
            (outsideSince!=null || finishGate.crossing(prior,q,tolerance)==null)) {
            finishGate.crossing(prior,q,tolerance+15)?.let { fraction ->
                lastFinishMiss=time
                trace("finish_gate_missed",time) { mapOf("gateToleranceM" to tolerance,"outerSinceMs" to outsideSince,
                    "gateDistanceM" to (prior+(q-prior)*fraction-finishGate.center).length()) }
            }
        }
        if(started!=null && outsideSince==null && length-along<=reach && prior!=null) {
            val finish=finishGate.crossing(prior,q,tolerance)
            if(finish!=null && followsPath(along,length,prior,prior+(q-prior)*finish,tolerance)) {
                val end=oldTime+(interval*finish).roundToLong()
                if(end>start) {
                    val ridingMs=(end-start-pausedMs).coerceAtLeast(0)
                    trace("attempt_complete",time) { mapOf("endMs" to end,"ridingMs" to ridingMs,"elapsedMs" to end-start,
                        "finishFraction" to finish,"gateToleranceM" to tolerance) }
                    candidateTraced=false
                    clearAttempt()
                    // A circuit's finish can also be the start of the next lap.
                    if((finishGate.center-startGate.center).length()<=3.0)entered=end
                    return SegmentResult(entry.id,entry.name,start,end,ridingMs)
                }
            }
        }
        val from=max(0.0,along-tolerance)
        val to=min(length,along+reach)
        val outer=min(22.0,tolerance+6)
        val pending=outsideSince
        val hit=edges.nearest(q,from,to,along,within=tolerance) {_,candidate->
            prior==null || followsPath(along,candidate.along,prior,q,if(pending==null)tolerance else outer)
        }
        val allowance=min(150.0,length*.25)
        if(pending!=null && (time-pending>25_000 || hit!=null && hit.along-outsideFromM>allowance)) {
            trace("corridor_rejected",time) { mapOf("reason" to "outer_limit","outerMs" to time-pending,
                "innerM" to tolerance,"outerM" to outer,"maxOuterProgressM" to allowance) }
            interrupt("偏离赛段或折返",pending)
            return null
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
            // already confirmed attempt provisional until it returns to the inner corridor.
            // This allowance can neither open nor finish an attempt or skip a course branch.
            if(started!=null && prior!=null) {
                val since=pending ?: oldTime
                val startM=if(pending==null)along else outsideFromM
                val nearby=hit ?: edges.nearest(q,from,to,along,within=outer) {_,candidate->
                    candidate.distance>tolerance && followsPath(along,candidate.along,prior,q,outer)
                }
                if(nearby!=null && nearby.along>=along-4 && time-since<=25_000 &&
                    nearby.along-startM<=allowance) {
                    if(pending==null)trace("corridor_pending",time) { mapOf("lateralM" to nearby.distance,
                        "innerM" to tolerance,"outerM" to outer,"maxOuterProgressM" to allowance) }
                    outsideSince=since;outsideFromM=startM;along=max(along,nearby.along)
                    return null
                }
            }
            if(started!=null)trace("corridor_rejected",time) { mapOf("reason" to "outside_ordered_corridor",
                "innerM" to tolerance,"outerM" to outer,"stepM" to step,"reachM" to reach) }
            interrupt("偏离赛段或折返",pending ?: oldTime)
            return null
        }
        if(pending!=null)trace("corridor_rejoined",time) { mapOf("outerMs" to time-pending,
            "outerProgressM" to hit.along-outsideFromM,"lateralM" to hit.distance) }
        outsideSince=null
        if(hit.along>along+1)observations++
        along=max(along,hit.along)
        if(started==null && observations>=2 && along>=min(25.0,length*.32)) {
            started=start
            trace("attempt_started",time) { mapOf("observations" to observations,"lateralM" to hit.distance,"gateToleranceM" to tolerance) }
        }
        return null
    }
}

/** Construct off the UI thread. Each position uses the spatial index, not a full course scan. */
/** Stronger evidence than a single lateral offset: sustained forward travel along the same
 * stretch, with good fixes and no jump across the course. Close parallel cycleways stay quiet. */
private class ParallelDeparture {
    private var firstAlong=0.0
    private var since=0L
    private var lastTime=0L
    private var lastAlong=0.0
    private var previous:V3?=null
    private var offset=V3(0.0,0.0,0.0)
    private var segment=-1
    private var fixes=0
    private var approachAlong:Double?=null
    private var aligned=false
    private var leaving=false

    fun clear() { previous=null;approachAlong=null;aligned=false;leaving=false;fixes=0 }
    fun observe(hit:Match, point:V3, time:Long):Boolean {
        val last=previous
        val elapsed=time-lastTime
        val lateral=point-hit.position
        if(last!=null && (elapsed !in 1..3000 || hit.segment!=segment || hit.along<lastAlong-4 ||
            (point-last).length()>6+.018*elapsed))clear()
        when {
            hit.distance<=10 -> {
                if(approachAlong==null)approachAlong=hit.along
                if(hit.along-approachAlong!!>=24)aligned=true
                leaving=false;fixes=0
            }
            hit.distance<28 -> {
                approachAlong=null
                if(aligned && previous!=null && hit.distance>offset.length()+1)leaving=true
                fixes=0
            }
            aligned && leaving && lateral.dot(offset)>0 -> {
                if(fixes==0) {since=time;firstAlong=hit.along}
                fixes++
            }
            else -> clear()
        }
        lastTime=time
        lastAlong=hit.along
        segment=hit.segment
        previous=point
        offset=lateral
        return fixes>=5 && time-since>=8000 && hit.along-firstAlong>=45
    }
}

internal class CourseNavigator(course:BikeCourse) {
    private val index=EdgeIndex(edgeList(course))
    private val length=index.edges.lastOrNull()?.end ?: 0.0
    private val cues=buildCourseCues(course,index)
    private val turns=cues.filter {it.maneuver!=null}
    var progress=CourseProgress()
        private set
    private var anchor:Match?=null
    private var lastInput:Long?=null
    private var lastGood:Long?=null
    private var lastOn:Long?=null
    private var farSince:Long?=null
    private val parallel=ParallelDeparture()
    private var nearSince:Long?=null
    private var finishSince:Long?=null
    private var relocateSince:Long?=null
    private var relocateAt=0.0
    private var finishArmed=false
    private var approachedFromOutside=false
    private var entryPoint:V3?=null
    private var entryAccuracy=0.0

    fun reset() {
        anchor=null
        approachedFromOutside=false
        finishArmed=false
        progress=CourseProgress()
        resume()
    }
    fun resume() {
        lastInput=null
        entryPoint=null
        lastGood=null
        lastOn=null
        farSince=null
        parallel.clear()
        nearSince=null
        finishSince=null
        relocateSince=null
        if(progress.state!=CourseState.ARRIVED)progress=CourseProgress()
    }
    private fun nextCue(hit:Match):LocatedCue? {
        fun next(items:List<LocatedCue>):LocatedCue? {
            var lo=0
            var hi=items.size
            while(lo<hi) {
                val mid=lo+(hi-lo)/2
                if(items[mid].position<hit.along-4 || items[mid].segment<hit.segment)lo=mid+1 else hi=mid
            }
            return items.getOrNull(lo)?.takeIf { it.segment==hit.segment }
        }
        val upcoming=next(cues) ?: return null
        if(upcoming.maneuver!=null)return upcoming
        return next(turns)?.takeIf {it.position-hit.along<=100.0} ?: upcoming
    }

    /** Choose a branch only after observed movement distinguishes separate visits to the same place. */
    private fun firstMatch(point:V3,closest:Match,accuracy:Double,near:Double):Match? {
        val start=index.edges.first().a
        val startRadius=minOf(12.0,max(6.0,accuracy),length*.12)
        if((point-start).length()<=startRadius) {
            index.nearest(point,0.0,min(40.0,length*.25))?.let { return it }
        }
        val radius=min(near,closest.distance+accuracy.coerceIn(2.0,8.0))
        // Nearby vertices on the same line do not represent different branches.
        val separation=max(12.0,2*radius+1)
        fun otherBranch(reference:Match,heading:((CourseEdge)->Boolean)?=null)=index.nearest(point,within=radius) { edge,hit ->
            abs(hit.along-reference.along)>separation && heading?.invoke(edge)!=false
        }
        if(!approachedFromOutside && closest.distance<=accuracy.coerceIn(6.0,12.0) && otherBranch(closest)==null)
            return closest

        val previous=entryPoint
        if(previous==null) {
            entryPoint=point
            entryAccuracy=accuracy
            return null
        }
        val movement=point-previous
        val distance=movement.length()
        if(distance<max(min(12.0,length*.2),entryAccuracy+accuracy))return null
        val aligned:(CourseEdge)->Boolean={ edge -> edge.delta.dot(movement)>=.75*edge.delta.length()*distance }
        val candidate=index.nearest(point,within=radius) {edge,_->aligned(edge)}
        // At a crossing, discard the approach vector and let the next fixes show the exit direction.
        entryPoint=point
        entryAccuracy=accuracy
        return candidate?.takeIf { otherBranch(it,aligned)==null }
    }
    fun update(lat:Double,lon:Double,accuracyM:Double,timeMs:Long):CourseProgress {
        if(progress.state==CourseState.ARRIVED || lastInput?.let { timeMs<=it }==true)return progress
        lastInput=timeMs
        if(lat !in -90.0..90.0 || lon !in -180.0..180.0 || accuracyM !in 0.0..40.0) {
            entryPoint=null
            parallel.clear()
            farSince=null;nearSince=null;finishSince=null;relocateSince=null
            progress=if(lastGood?.let { timeMs-it>5_000 }==true) CourseProgress()
                else progress.copy(nextCueName=null,nextCueM=null,nextCueId=null,rejoinPoint=null,landmark=null,
                    confirmingRejoin=false,deviationFixMs=null,cuePoint=null)
            return progress
        }
        if(lastGood?.let { timeMs-it>5_000 }==true) {
            entryPoint=null
            parallel.clear()
            farSince=null;nearSince=null;finishSince=null;relocateSince=null
            if(progress.state==CourseState.OFF_ROUTE) progress=CourseProgress()
        }
        lastGood=timeMs
        val point=RoutePoint(lat,lon).earthPoint()
        val near=if(progress.state==CourseState.OFF_ROUTE) (accuracyM*1.3).coerceIn(18.0,22.0)
            else max(18.0,accuracyM*1.3)
        val far=max(40.0,accuracyM*2)
        val prior=anchor
        val reach=if(lastOn==null)120.0 else (40+(timeMs-lastOn!!)*.025).coerceIn(40.0,1000.0)
        val local=prior?.let { index.nearest(point,it.along-reach,it.along+reach,it.along) }
        val closest=if(prior!=null && local!=null && local.distance<=min(8.0,accuracyM))local
            else index.nearest(point) ?: return progress
        val hit=if(prior==null) {
            if(closest.distance>near) {
                approachedFromOutside=true
                entryPoint=null
            }
            val initial=if(closest.distance<=near) firstMatch(point,closest,accuracyM,near) else null
            if(initial==null) {
                progress=CourseProgress(CourseState.JOINING,offRouteM=closest.distance)
                return progress
            }
            initial
        } else if(local!=null && local.distance<=near && local.distance<=closest.distance+min(12.0,near/2))local else closest
        val tracksParallel=if(accuracyM<=6 && closest.distance<far && (prior==null ||
            (local!=null && closest.segment==prior.segment && abs(local.along-closest.along)<=8 &&
                abs(closest.along-prior.along)<=reach))) {
            parallel.observe(closest,point,timeMs)
        } else {parallel.clear();false}
        if(hit.distance>near) {
            nearSince=null;finishSince=null;relocateSince=null
            if(closest.distance>=far) {
                val since=farSince ?: timeMs
                farSince=since
                if(timeMs-since>=3000)progress=CourseProgress(CourseState.OFF_ROUTE,
                    anchor?.let { length-it.along },closest.distance)
            } else {
                farSince=null
                if(tracksParallel)progress=CourseProgress(CourseState.OFF_ROUTE,prior?.let {length-it.along},closest.distance)
            }
            val rejoin=if(progress.state!=CourseState.OFF_ROUTE)null else when {
                local!=null && local.distance<=closest.distance+max(8.0,accuracyM) -> local
                prior==null || abs(closest.along-prior.along)<=reach+120 -> closest
                else -> null
            }
            progress=progress.copy(offRouteM=closest.distance,nextCueName=null,nextCueM=null,nextCueId=null,landmark=null,cuePoint=null,
                rejoinPoint=rejoin?.position?.coordinates(),confirmingRejoin=false,
                deviationFixMs=timeMs.takeIf { progress.state==CourseState.OFF_ROUTE && (closest.distance>=far || tracksParallel) })
            return progress
        }
        farSince=null
        if(prior!=null && lastOn!=null && abs(hit.along-prior.along)>reach) {
            // Do not jump to a distant crossing or finish line on one apparently accurate GPS spike.
            val since=relocateSince?.takeIf { abs(relocateAt-hit.along)<=100 } ?: timeMs
            relocateSince=since
            relocateAt=hit.along
            if(timeMs-since<3000) {
                finishSince=null
                progress=progress.copy(nextCueName=null,nextCueM=null,nextCueId=null,landmark=null,cuePoint=null,
                    confirmingRejoin=progress.state==CourseState.OFF_ROUTE,deviationFixMs=null)
                return progress
            }
        }
        relocateSince=null
        if(progress.state==CourseState.OFF_ROUTE) {
            val since=nearSince ?: timeMs
            nearSince=since
            if(timeMs-since<1500)return progress.copy(offRouteM=hit.distance,rejoinPoint=null,confirmingRejoin=true,deviationFixMs=null).also { progress=it }
        }
        nearSince=null
        anchor=hit
        lastOn=timeMs
        val remaining=(length-hit.along).coerceAtLeast(0.0)
        if(remaining>=min(50.0,length*.55))finishArmed=true
        val arrivalRadius=minOf(max(12.0,accuracyM),22.0,length*.22)
        val last=index.edges.last()
        val nearFinish=finishArmed && hit.segment==last.segment && remaining<=arrivalRadius &&
            arcM((point-last.b).length())<=arrivalRadius
        if(nearFinish) {
            val since=finishSince ?: timeMs
            finishSince=since
            if(timeMs-since>=2000) {
                progress=CourseProgress(CourseState.ARRIVED,0.0,hit.distance)
                return progress
            }
        } else finishSince=null
        val cue=nextCue(hit)
        val rejoinedUntil=when {
            progress.state==CourseState.OFF_ROUTE -> timeMs+2_600
            progress.rejoinedUntilMs>timeMs -> progress.rejoinedUntilMs
            else -> 0L
        }
        progress=CourseProgress(CourseState.ON_ROUTE,remaining,hit.distance,cue?.name,
            cue?.let { max(0.0,it.position-hit.along) },cue?.id,cuePoint=cue?.point,rejoinedUntilMs=rejoinedUntil,landmark=cue?.landmark)
        return progress
    }
}
