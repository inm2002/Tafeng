package cn.roadmeter

import kotlin.math.abs

internal enum class PauseObstacleKind { BLOCKED, PASSAGE_UNKNOWN, WATER, OPENING }
internal data class PauseRoadObstacle(val kind:PauseObstacleKind,val shape:List<RoutePoint>,val layer:Int,
                                      val waterHoles:List<List<RoutePoint>>?=null) {
    private val west=shape.minOfOrNull {it.lon} ?: Double.POSITIVE_INFINITY
    private val east=shape.maxOfOrNull {it.lon} ?: Double.NEGATIVE_INFINITY
    private val south=shape.minOfOrNull {it.lat} ?: Double.POSITIVE_INFINITY
    private val north=shape.maxOfOrNull {it.lat} ?: Double.NEGATIVE_INFINITY
    fun overlaps(left:Double,right:Double,bottom:Double,top:Double)=east>=left && west<=right && north>=bottom && south<=top
}

private fun insideRing(point:RoutePoint,ring:List<RoutePoint>):Boolean {
    var inside=false
    for(i in 1 until ring.size) {
        val a=ring[i-1];val b=ring[i]
        if((a.lat>point.lat)!=(b.lat>point.lat) &&
            point.lon<(b.lon-a.lon)*(point.lat-a.lat)/(b.lat-a.lat)+a.lon)inside=!inside
    }
    return inside
}

/** Recognize map features, not nearby private POIs or ordinary minor streams. */
internal fun pauseObstacleKind(tags:Map<String,String>,node:Boolean):PauseObstacleKind? {
    val barrier=tags["barrier"]
    val restricted=tags["bicycle"] in setOf("no","private","dismount","use_sidepath") ||
        tags["access"] in setOf("private","no") || tags["locked"]=="yes"
    if(node && restricted && (barrier!=null || "bicycle" in tags || tags["highway"]=="crossing"))
        return PauseObstacleKind.BLOCKED
    return when(barrier) {
        "fence","wall","city_wall","retaining_wall","jersey_barrier","block","stile","turnstile" -> PauseObstacleKind.BLOCKED
        "gate","swing_gate","lift_gate","cycle_barrier","chain","kissing_gate","bollard","entrance" -> when {
            restricted -> PauseObstacleKind.BLOCKED
            node && (barrier=="entrance" || tags["bicycle"] in setOf("yes","designated","permissive","official")) -> PauseObstacleKind.OPENING
            else -> PauseObstacleKind.PASSAGE_UNKNOWN
        }
        else -> if(!node && (tags["waterway"] in setOf("river","riverbank","canal") || tags["natural"]=="water" ||
            tags["water"] in setOf("lake","river","canal","reservoir"))) PauseObstacleKind.WATER else null
    }
}

/** A point intersection, including shared ends. A path merely running alongside a fence does not cross it. */
private fun intersection(a:RoutePoint,b:RoutePoint,c:RoutePoint,d:RoutePoint):RoutePoint? {
    val dx=b.lon-a.lon;val dy=b.lat-a.lat
    val ex=d.lon-c.lon;val ey=d.lat-c.lat
    val denom=dx*ey-dy*ex
    if(abs(denom)<1e-18)return null
    val cx=c.lon-a.lon;val cy=c.lat-a.lat
    val t=(cx*ey-cy*ex)/denom
    val u=(cx*dy-cy*dx)/denom
    if(t !in -1e-8..1.00000001 || u !in -1e-8..1.00000001)return null
    return RoutePoint(a.lat+t*dy,a.lon+t*dx)
}

/** Called after matching. For a mapped road inspect its actual bends and both small GPS→road connections. */
internal fun inspectPauseObstacles(result:PauseRoadMatch,from:RoutePoint,to:RoutePoint,
                                  layer:Int?,waterCrossing:Boolean,obstacles:List<PauseRoadObstacle>,
                                  finalGeometry:Boolean=false):PauseRoadMatch {
    if(obstacles.isEmpty() || result===PauseRoadMatch.Conflict)return result
    val path=if(result is PauseRoadMatch.Found) listOf(from)+result.path+to else listOf(from,to)
    // Covers the 1.5 m point tolerance up to the reader's 80° latitude limit.
    val left=path.minOf {it.lon}-.0001;val right=path.maxOf {it.lon}+.0001
    val bottom=path.minOf {it.lat}-.0001;val top=path.maxOf {it.lat}+.0001
    val relevant=obstacles.filter {(layer==null || it.layer==layer) && it.overlaps(left,right,bottom,top)}
    val openings=relevant.filter {it.kind==PauseObstacleKind.OPENING && it.shape.size==1}
    var needsVisit=false
    fun impact(obstacle:PauseRoadObstacle,at:RoutePoint):Boolean {
        // A real entrance only opens a linear fence or wall right at this crossing, never a locked node.
        if(obstacle.kind==PauseObstacleKind.BLOCKED && obstacle.shape.size>1 && openings.any {
            it.layer==obstacle.layer && weatherDistanceKm(at.lat,at.lon,it.shape[0].lat,it.shape[0].lon)<=.0015
        })return false
        needsVisit=true
        return obstacle.kind==PauseObstacleKind.BLOCKED && (finalGeometry || result is PauseRoadMatch.Found && layer!=null)
    }
    var lineBudget=400_000L
    for(obstacle in relevant.sortedBy {it.kind.ordinal}) {
        val shape=obstacle.shape
        if(obstacle.kind==PauseObstacleKind.OPENING || shape.isEmpty() ||
            obstacle.kind==PauseObstacleKind.WATER && waterCrossing && result is PauseRoadMatch.Found)continue
        if(shape.size==1) {
            if(nearPauseRoad(path,shape.first(),1.5) && impact(obstacle,shape.first()))return PauseRoadMatch.Conflict
        } else {
            val holes=obstacle.waterHoles
            if(holes!=null && insideRing(from,shape) && holes.none {insideRing(from,it)})needsVisit=true
            for(line in listOf(shape)+holes.orEmpty()) {
                lineBudget-=(path.size-1).toLong()*(line.size-1)
                if(lineBudget<0)return if((layer!=null || finalGeometry) && obstacle.kind==PauseObstacleKind.BLOCKED)PauseRoadMatch.Conflict
                    else PauseRoadMatch.NeedsRecordedPass
                for(i in 1 until path.size)for(j in 1 until line.size) {
                    val cross=intersection(path[i-1],path[i],line[j-1],line[j]) ?: continue
                    if(impact(obstacle,cross))return PauseRoadMatch.Conflict
                }
            }
        }
    }
    return if(needsVisit)PauseRoadMatch.NeedsRecordedPass else result
}

internal fun permitsPauseBridge(path:List<RoutePoint>,recordedPass:Boolean,layer:Int?,waterCrossing:Boolean,
                                obstacles:List<PauseRoadObstacle>):Boolean {
    if(path.size<2)return false
    val checked=inspectPauseObstacles(PauseRoadMatch.Found(path),path.first(),path.last(),layer,waterCrossing,obstacles,finalGeometry=true)
    return checked is PauseRoadMatch.Found || checked===PauseRoadMatch.NeedsRecordedPass && recordedPass
}
