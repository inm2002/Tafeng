package cn.roadmeter

import kotlin.math.*

internal enum class CourseState { WAITING, ON_ROUTE, OFF_ROUTE, ARRIVED }
internal data class CourseProgress(
    val state:CourseState=CourseState.WAITING, val remainingM:Double?=null, val offRouteM:Double?=null,
    val nextCueName:String?=null, val nextCueM:Double?=null, val nextCueId:String?=null, val rejoinPoint:RoutePoint?=null
)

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
    fun nearest(q:V3,from:Double=0.0,to:Double=Double.POSITIVE_INFINITY,anchor:Double?=null):Match? {
        var best:Match?=null
        fun breaksTie(hit:Match,old:Match):Boolean {
            if(anchor==null)return hit.along<old.along
            val forward=hit.along>=anchor-1
            val oldForward=old.along>=anchor-1
            return if(forward!=oldForward)forward else abs(hit.along-anchor)<abs(old.along-anchor)
        }
        fun visit(n:Node,bound:Double) {
            if(edges[n.first].start>to || edges[n.until-1].end<from) return
            val limit=(best?.distance ?: Double.POSITIVE_INFINITY)+.02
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
                if(hit.along !in from..to)continue
                val old=best
                if(old==null || hit.distance<old.distance-.02 ||
                    (abs(hit.distance-old.distance)<=.02 && breaksTie(hit,old))) best=hit
            }
        }
        root?.let {visit(it,it.bound(q))}
        return best
    }
}

private data class LocatedCue(val position:Double,val segment:Int,val name:String,val id:String)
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
        LocatedCue(match.along,match.segment,cue.name,"point-$n")
    }.sortedBy { it.position }
    val result=explicit.toMutableList()
    val namedBySegment=explicit.groupBy { it.segment }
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
            while(firstExplicit<named.size && named[firstExplicit].position<pos-50)firstExplicit++
            if(firstExplicit<named.size && named[firstExplicit].position<=pos+50)continue
            val before=at(pos-8,first,after)
            val beyond=at(pos+8,first,after)
            val entering=e.a-before
            val leaving=beyond-e.a
            val turn=signedTurn(entering,leaving,e.a)
            if(abs(turn) !in 50.0..150.0)continue
            val beforeHeading=before-at(pos-32,first,after)
            val afterHeading=at(pos+32,first,after)-beyond
            if(abs(signedTurn(beforeHeading,entering,e.a))>18 || abs(signedTurn(leaving,afterHeading,e.a))>18)continue
            result.add(LocatedCue(pos,segment,if(turn>0)"路线向左弯" else "路线向右弯","bend-$i"))
            nextTest=pos+45
        }
        first=after
    }
    return result.sortedBy { it.position }
}

/** Construct off the UI thread. Each position uses the spatial index, not a full course scan. */
internal class CourseNavigator(course:BikeCourse) {
    private val index=EdgeIndex(edgeList(course))
    private val length=index.edges.lastOrNull()?.end ?: 0.0
    private val cues=buildCourseCues(course,index)
    var progress=CourseProgress()
        private set
    private var anchor:Match?=null
    private var lastInput:Long?=null
    private var lastGood:Long?=null
    private var lastOn:Long?=null
    private var farSince:Long?=null
    private var nearSince:Long?=null
    private var finishSince:Long?=null
    private var relocateSince:Long?=null
    private var relocateAt=0.0
    private var finishArmed=false

    fun reset() {
        anchor=null
        finishArmed=false
        progress=CourseProgress()
        resume()
    }
    fun resume() {
        lastInput=null
        lastGood=null
        lastOn=null
        farSince=null
        nearSince=null
        finishSince=null
        relocateSince=null
        if(progress.state!=CourseState.ARRIVED)progress=CourseProgress()
    }
    private fun nextCue(hit:Match):LocatedCue? {
        var lo=0
        var hi=cues.size
        while(lo<hi) {
            val mid=lo+(hi-lo)/2
            if(cues[mid].position<hit.along-4)lo=mid+1 else hi=mid
        }
        while(lo<cues.size && cues[lo].segment<hit.segment)lo++
        return cues.getOrNull(lo)?.takeIf { it.segment==hit.segment }
    }
    fun update(lat:Double,lon:Double,accuracyM:Double,timeMs:Long):CourseProgress {
        if(progress.state==CourseState.ARRIVED || lastInput?.let { timeMs<=it }==true)return progress
        lastInput=timeMs
        if(lat !in -90.0..90.0 || lon !in -180.0..180.0 || accuracyM !in 0.0..40.0) {
            farSince=null;nearSince=null;finishSince=null;relocateSince=null
            progress=if(lastGood?.let { timeMs-it>15_000 }==true) CourseProgress()
                else progress.copy(nextCueName=null,nextCueM=null,nextCueId=null,rejoinPoint=null)
            return progress
        }
        if(lastGood?.let { timeMs-it>10_000 }==true) {
            farSince=null;nearSince=null;finishSince=null;relocateSince=null
        }
        lastGood=timeMs
        val point=RoutePoint(lat,lon).earthPoint()
        val near=max(18.0,accuracyM*1.3)
        val far=max(40.0,accuracyM*2)
        val prior=anchor
        val reach=if(lastOn==null)120.0 else (40+(timeMs-lastOn!!)*.025).coerceIn(40.0,1000.0)
        val local=if(prior==null) index.nearest(point,0.0,40.0)
            else index.nearest(point,prior.along-reach,prior.along+reach,prior.along)
        val closest=if(prior!=null && local!=null && local.distance<=min(8.0,accuracyM))local
            else index.nearest(point) ?: return progress
        val hit=if(local!=null && local.distance<=near && local.distance<=closest.distance+min(12.0,near/2))local else closest
        if(hit.distance>near) {
            nearSince=null;finishSince=null;relocateSince=null
            if(closest.distance>=far) {
                val since=farSince ?: timeMs
                farSince=since
                if(timeMs-since>=3000)progress=CourseProgress(CourseState.OFF_ROUTE,
                    anchor?.let { length-it.along },closest.distance)
            } else farSince=null
            val rejoin=if(progress.state!=CourseState.OFF_ROUTE)null else when {
                local!=null && local.distance<=closest.distance+max(8.0,accuracyM) -> local
                prior==null || abs(closest.along-prior.along)<=reach+120 -> closest
                else -> null
            }
            progress=progress.copy(offRouteM=closest.distance,nextCueName=null,nextCueM=null,nextCueId=null,
                rejoinPoint=rejoin?.position?.coordinates())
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
                progress=progress.copy(nextCueName=null,nextCueM=null,nextCueId=null)
                return progress
            }
        }
        relocateSince=null
        if(progress.state==CourseState.OFF_ROUTE) {
            val since=nearSince ?: timeMs
            nearSince=since
            if(timeMs-since<1500)return progress.copy(offRouteM=hit.distance,rejoinPoint=null).also { progress=it }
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
        progress=CourseProgress(CourseState.ON_ROUTE,remaining,hit.distance,cue?.name,
            cue?.let { max(0.0,it.position-hit.along) },cue?.id)
        return progress
    }
}
