package cn.roadmeter

import kotlin.math.*

private const val earthM=6_371_000.0
internal const val PROJECTION_TIE_M = .02
private fun arcM(chord:Double)=2*earthM*asin((chord/(2*earthM)).coerceIn(0.0,1.0))
internal data class EarthVector(val x:Double,val y:Double,val z:Double) {
    fun dot(p:EarthVector)=x*p.x+y*p.y+z*p.z
    fun length()=sqrt(dot(this))
    fun arcDistanceTo(other: EarthVector) = arcM((this - other).length())
    operator fun minus(p:EarthVector)=EarthVector(x-p.x,y-p.y,z-p.z)
    operator fun plus(p:EarthVector)=EarthVector(x+p.x,y+p.y,z+p.z)
    operator fun times(v:Double)=EarthVector(x*v,y*v,z*v)
    fun cross(p:EarthVector)=EarthVector(y*p.z-z*p.y,z*p.x-x*p.z,x*p.y-y*p.x)
    fun coordinates()=RoutePoint(Math.toDegrees(atan2(z,hypot(x,y))),Math.toDegrees(atan2(y,x)))
}
internal fun RoutePoint.earthPoint():EarthVector {
    val latRad=Math.toRadians(lat)
    val lonRad=Math.toRadians(lon)
    return EarthVector(earthM*cos(latRad)*cos(lonRad),earthM*cos(latRad)*sin(lonRad),earthM*sin(latRad))
}
internal data class EdgeMatch(val distance:Double,val along:Double,val segment:Int,val position:EarthVector) {
    fun coincidesWith(other: EdgeMatch) = (position - other.position).length() <= PROJECTION_TIE_M
}
internal class CourseEdge(val a:EarthVector,val b:EarthVector,val start:Double,val segment:Int) {
    val delta=b-a
    private val chord=delta.length()
    val length=arcM(chord)
    val end=start+length
    // An arc may extend outside its endpoints' Cartesian bounding box by at most its sagitta.
    val sag=2*earthM*sin(length/(4*earthM)).pow(2)
    private val mid=(a+b)*.5

    fun pointAt(distance: Double) = point(((distance - start) / length).coerceIn(0.0, 1.0))

    private fun point(fraction:Double):EarthVector {
        val p=a+delta*fraction
        return p*(earthM/p.length())
    }
    fun nearest(q:EarthVector):EdgeMatch {
        val projection=q.dot(mid)
        val fraction=if(projection<=0) {
            if(q.dot(delta)>0)1.0 else 0.0
        } else (.5+q.dot(delta)*mid.dot(mid)/(projection*chord*chord)).coerceIn(0.0,1.0)
        val p=when(fraction) {0.0->a; 1.0->b; else->point(fraction)}
        val along=when(fraction) {0.0->start; 1.0->end; else->start+p.arcDistanceTo(a)}
        return EdgeMatch(q.arcDistanceTo(p),along,segment,p)
    }
}

/** Bounding hierarchy over groups of adjacent route edges. Cartesian bounds work across the dateline. */
internal class CourseIndex(
    course: BikeCourse,
    from: Double = 0.0,
    to: Double = Double.POSITIVE_INFINITY,
    checkActive: (() -> Unit)? = null
) {
    val edges = edgeList(course, from, to, checkActive)
    val length = edges.lastOrNull()?.end ?: 0.0

    // Search only the requested continuous run when sampling a bend. At a break
    // the adjacent edges have equal mileage but can be kilometres apart.
    private fun edgeIndexAt(distance: Double, first: Int, after: Int): Int {
        var low = first
        var high = after - 1
        while (low < high) {
            val middle = (low + high) ushr 1
            if (edges[middle].end < distance) low = middle + 1 else high = middle
        }
        return low
    }

    /** Clamp at the ends of the chosen edge range. The caller has a non-empty path. */
    fun pointAt(distance: Double, first: Int = 0, after: Int = edges.size): EarthVector =
        edges[edgeIndexAt(distance, first, after)].pointAt(distance)

    /** A turn or finish heading requires an actual point in this segment. */
    fun pointOnSegment(distance: Double, segment: Int): EarthVector? {
        if (edges.isEmpty()) return null
        val i = edgeIndexAt(distance, 0, edges.size)
        val edge = edges[i]
        if (distance !in edge.start..edge.end) return null
        if (edge.segment == segment) return edge.pointAt(distance)
        // At a break both endpoints exist, but the requested segment selects the side.
        return edges.getOrNull(i + 1)?.takeIf { it.segment == segment && it.start == distance }?.a
    }

    // A point behind the rider projects to the start of every later short edge.
    // A clamped endpoint is valid only at a local minimum, e.g. an actual corner.
    fun isLocalProjection(q: EarthVector, edge: CourseEdge, candidate: EdgeMatch): Boolean {
        val start = candidate.along == edge.start
        if (!start && candidate.along != edge.end) return true
        val i = edges.binarySearchBy(edge.start) { it.start }
        val neighbor = edges.getOrNull(if (start) i - 1 else i + 1)
        return if (neighbor != null && neighbor.segment == edge.segment)
            neighbor.nearest(q).along == candidate.along
        else abs((q - candidate.position).dot(edge.delta)) / edge.length < 1.0
    }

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
        fun bound(q:EarthVector):Double {
            val x=maxOf(xmin-q.x,0.0,q.x-xmax)
            val y=maxOf(ymin-q.y,0.0,q.y-ymax)
            val z=maxOf(zmin-q.z,0.0,q.z-zmax)
            return x*x+y*y+z*z
        }
    }
    private val root=if(edges.isEmpty())null else Node(0,edges.size)
    fun nearest(q:EarthVector,from:Double=0.0,to:Double=Double.POSITIVE_INFINITY,anchor:Double?=null,
                within:Double=Double.POSITIVE_INFINITY,accept:((CourseEdge,EdgeMatch)->Boolean)?=null):EdgeMatch? {
        var best:EdgeMatch?=null
        fun breaksTie(hit:EdgeMatch,old:EdgeMatch):Boolean {
            if(anchor==null)return hit.along<old.along
            val forward=hit.along>=anchor-1
            val oldForward=old.along>=anchor-1
            return if(forward!=oldForward)forward else abs(hit.along-anchor)<abs(old.along-anchor)
        }
        fun visit(n:Node,bound:Double) {
            if(edges[n.first].start>to || edges[n.until-1].end<from) return
            val limit=min(within,best?.distance ?: Double.POSITIVE_INFINITY)+PROJECTION_TIE_M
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
                if(old==null || hit.distance<old.distance-PROJECTION_TIE_M ||
                    (abs(hit.distance-old.distance)<=PROJECTION_TIE_M && breaksTie(hit,old))) best=hit
            }
        }
        root?.let {visit(it,it.bound(q))}
        return best
    }
}

private fun edgeList(course:BikeCourse,from:Double,to:Double,
                     checkActive:(()->Unit)?):List<CourseEdge> {
    val edges=ArrayList<CourseEdge>()
    var total=0.0
    course.segments.forEachIndexed { segment,points ->
        var previous:EarthVector?=null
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
    private val index = CourseIndex(course, from, to, checkActive)
    private val edges = index.edges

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

    data class Projection(val aheadM:Double,val offsetM:Double,val segment:Int)

    fun project(point:RoutePoint,radius:Double):Projection? {
        val q=point.earthPoint()
        val hit=index.nearest(q,from,to,within=radius) { edge,candidate ->
            candidate.along > from && index.isLocalProjection(q, edge, candidate)
        } ?: return null
        return Projection(hit.along-from,hit.distance,hit.segment)
    }
}

internal fun signedTurn(first:EarthVector,second:EarthVector,up:EarthVector):Double =
    Math.toDegrees(atan2(up.dot(first.cross(second))/earthM,first.dot(second)))

/** A directed line across the track. Interpolation puts the time at the line between GPS fixes. */
internal class SegmentGate(val center:EarthVector, heading:EarthVector) {
    private val forward=heading*(1.0/heading.length())
    fun signed(p:EarthVector)=(p-center).dot(forward)
    fun lateral(p:EarthVector)=(p-center-forward*signed(p)).length()
    fun crossing(from:EarthVector,to:EarthVector,tolerance:Double,minForward:Double=.45):Double? {
        val before=signed(from)
        val after=signed(to)
        val delta=to-from
        if(before>0.02 || after<-.02 || after-before<max(.5,delta.length()*minForward))return null
        val fraction=(-before/(after-before)).coerceIn(0.0,1.0)
        return fraction.takeIf { (from+delta*it-center).length()<=tolerance }
    }
}
