package cn.roadmeter

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToLong

private fun metricSource(metric: TrainingMetric): String? = when (metric) {
    TrainingMetric.POWER -> "功率计实测"
    TrainingMetric.PRESSURE -> "手机气压计 · 实测"
    TrainingMetric.TEMPERATURE -> "沿途天气 · 气温"
    TrainingMetric.WEATHER_PRESSURE -> "沿途天气 · 地面气压"
    TrainingMetric.WIND -> "沿途天气 · 风速"
    TrainingMetric.HEADWIND -> "根据附近风况与骑行方向估算，正值迎风，负值顺风"
    TrainingMetric.RESISTANCE_POWER -> "速度、坡度与模式风推算 · 非功率计读数"
    else -> null
}

@Composable private fun ReportNote(value: String) {
    Text(value,color=rc.muted,fontSize=11.sp,lineHeight=16.sp)
}

@Composable internal fun MetricReportCard(data: TrainingReview, samples: List<Sample>, metric: TrainingMetric,
                                         start: Long, end: Long, cache:ReportTraceCache,
                                         selectorLabel:String?=null,availableMetrics:List<TrainingMetric> = emptyList(),
                                         onMetricSelected:((TrainingMetric)->Unit)?=null,
                                         showPowerZones:Boolean=false) {
    val color = trainingChartColor(metric,rc.dark)
    var choosingMetric by remember {mutableStateOf(false)}
    var details by remember {mutableStateOf(false)}
    var selected by rememberSaveable(data.ride.id, metric, start, end) { mutableStateOf<Long?>(null) }
    val prepared=key(cache,metric,start,end,samples.firstOrNull()?.timeMs,samples.lastOrNull()?.timeMs,samples.size) {
        produceState(cache.cachedMetric(samples,metric,start,end)) {
            value = withContext(Dispatchers.Default) { cache.metric(samples,metric,start,end) }
        }.value
    }
    val trace=prepared?.trace
    MetricCardSurface {
        Row(Modifier.fillMaxWidth().heightIn(min=36.dp),verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.width(3.dp).height(16.dp).clip(RoadShape.small).background(color))
            if(onMetricSelected!=null && availableMetrics.size>1) Box(Modifier.weight(1f)) {
                TextButton(onClick={choosingMetric=true},modifier=Modifier.heightIn(min=48.dp),shape=RoadShape.control,
                    contentPadding=PaddingValues(horizontal=9.dp)) {
                    Text(metric.label,Modifier.weight(1f,fill=false),color=rc.ink,fontSize=17.sp,fontWeight=androidx.compose.ui.text.font.FontWeight.SemiBold)
                    Spacer(Modifier.width(7.dp))
                    RoadChevron(rc.muted,Modifier.size(18.dp))
                }
                DropdownMenu(expanded=choosingMetric,onDismissRequest={choosingMetric=false},modifier=Modifier.heightIn(max=320.dp)) {
                    availableMetrics.forEach {option->
                        DropdownMenuItem(text={Text(option.label)},onClick={
                            choosingMetric=false;onMetricSelected(option)
                        },trailingIcon={if(option==metric)Box(Modifier.size(6.dp).clip(RoadShape.small).background(color))})
                    }
                }
            } else Text(metric.label,color=rc.ink,fontSize=17.sp,fontWeight=androidx.compose.ui.text.font.FontWeight.SemiBold,
                modifier=Modifier.weight(1f).padding(start=9.dp))
            IconButton(onClick={details=true},modifier=Modifier.size(48.dp)) {
                RoadSymbol(RoadIcon.Info,rc.muted,Modifier.size(20.dp),contentDescription=metric.label+"数据说明")
            }
        }
        if (trace == null) {
            Box(Modifier.fillMaxWidth().height(230.dp),contentAlignment=Alignment.Center) { Label("正在读取曲线…") }
            return@MetricCardSurface
        }
        if(trace.count==0) {
            Label("这个时段没有${metric.label}读数。")
            return@MetricCardSurface
        }
        val second = selected
        val sample = remember(samples, second) { second?.let { replaySampleAt(samples, it) } }
        val selectedValue = sample?.let(metric::measurement)
        val currentValue=decimal(if(second==null)trace.average else selectedValue,metric.decimals)
        val largeText=LocalDensity.current.fontScale>1.2f
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if(largeText && maxWidth<270.dp)Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                MetricHeadline(if(second==null)"采样均值" else clockText(second),currentValue,metric.unit,Modifier.fillMaxWidth())
                MetricHeadline("最高",decimal(trace.high,metric.decimals),metric.unit,Modifier.fillMaxWidth())
            } else Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(16.dp)) {
                MetricHeadline(if(second==null)"采样均值" else clockText(second),currentValue,metric.unit,Modifier.weight(1f))
                MetricHeadline("最高",decimal(trace.high,metric.decimals),metric.unit,Modifier.weight(1f))
            }
        }
        TrainingPlot(trace, metric, color, start, end, selected, selectedValue) { selected = it }
        if(second!=null)Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Text(when {
                sample == null -> "这一秒没有记录"
                selectedValue == null -> "这一秒没有${metric.label}读数"
                else -> decimal(sample.distanceM / 1000, 2) + " km"
            },color=rc.muted,fontSize=11.sp,
                modifier=Modifier.weight(1f))
            TextButton(onClick={selected=null},shape=RoadShape.control,modifier=Modifier.heightIn(min=48.dp)) {Text("清除游标",fontSize=11.sp)}
        } else if(metric.isForecast || metric.isEstimate) {
            Text(when {
                metric.isForecast->"沿途天气数据"
                metric==TrainingMetric.RESISTANCE_POWER->"模型估算 · 非功率计读数"
                else->"风与航向推算 · 非风速仪实测"
            },color=rc.muted,fontSize=10.sp)
        }
        if(showPowerZones && metric==TrainingMetric.POWER) {
            HorizontalDivider(color=rc.line)
            TrainingZoneRows(data)
        }
    }
    if(details) AlertDialog(onDismissRequest={details=false},shape=RoadShape.sheet,
        title={Text(metric.label+"数据说明")},text={
            Column(Modifier.heightIn(max=360.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                metricSource(metric)?.let {ReportNote(it)}
                ReportNote("采样均值取有效样本平均；缺测与暂停不补零，曲线保留中断。横向虚线表示样本均值；估算曲线另以虚线标识。")
                if(metric==TrainingMetric.SPEED)ReportNote("摘要均速按骑行距离 ÷ 骑行计时计算；本图按有效速度样本求平均，两者可能不同。")
                prepared?.let { report ->
                    if (report.trace.count > 0) ReportNote("最低 ${decimal(report.trace.low, metric.decimals)} ${metric.unit}")
                    ReportNote("所选范围有 ${report.recordedSlots} 秒记录，其中 ${report.trace.count} 秒有${metric.label}读数。")
                }
                if(metric.isForecast)ReportNote("同一预报会沿用至更新；阶梯变化不代表实时测量。")
                if(metric==TrainingMetric.RESISTANCE_POWER) {
                    val profile=data.physicsProfile
                    ReportNote(if(profile==null)"本次未保存估算参数，仅展示记录时的估算结果。" else
                        "记录时假设：人 ${decimal(profile.riderMassKg,1)} kg · 车 ${decimal(profile.bikeMassKg,1)} kg\n"+
                        "CdA ${decimal(profile.cdaM2,2)} m² · 滚阻 ${decimal(profile.rollingCoefficient,3)} · 传动效率 ${decimal(profile.driveEfficiency*100,0)}%")
                    ReportNote("稳态阻力参考；未计加速、跟骑、阵风和姿态变化。")
                }
            }
        },confirmButton={TextButton(onClick={details=false}) {Text("知道了")}})
}

@Composable private fun MetricHeadline(label:String,value:String,unit:String,modifier:Modifier) {
    val large=LocalDensity.current.fontScale>1.2f
    Column(modifier,verticalArrangement=Arrangement.spacedBy(3.dp),horizontalAlignment=Alignment.CenterHorizontally) {
        Text(if(large)"$label · $unit" else label,color=rc.muted,fontSize=11.sp)
        Row(verticalAlignment=Alignment.Bottom,horizontalArrangement=Arrangement.spacedBy(4.dp)) {
            ReportNumber(value,25,rc.ink)
            if(!large)Text(unit,color=rc.muted,fontSize=11.sp,modifier=Modifier.padding(bottom=3.dp))
        }
    }
}

@Composable private fun MetricCardSurface(content:@Composable ColumnScope.()->Unit) {
    Column(Modifier.fillMaxWidth().clip(RoadShape.card).background(rc.surface).padding(16.dp),
        verticalArrangement=Arrangement.spacedBy(8.dp),content=content)
}

/** One explanation for the shared power integral, rather than two almost identical summary cards. */
@Composable internal fun TrainingOutputSummary(samples:List<Sample>,cache:ReportTraceCache) {
    val totals=rememberReportTotals(samples,cache)
    val work=totals?.work
    val energy=totals?.energy
    var explain by remember { mutableStateOf(false) }
    Panel {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { Section("做功与热量") }
            if(energy!=null) IconButton(onClick={explain=true}) {
                RoadSymbol(RoadIcon.Info,rc.muted,contentDescription="查看做功与热量的计算方法")
            }
        }
        if(totals==null) {Label("正在分析…");return@Panel}
        if(work==null || energy==null) {Label("这次没有足够的连续功率读数。");return@Panel}
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(16.dp)) {
            Column(Modifier.weight(1f)) {
                Label("机械净做功")
                ReportNumber(decimal(work.kilojoules,1),26)
                Label("kJ")
            }
            Column(Modifier.weight(1f)) {
                Label("热量估算")
                ReportNumber(decimal(energy.kcal,0),26,rc.ink)
                Label("kcal")
            }
        }
        HorizontalDivider(color=rc.line)
        ReportNote("仅统计有连续功率读数的 ${clockText(energy.coveredSeconds)}。热量由踩踏做功折算。")
    }
    if(explain && energy!=null) AlertDialog(onDismissRequest={explain=false},shape=RoadShape.sheet,
        title={Text("做功与热量怎么算")},text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                Text("机械净做功按相邻功率读数和实际间隔计算，负功率也计入。遇到暂停或缺测就中断。")
                Text("热量只用正向做功折算。默认假设人体效率为 22%。若取 20%–25%，本次约为 ${decimal(energy.lowKcal,0)}–${decimal(energy.highKcal,0)} kcal。")
                Text("实际效率因人和强度而异。滑行、暂停和缺测期间的身体消耗无法从功率计推算。")
            }
        },confirmButton={TextButton(onClick={explain=false}) {Text("知道了")}})
}

@Composable private fun TrainingPlot(trace: TrainingTrace, metric: TrainingMetric, color: Color, start: Long, end: Long,
                                     selected: Long?, selectedValue: Double?, select: (Long) -> Unit) {
    val line = rc.line
    val span = (end-start).coerceAtLeast(1)
    val bounds = remember(trace.low, trace.high, metric) { chartBounds(metric, trace.low, trace.high) }
    val floor = bounds.floor
    val ceiling = bounds.ceiling
    fun secondAt(x: Float, width: Int) = (start + (x / width.coerceAtLeast(1)).coerceIn(0f,1f) * span)
        .roundToLong().coerceIn(start, end)
    Row(Modifier.fillMaxWidth().height(144.dp)) {
        Column(Modifier.fillMaxHeight().padding(end = 6.dp), verticalArrangement = Arrangement.SpaceBetween) {
            for (step in 0..3) Caption(decimal(ceiling - (ceiling - floor) * step / 3,metric.decimals),10,rc.muted)
        }
        Box(Modifier.weight(1f).fillMaxHeight()
            .semantics {
                contentDescription = metric.label + "时间曲线"
                stateDescription = selected?.let { clockText(it) + "，" +
                    (selectedValue?.let { v -> decimal(v, metric.decimals) + " " + metric.unit } ?: "缺测") } ?: "选择时间"
                progressBarRangeInfo = ProgressBarRangeInfo((selected ?: start).toFloat(),start.toFloat()..end.toFloat())
                setProgress { select(it.roundToLong().coerceIn(start,end)); true }
            }
            .pointerInput(start,end) { detectTapGestures { select(secondAt(it.x,size.width)) } }
            .pointerInput(start,end) {
                detectHorizontalDragGestures(onDragStart={select(secondAt(it.x,size.width))}) { event,_ ->
                    event.consume()
                    select(secondAt(event.position.x,size.width))
                }
            }) {
            val background=remember(trace,metric,color,line,start,end,floor,ceiling) { Modifier.fillMaxSize().drawWithCache {
                val strokes = Path()
                val fill = Path()
                val dots = mutableListOf<Offset>()
                var firstX = 0f
                var previous: Offset? = null
                var runId = -1
                var runLength = 0
                fun closeRun() {
                    val last = previous ?: return
                    if (runLength == 1) dots.add(last)
                    fill.lineTo(last.x,size.height)
                    fill.lineTo(firstX,size.height)
                    fill.close()
                }
                for (p in trace.points) {
                    val x = size.width * ((p.sec-start).toDouble()/span).toFloat()
                    val y = size.height * ((ceiling-p.value)/(ceiling-floor)).toFloat()
                    if (p.run != runId) {
                        closeRun()
                        fill.moveTo(x,y)
                        strokes.moveTo(x,y)
                        firstX = x
                        runId = p.run
                        runLength = 0
                    } else {
                        if (metric.isForecast) previous?.let { prior ->
                            fill.lineTo(x,prior.y)
                            strokes.lineTo(x,prior.y)
                        }
                        fill.lineTo(x,y)
                        strokes.lineTo(x,y)
                    }
                    runLength++
                    previous = Offset(x,y)
                }
                closeRun()
                val shade = Brush.verticalGradient(listOf(color.copy(alpha=TrainingFillAlpha), color.copy(alpha=0f)))
                onDrawBehind {
                    for (i in 0..3) {
                        val y = size.height*i/3f
                        drawLine(line,Offset(0f,y),Offset(size.width,y),1.dp.toPx())
                    }
                    drawPath(fill,shade)
                    if (metric == TrainingMetric.HEADWIND && floor < 0 && ceiling > 0) {
                        val zeroY = size.height * (ceiling / (ceiling-floor)).toFloat()
                        drawLine(color.copy(alpha=.65f),Offset(0f,zeroY),Offset(size.width,zeroY),1.dp.toPx())
                    }
                    val averageY = size.height * ((ceiling - trace.average) / (ceiling - floor)).toFloat()
                    drawLine(color.copy(alpha = .4f),Offset(0f,averageY),Offset(size.width,averageY),1.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx())))
                    drawPath(strokes,color,style=Stroke(width=TrainingLineWidth.dp.toPx(),cap=StrokeCap.Round,join=StrokeJoin.Round,
                        pathEffect=if(metric.isEstimate)PathEffect.dashPathEffect(floatArrayOf(8.dp.toPx(),4.dp.toPx())) else null))
                    for (dot in dots) drawCircle(color,2.dp.toPx(),dot)
                }
            } }
            Spacer(background)
            if (selected != null) Canvas(Modifier.fillMaxSize()) {
                val x = size.width * ((selected-start).toDouble()/span).toFloat()
                drawLine(color,Offset(x,0f),Offset(x,size.height),1.5.dp.toPx())
                selectedValue?.let { value ->
                    val y = size.height * ((ceiling-value)/(ceiling-floor)).toFloat()
                    drawCircle(color, 4.dp.toPx(), Offset(x,y))
                }
            }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Caption(clockText(start),11,rc.muted)
        Caption(clockText(start+(end-start)/2),11,rc.muted)
        Caption(clockText(end),11,rc.muted)
    }
}

@Composable internal fun EnergyEstimateCard(samples: List<Sample>,cache:ReportTraceCache?=null) {
    val totals=rememberReportTotals(samples,cache)
    if(totals==null) {
        Panel { Caption("有功率记录时的热量估算",17,rc.ink,bold=true);Label("正在分析…") }
        return
    }
    val estimate = totals.energy ?: return
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Caption("有功率记录时的热量估算",17,rc.ink,bold=true)
                Caption("根据功率计正向机械做功",11,rc.muted)
            }
            ReportNumber(decimal(estimate.kcal,0),30,rc.green)
            Caption(" kcal",12,rc.muted)
        }
        ReportNote("积分覆盖 ${clockText(estimate.coveredSeconds)} · 假设人体效率 22%")
        Label("若效率取 20%–25%，同一段功率对应约 ${decimal(estimate.lowKcal,0)}–${decimal(estimate.highKcal,0)} kcal。实际效率因人和骑行强度而异，暂停和缺测时段不补算。")
    }
}

@Composable internal fun WeatherPeriodCard(samples: List<Sample>, start: Long, end: Long,cache:ReportTraceCache?=null) {
    WeatherTimelineCard(samples,start,end,cache)
}

internal fun effortTitle(seconds: Int) = when {
    seconds < 60 -> "$seconds 秒"
    seconds % 60 == 0 -> "${seconds / 60} 分钟"
    else -> "${seconds / 60} 分 ${seconds % 60} 秒"
}

private val zoneNames = listOf("恢复","耐力","节奏","阈值","最大摄氧","无氧","冲刺")

@Composable internal fun TrainingZones(data:TrainingReview) {Panel {TrainingZoneRows(data)}}

@Composable private fun TrainingZoneRows(data:TrainingReview) {
    Column(verticalArrangement=Arrangement.spacedBy(6.dp)) {
        Text("功率区间",color=rc.ink,fontSize=15.sp,fontWeight=androidx.compose.ui.text.font.FontWeight.SemiBold)
        if(data.ftp<=0) {
            Text(if(data.ride.ftpAtStart==0) "本次骑行开始时未设置 FTP" else "设置 FTP 后可估算本次功率区间",color=rc.muted,fontSize=11.sp)
        } else {
            Text((if(data.ride.ftpAtStart==null) "按当前 FTP 估算" else "骑行时 FTP")+" ${data.ftp} W · 有效样本占比",color=rc.muted,fontSize=10.sp)
            val total=data.zoneCounts.sum().coerceAtLeast(1)
            data.zoneCounts.forEachIndexed {i,n->
                val color=trainingZoneColor(i,rc.dark)
                Row(Modifier.fillMaxWidth().heightIn(min=26.dp),verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    Text("Z${i+1}",color=rc.ink,fontSize=11.sp,modifier=Modifier.width(24.dp))
                    Text(zoneNames[i],color=rc.muted,fontSize=11.sp,modifier=Modifier.width(72.dp))
                    Box(Modifier.weight(1f).height(6.dp).clip(RoadShape.small).background(color.copy(alpha=.09f))) {
                        if(n>0)Box(Modifier.fillMaxWidth(n.toFloat()/total).fillMaxHeight().background(color))
                    }
                    Text(decimal(100.0*n/total,0)+"%",color=rc.ink,fontSize=11.sp,modifier=Modifier.width(35.dp))
                }
            }
        }
    }
}
