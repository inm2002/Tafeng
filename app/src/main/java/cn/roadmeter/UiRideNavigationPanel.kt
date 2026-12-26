package cn.roadmeter

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal data class MapMetric(val label:String,val value:String)

internal fun liveMapMetrics(live:Live):List<MapMetric> {
    val distance=live.recordedDistanceKm
    return listOf(
        MapMetric("均速",decimal(live.rideAvgSpeedKmh)),
        if(distance!=null && distance<1) MapMetric("已骑 m",decimal(distance*1000,0))
        else MapMetric("已骑 km",decimal(distance,if((distance ?: 0.0)<100)2 else 1)),
        MapMetric(if(live.state=="recording")"骑行计时" else "已暂停",clockText(live.movingSec))
    )
}

internal fun liveMapSensors(live:Live,equipment:DashboardEquipment):List<MapMetric> = buildList {
    if(!equipment.lapTraining) add(MapMetric(if(live.usingEstimatedPower)"估算 W" else "功率 W",live.displayPower3s?.toString() ?: "—"))
    if(equipment.heartRate)add(MapMetric("心率",live.hr?.toString() ?: "—"))
    if(equipment.powerMeter)add(MapMetric("踏频",live.cadence?.toString() ?: "—"))
}

/** The first row pairs the next decision with speed. The lower rail uses the meter's numerals. */
@Composable private fun GuidanceInstrument(live:Live,compact:Boolean,equipment:DashboardEquipment,
    onGnss:(()->Unit)?,modifier:Modifier,instructions:@Composable ()->Unit) {
    Surface(modifier,shape=RoadShape.card,color=if(rc.dark)rc.hero else rc.bg,shadowElevation=5.dp) {
        Column {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { instructions() }
                Spacer(Modifier.width(1.dp).height(48.dp).background(rc.line))
                Column(Modifier.width(if(compact)80.dp else 91.dp),
                    horizontalAlignment=Alignment.CenterHorizontally) {
                    FittedRideNumeral(decimal(live.speedKmh),if(compact)36f else 44f,rc.ink,
                        Modifier.fillMaxWidth().height(if(compact)39.dp else 49.dp).padding(horizontal=6.dp),Alignment.Center)
                    Caption("km/h",14,rc.green,bold=true)
                }
            }
            val metrics=liveMapMetrics(live)
            val sensors=liveMapSensors(live,equipment)
            val gps=if(live.state=="paused") "暂停" else (live.gps as? GpsSignal.Fix)?.mapLabel ?: "待定位"
            HorizontalDivider(Modifier.padding(horizontal=14.dp),color=rc.line)
            Row(Modifier.fillMaxWidth().padding(horizontal=5.dp).heightIn(min=if(compact)49.dp else 56.dp),
                verticalAlignment=Alignment.CenterVertically) {
                metrics.forEachIndexed { i,m ->
                    Column(Modifier.weight(if(i==2 && live.movingSec>=3600)1.35f else 1f),
                        horizontalAlignment=Alignment.CenterHorizontally) {
                        FittedRideNumeral(m.value,if(compact)21f else 24f,rc.ink,
                            Modifier.fillMaxWidth().height(if(compact)24.dp else 28.dp).padding(horizontal=3.dp),Alignment.Center)
                        Caption(m.label,12,rc.muted)
                    }
                }
                Column(Modifier.weight(1f).heightIn(min=48.dp)
                    .then(if(onGnss==null) Modifier else Modifier.clickable(role=Role.Button,
                        onClickLabel="查看卫星定位",onClick=onGnss)),
                    verticalArrangement=Arrangement.Center,horizontalAlignment=Alignment.CenterHorizontally) {
                    Box(Modifier.height(if(compact)24.dp else 28.dp),contentAlignment=Alignment.Center) {
                        Caption(gps,if(compact)14 else 16,if(live.navigationFixReady)rc.green else rc.muted,bold=true)
                    }
                    Caption("GPS",12,rc.muted)
                }
            }
            if(sensors.isNotEmpty())Row(Modifier.fillMaxWidth().background(rc.tint)
                .padding(vertical=5.dp,horizontal=8.dp),horizontalArrangement=Arrangement.SpaceEvenly) {
                sensors.forEach { metric ->
                    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                        Caption(metric.label,12,rc.muted)
                        Numeral(metric.value,18f,rc.ink)
                    }
                }
            }
        }
    }
}

private val arrivalClock=DateTimeFormatter.ofPattern("HH:mm",Locale.CHINA)

internal fun arrivalLabel(dest:RideDestination,now:ZonedDateTime):String? {
    val minutes=dest.etaMinutes ?: return null
    val eta=now.plusMinutes(minutes.toLong())
    val day=when(eta.toLocalDate().toEpochDay()-now.toLocalDate().toEpochDay()) {
        0L -> "预计 "
        1L -> "预计明天 "
        else -> return null
    }
    return day+eta.format(arrivalClock)+" 到达"
}

internal fun remainingLabel(dest:RideDestination,recording:Boolean):String {
    if(dest.remainingM<0.5) return "终点附近"
    val duration=if(recording)dest.timeLabel else null
    return if(duration==null) "剩余 "+dest.distanceLabel else dest.distanceLabel+"  ·  "+duration
}

private val routeNumber=Regex("""\d+(?:\.\d+)?""")

/** Set the units on the same baseline as the instrument numerals. Keep long rides on one line. */
@Composable private fun RemainingRide(label:String) {
    val colors=rc
    val measure=rememberTextMeasurer()
    val style=LocalTextStyle.current.copy(color=colors.ink,fontWeight=FontWeight.SemiBold)
    BoxWithConstraints(Modifier.fillMaxWidth(),contentAlignment=Alignment.Center) {
        val width=constraints.maxWidth
        val text=remember(label,colors,style,measure,width) {
            fun line(size:Int)=buildAnnotatedString {
                val units=SpanStyle(fontSize=(size*.53f).sp,color=colors.green)
                val digits=SpanStyle(fontSize=size.sp,fontFamily=RaceFont,fontWeight=FontWeight.Normal)
                var next=0
                for(number in routeNumber.findAll(label)) {
                    withStyle(units) { append(label.substring(next,number.range.first)) }
                    withStyle(digits) { append(number.value) }
                    next=number.range.last+1
                }
                withStyle(units) { append(label.substring(next)) }
            }
            val full=line(32)
            val measured=measure.measure(full,style,softWrap=false,maxLines=1).size.width
            if(measured<=width) full else line((31f*width/measured).toInt().coerceAtLeast(20))
        }
        Text(text,style=style,textAlign=TextAlign.Center,maxLines=2)
    }
}

@Composable private fun MapDestination(live:Live,progress:CourseProgress?,lapNotice:Int?,example:Boolean,
                                       onMeter:(()->Unit)?,modifier:Modifier) {
    val dest=rideDestination(live,progress).takeIf { lapNotice==null && !example }
    val recording=live.state=="recording"
    val lap=lapNotice?.let { "第 $it 圈已记录" }
    val main=when {
        lap!=null -> lap
        example -> "示例路线"
        dest!=null -> remainingLabel(dest,recording)
        progress?.state==CourseState.ARRIVED -> "已到达终点"
        else -> "第 "+live.lapNumber+" 圈  "+clockText(live.lapMovingSec)
    }
    val detail=when {
        lap!=null -> "第 "+live.lapNumber+" 圈  "+clockText(live.lapMovingSec)
        example -> "码表布局预览"
        dest!=null && recording -> arrivalLabel(dest,ZonedDateTime.now())
        live.elapsedSec>live.movingSec -> "总用时 "+clockText(live.elapsedSec)
        else -> null
    }
    Row(modifier.heightIn(min=66.dp),verticalAlignment=Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(horizontal=8.dp,vertical=4.dp)
            .semantics(mergeDescendants=true) {},horizontalAlignment=Alignment.CenterHorizontally) {
            if(dest!=null) RemainingRide(main)
            else Caption(main,20,rc.ink,bold=true)
            if(detail!=null)Caption(detail,15,rc.muted)
        }
        if(onMeter!=null) {
            Spacer(Modifier.width(1.dp).height(36.dp).background(rc.line))
            MeterLink(onMeter)
        }
    }
}

@Composable private fun MeterLink(onMeter:()->Unit) {
    Column(Modifier.width(76.dp).heightIn(min=60.dp).clip(RoadShape.control)
        .clickable(role=Role.Button,onClickLabel="切回码表",onClick=onMeter),
        horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center) {
        RoadSymbol(RoadIcon.Speed,rc.green,Modifier.size(26.dp))
        Caption("码表",14,rc.green,bold=true)
    }
}

internal fun recenterText(live:Live,example:Boolean)=when {
    example -> "返回预览"
    live.navigationFixReady && live.state=="recording" -> "回到当前位置"
    live.fixMeasurementMs>0 || live.distanceM>0 -> "回到最近位置"
    else -> "恢复跟随"
}

@Composable internal fun RideNavigationPanel(
    live:Live,progress:CourseProgress?,wide:Boolean,locked:Boolean,browsing:Boolean,example:Boolean,
    equipment:DashboardEquipment,lapNotice:Int?,onMeter:(()->Unit)?,onGnss:(()->Unit)?,
    onRecenter:()->Unit,instructions:@Composable ()->Unit,map:@Composable BoxScope.()->Unit
) {
    val showMeter=onMeter.takeUnless { locked }
    Column(Modifier.fillMaxSize().background(rc.bg)) {
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            map()
            val width=if(wide)minOf(394.dp,maxWidth*.48f) else minOf(500.dp,maxWidth-24.dp)
            if(!example || !browsing)GuidanceInstrument(live,wide,equipment,onGnss.takeUnless { locked },
                Modifier.align(if(wide)Alignment.TopStart else Alignment.TopCenter)
                    .padding(start=if(wide)12.dp else 0.dp,top=if(wide)8.dp else 12.dp).width(width),instructions)
            if(wide && !(example && browsing)) {
                Surface(Modifier.align(Alignment.BottomStart).padding(start=12.dp,bottom=32.dp).width(width),
                    color=rc.bg,shape=RoadShape.inset,shadowElevation=3.dp) {
                    MapDestination(live,progress,lapNotice,example,showMeter,Modifier.fillMaxWidth())
                }
            }
            // A floating action keeps the map's viewport stable during the entire drag.
            if(browsing && !locked) {
                val inset=if(wide && !example)width+12.dp else 0.dp
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .padding(start=inset,end=if(wide)72.dp else 0.dp,bottom=36.dp),
                    contentAlignment=Alignment.Center) {
                    Surface(onClick=onRecenter,shape=RoadShape.inset,shadowElevation=5.dp,
                        color=rc.bg,contentColor=rc.ink) {
                        Row(Modifier.heightIn(min=52.dp).padding(horizontal=16.dp),
                            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            RoadSymbol(RoadIcon.Location,rc.green,Modifier.size(23.dp))
                            Caption(recenterText(live,example),16,rc.ink,bold=true)
                        }
                    }
                }
            }
        }
        if(!wide) {
            HorizontalDivider(color=rc.line)
            MapDestination(live,progress,lapNotice,example,showMeter,Modifier.fillMaxWidth())
        }
    }
}
