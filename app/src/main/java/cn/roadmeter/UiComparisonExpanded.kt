package cn.roadmeter

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.os.Bundle
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.listSaver
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToLong

/** A temporary orientation request, shared across the configuration recreation it causes. */
internal object ComparisonOrientation {
    private var active=false
    private var original:Int?=null
    fun save(state:Bundle) {
        state.putBoolean("comparison.orientation.active",active)
        original?.let {state.putInt("comparison.orientation.original",it)}
    }
    fun restore(state:Bundle?) {
        if(state?.getBoolean("comparison.orientation.active")==true) {
            active=true
            original=state.getInt("comparison.orientation.original",ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED)
        }
    }
    fun requestedOrientation():Int?=if(active)ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else null
    fun originalRequest(activity:Activity?):Int=original ?: activity?.requestedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    fun enter(activity:Activity?,previous:Int) {
        if(activity==null)return
        if(!active)original=previous
        active=true
        activity.requestedOrientation=ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }
    fun leave(activity:Activity?,previous:Int) {
        if(!active)return
        active=false;original=null
        if(activity!=null && !activity.isFinishing)activity.requestedOrientation=previous
    }
}

private tailrec fun Context.comparisonActivity():Activity?=when(this) {
    is Activity->this
    is ContextWrapper->if(baseContext===this)null else baseContext.comparisonActivity()
    else->null
}

private data class VisibleComparison(val names:List<String>,val start:Long,val end:Long,
    val coverage:ComparisonViewport,val traces:Map<TrainingMetric,TrainingTrace>,val statistics:Map<TrainingMetric,TrainingTrace>)

private val ComparisonViewportSaver=listSaver<MutableState<ComparisonViewport>,Double>(
    save={listOf(it.value.start,it.value.end)},restore={mutableStateOf(ComparisonViewport(it[0],it[1]))})

private fun ComparisonViewport.visibleSecond(time:Double)=
    time.roundToLong().coerceIn(ceil(start).toLong(),floor(end).toLong())

/** Leave all single-finger movement to the readout. A second finger can take over at any time. */
private fun Modifier.comparisonGestures(key:Any, reset:()->Unit,
    transform:(zoom:Double,anchorFraction:Double,panFraction:Double)->Unit):Modifier = pointerInput(key) {
    var firstTapEnd:Long?=null
    var firstTapPosition=Offset.Zero
    awaitEachGesture {
        val down=awaitFirstDown(requireUnconsumed=false)
        var tap=!down.isConsumed
        var twoFingers=false
        do {
            val event=awaitPointerEvent()
            if(event.changes.count {it.pressed}>=2) {
                twoFingers=true
                firstTapEnd=null
                if(event.changes.count {it.pressed && it.previousPressed}>=2) {
                    val width=size.width.coerceAtLeast(1).toDouble()
                    val factor=event.calculateZoom()
                    val pan=event.calculatePan().x
                    if(factor!=1f || pan!=0f)
                        transform(factor.toDouble(),event.calculateCentroid(useCurrent=false).x/width,pan/width)
                }
            }
            if(twoFingers) {
                event.changes.forEach {it.consume()}
            } else if(event.changes.size==1 && event.changes[0].id==down.id) {
                val finger=event.changes[0]
                if(finger.isConsumed || (finger.position-down.position).getDistance()>viewConfiguration.touchSlop) tap=false
                if(!finger.pressed) {
                    if(tap && finger.uptimeMillis-down.uptimeMillis<viewConfiguration.longPressTimeoutMillis) {
                        val interval=firstTapEnd?.let {down.uptimeMillis-it}
                        if(interval!=null && interval in viewConfiguration.doubleTapMinTimeMillis..viewConfiguration.doubleTapTimeoutMillis &&
                            (down.position-firstTapPosition).getDistance()<=viewConfiguration.touchSlop*3) {
                            firstTapEnd=null
                            reset()
                        } else {
                            firstTapEnd=finger.uptimeMillis
                            firstTapPosition=down.position
                        }
                    } else firstTapEnd=null
                }
            } else { tap=false;firstTapEnd=null }
        } while(event.changes.any {it.pressed})
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun ComparisonExpanded(data:TrainingReview,samples:List<Sample>,start:Long,end:Long,
    cache:ReportTraceCache,selected:List<TrainingMetric>,selectedNames:List<String>,selectMetrics:(List<String>)->Unit,
    fullTraces:Map<TrainingMetric,TrainingTrace>,bounds:Map<TrainingMetric,ChartBounds>,shared:Boolean,
    cursor:Long?,onCursor:(Long?)->Unit,highlighted:TrainingMetric?,onHighlight:(TrainingMetric)->Unit,onDismiss:()->Unit) {
    val activity=LocalContext.current.comparisonActivity()
    if(activity==null) {LaunchedEffect(Unit) {onDismiss()};return}
    // Saved once before requesting landscape; the recreated Activity must not save landscape as the original.
    val previous=rememberSaveable(data.ride.id,start,end) {ComparisonOrientation.originalRequest(activity)}
    DisposableEffect(activity) {
        ComparisonOrientation.enter(activity,previous)
        onDispose {if(!activity.isChangingConfigurations)ComparisonOrientation.leave(activity,previous)}
    }
    fun close() {onDismiss();ComparisonOrientation.leave(activity,previous)}
    // Gesture writes are observed by drawing only. Text and statistics settle after a short idle gap.
    val viewport=rememberSaveable(data.ride.id,start,end,saver=ComparisonViewportSaver) {
        mutableStateOf(ComparisonViewport(start.toDouble(),end.toDouble()))
    }
    var view by remember {mutableStateOf(fitComparisonViewport(viewport.value,start,end))}
    var moving by remember {mutableStateOf(false)}
    LaunchedEffect(viewport,start,end) {
        snapshotFlow {viewport.value}.collectLatest {next->
            moving=next!=view
            delay(90)
            view=fitComparisonViewport(next,start,end);moving=false
        }
    }
    fun show(next:ComparisonViewport) {viewport.value=fitComparisonViewport(next,start,end)}
    fun reset() {show(ComparisonViewport(start.toDouble(),end.toDouble()));onCursor(null)}
    var choosing by rememberSaveable {mutableStateOf(false)}
    var focused by rememberSaveable(data.ride.id,start,end) {mutableStateOf(false)}
    var pressedSecond by remember(data.ride.id,start,end,selectedNames) {mutableStateOf<Long?>(null)}
    fun toggleFocus() {
        focused=!focused
        Diagnostics.get(activity.applicationContext).event("ui","comparison_focus",mapOf("enabled" to focused))
    }
    val names=remember(selected) {selected.map {it.name}}
    val renderStats=remember(data.ride.id,start,end) {ComparisonRenderStats()}
    DisposableEffect(renderStats,activity) {
        if(ComparisonRenderProbe.enabled)ComparisonRenderProbe.active=renderStats
        onDispose {
            Diagnostics.get(activity.applicationContext).event("performance","comparison_render_summary",
                renderStats.snapshot()+mapOf("scope" to "fullscreen","timing" to "CPU draw submission, not GPU or frame time"))
            if(ComparisonRenderProbe.active===renderStats)ComparisonRenderProbe.active=null
        }
    }
    val prepared by produceState<VisibleComparison?>(null,cache,names,view.traceStart to view.traceEnd) {
        val low=view.traceStart.coerceAtLeast(start)
        val high=view.traceEnd.coerceAtMost(end)
        val coverage=comparisonTraceCoverage(view,start,end)
        value=withContext(Dispatchers.Default) {
            val exact=comparisonSampleWindow(samples,low,high)
            val overscan=comparisonSampleWindow(samples,coverage.traceStart,coverage.traceEnd)
            VisibleComparison(names,low,high,coverage,
                selected.associateWith {cache.metric(overscan,it,coverage.traceStart,coverage.traceEnd).trace},
                selected.associateWith {cache.metric(exact,it,low,high).trace})
        }
    }
    val currentTrace=prepared?.takeIf {it.names==names && it.start==view.traceStart && it.end==view.traceEnd}
    // During gestures the last detailed layer remains, with the complete trace below it for newly exposed edges.
    val detailed=prepared?.takeIf {it.names==names}
    val traces=remember(fullTraces,names) {fullTraces.filterKeys {it in selected}}
    val inspected=pressedSecond ?: cursor
    val sample=remember(samples,inspected) {inspected?.let {replaySampleAt(samples,it)}}
    val readings=inspected?.let {comparisonReadout(selected,sample)}
    val zoom=(end-start).coerceAtLeast(1).toDouble()/view.span.coerceAtLeast(1.0)
    val zoomed=view.span<(end-start)-.01
    val timeLabel="${clockText(view.start.roundToLong())} – ${clockText(view.end.roundToLong())}"
    val active=highlighted ?: selected.firstOrNull()
    val activeScale=active?.let {bounds[it]}
    val stateLabel="$timeLabel，缩放 ${decimal(zoom,1)} 倍"
    val axisPan=Modifier.pointerInput(viewport,start,end) {
        detectHorizontalDragGestures {change,amount->
            val current=viewport.value
            if(current.span < end-start) {
                change.consume()
                show(panComparisonViewport(current,start,end,-amount/size.width.coerceAtLeast(1)*current.span))
            }
        }
    }
    ActivityFullscreenLayer(activity,onDismiss={if(focused)toggleFocus() else close()}) {
        Surface(Modifier.fillMaxSize(),color=rc.bg) {
          BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(
              WindowInsets.displayCutout.union(WindowInsets.mandatorySystemGestures).union(WindowInsets.captionBar))) {
            val compact=maxHeight<420.dp
            val density=LocalDensity.current
            val measurer=rememberTextMeasurer()
            val axisLabels=listOf(decimal(activeScale?.ceiling,active?.decimals ?: 0),
                decimal(activeScale?.let {(it.floor+it.ceiling)/2},active?.decimals ?: 0),
                decimal(activeScale?.floor,active?.decimals ?: 0))
            val axisWidth=remember(axisLabels,measurer,density) {
                with(density) {axisLabels.maxOf {measurer.measure(it,style=TextStyle(fontSize=12.sp,fontWeight=FontWeight.Medium)).size.width}.toDp()+4.dp}
            }
            Column(Modifier.fillMaxSize().padding(horizontal=if(focused)2.dp else if(compact)8.dp else 12.dp,vertical=2.dp),
                verticalArrangement=Arrangement.spacedBy(2.dp)) {
              // Fade chrome only: no animated chart size or per-frame path rebuild during this transition.
              AnimatedVisibility(!focused,enter=fadeIn(tween(RoadMotion.feedback)),exit=fadeOut(tween(RoadMotion.exit))) {
                Row(Modifier.fillMaxWidth().heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(2.dp)) {
                    TextButton(onClick={close()},shape=RoadShape.control,contentPadding=PaddingValues(0.dp),
                        modifier=Modifier.size(48.dp).semantics {contentDescription="退出全屏对比"}) {Text("‹",fontSize=28.sp,lineHeight=30.sp)}
                    Column(Modifier.weight(1f)) {
                        Text("曲线对比",fontSize=if(compact)16.sp else 18.sp,lineHeight=if(compact)19.sp else 22.sp,
                            fontWeight=FontWeight.SemiBold,color=rc.ink,maxLines=1,overflow=TextOverflow.Ellipsis,modifier=Modifier.semantics {heading()})
                        Text((if(moving)"正在调整时间范围" else timeLabel)+active?.let {" · ${it.label} ${it.unit}"}.orEmpty(),fontSize=if(compact)11.sp else 12.sp,
                            lineHeight=if(compact)15.sp else 16.sp,color=rc.muted,maxLines=1,overflow=TextOverflow.Ellipsis)
                    }
                    FilledTonalButton(onClick={show(zoomComparisonViewport(viewport.value,start,end,2.0))},enabled=view.span>minOf(ComparisonMinimumSpan,(end-start).toDouble()),
                        shape=RoadShape.control,
                        colors=ButtonDefaults.filledTonalButtonColors(containerColor=rc.surface,contentColor=rc.green,disabledContainerColor=rc.line.copy(alpha=.35f),disabledContentColor=rc.muted),
                        contentPadding=PaddingValues(0.dp),modifier=Modifier.size(48.dp).semantics {contentDescription="放大时间轴"}) {Text("+",fontSize=25.sp)}
                    FilledTonalButton(onClick={show(zoomComparisonViewport(viewport.value,start,end,.5))},enabled=zoomed,
                        shape=RoadShape.control,
                        colors=ButtonDefaults.filledTonalButtonColors(containerColor=rc.surface,contentColor=rc.green,disabledContainerColor=rc.line.copy(alpha=.35f),disabledContentColor=rc.muted),
                        contentPadding=PaddingValues(0.dp),modifier=Modifier.size(48.dp).semantics {contentDescription="缩小时间轴"}) {Text("−",fontSize=25.sp)}
                    TextButton(onClick={reset()},shape=RoadShape.control,contentPadding=PaddingValues(0.dp),
                        modifier=Modifier.size(48.dp).semantics {contentDescription="恢复完整时间范围"}) {Text("全览",maxLines=1)}
                    TextButton(onClick={choosing=true},shape=RoadShape.control,contentPadding=PaddingValues(0.dp),
                        modifier=Modifier.size(48.dp).semantics {contentDescription="选择对比指标"}) {Text("指标",maxLines=1)}
                    TextButton(onClick={toggleFocus()},shape=RoadShape.control,contentPadding=PaddingValues(0.dp),
                        modifier=Modifier.size(48.dp).semantics {contentDescription="专注看图，隐藏工具栏与读数卡"}) {
                        Text("专注",maxLines=1)
                    }
                }
              }
                Row(Modifier.weight(1f).fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(if(focused)0.dp else 5.dp)) {
                  AnimatedVisibility(!focused,enter=fadeIn(tween(RoadMotion.feedback)),exit=fadeOut(tween(RoadMotion.exit))) {
                    Column(Modifier.width(axisWidth).fillMaxHeight(),verticalArrangement=Arrangement.SpaceBetween) {
                        Caption(decimal(activeScale?.ceiling,active?.decimals ?: 0),12,rc.ink)
                        Caption(decimal(activeScale?.let {(it.floor+it.ceiling)/2},active?.decimals ?: 0),11,rc.muted)
                        Caption(decimal(activeScale?.floor,active?.decimals ?: 0),12,rc.ink)
                    }
                  }
                    Box(Modifier.weight(1f).fillMaxHeight().clip(if(focused)RoadShape.small else RoadShape.inset).background(rc.surface)
                        .semantics {
                            contentDescription="全屏对比画布"
                            stateDescription=inspected?.let {clockText(it)+"，"+readings.orEmpty().joinToString("，")}
                                ?: "$stateLabel，单指查看读数，双指平移或缩放，双击恢复全览"
                            progressBarRangeInfo=ProgressBarRangeInfo((inspected ?: view.visibleSecond(view.start)).toFloat().coerceIn(view.start.toFloat(),view.end.toFloat()),
                                view.start.toFloat()..view.end.toFloat())
                            setProgress {onCursor(view.visibleSecond(it.toDouble()));true}
                            customActions=listOf(
                                CustomAccessibilityAction(if(focused)"显示工具" else "专注看图") {toggleFocus();true},
                                CustomAccessibilityAction("放大时间轴") {show(zoomComparisonViewport(viewport.value,start,end,2.0));true},
                                CustomAccessibilityAction("缩小时间轴") {show(zoomComparisonViewport(viewport.value,start,end,.5));true},
                                CustomAccessibilityAction("向前查看") {show(panComparisonViewport(viewport.value,start,end,-viewport.value.span*.75));true},
                                CustomAccessibilityAction("向后查看") {show(panComparisonViewport(viewport.value,start,end,viewport.value.span*.75));true})+
                                if(cursor!=null)listOf(CustomAccessibilityAction("结束查看读数") {onCursor(null);true}) else emptyList()
                        }
                        .chartInspection(Triple(start,end,selectedNames),consumeHorizontalDrag=false) {fraction->
                            if(fraction!=null && cursor!=null)onCursor(null)
                            pressedSecond=fraction?.let {
                                val current=fitComparisonViewport(viewport.value,start,end)
                                current.visibleSecond(current.start + it.toDouble()*current.span)
                            }
                        }
                        .comparisonGestures(viewport,{reset()}) {factor,anchor,pan->
                            val current=viewport.value
                            val next=zoomComparisonViewport(current,start,end,factor,anchor)
                            show(panComparisonViewport(next,start,end,-pan*next.span))
                        }) {
                        ComparisonPlot(traces,bounds,view.start,view.end,inspected,sample,active,Modifier.fillMaxSize(),
                            viewport=viewport,stats=renderStats,detailedTraces=detailed?.traces,
                            detailedCoverage=detailed?.coverage)
                        if(traces.isEmpty())Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center) {Label("正在整理曲线…")}
                        if(focused) {
                            // These compact overlays keep units and time endpoints visible without a side rail.
                            Column(Modifier.align(Alignment.TopStart).padding(8.dp).padding(end=112.dp)
                                .background(rc.surface.copy(alpha=.92f),RoadShape.small).padding(horizontal=6.dp,vertical=3.dp)) {
                                Text(active?.let {"${it.label} ${it.unit} · ${decimal(activeScale?.floor,it.decimals)}–${decimal(activeScale?.ceiling,it.decimals)}"}.orEmpty(),
                                    color=rc.ink,fontSize=11.sp,lineHeight=14.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                                Text((if(shared)"统一刻度" else "独立刻度")+
                                    if(selected.any {it.isEstimate})" · 虚线估算" else "",color=rc.muted,fontSize=10.sp,lineHeight=13.sp)
                            }
                            TextButton(onClick={toggleFocus()},shape=RoadShape.control,
                                colors=ButtonDefaults.textButtonColors(containerColor=rc.surface.copy(alpha=.94f),contentColor=rc.green),
                                modifier=Modifier.align(Alignment.TopEnd).padding(4.dp).heightIn(min=48.dp)
                                    .semantics {contentDescription="显示对比工具栏"}) {Text("显示工具",fontSize=12.sp,maxLines=1)}

                        }
                        if(inspected!=null) {
                            val current=fitComparisonViewport(viewport.value,start,end)
                            if(inspected.toDouble() in current.start..current.end) ChartReadout(
                                ((inspected-current.start)/current.span.coerceAtLeast(1.0)).toFloat(),
                                clockText(inspected),readings.orEmpty(),Modifier.fillMaxSize())
                        }
                    }
                }
                // Reserve the legend's natural height so zero values remain visible above it.
                if(focused) {
                    Row(Modifier.fillMaxWidth().heightIn(min=32.dp).clip(RoadShape.small).background(rc.surface).then(axisPan)
                        .semantics {contentDescription="对比图例与时间轴"}
                        .padding(horizontal=6.dp,vertical=3.dp),horizontalArrangement=Arrangement.SpaceBetween,
                        verticalAlignment=Alignment.CenterVertically) {
                        Text(if(moving)"—" else clockText(view.start.roundToLong()),color=rc.muted,fontSize=10.sp,lineHeight=13.sp)
                        FlowRow(Modifier.weight(1f).padding(horizontal=12.dp),horizontalArrangement=Arrangement.spacedBy(10.dp,Alignment.CenterHorizontally)) {
                            selected.forEach {metric->
                                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)) {
                                    Box(Modifier.size(6.dp).background(comparisonColor(metric),CircleShape))
                                    Text(metric.legendLabel,color=rc.ink,fontSize=10.sp,lineHeight=13.sp,maxLines=1)
                                }
                            }
                        }
                        Text(if(moving)"—" else clockText(view.end.roundToLong()),color=rc.muted,fontSize=10.sp,lineHeight=13.sp)
                    }
                }
              AnimatedVisibility(!focused,enter=fadeIn(tween(RoadMotion.feedback)),exit=fadeOut(tween(RoadMotion.exit))) {
               Column(verticalArrangement=Arrangement.spacedBy(2.dp)) {
                Row(Modifier.fillMaxWidth().padding(start=axisWidth+5.dp).heightIn(min=32.dp).then(axisPan),
                    horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
                    Caption(if(moving)"—" else clockText(view.start.roundToLong()),10,rc.muted)
                    Caption(if(moving)"调整中" else clockText(((view.start+view.end)/2).roundToLong()),10,rc.muted)
                    Caption(if(moving)"—" else clockText(view.end.roundToLong()),10,rc.muted)
                }
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(5.dp)) {
                    selected.forEach {metric->
                        val scale=bounds[metric];val trace=currentTrace?.statistics?.get(metric)
                        val value=if(moving)null else trace?.takeIf {it.count>0}?.average
                        val color=comparisonColor(metric)
                        Column(Modifier.weight(1f).heightIn(min=48.dp).clip(RoadShape.inset)
                            .background(if(metric==active)color.copy(alpha=.09f) else rc.surface)
                            .clickable {onHighlight(metric)}
                            .semantics {stateDescription=if(scale==null)"当前范围缺测" else "刻度 ${decimal(scale.floor,metric.decimals)}–${decimal(scale.ceiling,metric.decimals)} ${metric.unit}"}
                            .padding(horizontal=8.dp,vertical=3.dp)) {
                            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)) {
                                Box(Modifier.size(6.dp).background(color,CircleShape))
                                Text(metric.legendLabel,
                                    fontSize=11.sp,lineHeight=14.sp,color=rc.ink,maxLines=1,overflow=TextOverflow.Ellipsis)
                            }
                            Row(verticalAlignment=Alignment.Bottom,horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                                Text(decimal(value,metric.decimals),fontSize=if(compact)18.sp else 20.sp,lineHeight=if(compact)22.sp else 24.sp,fontWeight=FontWeight.SemiBold,color=rc.ink,maxLines=1)
                                Text(metric.unit,fontSize=10.sp,lineHeight=13.sp,color=rc.muted,modifier=Modifier.padding(bottom=3.dp))
                            }
                            if(!compact) Text(if(scale==null)"当前范围缺测" else "${decimal(scale.floor,metric.decimals)}–${decimal(scale.ceiling,metric.decimals)} ${metric.unit}",
                                fontSize=10.sp,lineHeight=13.sp,color=rc.muted,maxLines=1,overflow=TextOverflow.Ellipsis)
                        }
                    }
                }
                Text((if(shared)"统一刻度" else "各项独立刻度")+
                    (if(moving || currentTrace==null)" · 更新中" else " · 当前时段均值")+
                    (if(selected.any {it.isEstimate})" · 虚线为估算" else ""),fontSize=10.sp,lineHeight=13.sp,color=rc.muted,maxLines=if(compact)1 else 2,overflow=TextOverflow.Ellipsis)
               }
              }
            }
          }
        }
        if(choosing) AlertDialog(onDismissRequest={choosing=false},shape=RoadShape.sheet,title={Text("选择对比指标")},text={
            Column(Modifier.heightIn(max=220.dp).verticalScroll(rememberScrollState())) {
                Text("最多选择 4 项",fontSize=12.sp,color=rc.muted)
                FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    data.metrics.forEach {metric->
                        val activeMetric=metric in selected
                        FilterChip(selected=activeMetric,enabled=(activeMetric && selected.size>1) || (!activeMetric && selected.size<4),shape=RoadShape.control,
                            colors=FilterChipDefaults.filterChipColors(selectedContainerColor=rc.green.copy(alpha=.13f),selectedLabelColor=rc.ink,labelColor=rc.ink),
                            onClick={selectMetrics(if(activeMetric && selected.size>1)selectedNames-metric.name
                                else if(!activeMetric && selected.size<4)selectedNames+metric.name else selectedNames)},
                            label={Text(metric.label)})
                    }
                }
            }
        },confirmButton={TextButton(onClick={choosing=false},shape=RoadShape.control) {Text("完成")}})
    }
}
