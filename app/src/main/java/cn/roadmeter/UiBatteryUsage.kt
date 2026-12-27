package cn.roadmeter

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToLong

@Composable internal fun BatteryUsageCard(samples:List<BatterySample>,live:Boolean=false,endurance:PhoneEndurance?=null,etaMinutes:Int?=null) {
    val summary=remember(samples) {summarizeBattery(samples)}
    var explain by remember {mutableStateOf(false)}
    val color=rc.green
    Panel {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            RoadSymbol(RoadIcon.Battery,color,Modifier.size(22.dp))
            Text("整机用电",Modifier.weight(1f),color=rc.ink,fontSize=17.sp,fontWeight=FontWeight.SemiBold)
            IconButton(onClick={explain=true},modifier=Modifier.size(40.dp)) {
                RoadSymbol(RoadIcon.Info,rc.muted,Modifier.size(20.dp),"电池统计说明")
            }
        }
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text("${summary.startPercent?.toString() ?: "—"}%  →  ${summary.endPercent?.toString() ?: "—"}%",
                    color=rc.ink,fontSize=26.sp,fontWeight=FontWeight.SemiBold,
                    style=androidx.compose.ui.text.TextStyle(fontFeatureSettings="tnum"))
            }
        }
        if(samples.size>1)BatteryTrend(samples)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(14.dp)) {
            BatteryStat("平均下降",summary.dropPerHour?.let {decimal(it,1)+"% / h"} ?: "—",Modifier.weight(1f))
            BatteryStat("亮屏时间",clockText(summary.screenOnMs/1000),Modifier.weight(1f))
        }
        if(live) {
            val plugged=samples.lastOrNull()?.let { it.plugged==true || it.charging==true }==true
            val margin=endurance?.margin(etaMinutes)
            Row(Modifier.fillMaxWidth().clip(RoadShape.control).background(color.copy(alpha=.07f)).padding(12.dp),
                verticalAlignment=Alignment.CenterVertically) {
                Text(when {
                    plugged -> "正在外接电源"
                    endurance==null -> "正在积累用电数据"
                    endurance.fromHistory -> "历史续航参考"
                    else -> "按本次耗电估算"
                }, Modifier.weight(1f),color=rc.ink,fontSize=14.sp)
                if(!plugged && endurance!=null)Text(endurance.durationLabel,color=color,fontSize=15.sp,fontWeight=FontWeight.SemiBold)
            }
            if(!plugged && margin!=null && etaMinutes!=null) {
                val warning=margin!=FinishMargin.ENOUGH
                Text("到终点约 "+batteryHours(etaMinutes.toLong())+" · "+margin.label,
                    color=if(warning)rc.warning else rc.green,fontSize=14.sp,fontWeight=FontWeight.SemiBold)
                if(warning) Label("可降低屏幕亮度或连接电源。")
            }
        }
        if(summary.pluggedMs>0 || summary.peakTemperatureC!=null) {
            HorizontalDivider(color=rc.line)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(14.dp)) {
                if(summary.peakTemperatureC!=null)BatteryStat("最高电池温度",decimal(summary.peakTemperatureC)+" °C",Modifier.weight(1f))
                if(summary.pluggedMs>0)BatteryStat("外接电源",clockText(summary.pluggedMs/1000),Modifier.weight(1f))
            }
        }
        if(summary.gapCount>0) Label("部分时段未记录")
    }
    if(explain)AlertDialog(onDismissRequest={explain=false},shape=RoadShape.sheet,title={Text("关于电池使用")},
        text={Text("这里记录整部手机的电量变化，包含屏幕、定位和其他应用的影响。平均下降仅统计有效的未充电时段，至少积累 30 分钟且电量下降 3 个百分点后才显示。\n\n外接电源、异常跳变和采集间断分开处理；电池温度与天气气温不同。已观测 ${clockText(summary.observedMs/1000)}。续航优先按本段耗电估算。数据不足时，参考近 90 天这部手机亮屏比例相近的骑行。亮度、温度、路况和停留时间都会影响结果。")},
        confirmButton={TextButton(onClick={explain=false}) {Text("知道了")}})
}

private fun batteryHours(minutes:Long):String = when {
    minutes<60 -> "$minutes 分钟"
    minutes%60L==0L -> "${minutes/60} 小时"
    else -> "${minutes/60} 小时 ${minutes%60} 分"
}

@Composable private fun BatteryStat(label:String,value:String,modifier:Modifier) {
    Column(modifier,verticalArrangement=Arrangement.spacedBy(3.dp)) {
        Label(label)
        Text(value,color=rc.ink,fontSize=18.sp,fontWeight=FontWeight.SemiBold,
            style=androidx.compose.ui.text.TextStyle(fontFeatureSettings="tnum"))
    }
}

@Composable private fun BatteryTrend(samples:List<BatterySample>) {
    val color=rc.green;val grid=rc.line;val charging=if(rc.dark)androidx.compose.ui.graphics.Color(0xFF8CCAA7) else androidx.compose.ui.graphics.Color(0xFF337E59)
    val from=samples.firstOrNull()?.rideElapsedMs ?: 0L
    val until=samples.lastOrNull()?.rideElapsedMs ?: from
    val span=(until-from).coerceAtLeast(1)
    var fraction by remember(samples) {mutableStateOf<Float?>(null)}
    val time=fraction?.let {from+(span*it.toDouble()).roundToLong()}
    val selected=time?.let {batterySampleAt(samples,it)}
    val cursor=selected?.let {(it.rideElapsedMs-from).toFloat()/span} ?: fraction
    Column(verticalArrangement=Arrangement.spacedBy(5.dp)) {
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
            Label("电量 %")
            if(samples.any {it.plugged==true})Text("浅绿区域 · 外接电源",color=rc.muted,fontSize=11.sp)
        }
        Row(Modifier.fillMaxWidth().height(100.dp)) {
        Column(Modifier.width(30.dp).fillMaxHeight(),verticalArrangement=Arrangement.SpaceBetween) {
            listOf("100","50","0").forEach {Text(it,color=rc.muted,fontSize=10.sp)}
        }
        Box(Modifier.weight(1f).fillMaxHeight().chartInspection(samples) {fraction=it}
            .semantics {contentDescription="骑行电量趋势，纵轴 0 至 100 百分比，按住查看，浅绿区域表示外接电源"}) {
            Spacer(Modifier.matchParentSize().drawWithCache {
                fun point(s:BatterySample)=Offset(size.width*(s.rideElapsedMs-from).toFloat()/span,
                    size.height*(1-(s.levelPercent ?: 0).coerceIn(0,100)/100f))
                val line=Path();val fill=Path();var last:Offset?=null;var first:Offset?=null
                fun closeRun() {if(first!=null && last!=null) {fill.lineTo(last!!.x,size.height);fill.lineTo(first!!.x,size.height);fill.close()};first=null;last=null}
                samples.forEachIndexed {i,s->
                    if(s.levelPercent==null) {closeRun();return@forEachIndexed}
                    val p=point(s)
                    val linked=i>0 && samples[i-1].levelPercent!=null && connectedBatterySamples(samples[i-1],s)
                    if(!linked || last==null) {closeRun();line.moveTo(p.x,p.y);fill.moveTo(p.x,p.y);first=p}
                    else {line.lineTo(p.x,p.y);fill.lineTo(p.x,p.y)}
                    last=p
                };closeRun()
                val brush=Brush.verticalGradient(listOf(color.copy(alpha=.13f),color.copy(alpha=0f)))
                val chargingBands=samples.zipWithNext().mapNotNull {(a,b)->
                    if(a.plugged==true && connectedBatterySamples(a,b))point(a).x to point(b).x else null
                }
                onDrawBehind {
                    for(i in 0..2)drawLine(grid,Offset(0f,size.height*i/2),Offset(size.width,size.height*i/2),.6.dp.toPx())
                    chargingBands.forEach {(x,right)->
                        drawRect(charging.copy(alpha=.09f),Offset(x,0f),androidx.compose.ui.geometry.Size((right-x).coerceAtLeast(0f),size.height))
                    }
                    drawPath(fill,brush)
                    drawPath(line,color,style=Stroke(1.7.dp.toPx(),cap=StrokeCap.Round,join=StrokeJoin.Round))
                    samples.lastOrNull()?.takeIf {it.levelPercent!=null}?.let {drawCircle(color,3.dp.toPx(),point(it))}
                }
            })
            if(cursor!=null && time!=null) {
                Canvas(Modifier.matchParentSize()) {
                    val x=size.width*cursor
                    drawLine(color.copy(alpha=.65f),Offset(x,0f),Offset(x,size.height),1.dp.toPx())
                    selected?.levelPercent?.let {drawCircle(color,4.dp.toPx(),Offset(x,size.height*(1-it.coerceIn(0,100)/100f)))}
                }
                val lines=if(selected==null) listOf("该时段无采样") else buildList {
                    add(selected.levelPercent?.let {"电量 $it%"} ?: "电量未记录")
                    selected.temperatureC?.let {add("电池温度 ${decimal(it,1)} °C")}
                    if(selected.plugged==true)add("外接电源")
                }
                ChartReadout(cursor,clockText((selected?.rideElapsedMs ?: time)/1000),lines,Modifier.matchParentSize())
            }
        }
        }
        Row(Modifier.fillMaxWidth().padding(start=30.dp),horizontalArrangement=Arrangement.SpaceBetween) {
            Label(clockText(from/1000));Label(clockText(until/1000))
        }
    }
}
