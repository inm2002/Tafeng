package cn.roadmeter

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalUriHandler
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.findViewTreeViewModelStoreOwner
import java.util.UUID
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** No permission prompt or GPS subscription is needed to draw away from the rider's current location. */
private fun lastDrawingLocation(context: Context): RoutePoint? {
    if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
        context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) return null
    val manager = context.getSystemService(LocationManager::class.java) ?: return null
    return manager.getProviders(true).mapNotNull { provider ->
        try { manager.getLastKnownLocation(provider) } catch (_: SecurityException) { null }
        catch (_: IllegalArgumentException) { null }
    }.filter { validWeatherCoordinates(it.latitude, it.longitude) }.maxByOrNull { it.elapsedRealtimeNanos }?.let {
        RoutePoint(it.latitude, it.longitude)
    }
}

internal fun drawingPointIssue(points: List<RoutePoint>, next: RoutePoint) =
    drawingPointIssue(points.size, points.lastOrNull(), next)

internal fun drawingPointIssue(count: Int, last: RoutePoint?, next: RoutePoint): String? {
    if (!validWeatherCoordinates(next.lat, next.lon)) return "此处无法添加路线点"
    if (count >= 2000) return "单条绘制路线最多可添加 2000 个点"
    if (last == null) return null
    return if (weatherDistanceKm(last.lat, last.lon, next.lat, next.lon) < 0.003)
        "请移动地图，与上一点相距至少 3 米。" else null
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun CourseDrawingScreen(forSegment: Boolean, library: CourseLibrary, segments: RideSegments,
    onBack: () -> Unit, onSaved: (segment: Boolean, entry: CourseEntry) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val controller = remember { DrawingMapController() }
    val owner = checkNotNull(LocalView.current.findViewTreeViewModelStoreOwner())
    val model = remember(owner) { ViewModelProvider(owner)[CourseDrawingModel::class.java] }
    val sessionId = rememberSaveable { UUID.randomUUID().toString() }
    LaunchedEffect(sessionId) { model.open(sessionId) }
    val state by model.state.collectAsState()
    val active = state.id == sessionId
    val line = state.draft
    val draft = remember(line.first,line.legs) { BikeCourse("", listOf(line.geometry), line.legs.flatMap { it.cues }) }
    val distance = remember(draft) { line.legs.sumOf { it.distance } }
    var initialFocus by remember { mutableStateOf<RoutePoint?>(null) }
    var initialized by remember { mutableStateOf(false) }
    LaunchedEffect(active,state.writing) {
        if (active && !state.writing && !initialized) {
            initialFocus = line.pending ?: line.end ?: withContext(Dispatchers.IO) { lastDrawingLocation(context) }
            initialized = true
        }
    }

    var naming by rememberSaveable { mutableStateOf(false) }
    var discard by rememberSaveable { mutableStateOf(false) }
    var segment by rememberSaveable { mutableStateOf(forSegment) }
    var name by rememberSaveable { mutableStateOf("") }
    var feedback by rememberSaveable { mutableStateOf("") }
    var readingPoint by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var options by remember { mutableStateOf(false) }
    var choosingTurn by remember { mutableStateOf(false) }
    var terrainOpen by rememberSaveable { mutableStateOf(false) }
    val links = LocalUriHandler.current
    val unresolved = line.pending != null
    val canSave = initialized && line.legs.isNotEmpty() && !unresolved && !state.writing && !readingPoint
    fun leave() {
        if (saving) return
        if (line.count == 0 && !state.writing) {model.close();onBack()} else discard = true
    }
    BackHandler { leave() }
    SettingsFrame("绘制路线", ::leave, action={
        if(canSave) TextButton(onClick={terrainOpen=true}) {Text("高程")}
        TextButton(enabled=canSave, onClick={naming=true;feedback=""}) {Text("保存")}
    }) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment=Alignment.Center) {
                if (initialized) MapSurface("draw", emptyList(), Modifier.fillMaxSize(),
                    focus=initialFocus, plannedCourse=draft, drawing=controller, guidePoint=line.pending)
                else CircularProgressIndicator()
            }
            HorizontalDivider(color=rc.line)
            Surface(color=rc.surface) {
                Column(Modifier.fillMaxWidth().padding(horizontal=16.dp, vertical=8.dp),
                    verticalArrangement=Arrangement.spacedBy(4.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment=Alignment.CenterVertically) {
                        Text(courseDistanceLabel(distance), color=rc.ink, fontWeight=FontWeight.SemiBold,
                            style=MaterialTheme.typography.titleLarge)
                        Spacer(Modifier.width(8.dp))
                        Label("${line.count} 个点",Modifier.weight(1f))
                        Box {
                            TextButton(enabled=initialized && !state.writing && !state.planning && !readingPoint,onClick={options=true}) {
                                Text(if(unresolved) "此段选项" else if(line.manual) "手动直线" else "沿路规划")
                                RoadSymbol(RoadIcon.ChevronDown,rc.green,Modifier.size(15.dp))
                            }
                            DropdownMenu(options,{options=false}) {
                                if(unresolved) DropdownMenuItem(text={Text("此段以直线连接")},onClick={options=false;model.straightOnce()})
                                else {
                                    DropdownMenuItem(text={Text("沿骑行道路规划")},onClick={options=false;model.setManual(false)})
                                    DropdownMenuItem(text={Text("手动直线 · 可离线")},onClick={options=false;model.setManual(true)})
                                    if(!segment && line.legs.isNotEmpty()) DropdownMenuItem(text={Text("设置当前点的路口提示")},
                                        onClick={options=false;choosingTurn=true})
                                }
                            }
                        }
                    }
                    val prompt = when {
                        state.planning -> "正在规划到橙色标记的骑行路线…"
                        state.message.isNotBlank() -> state.message
                        unresolved -> "此段尚未规划，可重试或在此段选项中改用直线。"
                        line.first == null -> "移动地图，将中心圆环对准起点。"
                        line.manual -> "手动直线模式，请沿道路转弯处逐点添加。"
                        line.legs.none { it.routed } -> "规划时仅发送本段两端坐标，FOSSGIS 会记录请求。"
                        else -> "将圆环移到下一处途经点或终点。"
                    }
                    Label(prompt,color=if(state.message.isNotBlank()) rc.warning else rc.muted)
                    if(!segment)line.endDirection?.let {Label("当前点 · ${it.label}",color=rc.green)}
                    Row(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(enabled=line.count>0 && !state.writing && !readingPoint, shape=RoadShape.control,
                            modifier=Modifier.heightIn(min=48.dp), onClick=model::undo) { Text("撤销") }
                        Button(enabled=initialized && !readingPoint && !state.writing && !state.planning, shape=RoadShape.control,
                            modifier=Modifier.weight(1f).heightIn(min=48.dp), onClick={
                                if(unresolved) model.retry() else {
                                    readingPoint=true
                                    controller.center { point ->
                                        readingPoint=false
                                        if(point==null) model.message("地图正在载入，请稍后再试。") else model.add(point)
                                    }
                                }
                            }) {
                            if(state.planning) CircularProgressIndicator(Modifier.size(16.dp),color=rc.onGreen,strokeWidth=2.dp)
                            else RoadSymbol(if(unresolved) RoadIcon.Refresh else RoadIcon.Plus,rc.onGreen,Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text(when {
                                state.planning -> "正在规划"
                                unresolved -> "重试规划"
                                line.count==0 -> "添加起点"
                                line.manual -> "直线连接到此处"
                                else -> "沿路规划到此处"
                            })
                        }
                    }
                    if (!line.manual || line.legs.any { it.routed }) Row(Modifier.fillMaxWidth(),
                        verticalAlignment=Alignment.CenterVertically) {
                        Label("FOSSGIS / OSRM · © OpenStreetMap",Modifier.weight(1f))
                        Text("纠正地图",Modifier.clickable {
                            try { links.openUri("https://www.openstreetmap.org/fixthemap") }
                            catch (_:IllegalArgumentException) {model.message("未找到可打开网页的应用。")}
                        }.padding(vertical=6.dp),color=rc.green,style=MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
    if(choosingTurn && canSave) ModalBottomSheet(onDismissRequest={choosingTurn=false},containerColor=rc.bg) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal=16.dp)) {
            Section("当前点的路口提示")
            (listOf(null)+CourseTurn.entries).forEach {turn ->
                val selected=line.endDirection?.turn==turn
                DropdownMenuItem(text={Text(turn?.label ?: "自动判断",color=if(selected)rc.green else rc.ink)},
                    leadingIcon={turn?.let {RoadSymbol(it.icon,rc.green)}},
                    trailingIcon={if(selected)RoadSymbol(RoadIcon.Check,rc.green)},
                    onClick={choosingTurn=false;model.setEndDirection(turn)})
            }
        }
    }
    if (terrainOpen && canSave) ModalBottomSheet(onDismissRequest={terrainOpen=false},containerColor=rc.bg) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal=16.dp,vertical=10.dp)) {
            val profile=cachedProfile(draft)
            var selected by rememberSaveable(draft){mutableIntStateOf(-1)}
            if(profile!=null && profile.climbs.isNotEmpty())MapSurface("full",draft.segments,
                Modifier.fillMaxWidth().height(170.dp),terrainClimbs=profile.climbs,selectedClimb=selected)
            CourseTerrainPreview(draft,profile=profile,selected=selected,select={selected=it})
        }
    }
    if (discard) RoadConfirmation("放弃绘制？", "这条路线已添加 ${line.count} 个点。", "放弃", "继续绘制",
        destructive = true, onDismiss = { discard = false }) { discard = false;model.close();onBack() }
    if (naming) AlertDialog(onDismissRequest={if(!saving)naming=false}, title={Text("保存路线")},
        text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                Choices(listOf("路书","赛段"), if(segment) 1 else 0, { if(!saving){segment=it==1;feedback=""} })
                OutlinedTextField(name,{name=it.take(100)}, label={Text(if(segment) "赛段名称" else "路书名称")},
                    enabled=!saving,singleLine=true, modifier=Modifier.fillMaxWidth())
                Label(when {
                    segment && distance < 60 -> "已绘制 ${courseDistanceLabel(distance)}，赛段至少需要 60 米。"
                    segment -> "${courseDistanceLabel(distance)} · 顺向经过时自动计时"
                    else -> "${courseDistanceLabel(distance)} · 可用于骑行导航"
                })
                if(feedback.isNotBlank()) Label(feedback,color=rc.warning)
            }
        },
        dismissButton={TextButton(enabled=!saving,onClick={naming=false;feedback=""}) { Text("继续绘制") }},
        confirmButton={
            TextButton(enabled=canSave && !saving && name.isNotBlank() && (!segment || distance >= 60),onClick={
                saving=true
                scope.launch {
                    try {
                        val course = line.asCourse(name.trim())
                        val entry = if (segment) segments.save(course) else withContext(Dispatchers.IO) { library.save(course) }
                        model.close()
                        onSaved(segment, entry)
                    } catch(cancel:CancellationException){ throw cancel }
                      catch(e:Exception){ feedback=e.message?.takeIf { it.any { c -> c.code in 0x4e00..0x9fff } } ?: "保存失败，请重试。" }
                    finally { saving=false }
                }
            }) { Text(if(saving) "正在保存…" else "保存") }
        })
}
