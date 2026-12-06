package cn.roadmeter

import androidx.compose.foundation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.material3.Text
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.*
import kotlin.math.*

private val zoneColors=listOf(Color(0xFFA0ACB4),Color(0xFF83B9EF),Color(0xFF8CDECE),Color(0xFFF0D36C),
    Color(0xFFFFA159),Color(0xFFFF735F),Color(0xFFDE93E8))
internal fun powerZone(pct:Double) = listOf(55,75,90,105,120,150).count { pct>it }+1

@Composable internal fun MainInstrument(l:Live,ftp:Int,page:Int,modifier:Modifier,planned:PlannedClimb?=null,inspectEnabled:Boolean=true) {
    val tone=if(page==2)ice else ember
    val watts=l.displayPower3s
    val percent=if(ftp>0 && watts!=null) watts*100.0/ftp else null
    val primary=when(page){1->watts?.toDouble();2->l.grade;else->l.speedKmh}
    val estimateTrend=page==1 && l.usingEstimatedPower
    val secondary=when(page){1->decimal(if(estimateTrend) l.estimate30 else l.lapAvgPower,0);2->decimal(l.ascentM.takeIf { l.hasClimbData },0);else->watts?.toString() ?: "—"}
    val waitNote=if(page==2)l.ascentNote else l.powerNote.takeIf {watts==null}.orEmpty()
    val details=if(waitNote.isNotEmpty())waitNote else when(page){
        1->"本圈计时   "+clockText(l.lapMovingSec)
        2->l.altitudeSource
        else->if (l.usingEstimatedPower) {
            "最近 3 秒平均值"
        } else "全程平均功率   "+decimal(l.rideAvgPower,0)+" W"
    }
    val chart=remember(page,estimateTrend,l.recentEstimateSeries,l.recentSpeedSeries,l.recentPowerSeries,l.recentAltitude){
        when(page){1->if(estimateTrend) l.recentEstimateSeries else l.recentPowerSeries.map { it?.toDouble() };2->l.recentAltitude;else->l.recentSpeedSeries}
    }
    val trace=when(page) {
        0->Modifier.readingDrawTrace(l,"speed",l.speedReceivedMs.takeIf {l.speedKmh!=null},l.speedObservedMs)
        1->Modifier
        else->Modifier.readingDrawTrace(l,"grade",l.fixReceivedMs.takeIf {l.grade!=null},l.fixMeasurementMs)
    }
    val wattTrace=when {
        page==2 || watts==null->Modifier
        l.usingEstimatedPower->Modifier.readingDrawTrace(l,"estimate3s",l.estimateGeneratedMs)
        else->Modifier.readingDrawTrace(l,"power3s",l.powerPacketMs)
    }
    BoxWithConstraints(modifier.then(trace).then(wattTrace).clip(RoadShape.inset).background(instrument)) {
        val scale=LocalDensity.current.fontScale
        val brief=maxHeight<(230f*scale).dp
        val padding=if(brief)8.dp else 10.dp
        val minimumMetrics=(32f+80f*scale).dp
        val roomy=maxHeight>maxWidth*.85f
        val primaryWeight=if(roomy)1.24f else 1.12f
        val primaryWidth=(maxWidth-32.dp)*primaryWeight/(primaryWeight+.94f)
        val dialHeight=primaryWidth*.86f
        val naturalMetrics=maxOf(minimumMetrics,dialHeight+(21f*scale).dp)
        val availableTrace=maxHeight-padding*2-minimumMetrics-(18f*scale).dp-10.dp
        val showTrace=availableTrace>=28.dp
        val preferredTrace=if(roomy)(maxHeight*.28f).coerceIn(64.dp,126.dp) else 64.dp
        // Leave room for the climb profile even when the speedometer would use all spare height.
        val traceHeight=if(page==2) {
            (maxHeight*.28f).coerceIn(48.dp,126.dp).coerceAtMost(availableTrace.coerceAtLeast(28.dp))
        } else minOf(preferredTrace,
            maxHeight-padding*2-naturalMetrics-(32f*scale).dp-10.dp).coerceIn(28.dp,availableTrace.coerceAtLeast(28.dp))
        Column(Modifier.fillMaxSize().padding(horizontal=12.dp,vertical=padding)) {
            Row(Modifier.fillMaxWidth().weight(1f),verticalAlignment=Alignment.CenterVertically) {
                Column(Modifier.weight(primaryWeight).heightIn(max=naturalMetrics),horizontalAlignment=Alignment.CenterHorizontally) {
                    Text(listOf("当前速度",l.power3sLabel,"当前坡度")[page],color=instrumentMuted,fontSize=16.sp,lineHeight=20.sp,fontWeight=FontWeight.Medium,maxLines=2)
                    val min=if(page==2) -max(15.0,ceil(abs(primary ?: 0.0)/5)*5) else 0.0
                    val max=when(page) {
                        1->max(ftp.takeIf {it>0}?.times(1.5) ?: 400.0, ceil((primary ?: 0.0)/50)*50)
                        2->-min
                        else->max(60.0,ceil((primary ?: 0.0)/10)*10)
                    }
                    Dial(primary, if(page==1)0 else 1, listOf("km/h","W","%")[page], min,max,tone,
                        Modifier.weight(1f,fill=false).height(dialHeight).fillMaxWidth())
                }
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(.94f),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                    Text(listOf(l.power3sLabel,if(estimateTrend) thirtySecondPowerEstimateLabel else "本圈平均功率","累计爬升")[page],color=instrumentMuted,fontSize=16.sp,lineHeight=20.sp,fontWeight=FontWeight.Medium,maxLines=2)
                    Row(Modifier.fillMaxWidth().height(((if(brief)60f else 84f)*scale).dp),verticalAlignment=Alignment.Bottom) {
                        FittedRideNumeral(secondary,if(brief)60f else 78f,Color.White,Modifier.weight(1f).fillMaxHeight())
                        Caption(if(page==2)"m" else "W",14,instrumentMuted,Modifier.padding(start=4.dp,bottom=(5f*scale).dp))
                    }
                    if(page!=2 && ftp>0 && waitNote.isEmpty()) {
                        ZoneRail(percent)
                    } else Text(if(waitNote.isEmpty() && !showTrace && planned!=null) planned.title+" · "+planned.detail else details,color=instrumentMuted,fontSize=13.sp,lineHeight=16.sp,maxLines=2)
                }
            }
            if(showTrace) {
                Spacer(Modifier.height(3.dp))
                Box(Modifier.fillMaxWidth().height(1.dp).background(Color.White.copy(alpha=.14f)))
                Spacer(Modifier.height(if(brief)3.dp else 6.dp))
                if(planned!=null) {
                    TerrainChart(planned.profile,planned.startM,planned.endM,planned.currentM,
                        ice,instrumentMuted,Modifier.fillMaxWidth().height(traceHeight),selected=planned.climbIndex,
                        instrument=true,inspectEnabled=inspectEnabled) {
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                            Caption(planned.title,12,Color.White,bold=true)
                            Caption(planned.detail,11,ice)
                        }
                    }
                } else {
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                        Caption(listOf("速度走势",if(estimateTrend) TrainingMetric.CYCLING_ESTIMATE.label else "实测功率走势","高度变化")[page],11,Color.White,bold=true)
                        Spacer(Modifier.weight(1f))
                        val tail=when(page) {
                            0->"均速  "+decimal(l.rideAvgSpeedKmh)+" km/h"
                            1->if(estimateTrend) "最近 60 秒" else "全程平均功率  "+decimal(l.rideAvgPower,0)+" W"
                            else->"高差  "+decimal(l.recentAltitude.takeIf{it.size>1}?.let{it.last()-it.first()},1)+" m"
                        }
                        Caption(tail,10,instrumentMuted)
                    }
                    TrendWithScale(chart,tone,page,inspectEnabled,Modifier.fillMaxWidth().height(traceHeight))
                    if(!brief && availableTrace>90.dp) Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                        Caption(if(page==2)"较早" else "−60 s",10,instrumentMuted)
                        Caption("现在",10,instrumentMuted)
                    }
                }
            }
        }
    }
}

@Composable private fun ZoneRail(pct:Double?) {
    val zone=pct?.let { powerZone(it) }
    Column(verticalArrangement=Arrangement.spacedBy(3.dp)) {
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(2.dp)) {
            zoneColors.forEachIndexed { index,c ->
                Box(Modifier.weight(1f).height(if(zone==index+1)6.dp else 4.dp)
                    .background(if(zone==index+1)c else c.copy(alpha=.38f),RoundedCornerShape(1.dp)))
            }
        }
        Caption(if(pct==null)"等待功率" else "Z${zone}   ·   ${pct.roundToInt()}% FTP",11,
            if(zone==null)instrumentMuted else zoneColors[zone-1],bold=true)
    }
}

@Composable private fun Dial(value:Double?,digits:Int,unit:String,low:Double,high:Double,tone:Color,modifier:Modifier) {
    BoxWithConstraints(modifier,contentAlignment=Alignment.Center) {
        val height=maxHeight.value
        val label=decimal(value,digits)
        val scale=LocalDensity.current.fontScale
        val target=((value ?: low)-low).div(high-low).coerceIn(0.0,1.0).toFloat()
        val arcPosition=key(unit,value!=null) {
            animateFloatAsState(target,tween(RoadMotion.feedback),label="仪表指针")
        }
        Canvas(Modifier.fillMaxSize()) {
            val radius=min(size.width*.46f,size.height*.575f)
            val center=Offset(size.width/2,size.height*.63f)
            val start=156f
            val total=228f
            fun point(angle:Float,r:Float):Offset {
                val rad=Math.toRadians(angle.toDouble())
                return Offset(center.x+cos(rad).toFloat()*r,center.y+sin(rad).toFloat()*r)
            }
            fun arc(r:Float,color:Color,a:Float,sweep:Float,w:Float) {
                drawArc(color,a,sweep,false,Offset(center.x-r,center.y-r),Size(r*2,r*2),style=Stroke(w,cap=StrokeCap.Butt))
            }
            val fraction=arcPosition.value
            val zero=(-low/(high-low)).coerceIn(0.0,1.0).toFloat()
            arc(radius*.91f,Color(0xFF3B454B),start,total,4.dp.toPx())
            if(value!=null) {
                arc(radius*.91f,tone,start+total*min(zero,fraction),total*abs(fraction-zero),4.dp.toPx())
                drawCircle(Color.White,2.5.dp.toPx(),point(start+total*fraction,radius*.91f))
            }
            for(i in 0..24) {
                val angle=start+total*i/24
                drawLine(if(i%4==0)instrumentMuted else Color(0xFF58636A),
                    point(angle,radius*.99f),point(angle,radius*(if(i%4==0)1.07f else 1.025f)),1.dp.toPx())
            }
        }
        Column(Modifier.offset(y=(height*.07f).dp).fillMaxWidth(.82f),horizontalAlignment=Alignment.CenterHorizontally) {
            FittedRideNumeral(label,104f,Color.White,Modifier.fillMaxWidth().height((height*.62f).dp),Alignment.Center)
            Caption(unit,if(height<66)11 else 14,instrumentMuted,bold=true)
        }
        if(height>=100f*scale)Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth(.92f),horizontalArrangement=Arrangement.SpaceBetween) {
            Caption(low.roundToInt().toString(),9,instrumentMuted)
            Caption(high.roundToInt().toString(),9,instrumentMuted)
        }
    }
}

@Composable private fun TrendWithScale(liveSeries:List<Double?>,color:Color,page:Int,inspectEnabled:Boolean,modifier:Modifier) {
    var snapshot by remember(page,inspectEnabled) { mutableStateOf<List<Double?>?>(null) }
    var fraction by remember(page,inspectEnabled) { mutableStateOf<Float?>(null) }
    val series=snapshot ?: liveSeries
    val valid=remember(series){series.filterNotNull().filter { it.isFinite() }}
    val step=when(page){0->2.0;1->25.0;else->5.0}
    val range=remember(valid,step) {
        val bottom=floor((valid.minOrNull() ?: 0.0)/step)*step
        val top=ceil((valid.maxOrNull() ?: step)/step)*step
        bottom to max(top,bottom+step)
    }
    Row(modifier,verticalAlignment=Alignment.CenterVertically) {
        val inspect=if(!inspectEnabled || valid.isEmpty()) Modifier else Modifier.chartInspection(page) { at ->
            if(at==null) snapshot=null else if(snapshot==null) snapshot=liveSeries
            fraction=at
        }
        Box(Modifier.weight(1f).fillMaxHeight().then(inspect)) {
            Trend(series,color,range,Modifier.fillMaxSize())
            if(valid.isEmpty()) Caption("等待"+listOf("速度","功率","高度")[page]+"采样",10,instrumentMuted,Modifier.align(Alignment.Center))
            fraction?.takeIf { series.isNotEmpty() }?.let { at ->
                val index=(at*series.lastIndex).roundToInt()
                val x=index.toFloat()/series.lastIndex.coerceAtLeast(1)
                Canvas(Modifier.matchParentSize()) {
                    val lineX=1.dp.toPx()+(size.width-2.dp.toPx())*x
                    drawLine(color,Offset(lineX,0f),Offset(lineX,size.height),1.dp.toPx())
                }
                val title=if(page==2)"海拔" else if(index==series.lastIndex)"最新" else "${series.lastIndex-index} 秒前"
                val value=series[index]?.let { decimal(it,if(page==1)0 else 1)+" "+listOf("km/h","W","m")[page] } ?: "缺测"
                ChartReadout(x,title,listOf(value))
            }
        }
        if(valid.isNotEmpty()) Column(Modifier.fillMaxHeight().padding(start=5.dp),
            horizontalAlignment=Alignment.End,verticalArrangement=Arrangement.SpaceBetween) {
            Caption(decimal(range.second,0),9,instrumentMuted)
            Caption(decimal(range.first,0),9,instrumentMuted)
        }
    }
}

@Composable private fun Trend(series:List<Double?>,color:Color,range:Pair<Double,Double>,modifier:Modifier) {
    Canvas(modifier) {
        val w=size.width
        val bottom=size.height-2.dp.toPx()
        val top=4.dp.toPx()
        for(i in 0..4) drawLine(Color.White.copy(alpha=.09f),Offset(w*i/4,top),Offset(w*i/4,bottom),1f)
        drawLine(Color.White.copy(alpha=.17f),Offset(0f,bottom),Offset(w,bottom),1f)
        val origin=range.first
        val span=range.second-origin
        var line=Path()
        var first:Offset?=null
        var last:Offset?=null
        var count=0
        fun finish() {
            val a=first ?: return
            val b=last ?: return
            if(count>1) {
                val fill=Path().apply { addPath(line);lineTo(b.x,bottom);lineTo(a.x,bottom);close() }
                drawPath(fill,Brush.verticalGradient(listOf(color.copy(alpha=.32f),color.copy(alpha=.02f)),top,bottom))
                drawPath(line,color,style=Stroke(2.dp.toPx(),cap=StrokeCap.Round,join=StrokeJoin.Round))
            } else drawCircle(color,2.dp.toPx(),a)
            first=null;last=null;count=0;line=Path()
        }
        series.forEachIndexed { i,value ->
            if(value==null || !value.isFinite()) finish() else {
                val pt=Offset(1.dp.toPx()+(w-2.dp.toPx())*i/(series.size-1).coerceAtLeast(1),
                    bottom-(bottom-top)*((value-origin)/span).toFloat())
                if (first == null) {
                    first = pt
                    line.moveTo(pt.x, pt.y)
                } else {
                    line.lineTo(pt.x, pt.y)
                }
                last = pt
                count++
                if(i==series.lastIndex) drawCircle(Color.White,2.5.dp.toPx(),pt)
            }
        }
        finish()
    }
}
