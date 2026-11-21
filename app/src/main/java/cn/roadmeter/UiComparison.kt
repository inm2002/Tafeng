package cn.roadmeter

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToLong

@Composable internal fun comparisonColor(metric:TrainingMetric)=trainingChartColor(metric,rc.dark)

/** Shared elapsed-time cursor. Units stay explicit; normalized visual ranges are never called absolute values. */
@OptIn(ExperimentalLayoutApi::class,ExperimentalMaterial3Api::class)
@Composable internal fun ComparisonCanvas(data:TrainingReview,samples:List<Sample>,start:Long,end:Long,
    cache:ReportTraceCache,selectedNames:List<String>,selectMetrics:(List<String>)->Unit,onRange:((Long,Long)->Unit)?=null) {
    val selected=remember(selectedNames,data.metrics) {selectedNames.distinct().mapNotNull {n->data.metrics.find {it.name==n}}.take(4)}
    var cursor by rememberSaveable(data.ride.id,start,end) {mutableStateOf<Long?>(null)}
    var sameUnits by rememberSaveable {mutableStateOf(true)}
    var choosingMetrics by rememberSaveable {mutableStateOf(false)}
    var expanded by rememberSaveable(data.ride.id,start,end) {mutableStateOf(false)}
    val openFullscreen=LocalComparisonFullscreenOpen.current
    var highlighted by rememberSaveable(data.ride.id) {mutableStateOf(selectedNames.firstOrNull().orEmpty())}
    val emphasized=selected.find {it.name==highlighted} ?: selected.firstOrNull()
    var choosingRange by rememberSaveable(start,end) {mutableStateOf(false)}
    var rangeStart by rememberSaveable(start,end) {mutableFloatStateOf(start.toFloat())}
    var rangeEnd by rememberSaveable(start,end) {mutableFloatStateOf(end.toFloat())}
    val prepared by produceState<Map<TrainingMetric,TrainingTrace>?>(null,cache,selectedNames,start to end) {
        value=withContext(Dispatchers.Default) {selected.associateWith {cache.metric(samples,it,start,end).trace}}
    }
    val traces=prepared.orEmpty().filterKeys {it in selected}
    val shared=sameUnits && selected.size>1 && selected.map {it.unit}.distinct().size==1
    val bounds=remember(traces,shared) {
        val own=traces.filterValues {it.count>0}.mapValues {(m,t)->chartBounds(m,t.low,t.high)}
        if(shared && own.isNotEmpty()) {
            val common=ChartBounds(own.values.minOf {it.floor},own.values.maxOf {it.ceiling})
            own.mapValues {common}
        } else own
    }
    val current=remember(samples,cursor) {cursor?.let {replaySampleAt(samples,it)}}
    Panel {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Section("曲线对比")
                Label("同步查看趋势")
            }
            IconButton(onClick={
                if(openFullscreen==null)expanded=true
                else {
                    val first=samples.firstOrNull()?.let(data.samples::indexOf)?.coerceAtLeast(0) ?: 0
                    val after=samples.lastOrNull()?.let {data.samples.lastIndexOf(it)+1} ?: first
                    openFullscreen(ComparisonFullscreenRequest(start,end,first,after,cursor,highlighted,sameUnits))
                }
            },modifier=Modifier.size(48.dp).clip(RoadShape.control).background(rc.bg).semantics {contentDescription="全屏对比"}) {
                ComparisonExpandIcon(rc.ink,Modifier.size(22.dp))
            }
            TextButton(onClick={choosingMetrics=true},shape=RoadShape.control,modifier=Modifier.semantics {contentDescription="选择对比指标"}) {Text("指标")}
        }
        val span=(end-start).coerceAtLeast(1)
        fun select(x:Float,width:Int) {cursor=(start+x.coerceIn(0f,width.toFloat())/width.coerceAtLeast(1)*span).roundToLong().coerceIn(start,end)}
        Box(Modifier.fillMaxWidth().height(224.dp).clip(RoadShape.inset).padding(vertical=8.dp)
            .semantics {
                contentDescription="多指标对比曲线";stateDescription=cursor?.let(::clockText) ?: "横拖查看同一时刻"
                progressBarRangeInfo=ProgressBarRangeInfo((cursor ?: start).toFloat(),start.toFloat()..end.toFloat())
                setProgress {cursor=it.roundToLong().coerceIn(start,end);true}
            }
            .pointerInput(start,end) {detectTapGestures {select(it.x,size.width)}}
            .pointerInput(start,end) {detectHorizontalDragGestures(onDragStart={select(it.x,size.width)}) {change,_->
                change.consume();select(change.position.x,size.width)
            }}) {
            ComparisonPlot(traces,bounds,start.toDouble(),end.toDouble(),cursor,current,emphasized,Modifier.fillMaxSize())
            if(prepared==null) Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center) {Label("正在整理曲线…")}
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
            Caption(clockText(start),11,rc.muted)
            if(cursor!=null) TextButton(onClick={cursor=null},shape=RoadShape.control) {Text(clockText(cursor!!)+" · 清除",fontSize=12.sp)}
            else Caption("横拖查看读数",12,rc.muted)
            Caption(clockText(end),11,rc.muted)
        }
        selected.chunked(2).forEach {row->
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        row.forEach {metric->
            val trace=traces[metric];val scale=bounds[metric];val value=if(cursor!=null)current?.let(metric::measurement) else trace?.takeIf {it.count>0}?.average
            val tint=comparisonColor(metric)
            Column(Modifier.weight(1f).clip(RoadShape.control)
                .background(if(metric==emphasized)tint.copy(alpha=.055f) else Color.Transparent)
                .clickable(role=Role.Button) {highlighted=metric.name}
                .semantics {this.selected=metric==emphasized}
                .padding(horizontal=10.dp,vertical=8.dp),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)) {
                    Box(Modifier.size(6.dp).clip(RoundedCornerShape(3.dp)).background(tint))
                    Text(metric.label+" · "+metric.unit,fontSize=12.sp,lineHeight=16.sp,color=rc.ink,maxLines=1,overflow=TextOverflow.Ellipsis)
                }
                Text(decimal(value,metric.decimals),fontSize=24.sp,lineHeight=28.sp,fontWeight=FontWeight.SemiBold,color=rc.ink,maxLines=1)
                Caption(if(trace==null) "读取中" else if(scale==null) "没有记录" else "${decimal(scale.floor,metric.decimals)}–${decimal(scale.ceiling,metric.decimals)}"+
                    (if(metric.isForecast)" · 模式" else if(metric.isEstimate)" · 估算" else ""),10,rc.muted)
            }
        }
        if(row.size==1)Spacer(Modifier.weight(1f))
        }
        }
        Caption((if(shared)"统一刻度" else "独立刻度")+" · "+(if(cursor==null)"样本均值" else "游标读数"),11,rc.muted)
        if(onRange!=null && end>start) {
            TextButton(onClick={choosingRange=!choosingRange},shape=RoadShape.control,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)) {
                Text(if(choosingRange) "收起区间选择" else "分析某段骑行")
            }
            AnimatedVisibility(choosingRange, enter = roadExpand(), exit = roadCollapse()) {
                Column {
                    Label(clockText(rangeStart.toLong())+" – "+clockText(rangeEnd.toLong()))
                    RangeSlider(value=rangeStart..rangeEnd,onValueChange={rangeStart=it.start;rangeEnd=it.endInclusive},
                        valueRange=start.toFloat()..end.toFloat(),modifier=Modifier.fillMaxWidth().semantics {contentDescription="分析时间范围"})
                    Button(onClick={onRange(rangeStart.roundToLong(),rangeEnd.roundToLong())},shape=RoadShape.control,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)) {Text("打开时段分析")}
                }
            }
        }
    }
    if(choosingMetrics) AlertDialog(onDismissRequest={choosingMetrics=false},shape=RoadShape.sheet,title={Text("选择对比指标")},text={
        Column(Modifier.heightIn(max=300.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Label("最多 4 项 · 已选 ${selected.size} 项")
            FlowRow(horizontalArrangement=Arrangement.spacedBy(7.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                data.metrics.forEach {metric->
                    val active=metric in selected
                    FilterChip(selected=active,onClick={
                        selectMetrics(if(active && selectedNames.size>1)selectedNames-metric.name
                            else if(!active && selectedNames.size<4)selectedNames+metric.name else selectedNames)
                    },enabled=(active && selectedNames.size>1) || (!active && selectedNames.size<4),shape=RoadShape.control,
                        label={Text(metric.label,fontSize=12.sp)},
                        colors=FilterChipDefaults.filterChipColors(selectedContainerColor=rc.green.copy(alpha=.13f),selectedLabelColor=rc.ink,labelColor=rc.ink))
                }
            }
            if(selected.size>1 && selected.map {it.unit}.distinct().size==1) Row(verticalAlignment=Alignment.CenterVertically) {
                Checkbox(sameUnits,{sameUnits=it});Label("使用统一 ${selected.first().unit} 刻度")
            }
            Label("不同单位使用独立刻度；每项下方标注范围。虚线为估算，缺测与暂停保留断点。")
        }
    },confirmButton={TextButton(onClick={choosingMetrics=false},shape=RoadShape.control) {Text("完成")}})
    if(expanded) ComparisonExpanded(data,samples,start,end,cache,selected,selectedNames,selectMetrics,
        traces,bounds,shared,cursor,{cursor=it},emphasized,{highlighted=it.name},{expanded=false})
}

/** Paths use time coordinates; zoom/pan transforms a reusable native scratch path, never rebuilds vertices.
 * The stroke is applied after the transform so its screen width does not grow with horizontal zoom. */
@Composable internal fun ComparisonPlot(traces:Map<TrainingMetric,TrainingTrace>,bounds:Map<TrainingMetric,ChartBounds>,
    from:Double,to:Double,cursor:Long?,sample:Sample?,highlighted:TrainingMetric?,modifier:Modifier=Modifier,
    viewport:State<ComparisonViewport>?=null,stats:ComparisonRenderStats?=null,
    detailedTraces:Map<TrainingMetric,TrainingTrace>?=null,detailedCoverage:ComparisonViewport?=null) {
    val dark=rc.dark;val grid=rc.line;val surface=rc.surface
    val highlightedState=rememberUpdatedState(highlighted)
    val fallbackView=rememberUpdatedState(ComparisonViewport(from,to))
    val renderViewport=viewport ?: fallbackView
    val drawing=remember(traces,bounds,dark,grid,renderViewport,stats,detailedTraces,detailedCoverage) {Modifier.fillMaxSize().drawWithCache {
        val began=System.nanoTime()
        val origin=traces.values.minOfOrNull {it.points.firstOrNull()?.sec ?: 0L}?.toDouble() ?: 0.0
        val solid=Stroke(TrainingLineWidth.dp.toPx(),cap=StrokeCap.Round,join=StrokeJoin.Round)
        val dashed=Stroke(TrainingLineWidth.dp.toPx(),cap=StrokeCap.Round,join=StrokeJoin.Round,
            pathEffect=PathEffect.dashPathEffect(floatArrayOf(7.dp.toPx(),4.dp.toPx())))
        val secondary=Stroke((TrainingLineWidth*.8f).dp.toPx(),cap=StrokeCap.Round,join=StrokeJoin.Round)
        val secondaryDash=Stroke((TrainingLineWidth*.8f).dp.toPx(),cap=StrokeCap.Round,join=StrokeJoin.Round,
            pathEffect=PathEffect.dashPathEffect(floatArrayOf(7.dp.toPx(),4.dp.toPx())))
        fun geometries(source:Map<TrainingMetric,TrainingTrace>)=source.mapNotNull {(metric,trace)->
            val scale=bounds[metric] ?: return@mapNotNull null
            val path=Path();val fill=Path();val dots=mutableListOf<Offset>()
            var prior:Offset?=null;var first:Offset?=null;var run= -1;var length=0
            fun closeFill() {
                if(length>1) {fill.lineTo(checkNotNull(prior).x,size.height);fill.lineTo(checkNotNull(first).x,size.height);fill.close()}
                else if(length==1)prior?.let(dots::add)
            }
            for(p in trace.points) {
                val point=Offset((p.sec-origin).toFloat(),
                    size.height*(1-(p.value-scale.floor)/(scale.ceiling-scale.floor)).toFloat())
                if(p.run!=run) {
                    closeFill();path.moveTo(point.x,point.y);fill.moveTo(point.x,point.y);first=point;length=0
                } else {
                    if(metric.isForecast)prior?.let {path.lineTo(point.x,it.y);fill.lineTo(point.x,it.y)}
                    path.lineTo(point.x,point.y);fill.lineTo(point.x,point.y)
                }
                run=p.run;prior=point;length++
            }
            closeFill()
            val color=trainingChartColor(metric,dark)
            ComparisonGeometry(metric,path,fill,dots,color,
                Brush.verticalGradient(listOf(color.copy(alpha=TrainingFillAlpha),color.copy(alpha=0f))))
        }
        val paths=geometries(traces)
        val details=detailedTraces?.takeIf {it!=traces}?.let(::geometries)
        val transform=android.graphics.Matrix()
        val matrixValues=floatArrayOf(1f,0f,0f,0f,1f,0f,0f,0f,1f)
        val scratch=Path()
        stats?.built(traces.values.sumOf {it.points.size}+(if(details!=null)detailedTraces?.values?.sumOf {it.points.size} ?: 0 else 0),System.nanoTime()-began)
        onDrawBehind {
            val drawBegan=if(stats!=null)System.nanoTime() else 0L
            val view=renderViewport.value
            val xScale=(size.width/view.span.coerceAtLeast(1.0)).toFloat()
            val xOffset=(-(view.start-origin)*xScale).toFloat()
            matrixValues[0]=xScale;matrixValues[2]=xOffset;transform.setValues(matrixValues)
            clipRect {
                for(i in 1..3)drawLine(grid.copy(alpha=.55f),Offset(0f,size.height*i/4),Offset(size.width,size.height*i/4),.6.dp.toPx())
                val selectedMetric=highlightedState.value
                fun render(layer:List<ComparisonGeometry>,left:Float,right:Float) {
                    if(right<=left)return
                    clipRect(left=left,right=right) {
                        layer.firstOrNull {it.metric==selectedMetric}?.let {g->
                            g.fill.asAndroidPath().transform(transform,scratch.asAndroidPath())
                            drawPath(scratch,g.gradient)
                        }
                        // Draw the selected trace last so crossings remain legible; selection never rebuilds paths.
                        for(pass in 0..1)layer.forEach {g->
                            val primary=g.metric==selectedMetric || selectedMetric==null
                            if(primary!=(pass==1))return@forEach
                            g.line.asAndroidPath().transform(transform,scratch.asAndroidPath())
                            val color=g.color.copy(alpha=if(primary)1f else if(dark).72f else .64f)
                            drawPath(scratch,color,style=if(primary) {if(g.metric.isEstimate)dashed else solid}
                                else {if(g.metric.isEstimate)secondaryDash else secondary})
                            g.dots.forEach {drawCircle(color,2.dp.toPx(),Offset(it.x*xScale+xOffset,it.y))}
                        }
                    }
                }
                if(details!=null && detailedCoverage!=null) {
                    val left=((detailedCoverage.start-view.start)*xScale).toFloat().coerceIn(0f,size.width)
                    val right=((detailedCoverage.end-view.start)*xScale).toFloat().coerceIn(0f,size.width)
                    render(paths,0f,left);render(details,left,right);render(paths,right,size.width)
                } else render(paths,0f,size.width)
            }
            stats?.drawn(System.nanoTime()-drawBegan)
        }
    }}
    Box(modifier) {
        Spacer(drawing)
        cursor?.let {sec->Canvas(Modifier.fillMaxSize()) {
            val view=renderViewport.value
            if(sec.toDouble() in view.start..view.end) {
                val x=size.width*((sec-view.start)/view.span.coerceAtLeast(1.0)).toFloat()
                clipRect {
                    drawLine(grid,Offset(x,0f),Offset(x,size.height),1.dp.toPx())
                    traces.keys.forEach {metric->
                        val value=sample?.let(metric::measurement);val scale=bounds[metric]
                        if(value!=null && scale!=null) {
                            val at=Offset(x,size.height*(1-(value-scale.floor)/(scale.ceiling-scale.floor)).toFloat())
                            drawCircle(surface,5.dp.toPx(),at)
                            drawCircle(trainingChartColor(metric,dark),3.dp.toPx(),at)
                        }
                    }
                }
            }
        }}
    }
}

private data class ComparisonGeometry(val metric:TrainingMetric,val line:Path,val fill:Path,val dots:List<Offset>,
    val color:Color,val gradient:Brush)

@Composable internal fun ComparisonExpandIcon(color:Color,modifier:Modifier=Modifier) {
    RoadSymbol(RoadIcon.Expand,color,modifier)
}
