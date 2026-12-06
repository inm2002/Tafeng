package cn.roadmeter

import android.content.Context
import org.mapsforge.core.model.Tile
import org.mapsforge.core.util.MercatorProjection
import org.mapsforge.map.reader.MapFile
import java.io.File
import kotlin.math.abs
import kotlin.math.cos

/** Create once on the derivation worker. This reader only opens already-installed vector maps. */
internal fun localPauseRoadLookup(context:Context):PauseRoadLookup {
    val packs=OfflineMaps.installedRoadMaps(context)
    return PauseRoadReader {from,to->
        packs.filter {(pack,_)->pack.contains(from.lat,from.lon) && pack.contains(to.lat,to.lon)}.map {it.second}
    }
}

internal fun mapsforgePauseRoadLookup(files:List<File>):PauseRoadLookup=PauseRoadReader {_,_->files}

private data class RoadWindow(val file:File,val left:Int,val top:Int,val right:Int,val bottom:Int)
private data class RoadTileData(val ways:List<PauseRoadWay>,val obstacles:List<PauseRoadObstacle>)
private const val roadZoom:Byte=16

private class PauseRoadReader(private val filesFor:(RoutePoint,RoutePoint)->List<File>):PauseRoadLookup,PauseBridgeValidator {
    private val cache=object:LinkedHashMap<RoadWindow,RoadTileData>(8,.75f,true) {
        override fun removeEldestEntry(eldest:MutableMap.MutableEntry<RoadWindow,RoadTileData>)=size>6
    }

    // One instance per sequential derivation. The validator reuses precisely the preceding
    // lookup so the final blended/recorded path is checked without opening files a second time.
    private var validator:((List<RoutePoint>,Boolean)->Boolean)?=null
    override fun permitsBridge(path:List<RoutePoint>,recordedPass:Boolean)=validator?.invoke(path,recordedPass) ?: true

    override fun invoke(before:List<RoutePoint>,after:List<RoutePoint>,radius:Double):PauseRoadMatch {
        validator=null
        val from=before.lastOrNull() ?: return PauseRoadMatch.Unavailable
        val to=after.firstOrNull() ?: return PauseRoadMatch.Unavailable
        val files=filesFor(from,to)
        val chordM=weatherDistanceKm(from.lat,from.lon,to.lat,to.lon)*1_000
        if(files.isEmpty() || !radius.isFinite() || radius<=0 || abs(from.lat)>80 || abs(to.lat)>80 ||
            chordM !in 0.0..450.0)return PauseRoadMatch.Unavailable
        // The accepted curved path can leave the endpoint rectangle. Read adjacent obstacles too.
        val paddingY=(minOf(30.0,radius)+8+chordM*.70)/111_195.0
        val paddingX=paddingY/cos(Math.toRadians(maxOf(abs(from.lat),abs(to.lat))))
        val west=minOf(from.lon,to.lon)-paddingX;val east=maxOf(from.lon,to.lon)+paddingX
        if(west< -180 || east>180 || east-west>1)return PauseRoadMatch.Unavailable
        val left=MercatorProjection.longitudeToTileX(west,roadZoom)
        val right=MercatorProjection.longitudeToTileX(east,roadZoom)
        val top=MercatorProjection.latitudeToTileY(maxOf(from.lat,to.lat)+paddingY,roadZoom)
        val bottom=MercatorProjection.latitudeToTileY(minOf(from.lat,to.lat)-paddingY,roadZoom)
        if((bottom-top+1)*(right-left+1)>16)return PauseRoadMatch.Unavailable
        val ways=mutableListOf<PauseRoadWay>()
        val obstacles=mutableListOf<PauseRoadObstacle>()
        for(file in files) {
            val window=RoadWindow(file,left,top,right,bottom)
            val data=try {cache[window] ?: read(window)?.also {cache[window]=it}}
                catch(_:java.io.IOException){null} catch(_:RuntimeException){null}
            if(data==null)continue
            ways+=data.ways;obstacles+=data.obstacles
        }
        var layer:Int?=null
        var waterCrossing=false
        val result=matchLocalPauseRoad(before,after,radius,ways,obstacles) { level,crossing ->
            layer=level;waterCrossing=crossing
        }
        if(obstacles.isNotEmpty())validator={path,recorded ->
            path.size>=2 && path.first()==from && path.last()==to &&
                permitsPauseBridge(path,recorded,layer,waterCrossing,obstacles)
        }
        return result
    }

    private fun read(window:RoadWindow):RoadTileData? {
        val map=MapFile(window.file)
        try {
            val info=map.mapFileInfo
            if(roadZoom !in info.zoomLevelMin..info.zoomLevelMax)return RoadTileData(emptyList(),emptyList())
            val a=Tile(window.left,window.top,roadZoom,256)
            val b=Tile(window.right,window.bottom,roadZoom,256)
            if(!info.boundingBox.intersects(a.boundingBox.extendBoundingBox(b.boundingBox)))return RoadTileData(emptyList(),emptyList())
            val raw=map.readMapData(a,b) ?: return null
            val tags=info.wayTags.mapTo(mutableSetOf()) {it.key to it.value}
            val restricted=("bicycle" to "no") in tags && ("access" to "no") in tags && ("access" to "private") in tags
            val ways=LinkedHashSet<PauseRoadWay>()
            val obstacles=LinkedHashSet<PauseRoadObstacle>()
            var coordinates=0
            for(way in raw.ways) {
                if(way.tags.none {it.key in roadFeatureKeys})continue
                val attributes=way.tags.associate {it.key to it.value}
                val kind=pauseObstacleKind(attributes,node=false)
                val road="highway" in attributes && way.latLongs.size==1
                if(!road && kind==null)continue
                coordinates+=way.latLongs.sumOf {it.size}
                if(coordinates>60_000 || ways.size+obstacles.size>2400)return null
                val lines=way.latLongs.filter {it.size>=2}.map {line->line.map {RoutePoint(it.latitude,it.longitude)}}
                if(lines.isEmpty())continue
                if(road)ways+=PauseRoadWay(lines.first(),attributes,way.layer.toInt(),restricted)
                if(kind==null)continue
                val area=kind==PauseObstacleKind.WATER && (attributes["natural"]=="water" || "water" in attributes ||
                    attributes["waterway"]=="riverbank") && lines.all {it.size>=4 && it.first()==it.last()}
                if(area)obstacles+=PauseRoadObstacle(kind,lines.first(),way.layer.toInt(),lines.drop(1))
                else lines.forEach {obstacles+=PauseRoadObstacle(kind,it,way.layer.toInt())}
            }
            for(p in raw.pois) {
                if(p.tags.none {it.key=="barrier" || it.key=="bicycle" || it.key=="access"})continue
                val kind=pauseObstacleKind(p.tags.associate {it.key to it.value},node=true) ?: continue
                obstacles+=PauseRoadObstacle(kind,listOf(RoutePoint(p.position.latitude,p.position.longitude)),p.layer.toInt())
            }
            return RoadTileData(ways.toList(),obstacles.toList())
        } finally {map.close()}
    }
}

private val roadFeatureKeys=setOf("highway","barrier","natural","waterway","water")
