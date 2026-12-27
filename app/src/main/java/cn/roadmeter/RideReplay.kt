package cn.roadmeter

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToLong

private enum class ReplayLayer(val title: String, val key: String, val metric: TrainingMetric?) {
    ROUTE("轨迹", "route", null), SPEED("速度", "speed", TrainingMetric.SPEED),
    POWER("功率", "power", TrainingMetric.POWER), HEART("心率", "heart", TrainingMetric.HEART),
    ALTITUDE("海拔", "altitude", TrainingMetric.ALTITUDE)
}

private tailrec fun Context.replayActivity():Activity?=when(this) {
    is Activity->this
    is ContextWrapper->if(baseContext===this)null else baseContext.replayActivity()
    else->null
}

@Composable internal fun RideReplay(data: TrainingReview, initialSecond: Long? = null, initialPanelAnchor:Float=.68f,
    initialPlaying:Boolean=false, close: () -> Unit) {
    val duration = data.endSec.coerceAtLeast(0)
    val layers = remember(data) { ReplayLayer.entries.filter { it.metric == null || it.metric in data.metrics } }
    var layer by rememberSaveable(data.ride.id) {
        mutableStateOf(if (TrainingMetric.SPEED in data.metrics) ReplayLayer.SPEED else ReplayLayer.ROUTE)
    }
    var position by rememberSaveable(data.ride.id, initialSecond) {
        mutableDoubleStateOf((initialSecond ?: data.samples.firstOrNull()?.elapsedSec ?: 0).coerceIn(0, duration).toDouble())
    }
    var playing by rememberSaveable(data.ride.id,initialPlaying) { mutableStateOf(initialPlaying) }
    var rate by rememberSaveable { mutableIntStateOf(30) }
    var panelAnchor by rememberSaveable(data.ride.id,initialPanelAnchor) { mutableFloatStateOf(initialPanelAnchor.coerceIn(.25f,1f)) }
    var panelFraction by remember(data.ride.id) {mutableFloatStateOf(panelAnchor)}
    var panelAnimation by remember {mutableStateOf<Job?>(null)}
    val motionScope=rememberCoroutineScope()
    val density=LocalDensity.current
    fun settlePanel(target:Float,minimumFraction:Float) {
        panelAnimation?.cancel()
        panelAnchor=target.coerceIn(.25f,1f)
        panelAnimation=motionScope.launch {
            animate(panelFraction.coerceIn(minimumFraction,1f),panelAnchor.coerceAtLeast(minimumFraction),animationSpec=tween(RoadMotion.settle)) {value,_->
                panelFraction=value
            }
        }
    }
    var manage by rememberSaveable { mutableStateOf(false) }
    var help by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var closing by remember {mutableStateOf(false)}
    val presentation = remember { Animatable(0f) }
    val onClosed by rememberUpdatedState(close)
    LaunchedEffect(closing) {
        presentation.animateTo(if (closing) 0f else 1f, tween(RoadMotion.page))
        if (closing) onClosed()
    }
    fun requestClose() {
        if(manage) {manage=false;return}
        if(closing)return
        playing=false;closing=true
    }
    val second = position.toLong().coerceIn(0, duration)
    val completed=second>=duration
    val sample = remember(data, second) { replayDisplaySample(data.samples, second, duration) }
    val pause=data.pauses.pauseAt(data.ride.startMs+second*1000L).takeUnless {completed}
    val mapSecond=if(completed)sample?.elapsedSec ?: second else second
    val diagnostics=Diagnostics.get(LocalContext.current.applicationContext)
    DisposableEffect(data.ride.id) {
        diagnostics.event("replay","open",mapOf("sourceRideId" to data.ride.id,"durationSec" to duration))
        onDispose {diagnostics.event("replay","close",mapOf("sourceRideId" to data.ride.id))}
    }
    LaunchedEffect(completed) {
        if(completed)diagnostics.event("replay","complete",mapOf("sourceRideId" to data.ride.id,
            "durationSec" to duration,"lastSampleSec" to sample?.elapsedSec,
            "lastSampleHasLocation" to (sample?.lat!=null && sample.lon!=null)))
    }
    val view = LocalView.current
    DisposableEffect(view) {
        val lifecycle = view.findViewTreeLifecycleOwner()?.lifecycle
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_PAUSE) playing = false }
        lifecycle?.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer) }
    }
    LaunchedEffect(playing, rate) {
        if (!playing) return@LaunchedEffect
        var previous = SystemClock.elapsedRealtime()
        while (playing) {
            delay(100)
            if (!playing) break
            val now = SystemClock.elapsedRealtime()
            position = (position + (now - previous) * rate / 1000.0).coerceAtMost(duration.toDouble())
            previous = now
            if (position >= duration) playing = false
        }
    }
    val activity=LocalContext.current.replayActivity()
    if(activity==null) {LaunchedEffect(Unit) {close()};return}
    ActivityFullscreenLayer(activity,onDismiss=::requestClose,screenName="route_replay",immersive=false) {
        Column(Modifier.fillMaxSize().graphicsLayer {
            alpha=presentation.value;translationY=(1f-presentation.value)*24.dp.toPx()
        }.background(rc.bg).safeDrawingPadding()) {
            if (manage) OfflineMapManager { manage = false }
            else {
                val controls: @Composable (Modifier,(@Composable ()->Unit)?) -> Unit = { modifier,paneChoices ->
                    ReplayControls(data, layers, layer, { layer = it }, sample.takeIf { pause==null }, second, duration, playing, rate,
                        seek = {
                            playing = false; position = it.coerceIn(0, duration).toDouble()
                        },
                        play = {
                            if (second >= duration) position = (data.samples.firstOrNull()?.elapsedSec ?: 0L).toDouble()
                            playing = !playing
                        }, setRate = { rate = it }, modifier = modifier, paneChoices = paneChoices,
                        compactMap = paneChoices != null && panelAnchor == .25f)
                }
                Row(Modifier.fillMaxWidth().heightIn(min=52.dp).padding(horizontal=8.dp),
                    verticalAlignment=Alignment.CenterVertically) {
                    IconButton(onClick=::requestClose,modifier=Modifier.size(48.dp).semantics {contentDescription="返回骑行详情"}) {
                        ReplayGlyph("back",rc.ink)
                    }
                    Text(if(data.ride.isSimulated) "模拟动态轨迹" else "动态轨迹",Modifier.weight(1f),
                        color=rc.ink,fontSize=17.sp,fontWeight=FontWeight.SemiBold,maxLines=1,overflow=TextOverflow.Ellipsis)
                    Box {
                        IconButton(onClick={playing=false;menu=true},modifier=Modifier.size(48.dp)
                            .semantics {contentDescription="更多回放选项"}) {ReplayGlyph("more",rc.ink)}
                        DropdownMenu(expanded=menu,onDismissRequest={menu=false}) {
                            DropdownMenuItem(text={Text("地图与定位")},onClick={menu=false;help=true})
                            DropdownMenuItem(text={Text("离线地图管理")},onClick={menu=false;manage=true})
                        }
                    }
                }
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                    if(maxWidth>=600.dp) {
                        Row(Modifier.fillMaxSize()) {
                            MapSurface("replay",data.route,Modifier.weight(1f).fillMaxHeight(),samples=data.samples,
                                pauses=data.pauses,replayPaused=pause!=null,replaySecond=mapSecond,replayMetric=layer.key)
                            controls(Modifier.width(if(density.fontScale>1.3f)360.dp else 320.dp).fillMaxHeight(),null)
                        }
                    } else {
                        val contentPx=with(density){maxHeight.toPx()}.coerceAtLeast(1f)
                        val minimum=replayPanelMinimumFraction(contentPx,with(density){144.dp.toPx()})
                        val fraction=panelFraction.coerceIn(minimum,1f)
                        val sheetShape=remember {RoadShape.sheet.copy(bottomStart=CornerSize(0.dp),bottomEnd=CornerSize(0.dp))}
                        // Keep the WebView measured once. Only the visible native sheet height changes during dragging.
                        // Map controls/fit use the settled obscured area instead of sending a bridge update per drag event.
                        MapSurface("replay",data.route,Modifier.fillMaxSize(),samples=data.samples,
                            pauses=data.pauses,replayPaused=pause!=null,replaySecond=mapSecond,replayMetric=layer.key,active=fraction<.995f,
                            bottomObscuredFraction=panelAnchor.coerceAtLeast(minimum))
                        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(maxHeight*fraction)
                            .shadow(if(fraction<.995f)3.dp else 0.dp,if(fraction<.995f)sheetShape else RectangleShape)
                            .clip(if(fraction<.995f)sheetShape else RectangleShape).background(rc.surface)) {
                            val drag=rememberDraggableState {delta ->
                                panelFraction=(panelFraction.coerceIn(minimum,1f)-delta/contentPx).coerceIn(minimum,1f)
                            }
                            Box(Modifier.fillMaxWidth().height(48.dp)
                                .draggable(drag,Orientation.Vertical,onDragStarted={panelAnimation?.cancel()},onDragStopped={velocity ->
                                    settlePanel(replayPanelAnchor(panelFraction,velocity/contentPx,minimum),minimum)
                                }).semantics {
                                    contentDescription="上下拖动调整地图和数据高度"
                                    stateDescription=when(panelAnchor) {.25f->"地图";1f->"数据";else->"概览"}
                                },contentAlignment=Alignment.Center) {
                                Box(Modifier.size(32.dp,4.dp).clip(RoadShape.small).background(rc.line))
                            }
                            controls(Modifier.fillMaxWidth().weight(1f)) {
                                Row(Modifier.fillMaxWidth()) {
                                    listOf("地图" to .25f,"概览" to .68f,"数据" to 1f).forEach { (title,target) ->
                                        TextButton(onClick={settlePanel(target,minimum)},shape=RoadShape.control,
                                            modifier=Modifier.weight(1f).heightIn(min=48.dp),contentPadding=PaddingValues(horizontal=5.dp)) {
                                            Text(title,color=if(panelAnchor==target)rc.green else rc.muted,fontSize=13.sp,
                                                fontWeight=if(panelAnchor==target)FontWeight.SemiBold else FontWeight.Normal)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (help) AlertDialog(onDismissRequest = { help = false },shape=RoadShape.sheet, title = { Text("地图与定位") }, text = {
            Text("在线底图通过网络加载道路，离线底图读取已下载的地图包。\n\n骑行定位由手机接收卫星信号提供，没有网络也可定位；本页游标显示记录时的位置。\n\n默认使用在线地图，可在图层中手动选择离线地图；选定的来源会保持，拖动地图不会切换。")
        }, confirmButton = { TextButton(onClick = { help = false }) { Text("知道了") } })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun ReplayControls(data: TrainingReview, layers: List<ReplayLayer>, layer: ReplayLayer,
                                      selectLayer: (ReplayLayer) -> Unit, sample: Sample?, second: Long, duration: Long,
                                      playing: Boolean, rate: Int,
                                      seek: (Long) -> Unit, play: () -> Unit, setRate: (Int) -> Unit, modifier: Modifier,
                                      paneChoices:(@Composable ()->Unit)?, compactMap: Boolean) {
    val color = layer.metric?.let {trainingChartColor(it,rc.dark)} ?: rc.green
    val chartMetric = layer.metric ?: if (TrainingMetric.ALTITUDE in data.metrics) TrainingMetric.ALTITUDE else TrainingMetric.SPEED
    val trace by produceState<TrainingTrace?>(null, data, chartMetric) {
        value = null
        value = withContext(Dispatchers.Default) { trainingTrace(data.samples, chartMetric, 0, duration, 160) }
    }
    var showLayers by remember { mutableStateOf(false) }
    var showRates by remember { mutableStateOf(false) }
    val pause=data.pauses.pauseAt(data.ride.startMs+second*1000L).takeIf {second<duration}
    val pauseText=pause?.let {
        (if(it.automatic) "自动暂停 " else "已暂停 ")+clockText((data.ride.startMs+second*1000L-it.startMs)/1000)
    }
    // This is the one scroll viewport. Transport is part of its content, so users can
    // always reveal it in the map position, on short screens, or with larger text.
    Column(modifier.background(rc.surface).verticalScroll(rememberScrollState())
        .semantics {contentDescription="回放数据与控制"}
        .padding(start=20.dp,end=20.dp,top=6.dp,bottom=20.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        paneChoices?.invoke()
        Row(Modifier.fillMaxWidth().heightIn(min=48.dp), verticalAlignment = Alignment.CenterVertically) {
            Box {
                TextButton(onClick = { showLayers = true },shape=RoadShape.control, contentPadding = PaddingValues(horizontal = 0.dp),
                    modifier = Modifier.semantics { contentDescription = "路线着色指标" }) {
                    Text(layer.title,
                        color = rc.ink, fontWeight = FontWeight.Medium, fontSize = 13.sp)
                    Spacer(Modifier.width(6.dp))
                    RoadChevron(rc.muted,Modifier.size(16.dp))
                }
                DropdownMenu(expanded = showLayers, onDismissRequest = { showLayers = false }) {
                    layers.forEach { option ->
                        DropdownMenuItem(text = { Text(option.title) }, onClick = { selectLayer(option); showLayers = false },
                            trailingIcon = { if (option == layer) ReplayGlyph("check", rc.green, Modifier.size(18.dp)) })
                    }
                }
            }
            val status = when {
                second >= duration -> "播放完成"
                pauseText != null -> pauseText
                sample == null -> "记录间断"
                else -> decimal(sample.distanceM / 1000, 2) + " km"
            }
            // The timeline is below the fold in map mode. Keep a seek target visible.
            Text(if (compactMap) clockText(second) + "  ·  " + status else status,
                Modifier.weight(1f), textAlign = TextAlign.End, fontSize = 12.sp, color = rc.muted)

        }
        val metric=layer.metric
        val range=trace
        if(metric!=null && range!=null && range.count>0) {
            Row(Modifier.fillMaxWidth().heightIn(min=18.dp),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                Text(decimal(range.low,metric.decimals)+" "+metric.unit,fontSize=10.sp,color=rc.muted)
                Box(Modifier.weight(1f).height(3.dp).clip(CircleShape).background(Brush.horizontalGradient(
                    listOf(Color(0xFF18BF55),Color(0xFFC1D737),Color(0xFFF6C315),Color(0xFFFF801E),Color(0xFFE74325)))))
                Text(decimal(range.high,metric.decimals)+" "+metric.unit,fontSize=10.sp,color=rc.muted)
            }
        }
        ReplayReadouts(listOf(Triple("速度",decimal(sample?.speedKmh),"km/h"),
            Triple("功率",sample?.power?.toString() ?: "—","W"),
            Triple("心率",sample?.hr?.takeIf { it>0 }?.toString() ?: "—","bpm")))
        run {
            HorizontalDivider(color = rc.line)
            ReplayReadouts(listOf(Triple("踏频",sample?.cadence?.toString() ?: "—","rpm"),
                Triple("海拔",decimal(sample?.altitudeM,0),"m"),Triple("坡度",decimal(sample?.grade),"%")))
        }
        ReplayTimeline(data, trace, chartMetric, second, duration, color, seek)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(clockText(second), style = TextStyle(fontFeatureSettings = "tnum"), fontSize = 12.sp,
                fontWeight = FontWeight.Medium, color = rc.ink)
            Text(clockText(duration), style = TextStyle(fontFeatureSettings = "tnum"), fontSize = 12.sp, color = rc.muted)
        }
        HorizontalDivider(color=rc.line)
        FlowRow(Modifier.fillMaxWidth().padding(vertical=4.dp),
            horizontalArrangement=Arrangement.SpaceBetween,verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,modifier=Modifier.heightIn(min=56.dp)) {
                TextButton(onClick = { seek(second - 10) }, enabled = second > 0,
                    shape=RoadShape.control,contentPadding = PaddingValues(0.dp), modifier = Modifier.size(48.dp).semantics { contentDescription = "后退 10 秒" }) {
                    Text("−10s",fontSize=12.sp,maxLines=1,softWrap=false,color=if(second>0)rc.muted else rc.muted.copy(alpha=.4f))
                }
                val playInk = rc.onGreen
                FilledIconButton(onClick = play, enabled = duration > 0 && data.samples.isNotEmpty(), shape = RoadShape.control,
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = rc.green, contentColor = playInk),
                    modifier = Modifier.size(52.dp).semantics {
                        contentDescription = if (playing) "暂停回放" else if (second >= duration) "重新播放" else "播放回放"
                    }) {
                    ReplayGlyph(if (playing) "pause" else "play", playInk, Modifier.size(23.dp))
                }
                TextButton(onClick = { seek(second + 10) }, enabled = second < duration,
                    shape=RoadShape.control,contentPadding = PaddingValues(0.dp), modifier = Modifier.size(48.dp).semantics { contentDescription = "前进 10 秒" }) {
                    Text("+10s",fontSize=12.sp,maxLines=1,softWrap=false,color=if(second<duration)rc.muted else rc.muted.copy(alpha=.4f))
                }
            }
            Box(Modifier.heightIn(min=56.dp),contentAlignment=Alignment.Center) {
                TextButton(onClick = { showRates = true },shape=RoadShape.control, contentPadding = PaddingValues(horizontal=8.dp),
                    modifier = Modifier.widthIn(min=64.dp).heightIn(min=48.dp).semantics { contentDescription = "回放速度 ${rate} 倍" }) {
                    Text("${rate}×",color=rc.ink,fontSize=13.sp,maxLines=1,softWrap=false)
                    Spacer(Modifier.width(4.dp))
                    RoadChevron(rc.muted,Modifier.size(14.dp))
                }
                DropdownMenu(expanded = showRates, onDismissRequest = { showRates = false }) {
                    listOf(1, 10, 30, 60).forEach { speed ->
                        DropdownMenuItem(text = { Text("${speed}×") }, onClick = { setRate(speed); showRates = false },
                            trailingIcon = { if (speed == rate) ReplayGlyph("check", rc.green, Modifier.size(18.dp)) })
                    }
                }
            }
        }
        // Keep the scrubber and transport in place as playback crosses gaps in the track.
        val status = when {
            second >= duration -> sample?.let { "已播放完 · 最后记录 ${clockText(it.elapsedSec)} · 可重新播放" }
                ?: "已播放完 · 没有可显示的记录样本"
            pauseText != null -> "暂停期间保留最后定位。"
            sample == null -> "这个时刻没有记录样本。"
            sample.lat == null || sample.lon == null || sample.lat !in -90.0..90.0 || sample.lon !in -180.0..180.0 ->
                "等待定位，地图保留上次位置。"
            else -> ""
        }
        Text(status, fontSize = 11.sp, color = rc.muted)
    }
}

@Composable private fun ReplayReadouts(values:List<Triple<String,String,String>>) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
    if(LocalDensity.current.fontScale>1.3f || maxWidth<280.dp) {
        Column(Modifier.fillMaxWidth()) {
            values.forEach { (title,value,unit) ->
                Row(Modifier.fillMaxWidth().heightIn(min=40.dp),verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                    Text("$title  $unit",fontSize=12.sp,color=rc.muted,modifier=Modifier.weight(1f))
                    Text(value,fontSize=21.sp,fontWeight=FontWeight.SemiBold,color=rc.ink,
                        style=TextStyle(fontFeatureSettings="tnum"),maxLines=1)
                }
            }
        }
    } else Row(Modifier.fillMaxWidth().padding(bottom=4.dp),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        values.forEach { (title,value,unit) -> ReplayValue(title,value,unit,Modifier.weight(1f)) }
    }
    }
}

@Composable private fun ReplayValue(title: String, value: String, unit: String, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, fontSize = 11.sp, color = rc.muted, maxLines = 1)
            Text(unit, fontSize = 10.sp, color = rc.muted, maxLines = 1)
        }
        Text(value, fontSize = 24.sp, fontWeight = FontWeight.SemiBold, color = rc.ink, maxLines = 1,
            style = TextStyle(fontFeatureSettings = "tnum"))
    }
}

/** Touch previews a sample immediately. A tap or horizontal scrub also seeks the replay. */
@Composable private fun ReplayTimeline(data: TrainingReview, trace: TrainingTrace?, metric: TrainingMetric, second: Long, duration: Long,
                                      color: Color, seek: (Long) -> Unit) {
    val grid = rc.line
    val inspectionInk = rc.ink
    val span = duration.coerceAtLeast(1)
    val select by rememberUpdatedState(seek)
    val inspectionKey = remember(data.ride.id,data.ride.startMs,duration,metric) { Any() }
    var inspected by remember(inspectionKey) { mutableStateOf<Float?>(null) }
    val inspectedSecond = inspected?.let { (it.toDouble()*span).roundToLong().coerceIn(0,duration) }
    val reading = remember(data,metric,inspectedSecond) {
        inspectedSecond?.let { time ->
            val pause = data.pauses.pauseAt(data.ride.startMs + time*1000L)
            val v = replaySampleAt(data.samples,time)?.let(metric::measurement)
            when {
                pause != null -> if(pause.automatic) "自动暂停" else "已暂停"
                v == null -> "此刻无${metric.label}记录"
                else -> "${metric.label}  ${decimal(v,metric.decimals)} ${metric.unit}"
            }
        }
    }
    fun secondAt(x: Float, width: Int) = (x / width.coerceAtLeast(1)).coerceIn(0f, 1f).times(span).roundToLong().coerceIn(0, duration)
    // Keep this modifier/cache stable while only the cursor second changes.
    val plot=remember(trace,span,color,grid) {
        Modifier.fillMaxSize().drawWithCache {
            val paths = mutableListOf<Pair<Path, Path>>()
            if (trace != null && trace.count > 0) {
                val range = (trace.high - trace.low).coerceAtLeast(1.0)
                val runs = trace.points.groupBy { it.run }
                for (run in runs.values) {
                    val line = Path()
                    val area = Path()
                    run.forEachIndexed { index, point ->
                        val x = (point.sec.toDouble() / span * size.width).toFloat()
                        val y = (size.height * .85 - (point.value - trace.low) / range * size.height * .68).toFloat()
                        if (index == 0) {
                            line.moveTo(x, y); area.moveTo(x, size.height); area.lineTo(x, y)
                        } else { line.lineTo(x, y); area.lineTo(x, y) }
                        if (index == run.lastIndex) { area.lineTo(x, size.height); area.close() }
                    }
                    paths.add(line to area)
                }
            }
            val fill = Brush.verticalGradient(listOf(color.copy(alpha = TrainingFillAlpha), color.copy(alpha = 0f)))
            onDrawBehind {
                drawLine(grid, Offset(0f, size.height - 1.dp.toPx()), Offset(size.width, size.height - 1.dp.toPx()), 1.dp.toPx())
                for ((line, area) in paths) {
                    drawPath(area, fill)
                    drawPath(line, color, style = Stroke(TrainingLineWidth.dp.toPx(), cap = StrokeCap.Round))
                }
            }
        }
    }
    Box(Modifier.fillMaxWidth().height(72.dp)
        .semantics {
            contentDescription = "回放时间轴 · ${metric.label}曲线"
            stateDescription = inspectedSecond?.let { "查看 ${clockText(it)}，$reading" } ?: clockText(second)
            progressBarRangeInfo = ProgressBarRangeInfo(second.toFloat(), 0f..span.toFloat())
            setProgress { target -> select(target.roundToLong().coerceIn(0, duration)); true }
        }
        .chartInspection(inspectionKey, consumeHorizontalDrag = false) { inspected=it }
        .pointerInput(duration) {
            detectTapGestures(onLongPress = {}, onTap = { select(secondAt(it.x, size.width)) })
        }
        .pointerInput(duration) {
            detectHorizontalDragGestures(onDragStart = { select(secondAt(it.x, size.width)) }) { change, _ ->
                change.consume(); select(secondAt(change.position.x, size.width))
            }
        }) {
        Canvas(plot) {}
        Canvas(Modifier.fillMaxSize()) {
            val inset = minOf(2.dp.toPx(),size.width/2f)
            val x = (second.toDouble() / span * size.width).toFloat().coerceIn(inset, size.width - inset)
            drawCircle(color, 2.5.dp.toPx(), Offset(x, size.height - 3.dp.toPx()))
            inspected?.let { fraction ->
                val cursorX = (fraction * size.width).coerceIn(inset,size.width - inset)
                drawLine(inspectionInk,Offset(cursorX,0f),Offset(cursorX,size.height),1.5.dp.toPx())
            }
        }
        val fraction = inspected
        if(fraction!=null && inspectedSecond!=null && reading!=null)
            ChartReadout(fraction,clockText(inspectedSecond),listOf(reading),Modifier.matchParentSize())
    }
}

@Composable private fun ReplayGlyph(kind: String, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(24.dp)) {
        val u = size.minDimension / 24f
        fun point(x: Float, y: Float) = Offset(x * u, y * u)
        fun line(x: Float, y: Float, toX: Float, toY: Float) =
            drawLine(color, point(x, y), point(toX, toY), 1.8f * u, cap = StrokeCap.Round)
        when (kind) {
            "back" -> { line(15f, 5f, 8f, 12f); line(8f, 12f, 15f, 19f) }
            "more" -> listOf(5f, 12f, 19f).forEach { y -> drawCircle(color, 1.65f * u, point(12f, y)) }
            "up" -> { line(5f, 15f, 12f, 8f); line(12f, 8f, 19f, 15f) }
            "down" -> { line(5f, 9f, 12f, 16f); line(12f, 16f, 19f, 9f) }
            "check" -> { line(4f, 12f, 9f, 17f); line(9f, 17f, 20f, 6f) }
            "pause" -> { line(8f, 5f, 8f, 19f); line(16f, 5f, 16f, 19f) }
            "play" -> drawPath(Path().apply {
                moveTo(8f * u, 4.5f * u); lineTo(19f * u, 12f * u); lineTo(8f * u, 19.5f * u); close()
            }, color)
        }
    }
}
