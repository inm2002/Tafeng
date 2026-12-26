package cn.roadmeter

import kotlin.math.*

internal enum class CourseState { WAITING, JOINING, ON_ROUTE, OFF_ROUTE, ARRIVED }
internal enum class DeviationPhase { OFF_ROUTE, CONFIRMING, REJOINED }
internal data class CourseProgress(
    val state:CourseState=CourseState.WAITING, val remainingM:Double?=null, val offRouteM:Double?=null,
    val nextCueName:String?=null, val nextCueM:Double?=null, val nextCueId:String?=null, val rejoinPoint:RoutePoint?=null,val cuePoint:RoutePoint?=null,
    val rejoinedUntilMs:Long=0, val confirmingRejoin:Boolean=false, val deviationFixMs:Long?=null,
    val landmark:String?=null, val rejoinApproach:Boolean=false,
    // ON_ROUTE is debounced. The last matched distance is not necessarily a current fix.
    val matchPending:Boolean=false, val followingTurn:FollowingTurn?=null
) {
    val maneuver=CourseManeuver.parse(nextCueName)
    fun deviationNotice(guiding:Boolean, turnVisible:Boolean, now:Long):DeviationPhase? = when {
        !guiding || matchPending -> null
        rejoinApproach && turnVisible -> null
        state==CourseState.OFF_ROUTE -> if(confirmingRejoin) DeviationPhase.CONFIRMING else DeviationPhase.OFF_ROUTE
        state==CourseState.ON_ROUTE && !turnVisible && now<rejoinedUntilMs -> DeviationPhase.REJOINED
        else -> null
    }
}

/** Gap is measured along the route from the first junction, never from the bike. */
internal data class FollowingTurn(val turn:CourseTurn, val gapM:Double) {
    val meters get() = (gapM / 5).roundToInt() * 5
    val hint get() = "随后 $meters 米"+turn.label
}

/** Show a second maneuver only if the rider would have at most eight seconds to react. */
internal fun CourseProgress.upcomingTurn(speedKmh:Double?):FollowingTurn? {
    val next=followingTurn ?: return null
    if(state!=CourseState.ON_ROUTE || matchPending || rejoinApproach || confirmingRejoin || rejoinedUntilMs!=0L ||
        (nextCueM ?: return null) !in 0.0..100.0 || speedKmh==null || !speedKmh.isFinite())return null
    return next.takeIf { it.gapM<=speedKmh / 3.6 * 8 + 0.5 }
}

/** Keep the last accepted position for matching, never its instructions or return notice. */
private fun CourseProgress.withoutMatch(
    distance:Double?=offRouteM, rejoin:RoutePoint?=null, confirming:Boolean=false, deviationTime:Long?=null
) = CourseProgress(state, remainingM, distance, rejoinPoint=rejoin, confirmingRejoin=confirming,
    deviationFixMs=deviationTime, matchPending=state==CourseState.ON_ROUTE)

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
private fun edgeList(course:BikeCourse,from:Double=0.0,to:Double=Double.POSITIVE_INFINITY,
                     checkActive:(()->Unit)?=null):List<CourseEdge> {
    val edges=ArrayList<CourseEdge>()
    var total=0.0
    course.segments.forEachIndexed { segment,points ->
        var previous:V3?=null
        for((i,point) in points.withIndex()) {
            if(checkActive!=null && i%256==0)checkActive()
            val current=if(point.lat in -90.0..90.0 && point.lon.isFinite())point.earthPoint() else null
            val prior=previous
            if(prior!=null && current!=null) {
                val edge=CourseEdge(prior,current,total,segment)
                if(edge.length>.02 && edge.length<PI*earthM-1) {
                    if(edge.end>=from)edges.add(edge)
                    total=edge.end
                    if(total>to)return edges
                }
            }
            previous=current
        }
    }
    return edges
}

/** Read-only view of the same spherical edges and along-track distances as live navigation. */
internal class CourseWindow(course:BikeCourse,private val from:Double,private val to:Double,checkActive:()->Unit) {
    private val edges=edgeList(course,from,to,checkActive)
    private val index=EdgeIndex(edges)

    fun centers(spacing:Double,limit:Int):List<RoutePoint> = buildList {
        require(spacing>0)
        var next=from
        for((i,edge) in edges.withIndex()) {
            if(edge.start>=to)break
            if(edge.segment!=edges.getOrNull(i-1)?.segment)next=max(edge.start,from)
            val end=min(edge.end,to)
            fun addAt(distance:Double) {
                require(size<limit)
                val left=sin((edge.end-distance)/earthM)
                val right=sin((distance-edge.start)/earthM)
                add((edge.a*left+edge.b*right).coordinates())
            }
            while(next<=end) { addAt(next); next+=spacing }
            if((end==to || edge.segment!=edges.getOrNull(i+1)?.segment) && next-end<spacing/2)addAt(end)
        }
    }

    data class Projection(val aheadM:Double,val offsetM:Double)

    fun project(point:RoutePoint,radius:Double):Projection? {
        val q=point.earthPoint()
        val hit=index.nearest(q,from,to,within=radius) { edge,candidate ->
            // A point behind the rider projects to the beginning of every subsequent short
            // edge. Keep a clamped endpoint only if it is a genuine local minimum at a corner.
            if(candidate.along<=from)return@nearest false
            val start=candidate.along==edge.start
            if(!start && candidate.along!=edge.end)return@nearest true
            val i=edges.binarySearchBy(edge.start) { it.start }
            val neighbor=edges.getOrNull(if(start)i-1 else i+1)
            if(neighbor!=null && neighbor.segment==edge.segment)neighbor.nearest(q).along==candidate.along
            else abs((q-candidate.position).dot(edge.delta))/edge.length < 1.0
        } ?: return null
        return Projection(hit.along-from,hit.distance)
    }
}

private fun signedTurn(first:V3,second:V3,up:V3):Double =
    Math.toDegrees(atan2(up.dot(first.cross(second))/earthM,first.dot(second)))

private inline fun <T:Any> mapCourseCues(course:BikeCourse,index:EdgeIndex,
                                        place:(Int,CourseCue,Match)->T):List<T> {
    val earlierVisits=HashMap<RoutePoint,Double>()
    return course.cues.mapIndexedNotNull { n,cue ->
        val position=cue.point.earthPoint()
        val nearest=index.nearest(position) ?: return@mapIndexedNotNull null
        if(nearest.distance>65 || cue.name.isBlank())return@mapIndexedNotNull null
        // GPX routes may name the same junction on more than one visit to a circuit.
        val later=earlierVisits[cue.point]?.let { previous->index.nearest(position,from=previous+12) }
        val match=later?.takeIf { it.distance<=nearest.distance+3 } ?: nearest
        earlierVisits[cue.point]=match.along
        place(n,cue,match)
    }
}

/** Keep the original GPX waypoint and its visit, before navigation derives bends and combines prompts. */
internal data class PlacedCourseCue(val cue:CourseCue,val segment:Int,val distanceM:Double)

internal fun placedCourseCues(course:BikeCourse):List<PlacedCourseCue> {
    if(course.cues.isEmpty())return emptyList()
    return mapCourseCues(course,EdgeIndex(edgeList(course))) { _,cue,match ->
        PlacedCourseCue(cue,match.segment,match.along)
    }
}

private fun buildCourseCues(course:BikeCourse,index:EdgeIndex):List<LocatedCue> {
    val explicit=mapCourseCues(course,index) { n,cue,match ->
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
    fun lateral(p:V3)=(p-center-forward*signed(p)).length()
    fun crossing(from:V3,to:V3,tolerance:Double,minForward:Double=.45):Double? {
        val before=signed(from)
        val after=signed(to)
        val delta=to-from
        if(before>0.02 || after<-.02 || after-before<max(.5,delta.length()*minForward))return null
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
    // A coarse GPX may represent a curved road with long chords. Only consider the final
    // gently aligned chords, after most of the segment has already been matched normally.
    private val sparseFinishFrom=run {
        val last=edges.edges.lastOrNull() ?: return@run Double.POSITIVE_INFINITY
        if((last.b-edges.edges.first().a).length()<80.0)return@run Double.POSITIVE_INFINITY
        var from=length
        val limit=length-min(250.0,length*.15)
        for(edge in edges.edges.asReversed()) {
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
    private var previous:V3?=null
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

    private fun pointAt(distance:Double):V3 {
        val track=edges.edges
        val index=track.binarySearchBy(distance) { it.end }
        val edge=track[if(index<0)(-index-1).coerceAtMost(track.lastIndex) else index]
        return edge.point(((distance-edge.start)/edge.length).coerceIn(0.0,1.0))
    }

    /** Check the section between fixes too. At a crossing, two on-line fixes can skip a bend. */
    private fun followsPath(from:Double,to:Double,a:V3,b:V3,tolerance:Double):Boolean {
        if(to-from<=tolerance)return true
        val chord=b-a
        val squaredLength=chord.dot(chord)
        var distance=from+5.0
        while(distance<to) {
            val point=pointAt(distance)
            val fraction=if(squaredLength>0) ((point-a).dot(chord)/squaredLength).coerceIn(0.0,1.0) else 0.0
            if((point-(a+chord*fraction)).length()>tolerance)return false
            distance+=5.0
        }
        return true
    }

    // On the last/first few metres traces may cross at a lateral offset. Widen only the
    // position check; the shape and length of the intervening course must still match.
    private fun followsGateLeg(from:Double,to:Double,a:V3,b:V3,inner:Double,width:Double):Boolean =
        to-from<=(b-a).length()*1.35+3.0 && followsPath(from,to,a,b,width) &&
            followsPath(from,to,pointAt(from),pointAt(to),inner)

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

    private fun tracksSparseLeg(hit:Match,prior:V3,q:V3,step:Double,tolerance:Double,width:Double):Boolean {
        val advance=hit.along-along
        val lateralShift=(q-hit.position)-(prior-pointAt(along))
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
            val candidate=edges.nearest(q,from,to,along,within=endpointWidth)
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
        val hit=edges.nearest(q,from,to,along,within=tolerance) {_,candidate->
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
                val nearby=hit ?: edges.nearest(q,from,to,along,within=width) {_,candidate->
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
                    diagnosticEvent!=null && edges.nearest(q,from,to,along,within=outer)!=null -> "path_discontinuous"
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

/** The usual two-second arrival window misses a rider who continues past the destination.
 * Require a precise approach, a crossing, then a separate fix continuing beyond the line. */
private class CourseFinishPass(private val gate: SegmentGate) {
    private data class Fix(val point: V3, val time: Long, val offset: Double)
    private var approach: Fix? = null
    private var crossing: Fix? = null
    val hasApproach get() = approach != null

    fun clear() { approach = null; crossing = null }

    fun observe(point: V3, time: Long, accuracy: Double): Boolean {
        val offset = gate.signed(point)
        if (accuracy > 8 || gate.lateral(point) > 8 || offset !in -45.0..70.0) {
            clear()
            return false
        }
        // Always advance the last pre-line fix, including just before the destination.
        // With two-second updates an older fix may already be four seconds behind.
        if (offset < -.02) {
            approach = Fix(point, time, offset)
            crossing = null
            return false
        }
        val start = approach ?: return false
        val crossed = crossing
        val previous = crossed ?: start
        val elapsed = time - previous.time
        val step = (point - previous.point).length()
        if (elapsed !in 1..3000 || step > 4 + .020 * elapsed) {
            clear()
            return false
        }
        if (crossed == null) {
            if (gate.crossing(start.point, point, 8.0, .85) != null) {
                crossing = Fix(point, time, offset)
            }
            return false
        }
        return elapsed >= 500 && time - start.time >= 1500 && offset >= 10 &&
            offset - crossed.offset >= max(4.0, step * .80)
    }
}

internal class CourseNavigator(course:BikeCourse) {
    private val index=EdgeIndex(edgeList(course))
    private val length=index.edges.lastOrNull()?.end ?: 0.0
    private val cues=buildCourseCues(course,index)
    private val turns=cues.filter {it.maneuver!=null}
    private val finishPass = index.edges.lastOrNull()?.let { last ->
        // Estimate the arrival heading on this continuous leg only. A final GPS jitter
        // or a gap between track segments must not create a virtual finish line.
        routePointAt(length - 12, last.segment)?.let { last.b - it }
            ?.takeIf { it.length() >= 10 }?.let { CourseFinishPass(SegmentGate(last.b, it)) }
    }
    var progress=CourseProgress()
        private set
    private var anchor:Match?=null
    private var lastInput:Long?=null
    private var lastGood:Long?=null
    private var lastOn:Long?=null
    private var farSince:Long?=null
    private val parallel=ParallelDeparture()
    private var nearSince:Long?=null
    private var awaitingRejoin=false
    private var nearPoint:V3?=null
    private var nearAccuracy=0.0
    private var wrongWayNearRoute=false
    private var passedRejoinCue:String?=null
    private data class ApproachFix(val point:V3,val accuracy:Double,val time:Long)
    private var approachFix:ApproachFix?=null
    private var approachHeading:V3?=null
    private var headingTime=0L
    private var finishSince:Long?=null
    private var relocateSince:Long?=null
    private var relocateAt=0.0
    private var finishArmed=false
    private var approachedFromOutside=false
    private var entryPoint:V3?=null
    private var entryAccuracy=0.0

    fun reset() {
        anchor=null
        awaitingRejoin=false
        passedRejoinCue=null
        approachedFromOutside=false
        finishArmed=false
        progress=CourseProgress()
        resume()
    }
    fun resume() {
        lastInput=null
        finishPass?.clear()
        resetApproach()
        entryPoint=null
        lastGood=null
        lastOn=null
        farSince=null
        parallel.clear()
        clearRejoinWindow()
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
            if(passedRejoinCue!=null && items.getOrNull(lo)?.id==passedRejoinCue)lo++
            return items.getOrNull(lo)?.takeIf { it.segment==hit.segment }
        }
        val upcoming=next(cues) ?: return null
        if(upcoming.maneuver!=null)return upcoming
        return next(turns)?.takeIf {it.position-hit.along<=100.0} ?: upcoming
    }
    private fun followingTurn(cue:LocatedCue,hit:Match,accuracyM:Double):FollowingTurn? {
        if(cue.position-hit.along>100 || accuracyM>15 || hit.distance>15)return null
        fun eligible(turn:CourseTurn?)=when(turn) {
            null, CourseTurn.STRAIGHT, CourseTurn.ROUNDABOUT, CourseTurn.EXIT_ROUNDABOUT, CourseTurn.UTURN -> false
            else -> true
        }
        if(!eligible(cue.maneuver?.turn))return null
        // Do not skip an intervening instruction, cross a track break or pick between conflicting cues.
        val index=turns.binarySearchBy(cue.position) { it.position }
        if(turns.getOrNull(index)?.id!=cue.id || turns.getOrNull(index-1)?.position==cue.position)return null
        val next=turns.getOrNull(index+1) ?: return null
        val turn=next.maneuver?.turn ?: return null
        if(next.segment!=cue.segment || !eligible(turn) || turns.getOrNull(index+2)?.position==next.position)return null
        val gap=next.position-cue.position
        if(gap !in max(15.0,accuracyM*2)..70.0)return null
        return FollowingTurn(turn,gap)
    }
    private fun clearRejoinWindow() {
        nearPoint=null
        nearSince=null
        wrongWayNearRoute=false
    }

    /** A fix inside the corridor starts an observation window. The next displacement must
     * follow a directed edge, advance onto its geometry, and stay close to that same road. */
    private fun rejoinMatch(point:V3,accuracy:Double,time:Long,prior:Match,reach:Double):Pair<Match,V3>? {
        val from=nearPoint
        val since=nearSince
        fun restart() { nearPoint=point;nearAccuracy=accuracy;nearSince=time }
        if(from==null || since==null || time-since>8000) {restart();wrongWayNearRoute=false;return null}
        val move=point-from
        val distance=move.length()
        if(time-since<1500 || distance<max(4.5,max(accuracy,nearAccuracy)*1.18))return null
        if(distance>6+.021*(time-since)) {restart();return null}
        val tolerance=(accuracy*1.35).coerceIn(7.0,17.0)
        fun follows(vector:V3)=vector.dot(move)>=.9*vector.length()*distance
        val aligned:(CourseEdge,Match)->Boolean={edge,hit ->
            follows(edge.delta) &&
                // A projection clamped to a junction ahead cannot prove the rider is on its exit.
                (hit.along!=edge.start || (point-hit.position).dot(move)>=-1.0*distance) &&
                (hit.position-from).dot(move)>=distance*distance*.55 &&
                // A two-metre kink in a sampled GPX is not a second road across an intersection.
                (edge.length>=8 || listOfNotNull(
                    routePointAt(hit.along-8,hit.segment)?.let {hit.position-it},
                    routePointAt(hit.along+8,hit.segment)?.let {it-hit.position}
                ).any {it.length()>4 && follows(it)})
        }
        val global=index.nearest(point,within=tolerance,anchor=prior.along,accept=aligned)
        if(global==null) {restart();wrongWayNearRoute=true;return null}
        wrongWayNearRoute=false
        val local=index.nearest(point,prior.along-reach,prior.along+reach,prior.along,
            within=min(tolerance,global.distance+3),accept=aligned)
        return (local ?: global) to move
    }

    private fun routePointAt(distance:Double,segment:Int):V3? {
        val edges=index.edges
        var lo=0
        var hi=edges.lastIndex
        while(lo<hi) {
            val mid=(lo+hi)/2
            if(edges[mid].end<distance)lo=mid+1 else hi=mid
        }
        val edge=edges[lo]
        if(edge.segment!=segment || distance !in edge.start..edge.end)return null
        return edge.point((distance-edge.start)/edge.length)
    }

    private fun nearestTurn(hit:Match,radius:Double):LocatedCue? {
        if(turns.isEmpty())return null
        val insertion=turns.binarySearchBy(hit.along) {it.position}.let {if(it<0) -it-1 else it}
        return listOfNotNull(turns.getOrNull(insertion-1),turns.getOrNull(insertion))
            .filter {it.segment==hit.segment && abs(it.position-hit.along)<=radius}
            .minByOrNull {abs(it.position-hit.along)}
    }

    /** If the rider came straight onto the exit of the original turn, its old approach
     * instruction no longer applies. Include a cue just behind this fix in case the next fix jitters. */
    private fun passedTurn(hit:Match,heading:V3):String? {
        val next=nearestTurn(hit,12.0) ?: return null
        val at=next.point.earthPoint()
        val before=routePointAt(next.position-12,next.segment) ?: return null
        val after=routePointAt(next.position+12,next.segment) ?: return null
        val incoming=at-before
        val outgoing=after-at
        val followsExit=outgoing.dot(heading)/(outgoing.length()*heading.length())
        val followsEntry=incoming.dot(heading)/(incoming.length()*heading.length())
        return next.id.takeIf { followsExit>.9 && followsExit-followsEntry>.1 }
    }

    private fun resetApproach() {
        approachFix=null
        approachHeading=null
    }
    private fun observeApproach(point:V3,accuracy:Double,time:Long):V3? {
        if(accuracy>9.0) {resetApproach();return null}
        val old=approachFix
        if(old==null || time-old.time>4000) {
            approachFix=ApproachFix(point,accuracy,time)
            approachHeading=null
        } else {
            val move=point-old.point
            if(move.length()>=max(7.0,1.5*max(old.accuracy,accuracy))) {
                approachHeading=move.takeIf {it.length()<=4+.020*(time-old.time)}
                headingTime=time
                approachFix=ApproachFix(point,accuracy,time)
            }
        }
        return approachHeading?.takeIf {time-headingTime<=1800}
    }

    /** A rider approaching a known junction from a side street can need a different turn.
     * Offer it while still off route; only travel on an outgoing edge confirms the rejoin. */
    private fun approachTurn(hit:Match,point:V3,heading:V3,accuracy:Double):Pair<LocatedCue,Double>? {
        val cue=nearestTurn(hit,20.0) ?: return null
        // Roundabout/exit geometry can contain several different decision points.
        when(cue.maneuver?.turn) {
            CourseTurn.LEFT,CourseTurn.RIGHT,CourseTurn.SHARP_LEFT,CourseTurn.SHARP_RIGHT,
            CourseTurn.LEFT_BEND,CourseTurn.RIGHT_BEND,CourseTurn.FORK_LEFT,CourseTurn.FORK_RIGHT -> Unit
            else -> return null
        }
        val center=cue.point.earthPoint()
        val toJunction=center-point
        val distance=toJunction.length()
        if(distance !in 1.0..18.0)return null
        val toward=toJunction.dot(heading)/(distance*heading.length())
        if(toward<.92 || distance*sqrt(max(0.0,1-toward*toward))>accuracy.coerceIn(3.0,6.0))return null
        val before=routePointAt(cue.position-12,cue.segment) ?: return null
        val after=routePointAt(cue.position+12,cue.segment) ?: return null
        val incoming=center-before
        if(incoming.dot(heading)>.8*incoming.length()*heading.length())return null
        val otherVisit=index.nearest(center,within=max(7.0,accuracy)) {_,candidate ->
            candidate.segment!=cue.segment || abs(candidate.along-cue.position)>25.0
        }
        if(otherVisit!=null)return null
        val angle=signedTurn(heading,after-center,center)
        if(abs(angle) !in 32.0..145.0)return null
        val action=if(angle>0.0) CourseTurn.LEFT else CourseTurn.RIGHT
        return cue.copy(name=action.spoken,id="rejoin-${cue.id}-${action.clip}",landmark=null) to distance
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
            finishPass?.clear()
            entryPoint=null
            resetApproach()
            parallel.clear()
            farSince=null;clearRejoinWindow();finishSince=null;relocateSince=null
            progress=if(lastGood?.let { timeMs-it>5_000 }==true) CourseProgress()
                else progress.withoutMatch()
            return progress
        }
        if(lastGood?.let { timeMs-it>5_000 }==true) {
            entryPoint=null
            resetApproach()
            parallel.clear()
            farSince=null;clearRejoinWindow();finishSince=null;relocateSince=null
            if(progress.state==CourseState.OFF_ROUTE) progress=CourseProgress()
        }
        lastGood=timeMs
        val point=RoutePoint(lat,lon).earthPoint()
        val approach=if(awaitingRejoin)observeApproach(point,accuracyM,timeMs) else null
        val near=if(awaitingRejoin) (accuracyM*1.3).coerceIn(18.0,22.0)
            else max(18.0,accuracyM*1.3)
        val far=max(40.0,accuracyM*2)
        val prior=anchor
        if(awaitingRejoin && progress.state!=CourseState.OFF_ROUTE)
            progress=CourseProgress(CourseState.OFF_ROUTE,prior?.let {length-it.along})
        val reach=if(lastOn==null)120.0 else (40+(timeMs-lastOn!!)*.025).coerceIn(40.0,1000.0)
        val local=prior?.let { index.nearest(point,it.along-reach,it.along+reach,it.along) }
        val closest=if(prior!=null && local!=null && local.distance<=min(8.0,accuracyM))local
            else index.nearest(point) ?: return progress
        var hit=if(prior==null) {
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
        // Just past a loop's finish the first edge can be closer than the endpoint.
        // Only continue an existing approach on the final leg. Keep the normal hit
        // for all other navigation, including relocation if the crossing fails.
        val finishHit = if (finishPass?.hasApproach == true && prior != null && local != null &&
            length - prior.along <= 50 && prior.segment == index.edges.last().segment &&
            local.along == length && abs(hit.along - prior.along) > reach) local else hit
        if (finishArmed && !awaitingRejoin && prior != null && lastOn != null &&
            finishHit.segment == index.edges.last().segment && length - finishHit.along <= 50 &&
            abs(finishHit.along - prior.along) <= reach) {
            if (finishPass?.observe(point, timeMs, accuracyM) == true) {
                progress = CourseProgress(CourseState.ARRIVED, 0.0, finishHit.distance)
                return progress
            }
        } else finishPass?.clear()
        val tracksParallel=if(accuracyM<=6 && closest.distance<far && (prior==null ||
            (local!=null && closest.segment==prior.segment && abs(local.along-closest.along)<=8 &&
                abs(closest.along-prior.along)<=reach))) {
            parallel.observe(closest,point,timeMs)
        } else {parallel.clear();false}
        if(hit.distance>near) {
            clearRejoinWindow();finishSince=null;relocateSince=null
            if(closest.distance>=far) {
                val since=farSince ?: timeMs
                farSince=since
                if(timeMs-since>=3000)progress=CourseProgress(CourseState.OFF_ROUTE,
                    anchor?.let { length-it.along },closest.distance)
            } else {
                farSince=null
                if(tracksParallel)progress=CourseProgress(CourseState.OFF_ROUTE,prior?.let {length-it.along},closest.distance)
            }
            if(progress.state==CourseState.OFF_ROUTE)awaitingRejoin=true
            val rejoin=if(!awaitingRejoin)null else when {
                local!=null && local.distance<=closest.distance+max(8.0,accuracyM) -> local
                prior==null || abs(closest.along-prior.along)<=reach+120 -> closest
                else -> null
            }
            progress=progress.withoutMatch(distance=closest.distance,rejoin=rejoin?.position?.coordinates(),
                deviationTime=timeMs.takeIf { progress.state==CourseState.OFF_ROUTE && (closest.distance>=far || tracksParallel) })
            return progress
        }
        farSince=null
        var rejoinHeading:V3?=null
        if(awaitingRejoin && prior!=null) {
            val directed=rejoinMatch(point,accuracyM,timeMs,prior,reach)
            if(directed==null) {
                finishSince=null
                val turn=approach?.let {approachTurn(hit,point,it,accuracyM)}
                progress=progress.copy(offRouteM=closest.distance,rejoinPoint=null,confirmingRejoin=!wrongWayNearRoute,
                    deviationFixMs=null,rejoinApproach=turn!=null,nextCueId=turn?.first?.id,nextCueName=turn?.first?.name,
                    cuePoint=turn?.first?.point,nextCueM=turn?.second,landmark=null)
                return progress
            }
            hit=directed.first
            rejoinHeading=directed.second
        }
        if(prior!=null && lastOn!=null && abs(hit.along-prior.along)>reach) {
            // Do not jump to a distant crossing or finish line on one apparently accurate GPS spike.
            val since=relocateSince?.takeIf { abs(relocateAt-hit.along)<=100 } ?: timeMs
            relocateSince=since
            relocateAt=hit.along
            if(timeMs-since<3000) {
                finishSince=null
                progress=progress.withoutMatch(rejoin=progress.rejoinPoint,confirming=progress.state==CourseState.OFF_ROUTE)
                return progress
            }
        }
        relocateSince=null
        if(rejoinHeading!=null) {
            passedRejoinCue=passedTurn(hit,rejoinHeading)
            awaitingRejoin=false
            resetApproach()
        }
        clearRejoinWindow()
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
            cue?.let { max(0.0,it.position-hit.along) },cue?.id,cuePoint=cue?.point,rejoinedUntilMs=rejoinedUntil,landmark=cue?.landmark,
            followingTurn=cue?.let { followingTurn(it,hit,accuracyM) })
        return progress
    }
}
