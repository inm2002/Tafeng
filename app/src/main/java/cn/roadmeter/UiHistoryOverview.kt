package cn.roadmeter

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import kotlin.math.roundToLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Compact report content; the page owns the single map behind the draggable sheet. */
@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun HistoryOverview(data:TrainingReview,cache:ReportTraceCache,attempt:HistoryAttempt?=null,
                                        onScores:(()->Unit)?=null, highlights:@Composable ()->Unit={}) {
    val ride=data.ride
    val distanceKm = if (attempt == null) ride.recordedDistanceKm else attempt.distanceKm
    val showTimer = attempt == null && distanceKm == null
    val totals=rememberReportTotals(data.samples,cache)
    val cadence by produceState(cache.cachedMetric(data.samples,TrainingMetric.CADENCE,0,data.endSec),cache) {
        if(TrainingMetric.CADENCE in data.metrics)value=withContext(Dispatchers.Default) {
            cache.metric(data.samples,TrainingMetric.CADENCE,0,data.endSec)
        }
    }
    val heartSlots by produceState<Int?>(null,cache) {
        if(TrainingMetric.HEART in data.metrics)value=withContext(Dispatchers.Default) {
            cache.metric(data.samples,TrainingMetric.HEART,0,data.endSec).trace.count
        }
    }
    val recorded=data.powerCoverage.recordedSlots
    val estimate=data.powerEstimate
    fun coverage(count:Int?)=count?.takeIf {it in 1 until recorded}?.let { "有效时长 "+clockText(it.toLong()) }
    val hasAltitude=TrainingMetric.ALTITUDE in data.metrics || TrainingMetric.GRADE in data.metrics
    Column(Modifier.fillMaxWidth().clip(RoadShape.card).background(rc.surface)) {
        Column(Modifier.fillMaxWidth().padding(16.dp),verticalArrangement=Arrangement.spacedBy(14.dp)) {
            Column(verticalArrangement=Arrangement.spacedBy(3.dp)) {
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                    val label = when {
                        showTimer -> "骑行计时"
                        attempt != null -> if (attempt.route) "路线距离" else "赛段距离"
                        else -> "骑行距离"
                    }
                    Text(label,Modifier.weight(1f),color=rc.muted,fontSize=12.sp)
                    val elapsed = attempt?.result?.let { scoreTime(it.end - it.start) } ?: clockText(ride.elapsedSec)
                    Text("总用时 "+elapsed,color=rc.muted,fontSize=11.sp)
                }
                FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                    Row(Modifier.align(Alignment.CenterVertically),verticalAlignment=Alignment.Bottom,
                        horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                        if(distanceKm!=null) {
                            ReportNumber(decimal(distanceKm,2),36,Modifier.weight(1f,fill=false))
                            Text("km",Modifier.padding(bottom=7.dp),color=rc.muted,fontSize=13.sp)
                        } else if (showTimer) {
                            ReportNumber(clockText(ride.movingSec),30)
                        } else Text("距离未记录",color=rc.ink,fontSize=22.sp,fontWeight=FontWeight.SemiBold)
                    }
                    if(onScores!=null) ScoreShortcut(if (attempt == null) "同路线对比" else "历次成绩", onScores)
                }
            }
            if (attempt != null) {
                Caption(attemptTime(attempt.result), 12, rc.muted)
                attempt.result.interruption?.let {Caption("未完成 · "+it,12,rc.warning)}
            }
            HorizontalDivider(color=rc.line)
            val values=listOfNotNull(
                if(showTimer) null else OverviewValue("骑行计时",
                    if(attempt!=null) scoreTime(ride.timerMs) else clockText(ride.movingSec),"",true),
                OverviewValue("平均速度",decimal(ride.avgSpeedKmh.takeIf { distanceKm != null }),"km/h"),
                OverviewValue("最高速度",decimal(ride.maxSpeedKmh),"km/h"),
                OverviewValue("平均实测功率",decimal(ride.avgPower,0),"W",note=coverage(data.powerCoverage.measuredSlots)),
                OverviewValue("最高实测功率",ride.maxPower?.toString() ?: "—","W"),
                estimate?.let { OverviewValue("平均"+it.metric.label,decimal(it.meanW,0),"W",note=coverage(it.count)) },
                estimate?.let { OverviewValue("最高"+it.metric.label,decimal(it.peakW,0),"W") },
                OverviewValue("平均心率",decimal(ride.avgHr,0),"bpm",note=coverage(heartSlots)),
                OverviewValue("平均踏频",decimal(cadence?.trace?.takeIf {it.count>0}?.average,0),"rpm",note=coverage(cadence?.trace?.count)),
                OverviewValue("累计爬升",decimal(ride.recordedAscent(hasAltitude),0),"m"),
                OverviewValue("踩踏热量估算",decimal(totals?.energy?.kcal,0),"kcal",
                    note=totals?.energy?.let { "有效时长 "+clockText(it.coveredSeconds) })
            ).filter {it.value != "—"}
            if (values.isNotEmpty()) HistoryOverviewGrid(values)
            val note = when {
                showTimer && data.route.isEmpty() -> "本次未记录距离和轨迹。户外骑行前，请确认卫星定位。"
                showTimer -> "定位数据不足，未记录距离。"
                data.route.isEmpty() -> "没有有效定位点，未记录轨迹。"
                else -> null
            }
            if (note!=null) Text(note,color=rc.muted,fontSize=12.sp,lineHeight=18.sp)
            highlights()
        }
    }
}

@Composable internal fun HistoryOverviewGrid(values:List<OverviewValue>) {
    val scale=LocalDensity.current.fontScale
    val density=LocalDensity.current
    val measurer=rememberTextMeasurer()
    val requiredWidth=remember(values,measurer,density) {values.maxOf {value->
        val number=measurer.measure(value.value,style=TextStyle(fontSize=(if(value.duration)18 else 21).sp,
            fontWeight=FontWeight.SemiBold,fontFamily=FontFamily.SansSerif,fontFeatureSettings="tnum",letterSpacing=(-.5).sp)).size.width
        val unit=if(value.unit.isEmpty())0f else measurer.measure(value.unit,style=TextStyle(fontSize=10.sp)).size.width+with(density) {4.dp.toPx()}
        maxOf(number+unit,measurer.measure(value.label,style=TextStyle(fontSize=11.sp)).size.width.toFloat())
    }}
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val threeFit=with(density) {((maxWidth-24.dp)/3).toPx()>=requiredWidth+2.dp.toPx()}
        val twoFit=with(density) {((maxWidth-12.dp)/2).toPx()>=requiredWidth+2.dp.toPx()}
        val columns=if(threeFit && scale<=1.2f)3 else if(twoFit)2 else 1
        Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {
            values.chunked(columns).forEachIndexed {index,row->
                if(index>0)HorizontalDivider(color=rc.line.copy(alpha=.55f))
                Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                    row.forEach {value->HistoryOverviewValue(value,Modifier.weight(1f))}
                    repeat(columns-row.size) {Spacer(Modifier.weight(1f))}
                }
            }
        }
    }
}

internal data class OverviewValue(val label:String,val value:String,val unit:String,val duration:Boolean=false,val note:String?=null)

@Composable private fun HistoryOverviewValue(value:OverviewValue,modifier:Modifier) {
    Column(modifier,verticalArrangement=Arrangement.spacedBy(2.dp)) {
        Text(value.label,color=rc.muted,fontSize=11.sp,lineHeight=15.sp)
        Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
            ReportNumber(value.value,if(value.duration)18 else 21,Modifier.alignByBaseline())
            if(value.value!="—" && value.unit.isNotEmpty())Text(value.unit,color=rc.muted,fontSize=10.sp,lineHeight=12.sp,modifier=Modifier.alignByBaseline())
        }
        value.note?.let { Text(it,color=rc.muted,fontSize=11.sp,lineHeight=15.sp) }
    }
}

@Composable internal fun HistoryDisclosure(title:String,subtitle:String,expanded:Boolean,onToggle:()->Unit) {
    val angle by animateFloatAsState(if(expanded)180f else 0f,tween(RoadMotion.page),label="详情分组展开")
    Surface(shape=RoadShape.card,color=rc.surface) {
        Row(Modifier.fillMaxWidth().clickable(role=Role.Button,onClick=onToggle,
            onClickLabel=if(expanded)"收起$title" else "展开$title")
            .semantics {stateDescription=if(expanded)"已展开" else "已收起"}
            .padding(16.dp).heightIn(min=44.dp),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                Text(title,color=rc.ink,fontSize=17.sp,fontWeight=FontWeight.SemiBold)
                Text(subtitle,color=rc.muted,fontSize=12.sp,lineHeight=17.sp)
            }
            RoadChevron(rc.muted,Modifier.size(20.dp).rotate(angle))
        }
    }
}

@Composable internal fun HistoryMetricCard(data:TrainingReview,samples:List<Sample>,metric:TrainingMetric,
    start:Long,end:Long,cache:ReportTraceCache,showPowerZones:Boolean=false) {
    if (metric.isModelPower) {
        val models=remember(data,samples) {
            if (samples===data.samples) data.powerModels else data.powerModels.filter { model ->
                samples.any { model.measurement(it)!=null }
            }
        }
        HistoryMetricDetail(data,samples,models,start,end,cache,"功率估算")
    } else {
        MetricReportCard(data,samples,metric,start,end,cache,showPowerZones=showPowerZones)
    }
}

/** A single, selectable detail chart complements the comparison canvas without repeating every metric. */
@Composable internal fun HistoryMetricDetail(data:TrainingReview,samples:List<Sample>,metrics:List<TrainingMetric>,
    start:Long,end:Long,cache:ReportTraceCache,label:String="单项数据") {
    if(metrics.isEmpty())return
    var selected by rememberSaveable(data.ride.id,start,end,label) {mutableStateOf(metrics.first().name)}
    val metric=metrics.firstOrNull {it.name==selected} ?: metrics.first()
    MetricReportCard(data,samples,metric,start,end,cache,selectorLabel=label,availableMetrics=metrics,
        onMetricSelected={selected=it.name})
}

/** One compact analysis entry; the report below remains immediately readable. */
@Composable internal fun HistoryComparisonEntry(selectedNames:List<String>,open:()->Unit) {
    val accent=rc.green
    val selectedLabel=remember(selectedNames) {selectedNames.mapNotNull {name->TrainingMetric.entries.find {it.name==name}?.label}.joinToString(" · ")}
    Surface(shape=RoadShape.card,color=rc.surface) {
        Row(Modifier.fillMaxWidth().clickable(role=Role.Button,onClickLabel="展开全屏曲线对比",onClick=open)
            .semantics {contentDescription="全屏对比"}.padding(horizontal=16.dp,vertical=12.dp).heightIn(min=44.dp),
            horizontalArrangement=Arrangement.spacedBy(12.dp),verticalAlignment=Alignment.CenterVertically) {
            Canvas(Modifier.size(26.dp)) {
                val stroke=1.8.dp.toPx()
                val c=accent
                drawLine(c,Offset(size.width*.1f,size.height*.75f),Offset(size.width*.38f,size.height*.43f),stroke,StrokeCap.Round)
                drawLine(c,Offset(size.width*.38f,size.height*.43f),Offset(size.width*.61f,size.height*.61f),stroke,StrokeCap.Round)
                drawLine(c,Offset(size.width*.61f,size.height*.61f),Offset(size.width*.9f,size.height*.2f),stroke,StrokeCap.Round)
            }
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                Text("曲线对比",color=rc.ink,fontSize=16.sp,fontWeight=FontWeight.SemiBold)
                Text(selectedLabel.ifEmpty {"横屏对比多项指标"},color=rc.muted,fontSize=11.sp)
            }
            RoadChevron(rc.muted,Modifier.size(20.dp).rotate(-90f))
        }
    }
}

internal fun selectedAnalysisSeconds(from:Float,to:Float,start:Long,end:Long):LongRange {
    val first=from.roundToLong().coerceIn(start,end)
    return first..to.roundToLong().coerceIn(first,end)
}

@Composable internal fun HistoryRangeSelection(rideId:Long,start:Long,end:Long,
    initialFrom:Long=start,initialTo:Long=end,recordedSeconds:LongRange=start..end,
    originLabel:String="骑行总用时",samples:List<Sample> = emptyList(),open:(Long,Long)->Unit) {
    var fixed by rememberSaveable(rideId,start,end) {mutableStateOf(false)}
    val bounds=start..end
    val overview=rememberTimeOverview(samples,bounds)
    val recorded=maxOf(start,recordedSeconds.first)..minOf(end,recordedSeconds.last)
    val available=recorded.last-recorded.first>=ftpTestSeconds-1
    // The report owns the range. A restored toggle must never silently narrow a reopened full ride.
    val seconds=selectedAnalysisSeconds(initialFrom.toFloat(),initialTo.toFloat(),start,end)
    val locked=fixed && seconds.isFtpWindowIn(recorded)
    if(fixed && !locked) SideEffect { fixed=false }
    Panel {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Text("选择分析时段",Modifier.weight(1f),color=rc.ink,fontSize=16.sp,fontWeight=FontWeight.SemiBold)
            Label(originLabel+" "+clockText(end-start))
        }
        if(available) Choices(listOf("自由选段","固定 20 分钟"),if(locked)1 else 0,{ index ->
            if(fixed!=(index==1)) {
                fixed=index==1
                if(fixed) {
                    val window=ftpWindow(recorded,seconds.first)
                    open(window.first,window.last)
                }
            }
        })
        TimeSelection(if(locked) recorded else bounds,seconds,if(locked) TimeEdit.Fixed else TimeEdit.Free,
            overview=overview) {
            open(it.first,it.last)
        }
    }
}
