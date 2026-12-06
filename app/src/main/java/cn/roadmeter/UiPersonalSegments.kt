package cn.roadmeter

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

@Composable internal fun HistorySegmentEditor(name:String, samples:List<Sample>, pauses:List<ReplayPause>,
    segments:RideSegments, prepared:(()->BikeCourse)?=null,onClose:()->Unit) {
    val context=LocalContext.current.applicationContext
    var retry by remember {mutableIntStateOf(0)}
    var course by remember(name,samples,pauses){mutableStateOf<BikeCourse?>(null)}
    var failed by remember(name,samples,pauses){mutableStateOf(false)}
    LaunchedEffect(name,samples,pauses,retry) {
        failed=false
        try { course=withContext(Dispatchers.IO){prepared?.invoke() ?: derivedRecordedCourse(context,name,samples,pauses)} }
        catch(cancel:CancellationException){throw cancel}
        catch(_:Exception){failed=true}
    }
    val ready=course
    if(ready!=null) SegmentEditor(ready,segments,onClose)
    else {
        BackHandler(onBack=onClose)
        SettingsFrame("截取赛段",onClose) { Page {
            if(failed) {
                Label("未能读取这段轨迹。")
                TextButton(onClick={retry++}) {Text("重试")}
            } else Label("正在整理路线…")
        } }
    }
}
@Composable internal fun SegmentEditor(course:BikeCourse, segments:RideSegments,onClose:()->Unit) {
    var name by rememberSaveable(course){mutableStateOf(course.name)}
    val lines=remember(course){course.segmentSections()}
    var line by rememberSaveable(course){mutableIntStateOf(0)}
    var rangeStart by rememberSaveable(line){mutableFloatStateOf(0f)}
    var rangeEnd by rememberSaveable(line){mutableFloatStateOf(1f)}
    val range=rangeStart..rangeEnd
    val group=lines.getOrNull(line) ?: BikeCourse("",emptyList())
    val route=group.segments
    val selection=key(group) {
        produceState<SegmentSelection?>(null) {value=withContext(Dispatchers.Default) {SegmentSelection(group)}}.value
    }
    if(selection==null) {
        BackHandler(onBack=onClose)
        SettingsFrame("截取赛段",onClose) {Page {Label("正在读取路段…")}}
        return
    }
    val track=selection.slice
    val from=track.position(range.start)
    val to=track.position(range.endInclusive,end=true)
    val distance=track.length*(range.endInclusive-range.start)
    var adjusting by remember(line){mutableStateOf(false)}
    var saving by remember {mutableStateOf(false)}
    var message by remember {mutableStateOf("")}
    val scope=rememberCoroutineScope()
    var chooseTrack by remember { mutableStateOf(false) }
    val close = { if (!saving) onClose() }
    BackHandler(onBack=close)
    SettingsFrame("截取赛段",close) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement=Arrangement.spacedBy(14.dp)) {
            Surface(shape=RoadShape.card,color=rc.surface) {
                Column(Modifier.fillMaxWidth()) {
                    if(route.isNotEmpty()) MapSurface("trim",route,Modifier.fillMaxWidth().height(218.dp),
                        trim=MapTrim(from,to,!adjusting))
                    Column(Modifier.fillMaxWidth().padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Caption("选中距离",12,rc.muted)
                                Text(courseDistanceLabel(distance),color=rc.ink,fontSize=24.sp,fontWeight=FontWeight.SemiBold)
                            }
                            if(lines.size>1) Box {
                                TextButton(enabled=!saving,onClick={chooseTrack=true}) {
                                    Text("路段 ${line+1} / ${lines.size}")
                                    RoadSymbol(RoadIcon.ChevronDown,rc.green,Modifier.size(16.dp))
                                }
                                DropdownMenu(expanded=chooseTrack,onDismissRequest={chooseTrack=false},
                                    modifier=Modifier.heightIn(max=320.dp)) {
                                    lines.indices.forEach { i ->
                                        DropdownMenuItem(text={Text("路段 ${i+1}")},onClick={
                                            chooseTrack=false
                                            line=i
                                        },trailingIcon={if(i==line)RoadSymbol(RoadIcon.Check,rc.green)})
                                    }
                                }
                            }
                        }
                        if(lines.size>1) Label("轨迹有未连接的位置，可按路段截取赛段。")
                        if(group.pauseJoins.isNotEmpty()) Label("自动暂停处以虚线标记，赛段距离按实线计算。")
                        RangeSlider(value=range,onValueChange={adjusting=true;rangeStart=it.start;rangeEnd=it.endInclusive},
                            onValueChangeFinished={adjusting=false},enabled=!saving && route.isNotEmpty())
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                            Label("起点  "+courseDistanceLabel(track.length*range.start))
                            Label("终点  "+courseDistanceLabel(track.length*range.endInclusive))
                        }
                    }
                }
            }
            OutlinedTextField(name,{name=it.take(100)},label={Text("赛段名称")},singleLine=true,
                enabled=!saving,modifier=Modifier.fillMaxWidth(),shape=RoadShape.control)
            Label(if(distance<60) "赛段长度至少为 60 米。" else "顺向通过起点和终点时自动记录成绩。",
                color=if(distance<60)rc.warning else rc.muted)
            if(message.isNotEmpty()) Label(message,color=rc.warning)
            Button(enabled=!saving && name.isNotBlank() && distance>=60,
                modifier=Modifier.fillMaxWidth().heightIn(min=48.dp),shape=RoadShape.control,onClick={
                saving=true
                scope.launch {
                    try {
                        val saved=withContext(Dispatchers.Default){selection.selected(name.trim(),from,to).also {it.distanceM}}
                        segments.save(saved);onClose()
                    }
                    catch(e:Exception){if(e is CancellationException)throw e;message=e.message ?: "赛段未保存"}
                    finally {saving=false}
                }
            }){Text(if(saving)"正在保存…" else "保存赛段")}
        }
    }
}
