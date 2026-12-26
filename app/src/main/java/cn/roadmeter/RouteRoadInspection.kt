package cn.roadmeter

import android.content.Context
import java.util.BitSet
import kotlin.math.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** A continuous piece inside one tile and on one side of every intersecting package boundary. */
private data class RoadSpan(val from:RoutePoint,val to:RoutePoint,val middle:RoutePoint)
private data class RoadHits(val street:BitSet=BitSet(),val overview:BitSet=BitSet(),val unknown:BitSet=BitSet())
internal data class RoadRemoval(val used:Boolean,val lost:Boolean,val uncertain:Boolean,val remaining:String,val alternatives:List<String>)
internal data class RouteRoadInspection(val coverage:Map<String,RouteTileCoverage>,val complete:Boolean,
    val missingRegions:List<MapRegion> = emptyList(),val removal:RoadRemoval?=null,val outsideCatalog:Boolean=false,
    val catalogUnavailable:Boolean=false,val error:String?=null,val installedRegions:Set<MapRegion> = emptySet()) {
    val label get()=error ?: routeMapCoverageLabel(coverage.values,complete)
}

private fun streetZoom(p:OfflineMapPack)=14.coerceIn(p.minZoom,p.maxZoom)
private fun mercatorY(lat:Double)=(1-asinh(tan(Math.toRadians(lat.coerceIn(-85.05112878,85.05112878))))/PI)*.5
private fun latitude(y:Double)=Math.toDegrees(atan(sinh(PI*(1-2*y))))

private fun routeRoadSpans(course:BikeCourse,packs:List<OfflineMapPack>,check:()->Unit):List<RoadSpan>? {
    // No data at all -> no tile boundaries to inspect. High-resolution-only imports are checked
    // at their lowest available level, but never extrapolate coverage beyond the work budget.
    data class Box(val left:Double,val top:Double,val right:Double,val bottom:Double,val zoom:Int?)
    val boxes=packs.map {p->Box((p.west+180)/360,mercatorY(p.north),
        (p.east+180)/360+(if(p.east<p.west)1 else 0),mercatorY(p.south),streetZoom(p).takeIf {p.minZoom<=20})}
    val result=ArrayList<RoadSpan>()
    for(line in course.segments) {
        if(line.size==1){result+=RoadSpan(line[0],line[0],line[0]);continue}
        for(i in 1 until line.size) {
            if(i%256==0)check()
            val a=line[i-1];val b=line[i]
            val ax=(a.gpsLongitude()+180)/360.0
            val bx0=(b.gpsLongitude()+180)/360.0
            val bx=bx0+round(ax-bx0)
            val ay=mercatorY(a.lat);val by=mercatorY(b.lat)
            val cuts=mutableListOf(0.0,1.0)
            fun cut(edge:Double,from:Double,to:Double) {
                if(edge>min(from,to) && edge<max(from,to))cuts+=(edge-from)/(to-from)
            }
            var zoom:Int?=null
            for(box in boxes) {
                val shift=round((ax+bx-box.left-box.right)*.5)
                val west=box.left+shift;val east=box.right+shift
                if(max(ax,bx)<west || min(ax,bx)>east || max(ay,by)<box.top || min(ay,by)>box.bottom)continue
                cut(west,ax,bx);cut(east,ax,bx);cut(box.top,ay,by);cut(box.bottom,ay,by)
                if(box.zoom!=null)zoom=maxOf(zoom ?: 0,box.zoom)
            }
            val scale=1 shl (zoom ?: 0)
            fun grid(from:Double,to:Double):Boolean {
                val low=floor(min(from,to)*scale).toInt()+1
                val high=ceil(max(from,to)*scale).toInt()-1
                if(high.toLong()-low>8192)return false
                for(k in low..high)cut(k.toDouble()/scale,from,to)
                return true
            }
            if(zoom!=null && (!grid(ax,bx) || !grid(ay,by)))return null
            cuts.sort()
            fun point(t:Double):RoutePoint {
                if(t==0.0)return a
                if(t==1.0)return b
                val lng=(ax+(bx-ax)*t)*360-180
                return RoutePoint(latitude(ay+(by-ay)*t),lng-360*floor((lng+180)/360))
            }
            for(j in 1 until cuts.size) {
                val left=cuts[j-1];val right=cuts[j]
                if(right-left>1e-12)result+=RoadSpan(point(left),point(right),point((left+right)*.5))
            }
            if(result.size>160_000)return null
        }
    }
    return result
}

/** Read each local tile at most once per file. A partial package can cover exactly the same
 * route pieces as another partial package, so aggregate percentages cannot predict deletion. */
internal fun inspectRoadRoute(course:BikeCourse,packs:List<OfflineMapPack>,removedId:String?=null,
    check:()->Unit={}, regions:(BikeCourse)->List<MapRegion> = {emptyList()},
    read:(OfflineMapPack,Set<Pair<Int,Int>>,Int)->Set<Pair<Int,Int>>):RouteRoadInspection {
    val spans=routeRoadSpans(course,packs,check) ?: return RouteRoadInspection(
        packs.associate {it.id to RouteTileCoverage.UNVERIFIED},false,
        removal=removedId?.let {RoadRemoval(false,false,true,"覆盖待核实",emptyList())})
    val hits=linkedMapOf<String,RoadHits>()
    val status=linkedMapOf<String,RouteTileCoverage>()
    for(pack in packs) {
        check()
        val h=RoadHits()
        hits[pack.id]=h
        val z=streetZoom(pack).coerceAtMost(20)
        val candidates=BitSet()
        val tiles=linkedSetOf<Pair<Int,Int>>()
        for((index,span) in spans.withIndex()) {
            if(index%256==0)check()
            val p=span.middle
            if(pack.contains(p.lat,p.gpsLongitude())) {
                candidates.set(index)
                if(tiles.size<=2048)tiles+=pointTile(p.lat,p.gpsLongitude(),z)
            }
        }
        if(!candidates.isEmpty) {
            val available=if(tiles.size>2048 || pack.minZoom>20)null else try {read(pack,tiles,z)}
                catch(e:CancellationException){throw e} catch(_:Exception){null}
            if(available==null)h.unknown.or(candidates)
            else {
                val target=if(!pack.mapsforge && pack.maxZoom<12)h.overview else h.street
                var i=candidates.nextSetBit(0)
                while(i>=0) {
                    val p=spans[i].middle
                    if(pointTile(p.lat,p.gpsLongitude(),z) in available)target.set(i)
                    i=candidates.nextSetBit(i+1)
                }
            }
        }
        status[pack.id]=when {
            !h.unknown.isEmpty -> RouteTileCoverage.UNVERIFIED
            spans.isNotEmpty() && h.street.cardinality()==spans.size -> RouteTileCoverage.COMPLETE
            !h.street.isEmpty -> RouteTileCoverage.PARTIAL
            !h.overview.isEmpty -> RouteTileCoverage.OVERVIEW
            else -> RouteTileCoverage.NONE
        }
    }
    fun union(entries:Collection<RoadHits>,part:(RoadHits)->BitSet)=BitSet().apply { entries.forEach { or(part(it)) } }
    val allStreet=union(hits.values){it.street}
    val complete=spans.isNotEmpty() && allStreet.cardinality()==spans.size
    val outside=mutableListOf<MutableList<RoutePoint>>()
    if(!complete && removedId==null)for((index,span) in spans.withIndex()) {
        if(allStreet[index])continue
        val last=outside.lastOrNull()
        if(last!=null && last.last()==span.from)last.add(span.to) else outside.add(mutableListOf(span.from,span.to))
    }
    val missing=if(outside.isEmpty())emptyList() else regions(BikeCourse(course.name,outside))
    val removal=removedId?.let {id->
        val target=hits[id] ?: RoadHits()
        val others=hits.filterKeys {it!=id}
        val streets=union(others.values){it.street};val overviews=union(others.values){it.overview}
        val unsure=union(others.values){it.unknown}
        val forfeited=target.street.clone() as BitSet
        forfeited.andNot(streets)
        val lostOverview=target.overview.clone() as BitSet
        lostOverview.andNot(streets);lostOverview.andNot(overviews);forfeited.or(lostOverview)
        val unconfirmed=target.unknown.clone() as BitSet
        unconfirmed.andNot(streets)
        val doubtful=!unconfirmed.isEmpty || forfeited.intersects(unsure)
        forfeited.andNot(unsure)
        val remaining=routeMapCoverageLabel(status.filterKeys {it!=id}.values,spans.isNotEmpty() && streets.cardinality()==spans.size)
        val alternatives=packs.filter {it.id!=id && hits[it.id]?.let {h->!h.street.isEmpty || !h.overview.isEmpty}==true}.map {it.name}
        RoadRemoval(!target.street.isEmpty || !target.overview.isEmpty,!forfeited.isEmpty,doubtful,remaining,alternatives)
    }
    return RouteRoadInspection(status,complete,missing,removal)
}

internal suspend fun OfflineMaps.inspectRoads(context:Context,course:BikeCourse,installed:List<OfflineMapPack>,removedId:String?=null)=
    withContext(Dispatchers.IO) {
        val job=currentCoroutineContext()
        var outsideCatalog=false
        var catalogUnavailable=false
        val result=inspectRoadRoute(course,installed,removedId,{job.ensureActive()},{missing->
            try {recommendedRegions(context,missing) {outsideCatalog=true}}
            catch(e:CancellationException){throw e}
            catch(_:Exception){catalogUnavailable=true;emptyList()}
        }) {pack,tiles,z->
            withCoverageReader(pack){read->tiles.filterTo(mutableSetOf()) {(x,y)->job.ensureActive();read(z,x,y)}}
        }
        result.copy(outsideCatalog=outsideCatalog,catalogUnavailable=catalogUnavailable,
            installedRegions=installed.mapNotNull(::downloadOrigin).toSet())
    }
