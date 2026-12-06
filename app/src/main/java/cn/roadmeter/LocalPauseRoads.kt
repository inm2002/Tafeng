package cn.roadmeter

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot

private enum class RoadAccess { ALLOWED, UNKNOWN, BLOCKED }
private val bicycleAccess=setOf("yes","permissive","designated","official")
private val minorRoads=setOf("residential","living_street","unclassified","tertiary","secondary")
private val otherWays=setOf("service","track","path","footway","pedestrian","primary","secondary_link","tertiary_link")
/** Mapsforge supplies drawing geometry. A shared coordinate and compatible levels are required at a junction. */
internal data class PauseRoadWay(
    val shape:List<RoutePoint>,
    val tags:Map<String,String>,
    val layer:Int,
    val preservesRestrictions:Boolean
)

private fun PauseRoadWay.access(forward:Boolean):RoadAccess {
    val highway=tags["highway"] ?: return RoadAccess.UNKNOWN
    if(highway in setOf("steps","construction","proposed","motorway","motorway_link","trunk","trunk_link"))return RoadAccess.BLOCKED
    if(tags.keys.any {it.endsWith(":conditional") || it in setOf("construction","proposed","barrier")} ||
        tags["area"]=="yes" || tags["motorroad"]=="yes")return RoadAccess.BLOCKED
    for(key in listOf("access","vehicle")) {
        val access=tags[key] ?: continue
        if(access !in bicycleAccess)return RoadAccess.BLOCKED
    }
    val directional=tags[if(forward)"bicycle:forward" else "bicycle:backward"]
    val bicycle=directional ?: tags["bicycle"]
    if(bicycle!=null && bicycle !in bicycleAccess)return RoadAccess.BLOCKED
    val oneway=tags["oneway:bicycle"] ?: tags["oneway"]
    when(oneway) {
        null -> if(tags["junction"] in setOf("roundabout","circular"))return RoadAccess.UNKNOWN
        "no","0","false" -> Unit
        "yes","1","true" -> if(!forward)return RoadAccess.BLOCKED
        "-1","reverse" -> if(forward)return RoadAccess.BLOCKED
        else -> return RoadAccess.UNKNOWN
    }
    return if(highway=="cycleway" || highway in minorRoads ||
        highway in otherWays && bicycle in bicycleAccess) RoadAccess.ALLOWED else RoadAccess.UNKNOWN
}

private class LocalMetric(origin:RoutePoint) {
    val xScale=111_195.0*cos(Math.toRadians(origin.lat))
    fun dx(a:RoutePoint,b:RoutePoint)=(b.lon-a.lon)*xScale
    fun dy(a:RoutePoint,b:RoutePoint)=(b.lat-a.lat)*111_195.0
    fun distance(a:RoutePoint,b:RoutePoint)=hypot(dx(a,b),dy(a,b))
}

internal fun nearPauseRoad(path:List<RoutePoint>,point:RoutePoint,meters:Double):Boolean {
    val metric=LocalMetric(point)
    for(i in 1 until path.size) {
        val a=path[i-1];val b=path[i]
        val x=metric.dx(a,b);val y=metric.dy(a,b)
        val px=metric.dx(a,point);val py=metric.dy(a,point)
        val length2=x*x+y*y
        val t=if(length2==0.0)0.0 else ((px*x+py*y)/length2).coerceIn(0.0,1.0)
        if(hypot(px-x*t,py-y*t)<=meters)return true
    }
    return false
}

private data class Observation(val point:RoutePoint,val witness:RoutePoint,val dx:Double,val dy:Double)
private data class RoadSnap(val road:Int,val edge:Int,val position:RoutePoint,
    val along:Double,val distance:Double,val forward:Boolean)

private fun PauseRoadWay.marked(key:String)=tags[key]?.let {it !in setOf("no","false","0")}==true
private fun PauseRoadWay.sameLevel(other:PauseRoadWay)=layer==other.layer &&
    marked("bridge")==other.marked("bridge") && marked("tunnel")==other.marked("tunnel")

private fun LocalMetric.observation(track:List<RoutePoint>,end:Boolean):Observation? {
    val p=if(end)track.lastOrNull() else track.firstOrNull()
    if(p==null || !validWeatherCoordinates(p.lat,p.lon))return null
    val neighbours=if(end)track.asReversed() else track
    for(q in neighbours) {
        if(!validWeatherCoordinates(q.lat,q.lon))return null
        val length=distance(q,p)
        if(length>55)return null
        if(length>=6) {
            val sign=if(end)1 else -1
            return Observation(p,q,dx(q,p)*sign/length,dy(q,p)*sign/length)
        }
    }
    return null
}

private fun LocalMetric.snaps(ways:List<PauseRoadWay>,obs:Observation,radius:Double):List<RoadSnap> = buildList {
    ways.forEachIndexed { road,way ->
        var along=0.0
        for(edge in 0 until way.shape.lastIndex) {
            val a=way.shape[edge];val b=way.shape[edge+1]
            val x=dx(a,b);val y=dy(a,b);val length=hypot(x,y)
            if(length<=.05)continue
            val cosine=(x*obs.dx+y*obs.dy)/length
            if(abs(cosine)>=.75) {
                val t=((dx(a,obs.point)*x+dy(a,obs.point)*y)/(length*length)).coerceIn(0.0,1.0)
                val point=RoutePoint(a.lat+(b.lat-a.lat)*t,a.lon+(b.lon-a.lon)*t)
                val error=distance(point,obs.point)
                if(error<=radius) add(RoadSnap(road,edge,point,along+length*t,error,cosine>0))
            }
            along+=length
        }
    }
}

private fun sameEdge(ways:List<PauseRoadWay>,a:RoadSnap,b:RoadSnap):Boolean {
    val u=ways[a.road];val v=ways[b.road]
    if(!u.sameLevel(v) || u.access(a.forward)!=v.access(b.forward))return false
    val a0=u.shape[a.edge];val a1=u.shape[a.edge+1]
    val b0=v.shape[b.edge];val b1=v.shape[b.edge+1]
    return (a0==b0 && a1==b1) || (a0==b1 && a1==b0)
}

private fun unambiguous(ways:List<PauseRoadWay>,choice:RoadSnap,near:List<RoadSnap>,radius:Double):Boolean =
    near.none { other ->
        // Nearby edges on the same bend share one position. A returning hairpin or another
        // level/parallel way can have an equally plausible heading and must remain unresolved.
        other.distance<=choice.distance+maxOf(5.0,radius*.5) && when {
            other.road==choice.road -> other.forward!=choice.forward || abs(other.along-choice.along)>radius*2+3
            else -> !sameEdge(ways,choice,other)
        }
    }

private fun witnessed(way:PauseRoadWay,snap:RoadSnap,evidence:Observation,radius:Double):Boolean {
    val tolerance=if(!way.preservesRestrictions && way.tags["highway"] in minorRoads)minOf(radius,12.0) else radius
    return snap.distance<=tolerance && nearPauseRoad(way.shape,evidence.witness,tolerance)
}

/** Return the actual part of this way between two projected points, in travel order. */
private fun section(shape:List<RoutePoint>,a:RoadSnap,b:RoadSnap):List<RoutePoint> {
    val forward=b.along>=a.along
    val low=if(forward)a else b
    val high=if(forward)b else a
    return buildList {
        add(low.position)
        for(i in low.edge+1..high.edge)if(shape[i]!=last())add(shape[i])
        if(high.position!=last())add(high.position)
    }.let {if(forward)it else it.asReversed()}
}

private fun sharedTurn(ways:List<PauseRoadWay>,a:RoadSnap,b:RoadSnap,entry:Observation,exit:Observation,
                       radius:Double,chord:Double,metric:LocalMetric):PauseRoadMatch {
    val incoming=ways[a.road];val outgoing=ways[b.road]
    if(incoming.access(a.forward)!=RoadAccess.ALLOWED || outgoing.access(b.forward)!=RoadAccess.ALLOWED ||
        !witnessed(incoming,a,entry,radius) || !witnessed(outgoing,b,exit,radius))return PauseRoadMatch.Unavailable
    if(!incoming.sameLevel(outgoing))return PauseRoadMatch.Conflict
    // Rendering geometry has no node IDs or turn restrictions. Only consider a short gap
    // at one exact shared vertex, in the measured direction, with no intermediate turns.
    if(chord>80)return PauseRoadMatch.NeedsRecordedPass
    val limit=chord*1.7+8
    fun nearbyVertices(way:PauseRoadWay,snap:RoadSnap,arrival:Boolean):List<RoadSnap> = buildList {
        var along=0.0
        for(i in way.shape.indices) {
            val p=way.shape[i]
            if(i>0)along+=metric.distance(way.shape[i-1],p)
            val travel=if(snap.forward==arrival)along-snap.along else snap.along-along
            if(travel in 0.0..limit)add(RoadSnap(snap.road,i.coerceAtMost(way.shape.lastIndex-1),p,along,0.0,snap.forward))
        }
    }
    val departures=nearbyVertices(outgoing,b,false).groupBy {it.position}
    var found:List<RoutePoint>?=null
    for(node in nearbyVertices(incoming,a,true))for(other in departures[node.position].orEmpty()) {
        val distance=abs(node.along-a.along)+abs(other.along-b.along)
        if(distance !in (chord*.45)..limit)continue
        val path=section(incoming.shape,a,node)+section(outgoing.shape,other,b).drop(1)
        if(found!=null && path!=found)return PauseRoadMatch.Conflict
        found=path
    }
    return found?.let {PauseRoadMatch.Found(it)} ?: PauseRoadMatch.NeedsRecordedPass
}

internal fun matchLocalPauseRoad(before:List<RoutePoint>,after:List<RoutePoint>,radiusM:Double,
                                roads:List<PauseRoadWay>,obstacles:List<PauseRoadObstacle> = emptyList(),
                                onPlacement:(Int?,Boolean)->Unit = {_,_->}):PauseRoadMatch {
    val from=before.lastOrNull() ?: return PauseRoadMatch.Unavailable
    if(!radiusM.isFinite() || radiusM<=0 || abs(from.lat)>80)return PauseRoadMatch.Unavailable
    val to=after.firstOrNull() ?: return PauseRoadMatch.Unavailable
    fun inspect(match:PauseRoadMatch,road:PauseRoadWay?=null):PauseRoadMatch {
        val waterCrossing=road?.let {it.marked("bridge") || it.marked("tunnel") || it.marked("ford")}==true
        onPlacement(road?.layer,waterCrossing && match is PauseRoadMatch.Found)
        return inspectPauseObstacles(match,from,to,road?.layer,waterCrossing,obstacles)
    }
    val radius=minOf(radiusM,30.0)
    val metric=LocalMetric(from)
    val chord=metric.distance(from,to)
    if(chord>450.0)return PauseRoadMatch.Unavailable
    val entry=metric.observation(before,true) ?: return inspect(PauseRoadMatch.Unavailable)
    val exit=metric.observation(after,false) ?: return inspect(PauseRoadMatch.Unavailable)
    val ways=roads.distinct()
    val starts=metric.snaps(ways,entry,radius)
    val ends=metric.snaps(ways,exit,radius)
    val start=starts.minByOrNull {it.distance}
    val end=ends.minByOrNull {it.distance}
    // One uncovered end offers no corroboration that the rider was on an overhead ramp.
    if((start==null || end==null) && (starts+ends).all { val way=ways[it.road]
        way.access(it.forward)==RoadAccess.UNKNOWN || way.marked("bridge") || way.marked("tunnel")
    })return inspect(PauseRoadMatch.Unavailable)
    if(listOfNotNull(start,end).any { ways[it.road].access(it.forward)==RoadAccess.BLOCKED })return PauseRoadMatch.Conflict
    if(start!=null && !unambiguous(ways,start,starts,radius) || end!=null && !unambiguous(ways,end,ends,radius))return PauseRoadMatch.Conflict
    if(start==null || end==null)return inspect(PauseRoadMatch.Unavailable)
    val incoming=ways[start.road];val outgoing=ways[end.road]
    val located=witnessed(incoming,start,entry,radius) && witnessed(outgoing,end,exit,radius)
    if(!incoming.sameLevel(outgoing))return if(located)PauseRoadMatch.Conflict else inspect(PauseRoadMatch.Unavailable)
    if(chord<4.0 && start.road==end.road)return inspect(PauseRoadMatch.Unavailable,incoming.takeIf {located})
    // A clipped way might appear in adjacent tiles. Only accept a single continuous geometry
    // carrying both winning directed edges, irrespective of which tile supplied their copies.
    val starting=starts.filter {it==start || sameEdge(ways,it,start)}.associateBy {it.road}
    var result:List<RoutePoint>?=null
    for(b in ends) {
        if(b!=end && !sameEdge(ways,b,end))continue
        val a=starting[b.road] ?: continue
        val way=ways[a.road]
        val forward=b.along>a.along
        val length=abs(b.along-a.along)
        if(forward!=a.forward || forward!=b.forward || length !in (chord*.45)..(chord*1.7+8))return PauseRoadMatch.Conflict
        if(way.access(forward)!=RoadAccess.ALLOWED)continue
        // A render-only map need not retain bicycle restrictions. Use ordinary streets as
        // geometry for a past ride only when the recorded approaches also lie on this way.
        if(!witnessed(way,a,entry,radius) || !witnessed(way,b,exit,radius))continue
        val shape=section(way.shape,a,b)
        if(result!=null && result!=shape)return PauseRoadMatch.Conflict
        result=shape
    }
    val match=result?.let {PauseRoadMatch.Found(it)}
        ?: if(start.road!=end.road)sharedTurn(ways,start,end,entry,exit,radius,chord,metric) else PauseRoadMatch.Unavailable
    return inspect(match,incoming.takeIf {located})
}
