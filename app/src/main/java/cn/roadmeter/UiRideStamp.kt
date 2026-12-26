package cn.roadmeter

import android.database.SQLException
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.cos
import kotlin.math.round


// Keep the thumbnail small even for all-day rides. Inspect intervening fixes to preserve gaps.
private fun readStamp(store:Store, id:Long):List<List<RoutePoint>> {
    val sql = """SELECT $routeSampleColumns FROM samples WHERE ride=? AND (lat IS NOT NULL OR lon IS NOT NULL) ORDER BY time,rowid"""
    return store.readableDatabase.rawQuery(sql,arrayOf(id.toString())).use { c ->
        val pauses by lazy { replayPauses(0L, store.events(id)) }
        val stride = (c.count / 160).coerceAtLeast(1)
        val runs = mutableListOf<MutableList<RoutePoint>>()
        var lastTime = -1L
        var segment = -1
        var previousLon:Double? = null
        var begin = true
        while(c.moveToNext()) {
            val lat = c.getDouble(2)
            val lon = c.getDouble(3)
            if(c.isNull(2) || c.isNull(3) || lat !in -90.0..90.0 || lon !in -180.0..180.0) {begin = true; continue}
            val time = c.getLong(0)
            val group = c.getInt(1)
            if (group != segment) {
                // Check adjacent original fixes before decimating the thumbnail.
                if (!begin) {
                    val right = c.routeSample()
                    c.moveToPrevious()
                    begin = !shouldLinkPause(c.routeSample(), right, pauses)
                    c.moveToNext()
                }
            } else if (time-lastTime !in 0L..5000L) begin = true
            lastTime = time
            segment = group
            val x = lon + 360 * round(((previousLon ?: lon)-lon)/360)
            previousLon = x
            if(c.position % stride != 0 && !c.isLast) continue
            if(begin) { runs.add(mutableListOf()); begin = false }
            runs.last().add(RoutePoint(lat,x))
        }
        runs.filter { it.size > 1 }
    }
}

@Composable internal fun RideStamp(store:Store?,ride:Ride,modifier:Modifier) {
    val paths by produceState(emptyList<List<RoutePoint>>(),store,ride.id,ride.startMs) {
        if(store!=null) value=withContext(Dispatchers.IO) {
            try { readStamp(store,ride.id) } catch (_:SQLException) { emptyList() }
        }
    }
    RouteStamp(paths,RoadIcon.Speed,modifier)
}

internal fun courseStampGeometry(parts: List<List<RoutePoint>>): List<List<RoutePoint>> {
    val stride=(parts.sumOf { it.size } / 160).coerceAtLeast(1)
    var previousLon:Double?=null
    return parts.filter { it.size>=2 }.map { part ->
        buildList {
            part.forEachIndexed { i,point ->
                val lon=point.gpsLongitude()
                val x=lon+360*round(((previousLon ?: lon)-lon)/360)
                previousLon=x
                if(i==0 || i==part.lastIndex || i%stride==0)add(RoutePoint(point.lat,x))
            }
        }
    }
}

internal class CourseStampCache:android.util.LruCache<String,List<List<RoutePoint>>>(160*64) {
    override fun sizeOf(key:String,value:List<List<RoutePoint>>)=value.sumOf {it.size}.coerceAtLeast(16)
}

@Composable internal fun LibraryStamp(library: CourseLibrary,id:String,segment:Boolean,
    cache:android.util.LruCache<String,List<List<RoutePoint>>>,modifier:Modifier) {
    val paths=key(library,id) {
        produceState(cache.get(id).orEmpty()) {
            if(cache.get(id)==null) withContext(Dispatchers.IO) {
                val data=try {library.load(id)?.let {courseStampGeometry(it.segments)}.orEmpty()}
                    catch(_:java.io.IOException){emptyList()}
                cache.put(id,data)
                value=data
            }
        }.value
    }
    RouteStamp(paths,if(segment)RoadIcon.Flag else RoadIcon.Route,modifier)
}

@Composable internal fun RouteStamp(paths:List<List<RoutePoint>>,fallback:RoadIcon,modifier:Modifier) {
    val points = remember(paths) { paths.flatten() }
    val land = if(rc.dark) Color(0xFF304138) else Color(0xFFE5EBDF)
    val grid = if(rc.dark) Color(0xFF405346) else Color(0xFFD1DCCC)
    val trace = if(rc.dark) Color(0xFFC1D6AA) else Color(0xFF3D5C49)
    Box(modifier.clip(RoundedCornerShape(8.dp)).background(land),contentAlignment=Alignment.Center) {
        if(points.isEmpty()) RoadSymbol(fallback,trace,Modifier.size(24.dp))
        else Canvas(Modifier.fillMaxSize()) {
            val step=12.dp.toPx()
            var x=step/2
            while(x<size.width) { drawLine(grid,Offset(x,0f),Offset(x,size.height),.5.dp.toPx()); x+=step }
            var y=step/2
            while(y<size.height) { drawLine(grid,Offset(0f,y),Offset(size.width,y),.5.dp.toPx()); y+=step }
            val lon0=points.minOf {it.lon}; val lon1=points.maxOf {it.lon}
            val lat0=points.minOf {it.lat}; val lat1=points.maxOf {it.lat}
            val cosLat=cos(Math.toRadians((lat0+lat1)/2)).coerceAtLeast(.001)
            val scale=minOf(size.width*.78/((lon1-lon0)*cosLat).coerceAtLeast(.0001),size.height*.74/(lat1-lat0).coerceAtLeast(.0001))
            fun pos(p:RoutePoint)=Offset((size.width/2+(p.lon-(lon0+lon1)/2)*scale*cosLat).toFloat(),
                (size.height/2-(p.lat-(lat0+lat1)/2)*scale).toFloat())
            paths.forEach { part ->
                val line=Path()
                part.forEachIndexed { i,p -> val a=pos(p); if(i==0) line.moveTo(a.x,a.y) else line.lineTo(a.x,a.y) }
                drawPath(line,trace,style=Stroke(1.8.dp.toPx(),cap=StrokeCap.Round))
            }
            drawCircle(fieldOrange,2.7.dp.toPx(),pos(points.first()))
        }
    }
}

@Composable internal fun FieldRideRow(ride:Ride,store:Store?,open:(Long)->Unit,kcal:Double?=null) {
    Row(Modifier.fillMaxWidth().clickable(role=Role.Button){open(ride.id)}
        .padding(vertical=9.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        RideStamp(store,ride,Modifier.size(62.dp,54.dp))
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)) {
            Text(rideDisplayTitle(ride),color=rc.ink,fontWeight=FontWeight.SemiBold,fontSize=16.sp,
                maxLines=2,overflow=TextOverflow.Ellipsis)
            val note = kcal?.takeIf { it >= 1.0 }?.let { "踩踏热量估算 ${decimal(it,0)}\u00A0kcal" }
                ?: ride.avgPower?.let { "平均实测功率 ${decimal(it,0)}\u00A0W" }
            val date = dateText(ride.startMs,"M/d HH:mm")
            if(note==null) Text(date,color=rc.muted,fontSize=12.sp)
            else BoxWithConstraints(Modifier.fillMaxWidth()) {
                val separator=if(maxWidth.value/LocalDensity.current.fontScale < 220f) "\n" else "  ·  "
                Text(date+separator+note,color=rc.muted,fontSize=12.sp,lineHeight=18.sp)
            }
        }
        Column(horizontalAlignment=Alignment.End) {
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(3.dp)) {
                val km=ride.recordedDistanceKm
                if(km!=null) {Numeral(decimal(km,2),25f,rc.ink);Text("km",color=rc.muted,fontSize=11.sp)}
                else Text("距离未记录",color=rc.muted,fontSize=12.sp)
            }
            Text(clockText(ride.timerMs/1000),color=rc.muted,fontSize=12.sp)
        }
    }
}
