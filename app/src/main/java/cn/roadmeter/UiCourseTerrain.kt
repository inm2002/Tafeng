package cn.roadmeter

import androidx.compose.foundation.layout.*
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.*

/** A cache read only. Opening a course or the climb page never starts a transfer. */
@Composable internal fun cachedProfile(course: BikeCourse?, inspection: TerrainInspection? = null): TerrainProfile? {
    if (course == null) return null
    val checkedPlan = inspection?.plan
    if (inspection != null && (checkedPlan?.cachedBytes ?: 0L) == 0L) return null
    val context = LocalContext.current.applicationContext
    val revision by TerrainElevationStore.revision.collectAsState()
    return key(course, revision, checkedPlan) {
        val profile by produceState<TerrainProfile?>(null) {
            val store = TerrainElevationStore(context)
            if (checkedPlan != null || withContext(Dispatchers.IO) { store.hasCachedTiles() }) {
                try {
                    val plan = checkedPlan ?: store.inspect(course)
                    if (plan.cachedBytes > 0) value = store.profile(plan).takeIf { it.totalAscentM != null }
                } catch (_: IOException) {
                    value = null
                }
            }
        }
        profile
    }
}

/** The editor opens this in its existing sheet. Saved courses show the profile inside their map card. */
@Composable internal fun CourseTerrainPreview(course: BikeCourse, embedded: Boolean = true,
    profile:TerrainProfile?=cachedProfile(course),selected:Int=-1,select:((Int)->Unit)?=null) {
    if (profile != null) {
        var expanded by rememberSaveable(course.name) { mutableStateOf(true) }
        val coverage = (profile.coverage * 100).roundToInt().coerceIn(0, 100)
        val gain = profile.totalAscentM?.roundToInt() ?: return
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Label(if (profile.coverage >= .99999) "预计爬升" else "已覆盖路段爬升 · $coverage%")
                    Text("$gain m", color = rc.ink, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                }
                if (profile.climbs.isNotEmpty()) TextButton(onClick = { expanded = !expanded }) {
                    Text(if (expanded) "收起坡段" else "坡段（" + profile.climbs.size + "）")
                    RoadChevron(rc.green, Modifier.size(16.dp), up = expanded)
                }
            }
            TerrainChart(profile, 0.0, course.distanceM, null, rc.green, rc.muted,
                Modifier.fillMaxWidth().height(104.dp),selected=selected)
            if (expanded) {
                var count by remember { mutableIntStateOf(5) }
                profile.climbs.take(count).forEachIndexed { i, hill ->
                    HorizontalDivider(color = rc.line)
                    val tint=climbColor(i,rc.dark)
                    val pick=if(select!=null)Modifier.selectable(selected==i,role=Role.RadioButton){select(if(selected==i)-1 else i)} else Modifier
                    Row(Modifier.fillMaxWidth().then(pick).background(if(selected==i)tint.copy(alpha=.12f) else Color.Transparent)
                        .heightIn(min=48.dp).padding(horizontal=4.dp,vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(23.dp).background(tint,RoadShape.small),contentAlignment=Alignment.Center) {
                            Caption((i+1).toString(),12,if(rc.dark)Color(0xFF17251C) else Color.White,bold=true)
                        }
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text("坡段 " + (i + 1), color = rc.ink, fontWeight = FontWeight.Medium)
                            Label(courseDistanceLabel(hill.startM) + " — " + courseDistanceLabel(hill.endM))
                        }
                        Label("↑ " + hill.gainM.roundToInt() + " m · 平均 " + decimal(hill.averageGradePct) + "%")
                    }
                }
                if (profile.climbs.size > count) TextButton(onClick = { count += 5 }) { Text("更多坡段") }
                if(selected>=0 && select!=null)TextButton(onClick={select(-1)}) {Text("查看全程")}
            }
        }
    }
    if (embedded && (profile == null || profile.coverage < .99999)) TerrainDownloadPanel(course)
}

internal data class PlannedClimb(val profile: TerrainProfile, val currentM: Double,
    val startM: Double, val endM: Double, val title: String, val detail: String,val climbIndex:Int=-1)

/** Both the colour boundary and the rider use this same point on the plotted profile. */
internal data class ProfileRider(val fraction: Float, val elevationM: Double)

internal fun TerrainProfile.riderAt(distanceM: Double, startM: Double, endM: Double): ProfileRider? {
    if (endM <= startM || distanceM !in startM..endM) return null
    val point = readingAt(distanceM) ?: return null
    val height = point.elevationM?.takeIf { it.isFinite() } ?: return null
    return ProfileRider(((point.distanceM - startM) / (endM - startM)).toFloat(), height)
}

internal fun plannedClimb(profile: TerrainProfile, progress: CourseProgress): PlannedClimb? {
    if (progress.state != CourseState.ON_ROUTE) return null
    val remaining = progress.remainingM?.takeIf { it.isFinite() && it >= 0 } ?: return null
    val length = profile.samples.lastOrNull()?.distanceM ?: return null
    if (length <= 0 || remaining > length + 2) return null
    val at = (length - remaining).coerceIn(0.0, length)
    if (profile.readingAt(at)?.elevationM == null) return null
    val hill = profile.currentClimb(at)
    if (hill != null) {
        val gain = profile.remainingAscentM(at, hill.endM) ?: return null
        val index=profile.climbs.indexOf(hill)
        return PlannedClimb(profile, at, hill.startM, hill.endM, "坡段 "+(index+1)+" · 距坡顶 " + courseDistanceLabel(hill.endM - at),
            "预计还需爬升 " + gain.roundToInt() + " m",index)
    }
    val next = profile.climbs.firstOrNull { it.startM > at }
    if (next != null && profile.remainingAscentM(at, next.startM) != null) {
        val from = profile.climbs.lastOrNull { it.endM <= at }?.endM ?: 0.0
        val index=profile.climbs.indexOf(next)
        return PlannedClimb(profile, at, from, next.endM,
            "距坡段 "+(index+1)+" "+courseDistanceLabel(next.startM - at), "坡段爬升 " + next.gainM.roundToInt() + " m",index)
    }
    val gain = profile.remainingAscentM(at, length) ?: return null
    return PlannedClimb(profile, at, 0.0, length, "路书剩余 " + courseDistanceLabel(remaining),
        "预计还需爬升 " + gain.roundToInt() + " m")
}

@Composable internal fun rememberPlannedClimb(course: BikeCourse?, progress: CourseProgress): PlannedClimb? {
    val profile = cachedProfile(course) ?: return null
    return remember(profile, progress.remainingM, progress.state) { plannedClimb(profile, progress) }
}

@Composable internal fun TerrainChart(profile: TerrainProfile, startM: Double, endM: Double, marker: Double?,
    color: Color, muted: Color, modifier: Modifier, selected:Int=-1, instrument:Boolean=false,
    inspectEnabled:Boolean=true, header:(@Composable ()->Unit)?=null) {
    val dark=rc.dark || instrument
    val points = remember(profile, startM, endM) {
        val first = profile.samples.binarySearchBy(startM) { it.distanceM }.let { if (it < 0) (-it - 2).coerceAtLeast(0) else it }
        val last = profile.samples.binarySearchBy(endM) { it.distanceM }.let { if (it < 0) (-it - 1).coerceAtMost(profile.samples.lastIndex) else it }
        profile.samples.subList(first, last + 1)
    }
    val axis = remember(points) {
        val heights = points.mapNotNull { it.elevationM }
        val low = floor((heights.minOrNull() ?: 0.0) / 5) * 5
        val high = max(low + 5, ceil((heights.maxOrNull() ?: low + 5) / 5) * 5)
        low to high
    }
    val inspectionKey=remember(profile,startM,endM,selected,inspectEnabled) { Any() }
    var inspection by remember(inspectionKey) { mutableStateOf<Float?>(null) }
    val inspectedM=inspection?.let { startM+(endM-startM)*it }
    val reading = remember(profile,inspectedM) { inspectedM?.let(profile::readingAt) }
    val distanceText = reading?.let {
        if (it.distanceM < 1000) "${it.distanceM.roundToInt()} m" else "${decimal(it.distanceM / 1000,2)} km"
    }
    val measurements = reading?.let {
        if(it.elevationM==null) "此处无高程数据" else "海拔 ${it.elevationM.roundToInt()} m · 坡度 ${gradeText(it.gradePct)}" +
            if(it.gradePct!=null) "%" else ""
    }
    val position = reading?.let { "距起点 $distanceText" + (it.climbNumber?.let { n -> " · 坡段 $n" } ?: "") }
    val activeLine = if(instrument) Color.White else rc.ink
    val currentReading = rememberUpdatedState(reading)
    val cursor = marker?.let { metres ->
        val motion = remember(profile, startM, endM) { Animatable(metres.toFloat()) }
        LaunchedEffect(motion, metres) {
            // Keep small GNSS steps smooth without travelling through an entire climb on rejoin.
            val target = metres.toFloat()
            if (abs(target - motion.value) in .01f..30f) {
                motion.animateTo(target, tween(360, easing = LinearEasing))
            } else motion.snapTo(target)
        }
        motion.asState()
    }
    val gesture = if(!inspectEnabled || endM<=startM) Modifier else Modifier
        .semantics {
            contentDescription="预计爬升曲线"
            stateDescription=if(position==null) "按住并左右滑动查看沿线数据" else "$position，$measurements"
            progressBarRangeInfo=ProgressBarRangeInfo((inspectedM ?: marker ?: startM).toFloat(),startM.toFloat()..endM.toFloat())
            setProgress { inspection=((it-startM)/(endM-startM)).toFloat().coerceIn(0f,1f); true }
            if(inspection!=null)customActions=listOf(CustomAccessibilityAction("结束查看"){inspection=null;true})
        }
        .chartInspection(inspectionKey) { inspection=it }
    if(instrument) header?.invoke()
    val drawing = remember(points, axis, startM, endM, profile, selected, color, muted, dark, activeLine, instrument, cursor) {
        Modifier.drawWithCache {
            val top = (if (instrument) 7.dp else 4.dp).toPx()
            val bottom = (size.height - top).coerceAtLeast(top + 1)
            val span = (endM - startM).coerceAtLeast(1.0)
            fun horizontal(m: Double) = (((m - startM) / span).coerceIn(0.0, 1.0) * size.width).toFloat()
            val stroke = Path()
            val fill = Path()
            var previousSegment: Int? = null
            var startX = 0f
            var lastX = 0f
            fun closeRun() {
                if (previousSegment != null) {
                    fill.lineTo(lastX, bottom)
                    fill.lineTo(startX, bottom)
                    fill.close()
                    previousSegment = null
                }
            }
            for (sample in points) {
                if (sample.segment != previousSegment) closeRun()
                val elevation = sample.elevationM
                if (elevation == null) { closeRun(); continue }
                val x = horizontal(sample.distanceM)
                val y = bottom - ((elevation - axis.first) / (axis.second - axis.first)).toFloat() * (bottom - top)
                if (previousSegment == null) {
                    startX = x
                    stroke.moveTo(x, y)
                    fill.moveTo(x, y)
                } else {
                    stroke.lineTo(x, y)
                    fill.lineTo(x, y)
                }
                lastX = x
                previousSegment = sample.segment
            }
            closeRun()
            val brush = Brush.verticalGradient(listOf(color.copy(alpha = .24f), color.copy(alpha = .04f)), top, bottom)
            val aheadLine = muted.copy(alpha = .68f)
            val aheadFill = muted.copy(alpha = .09f)
            val contour = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            val labels=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                this.color=if(dark)android.graphics.Color.rgb(23,37,28) else android.graphics.Color.WHITE
                textAlign=android.graphics.Paint.Align.CENTER
                textSize=10.sp.toPx()
                isFakeBoldText=true
            }
            val bands=profile.climbs.mapIndexedNotNull { i,hill ->
                if(hill.endM<=startM || hill.startM>=endM)null
                else Triple(i,horizontal(hill.startM),horizontal(hill.endM))
            }
            onDrawBehind {
                for (y in listOf(top, (top + bottom) / 2, bottom))
                    drawLine(muted.copy(alpha = .20f), Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
                val rider = cursor?.let { profile.riderAt(it.value.toDouble().coerceIn(startM, endM), startM, endM) }
                val splitX = rider?.let { it.fraction * size.width }
                if (cursor == null) {
                    drawPath(fill, brush)
                    drawPath(stroke, color, style = contour)
                } else {
                    drawPath(fill, aheadFill)
                    drawPath(stroke, aheadLine, style = contour)
                    if (splitX != null) clipRect(right = splitX) {
                        drawPath(fill, brush)
                        drawPath(stroke, color, style = contour)
                    }
                }
                var lastLabel=-1000f
                val radius=8.dp.toPx()
                val selectedBand=bands.firstOrNull {it.first==selected}
                val featured=selectedBand?.let {(it.second+it.third)/2}
                for((i,from,to) in bands){
                    val tint=climbColor(i,dark)
                    val coloredEnd = if (cursor == null) to else min(to, splitX ?: 0f)
                    if (coloredEnd > from) clipRect(left=from,right=coloredEnd) {
                        drawPath(fill,tint.copy(alpha=if(i==selected).33f else .16f))
                        drawPath(stroke,tint,style=Stroke(if(i==selected)3.dp.toPx() else 2.dp.toPx()))
                    }
                    if(instrument && bands.size==1 && selected==i) continue // The heading already names this climb.
                    val x=(from+to)/2
                    if(i==selected || x-lastLabel>radius*2.3f && (featured==null || abs(x-featured)>radius*2.3f)){
                        val y=top+radius
                        drawCircle(tint,radius,Offset(x,y))
                        drawContext.canvas.nativeCanvas.drawText((i+1).toString(),x,y-(labels.ascent()+labels.descent())/2,labels)
                        lastLabel=x
                    }
                }
                if (rider != null && splitX != null) {
                    val y = bottom - ((rider.elevationM - axis.first) / (axis.second - axis.first)).toFloat() * (bottom - top)
                    val center = Offset(splitX, y)
                    drawCircle(Color(0xFF1B2B23), 6.dp.toPx(), center)
                    drawCircle(Color.White, 4.8.dp.toPx(), center)
                    drawCircle(color, 2.8.dp.toPx(), center)
                }
                currentReading.value?.let { point ->
                    val x=horizontal(point.distanceM)
                    drawLine(activeLine,Offset(x,top),Offset(x,bottom),1.5.dp.toPx())
                    point.elevationM?.let { altitude ->
                        val y=bottom-((altitude-axis.first)/(axis.second-axis.first)).toFloat()*(bottom-top)
                        drawCircle(activeLine,4.5.dp.toPx(),Offset(x,y))
                        drawCircle(if(instrument) color else Color.White,2.4.dp.toPx(),Offset(x,y))
                    }
                }
            }
        }
    }
    Row(modifier.semantics { contentDescription = "海拔剖面，纵轴 " + axis.first.roundToInt() + " 至 " + axis.second.roundToInt() + " 米" }) {
        Box(Modifier.weight(1f).fillMaxHeight().padding(horizontal = if (instrument) 6.dp else 0.dp).then(gesture).then(drawing)) {
            val at=inspection
            if(at!=null && reading!=null) {
                ChartReadout(at,position.orEmpty(),listOf(measurements.orEmpty()),Modifier.matchParentSize())
            }
        }
        Column(Modifier.fillMaxHeight().padding(start = 6.dp), horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.SpaceBetween) {
            Caption(axis.second.roundToInt().toString() + " m", 10, muted)
            Caption(axis.first.roundToInt().toString() + " m", 10, muted)
        }
    }
    if(!instrument) {
        Row(Modifier.fillMaxWidth().heightIn(min=24.dp), verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            Caption("起点",11,muted)
            Box(Modifier.weight(1f),contentAlignment=Alignment.Center){ Caption("按住曲线查看",11,muted) }
            Caption(courseDistanceLabel(endM),11,muted)
        }
    }
}
