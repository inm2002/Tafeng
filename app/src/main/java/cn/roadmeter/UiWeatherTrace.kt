package cn.roadmeter

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.IconButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.*

@Composable internal fun WeatherTimelineCard(samples:List<Sample>,start:Long,end:Long,cache:ReportTraceCache?=null) {
    val owner=cache ?: remember(samples) {ReportTraceCache(samples)}
    val chart=key(owner,start,end,samples.firstOrNull()?.timeMs,samples.lastOrNull()?.timeMs,samples.size) {
        produceState(owner.cachedWeatherTimeline(samples,start,end)) {
            value=withContext(Dispatchers.Default) {owner.weatherTimeline(samples,start,end)}
        }.value
    }
    var selected by rememberSaveable(start,end,samples.firstOrNull()?.timeMs,samples.lastOrNull()?.timeMs,samples.size) {mutableStateOf<Long?>(null)}
    var details by remember {mutableStateOf(false)}
    val sample=remember(samples,selected) {selected?.let {replaySampleAt(samples,it)}}
    val accent=trainingChartColor(TrainingMetric.WIND,rc.dark)
    Panel {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Caption("天气与风向",17,rc.ink,bold=true)
                Caption("沿途风速与天气",11,rc.muted)
            }
            if(selected!=null)TextButton(onClick={selected=null},modifier=Modifier.heightIn(min=48.dp)) {
                Text("清除游标",color=rc.green,fontSize=12.sp)
            }
            val noteColor=rc.muted
            IconButton(onClick={details=true},modifier=Modifier.size(48.dp).semantics {contentDescription="天气与风向数据说明"}) {
                Canvas(Modifier.size(18.dp)) {
                    drawCircle(noteColor,radius=size.minDimension*.43f,style=Stroke(1.3.dp.toPx()))
                    drawCircle(noteColor,1.dp.toPx(),Offset(size.width*.5f,size.height*.29f))
                    drawLine(noteColor,Offset(size.width*.5f,size.height*.47f),Offset(size.width*.5f,size.height*.73f),1.5.dp.toPx(),StrokeCap.Round)
                }
            }
        }
        if(chart==null) {
            Box(Modifier.fillMaxWidth().height(200.dp),contentAlignment=Alignment.Center) {Label("正在整理天气曲线…")}
            return@Panel
        }
        if(chart.coveredSlots==0) {Label("这个时段没有天气记录。");return@Panel}
        val selectedWind=sample?.windSpeedMps?.takeIf {it.isFinite() && it>=0}
        val value=if(selected==null)chart.wind.average.takeIf {chart.wind.count>0} else selectedWind
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.Bottom,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Caption(selected?.let(::clockText) ?: "采样均值",12,rc.muted)
                Row(verticalAlignment=Alignment.Bottom,horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                    ReportNumber(decimal(value,1),25,rc.ink)
                    Caption("m/s",12,rc.muted,Modifier.padding(bottom=4.dp))
                }
            }
            Column(Modifier.weight(1f),horizontalAlignment=Alignment.End) {
                if(selected==null) {
                    Caption("最高 ${decimal(chart.wind.high.takeIf {chart.wind.count>0},1)} m/s",13,rc.ink,bold=true)
                    Caption("天气覆盖 ${decimal(100.0*chart.coveredSlots/chart.recordedSlots.coerceAtLeast(1),0)}%",11,rc.muted)
                } else {
                    Caption(if(selectedWind==0.0) "静风" else windDirectionText(sample?.windFromDegrees),15,rc.ink,bold=true)
                    Caption(if(sample==null) "这一秒没有记录" else sample.weatherText ?: weatherDescription(sample.weatherCode),12,rc.muted)
                }
            }
        }
        WeatherTimelinePlot(chart,accent,selected,selectedWind) {selected=it}
        val kinds=remember(chart) {chart.bands.map {it.kind}.distinct()}
        // The legend reflects only the categories present in this interval.
        if(kinds.isNotEmpty())Column(verticalArrangement=Arrangement.spacedBy(5.dp)) {
            kinds.chunked(3).forEach {row ->
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                    row.forEach {kind ->
                        Row(Modifier.weight(1f),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)) {
                            Spacer(Modifier.size(7.dp).background(weatherBandColor(kind,rc.dark)))
                            Caption(kind.title,11,rc.muted)
                        }
                    }
                }
            }
        }
        Caption("横拖查看 · 箭头指向风的来向 · 圆点为静风",11,rc.muted)
        if(chart.sources.isNotEmpty()) Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            chart.sources.forEach { WeatherProviderCredit(it) }
        }
    }
    if(details)AlertDialog(onDismissRequest={details=false},shape=RoadShape.sheet,
        title={Text("天气与风向数据说明")},text={
            Column(Modifier.heightIn(max=320.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Label("风速来自骑行时所在位置的在线天气。相邻采样会沿用同一次更新，曲线的台阶表示天气数据发生了变化。")
                Label("均值按有效风速样本计算，暂停和缺测的时段在曲线上留空。箭头指向风的来向，圆点表示静风。")
                Label("底部色带表示沿途天气。覆盖率是有风速、风向或天气状况记录的采样占比。")
            }
        },confirmButton={TextButton(onClick={details=false}) {Text("知道了")}})
}

private fun weatherBandColor(kind:WeatherKind,dark:Boolean)=when(kind) {
    WeatherKind.CLEAR -> if(dark)Color(0xFFE7BD70) else Color(0xFFD8A344)
    WeatherKind.CLOUD -> if(dark)Color(0xFF9CAEBE) else Color(0xFF94A5B4)
    WeatherKind.FOG -> if(dark)Color(0xFFBDACA6) else Color(0xFFB1A29B)
    WeatherKind.RAIN -> if(dark)Color(0xFF77B8E4) else Color(0xFF4E94BF)
    WeatherKind.SNOW -> if(dark)Color(0xFFB9DCE6) else Color(0xFF9ABFCB)
    WeatherKind.STORM -> if(dark)Color(0xFFBAA0DF) else Color(0xFF9379B3)
    WeatherKind.OTHER -> if(dark)Color(0xFFD7A17F) else Color(0xFF9C755A)
}

@Composable private fun WeatherTimelinePlot(chart:WeatherTimeline,color:Color,selected:Long?,wind:Double?,select:(Long)->Unit) {
    val span=(chart.end-chart.start).coerceAtLeast(1)
    val ceiling=remember(chart) {maxOf(2.0,ceil(chart.wind.high.takeIf {it.isFinite()} ?: 0.0))}
    val grid=rc.line
    val dark=rc.dark
    val background=rc.bg
    fun second(x:Float,width:Int)= (chart.start+(x/width.coerceAtLeast(1)).coerceIn(0f,1f)*span).roundToLong().coerceIn(chart.start,chart.end)
    val gestures=Modifier.pointerInput(chart.start,chart.end) {
        detectTapGestures {select(second(it.x,size.width))}
    }.pointerInput(chart.start,chart.end) {
        detectHorizontalDragGestures(onDragStart={select(second(it.x,size.width))}) {change,_ ->
            change.consume();select(second(change.position.x,size.width))
        }
    }
    Column {
        Row(Modifier.fillMaxWidth()) {
            Column(Modifier.width(31.dp).height(160.dp),verticalArrangement=Arrangement.SpaceBetween) {
                Caption(decimal(ceiling,0),10,rc.muted)
                Caption(decimal(ceiling/2,1),10,rc.muted)
                Caption("0",10,rc.muted)
            }
            Box(Modifier.weight(1f).height(160.dp).then(gestures).semantics {
                contentDescription="风速时间曲线，${clockText(chart.start)}至${clockText(chart.end)}。"+
                    (selected?.let {"游标${clockText(it)}，风速${decimal(wind,1)}米每秒。"} ?: "横拖查看记录。")
            }) {
                Box(Modifier.matchParentSize().drawWithCache {
                    val paths=mutableListOf<Pair<Path,Path>>()
                    val singletons=mutableListOf<Offset>()
                    var line=Path();var fill=Path();var previous:TracePoint?=null;var lastX=0f;var lastY=0f;var runPoints=0
                    fun finish() {
                        if(previous!=null) {
                            if(runPoints==1)singletons+=Offset(lastX,lastY)
                            fill.lineTo(lastX,size.height);fill.close();paths+=line to fill
                        }
                    }
                    chart.wind.points.forEach {point ->
                        val x=((point.sec-chart.start).toDouble()/span*size.width).toFloat()
                        val y=(size.height*(1-point.value/ceiling)).toFloat().coerceIn(0f,size.height)
                        val prior=previous
                        if(prior==null || prior.run!=point.run) {
                            finish();line=Path().apply {moveTo(x,y)}
                            fill=Path().apply {moveTo(x,size.height);lineTo(x,y)}
                            runPoints=0
                        } else {
                            val priorY=(size.height*(1-prior.value/ceiling)).toFloat().coerceIn(0f,size.height)
                            line.lineTo(x,priorY);line.lineTo(x,y)
                            fill.lineTo(x,priorY);fill.lineTo(x,y)
                        }
                        previous=point;lastX=x;lastY=y;runPoints++
                    }
                    finish()
                    val wash=Brush.verticalGradient(listOf(color.copy(alpha=TrainingFillAlpha),color.copy(alpha=0f)))
                    onDrawBehind {
                        for(fraction in listOf(0f,.5f,1f))drawLine(grid,Offset(0f,size.height*fraction),Offset(size.width,size.height*fraction),1.dp.toPx())
                        paths.forEach { (line,fill) ->drawPath(fill,wash);drawPath(line,color,style=Stroke(TrainingLineWidth.dp.toPx(),cap=StrokeCap.Round))}
                        singletons.forEach {drawCircle(color,2.dp.toPx(),it)}
                    }
                })
                Canvas(Modifier.matchParentSize()) {
                    selected?.let {time ->
                        val x=((time-chart.start).toDouble()/span*size.width).toFloat()
                        drawLine(color.copy(alpha=.65f),Offset(x,0f),Offset(x,size.height),1.dp.toPx())
                        wind?.let {
                            val y=(size.height*(1-it/ceiling)).toFloat().coerceIn(0f,size.height)
                            drawCircle(background,5.dp.toPx(),Offset(x,y));drawCircle(color,3.dp.toPx(),Offset(x,y))
                        }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top=8.dp),verticalAlignment=Alignment.CenterVertically) {
            Caption("风向",10,rc.muted,Modifier.width(31.dp))
            Canvas(Modifier.weight(1f).height(26.dp)) {
                chart.directions.forEach {point ->
                    val radius=8.dp.toPx()
                    val x=((point.sec-chart.start).toDouble()/span*size.width).toFloat().coerceIn(radius,size.width-radius)
                    val center=Offset(x,size.height/2)
                    if(point.calm)drawCircle(color.copy(alpha=.65f),3.dp.toPx(),center,style=Stroke(1.5.dp.toPx()))
                    else {
                        val theta=Math.toRadians(point.fromDegrees-90)
                        val vector=Offset(cos(theta).toFloat(),sin(theta).toFloat())
                        val tip=center+vector*radius
                        val tail=center-vector*(radius*.65f)
                        val side=Offset(-vector.y,vector.x)
                        drawLine(color,tail,tip,1.5.dp.toPx(),cap=StrokeCap.Round)
                        drawLine(color,tip,tip-vector*(radius*.55f)+side*(radius*.4f),1.5.dp.toPx(),cap=StrokeCap.Round)
                        drawLine(color,tip,tip-vector*(radius*.55f)-side*(radius*.4f),1.5.dp.toPx(),cap=StrokeCap.Round)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top=3.dp),verticalAlignment=Alignment.CenterVertically) {
            Caption("天气",10,rc.muted,Modifier.width(31.dp))
            Canvas(Modifier.weight(1f).height(12.dp)) {
                chart.bands.forEach {band ->
                    val x=((band.start-chart.start).toDouble()/span*size.width).toFloat()
                    val right=((band.end-chart.start+1).toDouble()/span*size.width).toFloat().coerceAtMost(size.width)
                    drawRect(weatherBandColor(band.kind,dark),Offset(x,2.dp.toPx()),Size((right-x).coerceAtLeast(.5f),8.dp.toPx()))
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(start=31.dp,top=8.dp),horizontalArrangement=Arrangement.SpaceBetween) {
            Caption(clockText(chart.start),10,rc.muted)
            Caption(clockText(chart.start+(chart.end-chart.start)/2),10,rc.muted)
            Caption(clockText(chart.end),10,rc.muted)
        }
    }
}
