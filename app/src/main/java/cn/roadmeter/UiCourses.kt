package cn.roadmeter

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.roundToInt

internal fun courseDistanceLabel(meters:Double):String =
    if(meters<1000) "${meters.roundToInt().coerceAtLeast(0)} m" else decimal(meters/1000,1)+" km"

internal fun courseStatusText(progress:CourseProgress) = when(progress.state) {
    CourseState.WAITING -> "等待可靠定位"
    CourseState.JOINING -> "等待接入路书"
    CourseState.OFF_ROUTE -> if(progress.rejoinApproach && progress.maneuver!=null && progress.nextCueM!=null)
        courseDistanceLabel(progress.nextCueM)+" 后 · "+progress.maneuver.spoken
        else if(progress.confirmingRejoin) "正在确认路线" else "已偏离路书"
    CourseState.ARRIVED -> "已到达终点"
    CourseState.ON_ROUTE -> progress.nextCueName?.let {name->
        progress.nextCueM?.let { courseDistanceLabel(it)+" 后 · "+name }
    } ?: "沿路书骑行"
}

private fun courseFileName(context:Context,uri:Uri):String = runCatching {
    context.contentResolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use {
        if(it.moveToFirst())it.getString(0)?.substringBeforeLast('.') else null
    }
}.getOrNull() ?: "导入的路书"

internal fun readCourseFile(context: Context, uri: Uri): BikeCourse =
    checkNotNull(context.contentResolver.openInputStream(uri)) { "无法打开文件" }
        .use { CourseGpx.read(it, courseFileName(context, uri)) }.let { derivedStoredCourse(context,it) }

@Composable internal fun rememberCourseExporter(make:suspend ()->BikeCourse): (String)->Unit {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    val currentMaker by rememberUpdatedState(make)
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/gpx+xml")) { uri->
        if(uri!=null)scope.launch {
            val text=try {
                withContext(Dispatchers.IO) {
                    val course=currentMaker()
                    checkNotNull(context.contentResolver.openOutputStream(uri,"wt")) { "这个位置不能写入" }.use {CourseGpx.write(course,it)}
                }
                "GPX 路书已保存"
            } catch(cancel:CancellationException) {throw cancel}
              catch(_:Exception) {"未能导出路书，请检查保存位置和可用空间。"}
            Toast.makeText(context,text,Toast.LENGTH_LONG).show()
        }
    }
    return {name-> picker.launch(name.replace(Regex("[^\\p{L}\\p{N} _.-]"),"_").trim().take(72).ifBlank {"骑行路书"}+".gpx") }
}

internal fun amapCyclingIntent(point:RoutePoint,label:String):Intent {
    val uri=Uri.Builder().scheme("amapuri").authority("route").path("/plan/")
        .appendQueryParameter("sourceApplication","踏风").appendQueryParameter("dlat",point.lat.toString())
        .appendQueryParameter("dlon",point.gpsLongitude().toString()).appendQueryParameter("dname",label)
        .appendQueryParameter("dev","1").appendQueryParameter("t","3").build()
    return Intent(Intent.ACTION_VIEW,uri).setPackage("com.autonavi.minimap")
}

@Composable internal fun CoursesScreen(guidance:RideCourse,riding:Boolean,pickingForRide:Boolean,
                                      onBack:()->Unit,onPrepareRide:()->Unit) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    val manager=guidance.segments
    var segmentPage by rememberSaveable {mutableStateOf(false)}
    val library=if(segmentPage)manager.library else guidance.library
    val routeStamps=remember(guidance.library) { CourseStampCache() }
    val segmentStamps=remember(manager.library) { CourseStampCache() }
    val stamps=if(segmentPage) segmentStamps else routeStamps
    val selected by guidance.selected.collectAsState()
    val progress by guidance.progress.collectAsState()
    val target by manager.selectedChallenge.collectAsState()
    val resultsRevision by manager.resultsRevision.collectAsState()
    var detailId by rememberSaveable {mutableStateOf<String?>(null)}
    var entries by remember(library) {mutableStateOf<List<CourseEntry>?>(null)}
    var details by remember(library,detailId) {mutableStateOf<BikeCourse?>(null)}
    var revision by remember {mutableIntStateOf(0)}
    var status by remember {mutableStateOf<String?>(null)}
    var working by remember {mutableStateOf(false)}
    var editId by rememberSaveable { mutableStateOf<String?>(null) }
    var removeId by rememberSaveable { mutableStateOf<String?>(null) }
    val routeSearch = rememberSaveable { mutableStateOf("") }
    val segmentSearch = rememberSaveable { mutableStateOf("") }
    val routeCategory = rememberSaveable { mutableStateOf<String?>(null) }
    val segmentCategory = rememberSaveable { mutableStateOf<String?>(null) }
    val entry=entries?.firstOrNull {it.id==detailId}
    val selectedHere=!segmentPage && detailId!=null && selected?.entry?.id==detailId
    val mapRevision by OfflineMaps.get(context).catalogRevision.collectAsState()
    val legacyReads=remember(library){Mutex()}
    LaunchedEffect(library,revision) {
        try { entries=withContext(Dispatchers.IO) {library.list()} }
        catch(_:java.io.IOException){status="读取路线库失败，请重新进入。"}
    }
    LaunchedEffect(library,detailId,mapRevision) {
        val id=detailId ?: return@LaunchedEffect
        details=try {withContext(Dispatchers.IO) {
            library.loadForNavigation(context,id,segmentPage)
        }} catch(_:java.io.IOException){null}
        if(details==null) {status=if(segmentPage)"找不到这个赛段，请重新导入。" else "找不到这份路书，请重新导入。";detailId=null}
    }
    var importingSegment by rememberSaveable {mutableStateOf(false)}
    var drawing by rememberSaveable {mutableStateOf(false)}
    var createMenu by remember {mutableStateOf(false)}
    var editingSource by rememberSaveable { mutableStateOf<String?>(null) }
    var importedEdit by remember { mutableStateOf<BikeCourse?>(null) }
    var mapsPage by rememberSaveable(detailId) { mutableStateOf(false) }
    var passStart by rememberSaveable(detailId){mutableStateOf<Long?>(null)}
    var passRide by rememberSaveable(detailId){mutableStateOf<Long?>(null)}
    var selectedClimb by rememberSaveable(detailId){mutableIntStateOf(-1)}
    val detailList=rememberSaveable(detailId,saver=androidx.compose.foundation.lazy.LazyListState.Saver){
        androidx.compose.foundation.lazy.LazyListState()
    }
    val import=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {uri->
        if(uri!=null && !working)scope.launch {
            working=true
            status=null
            try {
                val course=withContext(Dispatchers.IO) {readCourseFile(context,uri)}
                if(importingSegment) {
                    importedEdit=course
                    editingSource=uri.toString()
                } else {
                    val saved=withContext(Dispatchers.IO) {guidance.library.save(course)}
                    segmentPage=false
                    revision++
                    detailId=saved.id
                }
            } catch(cancel:CancellationException){throw cancel}
              catch(e:Exception){status=e.message?.takeIf {it.any {c->c.code in 0x4e00..0x9fff}} ?: "无法读取文件，请选择 GPX 文件。"}
            finally {working=false}
        }
    }
    val export=rememberCourseExporter {checkNotNull(details)}
    val routesState=androidx.compose.foundation.lazy.rememberLazyListState()
    val segmentsState=androidx.compose.foundation.lazy.rememberLazyListState()
    val back:()->Unit={if(detailId!=null) {detailId=null;details=null;status=null} else onBack()}
    val source=editingSource
    BackHandler(enabled=!drawing && source==null && !mapsPage,onBack=back)
    if(drawing) {
        CourseDrawingScreen(forSegment=segmentPage,library=guidance.library,segments=manager,onBack={drawing=false},onSaved={ isSegment, saved ->
            segmentPage = isSegment
            drawing = false
            detailId = saved.id
            revision++
            Toast.makeText(context, if (isSegment) "赛段已保存" else "路书已保存", Toast.LENGTH_SHORT).show()
        })
    } else if(source!=null) {
        val closeEdit:()->Unit={editingSource=null;importedEdit=null;revision++}
        val edit=if(source=="course") details else importedEdit
        if(edit!=null) SegmentEditor(edit,manager,closeEdit)
        else {
            // Only the source is saved into instance state. Reload large GPX tracks after recreation.
            LaunchedEffect(source,detailId) {
                if(source=="course") {
                    if(detailId==null)closeEdit()
                } else try { importedEdit=withContext(Dispatchers.IO){readCourseFile(context,Uri.parse(source))} }
                catch(e:CancellationException){ throw e }
                catch(_:Exception){status="无法读取原文件，请重新选择 GPX。";closeEdit()}
            }
            BackHandler(onBack=closeEdit)
            SettingsFrame("截取赛段",closeEdit) { Page {Label("正在读取轨迹…")} }
        }
    } else if(mapsPage) {
        val closeMaps:()->Unit={mapsPage=false}
        if(details!=null) OfflineMapsScreen(onBack=closeMaps,course=details,courseId=detailId)
        else {
            BackHandler(onBack=closeMaps)
            SettingsFrame("沿途离线地图",closeMaps) { Page {Label("正在读取路线…")} }
        }
    } else if(detailId==null) {
        SettingsFrame("路线库",back,action={
            Box {
                TextButton(enabled=!working,onClick={createMenu=true}) {
                    RoadSymbol(RoadIcon.Plus,rc.green,Modifier.size(17.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if(working)"导入中…" else "新建")
                }
                DropdownMenu(expanded=createMenu,onDismissRequest={createMenu=false}) {
                    DropdownMenuItem(text={Text("在地图上绘制")},leadingIcon={RoadSymbol(RoadIcon.Route)},onClick={createMenu=false;drawing=true})
                    DropdownMenuItem(text={Text("从 GPX 导入")},leadingIcon={RoadSymbol(RoadIcon.Download)},onClick={
                        createMenu=false
                        importingSegment=segmentPage
                        import.launch(arrayOf("*/*"))
                    })
                }
            }
        }) {
            Column(Modifier.fillMaxSize().padding(horizontal=16.dp)) {
                RoadSectionTabs(listOf("路书", "赛段"), if (segmentPage) 1 else 0, Modifier.padding(bottom=10.dp)) {
                    segmentPage = it == 1
                    status = null
                }
                val rows = entries
                val search = if (segmentPage) segmentSearch else routeSearch
                val category = if (segmentPage) segmentCategory else routeCategory
                val listState = if (segmentPage) segmentsState else routesState
                val categories = remember(rows) { rows.orEmpty().map { it.category }.distinct().sorted() }
                val activeCategory = category.value?.takeIf { it in categories }
                val visible = remember(rows, search.value, activeCategory) {
                    filterLibraryEntries(rows.orEmpty(), search.value, activeCategory)
                }
                fun resetScroll() { scope.launch { listState.scrollToItem(0) } }
                SettingsFilteredList(state = listState, contentPadding = PaddingValues(bottom = 16.dp), filters = {
                    if (!rows.isNullOrEmpty()) LibraryFilters(search.value, activeCategory, categories, segmentPage,
                        onSearch = { search.value = it; resetScroll() },
                        onCategory = { category.value = it; resetScroll() })
                }) {
                    status?.let { item { Label(it, color = rc.warning) } }
                    if (riding && !segmentPage && selected != null) item("guidance") {
                        Row(Modifier.fillMaxWidth().padding(start = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Caption("正在导航", 12, rc.muted)
                                Text(selected?.entry?.name.orEmpty(), color = rc.ink, fontWeight = FontWeight.SemiBold)
                            }
                            TextButton(onClick = { guidance.clear(); onBack() }) { Text("结束导航") }
                        }
                    }
                    if (rows == null) item { Label("正在读取…") }
                    else if (rows.isEmpty()) item {
                        Panel {
                            Section(if (segmentPage) "暂无赛段" else "暂无路书")
                            Label(if (segmentPage) "点「新建」绘制或导入赛段，也可从骑行记录截取。" else "点「新建」绘制或导入路书，也可保存骑行轨迹。")
                        }
                    } else if (visible.isEmpty()) item { Label("没有符合条件的路线。", Modifier.padding(16.dp)) }
                    items(visible, key = { it.id }, contentType = { "entry" }) { row ->
                        val record = if (segmentPage) {
                            val scores by produceState<List<SegmentResult>?>(null, row.id, resultsRevision) {
                                value = withContext(Dispatchers.IO) { Engine.get(context).store.resultsForSegment(row.id) }
                            }
                            scores?.let(::segmentRecordSummary)
                        } else null
                        val distance=if(row.legacyGeometry) produceState<Double?>(null,library,row.id,mapRevision) {
                            value=legacyReads.withLock { withContext(Dispatchers.IO) {
                                try {library.displayDistance(context,row,segmentPage)} catch(_:java.io.IOException){null}
                            } }
                        }.value else row.distanceM
                        val summary = listOfNotNull(distance?.let(::courseDistanceLabel) ?: "— km", row.category.ifEmpty { null },
                            record, "本次目标".takeIf { segmentPage && target == row.id },
                            "本次路书".takeIf { !segmentPage && selected?.entry?.id == row.id }).joinToString(" · ")
                        LibraryEntryRow(row, summary, segmentPage, canRemove = !riding || segmentPage && target != row.id ||
                            !segmentPage && selected?.entry?.id != row.id,
                            stamp={LibraryStamp(library,row.id,segmentPage,stamps,Modifier.size(62.dp,54.dp))},
                            open = { status = null; details = null; detailId = row.id },
                            edit = { editId = row.id }, remove = { removeId = row.id })
                    }
                }
                rows?.firstOrNull { it.id == editId }?.let { editing ->
                    EditLibraryEntry(editing, segmentPage, categories, dismiss = { editId = null }) { name, group ->
                        if (segmentPage) manager.updateDetails(editing.id, name, group)
                        else guidance.updateDetails(editing.id, name, group)
                        revision++
                        editId = null
                    }
                }
                rows?.firstOrNull { it.id == removeId }?.let { doomed ->
                    val kind = if (segmentPage) "赛段" else "路书"
                    RoadConfirmation("移除${kind}？",
                        if (segmentPage) "「${doomed.name}」将停止自动计时，历史成绩会保留。" else "从路线库移除「${doomed.name}」。",
                        "移除", destructive = true, onDismiss = { removeId = null }) {
                        removeId = null
                        scope.launch {
                            try {
                                if (!withContext(Dispatchers.IO) { library.remove(doomed.id) }) {
                                    status = "移除失败，请重试。"
                                    return@launch
                                }
                                if (segmentPage) {
                                    if (manager.pendingChallenge == doomed.id) manager.pendingChallenge = null
                                    manager.refresh()
                                } else if (guidance.selected.value?.entry?.id == doomed.id) guidance.clear()
                                revision++
                            } catch (cancel: CancellationException) { throw cancel }
                              catch (_: java.io.IOException) { status = "移除失败，请重试。" }
                        }
                    }
                }
            }
        }
    } else key("library-detail",segmentPage,detailId) {
        val store=Engine.get(context).store
        var scoresError by remember(detailId){mutableStateOf(false)}
        var readAttempt by remember(detailId){mutableIntStateOf(0)}
        val scores=produceState<List<CoursePass>?>(null,entry,resultsRevision,readAttempt){
            if(segmentPage && entry!=null){
                scoresError=false
                try {value=withContext(Dispatchers.IO){ store.coursePasses(entry) }}
                catch(_:android.database.SQLException){scoresError=true}
            }
        }.value
        val chosenPass=scores?.firstOrNull {it.ride==passRide && it.result.start==passStart}
        val closePass:()->Unit={passStart=null;passRide=null}
        if(passStart!=null){
            if(chosenPass!=null)CoursePassReport(store,chosenPass,closePass)
            else {BackHandler(onBack=closePass);Column {SettingsHeader("赛段成绩",closePass);Page {Label(if(scoresError)"无法读取成绩。" else if(scores==null)"正在读取成绩…" else "找不到这一趟记录。")}}}
        } else {
            val route=details.takeUnless {segmentPage}
            val terrain=rememberTerrainInspection(route,detailId)
            val profile=cachedProfile(route,terrain)
            Column(Modifier.fillMaxSize()) {
                SettingsHeader(entry?.name ?: if(segmentPage) "赛段预览" else "路书预览",back)
                val course=details
                val row=entry
                if(course==null || row==null) Box(Modifier.padding(18.dp)){Label("正在读取路线…")} else {
                    val short=androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp<480
                    LazyColumn(Modifier.weight(1f).fillMaxWidth(),state=detailList,contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                        item {
                            Surface(shape=RoadShape.card,color=rc.surface) {
                                Column {
                                    MapSurface("full",course.segments,Modifier.fillMaxWidth().height(if(short)132.dp else 230.dp),
                                        terrainClimbs=profile?.climbs.orEmpty(),selectedClimb=selectedClimb)
                                    Row(Modifier.fillMaxWidth().padding(14.dp),verticalAlignment=Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text(courseDistanceLabel(course.distanceM),fontSize=22.sp,color=rc.ink,fontWeight=FontWeight.Bold)
                                            if(segmentPage) {
                                                Label("按图中方向通过起点和终点")
                                            } else Label(when {
                                                selectedHere && riding -> courseStatusText(progress)
                                                course.segments.size>1 -> "${course.segments.size} 段路线 · 断点保留"
                                                course.cues.isNotEmpty() -> "${course.cues.size} 个路书提示"
                                                else -> "沿线引导"
                                            })
                                        }
                                        CourseFileMenu(row.name, export) { course }
                                    }
                                    if(!segmentPage) CourseTerrainPreview(course,embedded=false,profile=profile,selected=selectedClimb,select={
                                        selectedClimb=it;scope.launch{detailList.animateScrollToItem(0)}
                                    })
                                }
                            }
                        }
                        if(segmentPage) {
                            scores?.takeIf {it.any {pass->pass.result.eligible}}?.let { item { CourseScoreSummary(it) } }
                            item {Section("历次成绩")}
                            if(scoresError)item{TextButton(onClick={readAttempt++}){Text("成绩读取失败，重试")}}
                            else if(scores.isNullOrEmpty())item {Label(if(scores==null)"正在读取成绩…" else "还没有这段路的骑行成绩。顺向通过起点和终点后自动计时。")}
                            else {
                                val best=scores.filter {it.result.eligible}.minOfOrNull {it.result.end-it.result.start}
                                items(scores,key={"pass/"+it.ride+"/"+it.result.start}) { pass->
                                    CourseScoreRow(pass,best){passRide=pass.ride;passStart=pass.result.start}
                                }
                            }
                        } else item {Surface(shape=RoadShape.card,color=rc.surface) {Column {
                            val roads=rememberRouteRoadInspection(course)
                            SettingLink("沿途离线地图","道路 · ${roads?.label ?: "正在检查"}　高程 · ${terrain.label}",
                                {mapsPage=true},RoadIcon.Layers)
                            HorizontalDivider(Modifier.padding(horizontal=16.dp),color=rc.line)
                            SettingLink("截取赛段","在地图上选择起点和终点",{editingSource="course"},RoadIcon.Flag)
                            val start=course.segments.first().first()
                            val end=course.segments.last().last()
                            val rejoin=progress.rejoinPoint.takeIf { riding && selectedHere && progress.state==CourseState.OFF_ROUTE }
                            val dest=rejoin ?: if(riding)end else start
                            if(remember(context){amapCyclingIntent(start,"起点").resolveActivity(context.packageManager)!=null}) {
                                HorizontalDivider(Modifier.padding(horizontal=16.dp),color=rc.line)
                                SettingLink(if(rejoin!=null)"返回路线" else if(riding)"导航到终点" else "导航到起点","使用高德地图规划骑行路线",{try {
                                    context.startActivity(amapCyclingIntent(dest,if(rejoin!=null)"路书接回点" else if(riding)"路书终点" else "路书起点"))
                                    guidance.externalGuidance=riding
                                }
                                    catch(_:ActivityNotFoundException){status="高德地图暂时无法打开。"}},RoadIcon.Location)
                            }
                        }}}
                        status?.let {item {Label(it,color=rc.warning)}}
                    }
                    if(!segmentPage || !riding) Surface(color=rc.surface) {
                        val activeChoice=if(segmentPage) target==row.id else selectedHere
                        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (activeChoice) OutlinedButton(onClick = {
                                if(segmentPage) manager.pendingChallenge=null else guidance.clear()
                                if(pickingForRide) onBack()
                            }, shape = RoadShape.control, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text(if(segmentPage) "取消目标赛段" else if(riding) "结束导航" else "取消路书")
                            }
                            Button(onClick = {
                                if(activeChoice) {
                                    if(pickingForRide) onBack() else onPrepareRide()
                                } else if(segmentPage) {
                                    manager.pendingChallenge=row.id
                                    if(pickingForRide) onBack()
                                } else scope.launch {
                                    working = true
                                    try {
                                        guidance.select(row, course)
                                        if (pickingForRide && detailId == row.id && guidance.selected.value?.entry?.id == row.id) onBack()
                                    } catch (cancel: CancellationException) { throw cancel }
                                      catch (_: Exception) { status = "暂时无法开始这份路书，请重新导入。" }
                                    finally { working = false }
                                }
                            }, enabled = !working, modifier = Modifier.weight(1f).heightIn(min = 48.dp), shape = RoadShape.control) {
                                Text(when {
                                    working -> "正在准备路线…"
                                    activeChoice && riding -> "返回骑行"
                                    activeChoice && pickingForRide -> "返回骑行准备"
                                    activeChoice -> "前往骑行准备"
                                    segmentPage -> "设为目标赛段"
                                    riding -> "按此路书导航"
                                    else -> "选为本次路书"
                                })
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun segmentRecordSummary(results:List<SegmentResult>):String {
    val complete=results.filter {it.eligible}
    val best=complete.minOfOrNull {it.end-it.start} ?: return if(results.isEmpty())"暂无成绩" else "暂无完整成绩"
    return "已骑 ${complete.size} 趟 · 最佳用时 "+clockText(best/1000)
}

internal val CourseTurn.icon: RoadIcon get() = when (this) {
    CourseTurn.STRAIGHT -> RoadIcon.Straight
    CourseTurn.SHARP_LEFT -> RoadIcon.SharpLeft
    CourseTurn.SHARP_RIGHT -> RoadIcon.SharpRight
    CourseTurn.LEFT -> RoadIcon.TurnLeft
    CourseTurn.RIGHT -> RoadIcon.TurnRight
    CourseTurn.LEFT_BEND -> RoadIcon.BendLeft
    CourseTurn.RIGHT_BEND -> RoadIcon.BendRight
    CourseTurn.UTURN -> RoadIcon.UTurn
    CourseTurn.FORK_LEFT -> RoadIcon.ForkLeft
    CourseTurn.FORK_RIGHT -> RoadIcon.ForkRight
    CourseTurn.ROUNDABOUT -> RoadIcon.Roundabout
    CourseTurn.EXIT_ROUNDABOUT -> RoadIcon.LeaveRoundabout
}

internal data class TurnHint(val prompt: TurnPrompt, val meters: Int)

private data class RidingNotice(val turn:TurnHint?=null,val segment:SegmentNotice?=null,
                               val deviation:DeviationPhase?=null,val deviationMeters:Double?=null)

@Composable internal fun RideNoticeOverlay(turn:TurnHint?,segment:SegmentNotice?,wide:Boolean,locked:Boolean,
                                         dismiss:()->Unit,modifier:Modifier=Modifier,
                                         deviation:DeviationPhase?=null,deviationMeters:Double?=null,openMap:(()->Unit)?=null) {
    val target=when {
        deviation==DeviationPhase.OFF_ROUTE || deviation==DeviationPhase.CONFIRMING -> RidingNotice(deviation=deviation,deviationMeters=deviationMeters?.takeIf { it.isFinite() && it>=0 })
        turn!=null -> RidingNotice(turn=turn)
        deviation==DeviationPhase.REJOINED -> RidingNotice(deviation=deviation)
        segment!=null -> RidingNotice(segment=segment)
        else -> null
    }
    AnimatedContent(targetState=target,contentKey={if(it?.deviation==DeviationPhase.CONFIRMING) DeviationPhase.OFF_ROUTE else it?.deviation ?: it?.turn?.prompt ?: it?.segment?.serial},
        modifier=modifier.padding(horizontal=8.dp,vertical=6.dp).widthIn(max=440.dp).fillMaxWidth(),
        contentAlignment=Alignment.TopCenter,label="骑行提示",
        transitionSpec={
            val distance=if(initialState==null)6 else 16
            val enter=slideInVertically(tween(RoadMotion.settle,easing=LinearOutSlowInEasing)){-it/distance}+
                fadeIn(tween(RoadMotion.page))
            val exit=slideOutVertically(tween(RoadMotion.feedback,easing=FastOutLinearInEasing)){-it/16}+
                fadeOut(tween(RoadMotion.exit))
            (enter togetherWith exit).using(SizeTransform(clip=false){_,_->tween(RoadMotion.settle)})
        }) { notice ->
        if(notice!=null) {
            val hint=notice.turn
            val event=notice.segment
            val isTurn=hint!=null
            val last=hint?.prompt?.stage==TurnStage.IMMINENT
            val phase=notice.deviation
            val confirming=phase==DeviationPhase.CONFIRMING
            val off=phase==DeviationPhase.OFF_ROUTE || confirming
            val tile=when {off -> fieldOrange; isTurn || phase!=null -> Color(0xFF2C503D); else -> rc.tint}
            val tileInk=when {off -> onFieldOrange; isTurn || phase!=null -> Color(0xFFF4F6E9); else -> rc.green}
            val action=when {
                locked || notice!=target -> Modifier
                phase==null -> Modifier.clickable(role=Role.Button,onClickLabel="收起提示",onClick=dismiss)
                off && openMap!=null -> Modifier.clickable(role=Role.Button,onClickLabel="查看骑行地图",onClick=openMap)
                else -> Modifier
            }
            Surface(Modifier.fillMaxWidth(),shape=RoadShape.inset,shadowElevation=3.dp,
                color=rc.surface,border=androidx.compose.foundation.BorderStroke(1.dp,rc.line)) {
                Row(Modifier.fillMaxWidth().then(action)
                    .padding(8.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(14.dp)) {
                    val icon=hint?.prompt?.turn?.icon ?: when {
                        off -> RoadIcon.OffRoute
                        phase==DeviationPhase.REJOINED || event?.event==SegmentEvent.FINISH -> RoadIcon.Check
                        event?.event==SegmentEvent.INTERRUPTED -> RoadIcon.Stop
                        else -> RoadIcon.Flag
                    }
                    val size=if(!isTurn && phase==null) 54.dp else if(wide) 70.dp else 92.dp
                    Box(Modifier.size(size).background(tile,RoadShape.control),contentAlignment=Alignment.Center) {
                        RoadSymbol(icon,tileInk,Modifier.size(size*(if(isTurn) .81f else .55f)))
                    }
                    Column(Modifier.weight(1f).padding(end=6.dp),verticalArrangement=Arrangement.spacedBy(2.dp)) {
                        if(phase!=null) {
                            Text(when {
                                confirming -> "正在确认路线"
                                off -> "已偏离路线"
                                else -> "已回到路线"
                            },
                                Modifier.semantics { liveRegion=LiveRegionMode.Polite },
                                color=rc.ink,fontSize=if(wide)24.sp else 28.sp,lineHeight=32.sp,
                                fontWeight=FontWeight.Bold)
                            val detail=if(confirming) "已接近路书，继续沿线骑行" else if(off) notice.deviationMeters?.let {
                                if(it<1000) "距路线 ${(kotlin.math.round(it/5).toInt()*5)} 米" else "距路线 ${decimal(it/1000,1)} 公里"
                            } ?: "请返回原路线" else "继续沿路书骑行"
                            Text(detail,color=if(off)rc.warning else rc.green,fontSize=16.sp,lineHeight=21.sp,fontWeight=FontWeight.Medium)
                        } else if(hint!=null) {
                            if(last) Caption("现在",15,rc.green,bold=true)
                            else Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)){
                                Numeral(hint.meters.toString(),if(wide) 41f else 50f,rc.ink)
                                Caption("米后",17,rc.muted)
                            }
                            Text(hint.prompt.label,color=rc.ink,fontSize=if(last) 34.sp else 24.sp,lineHeight=36.sp,
                                fontWeight=FontWeight.Bold,maxLines=2,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            hint.prompt.detail?.let { detail ->
                                Text(detail,color=rc.muted,fontSize=15.sp,lineHeight=19.sp,maxLines=1,
                                    overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            }
                        } else if(event!=null) {
                            val n=event.members.size
                            val summary=when(event.event) {
                                SegmentEvent.START -> if(n>1) "${n} 个赛段开始计时" else "赛段开始计时"
                                SegmentEvent.FINISH -> if(n>1) "${n} 个赛段完成" else "赛段完成 · "+clockText(event.timeSec)
                                SegmentEvent.INTERRUPTED -> if(n>1) "${n} 个赛段计时中断" else "赛段计时中断"
                            }
                            Caption(summary,15,rc.green,bold=true)
                            Caption(event.name,22,rc.ink,bold=true)
                        }
                    }
                }
            }
        }
    }
}

@Composable internal fun CourseBanner(guidance:RideCourse,rideState:String,locked:Boolean,onMap:Boolean,open:()->Unit) {
    val active by guidance.selected.collectAsState()
    if(active==null)return
    val progress by guidance.progress.collectAsState()
    val cueName=progress.nextCueName
    val maneuver=progress.maneuver
    val meters=progress.nextCueM?.let { if(it>30) (it/10).roundToInt()*10 else it.roundToInt() }
    val text=when {
        rideState!="recording" -> "导航已暂停"
        progress.state==CourseState.WAITING -> "等待可靠定位"
        meters!=null && cueName!=null -> if(onMap) "${meters} 米 · ${maneuver?.spoken ?: cueName}"
            else "${meters} 米"+(if(maneuver!=null) "" else " · "+cueName)
        else -> courseStatusText(progress)
    }
    val color=if (progress.state == CourseState.OFF_ROUTE && rideState == "recording") rc.warning else rc.green
    val icon=when {
        rideState!="recording" -> RoadIcon.Pause
        progress.state==CourseState.ARRIVED -> RoadIcon.Flag
        !progress.hasTurnGuidance -> RoadIcon.Location
        maneuver!=null -> maneuver.turn.icon
        else -> RoadIcon.Route
    }
    Surface(shape=RoadShape.control,color=color.copy(alpha=.09f)) {
        Row((if(onMap) Modifier.fillMaxWidth() else Modifier.widthIn(max=160.dp)).clickable(enabled=!locked,role=Role.Button,onClickLabel=if(onMap)"打开路书导航" else "查看骑行地图",onClick=open)
            .heightIn(min=48.dp).padding(horizontal=12.dp,vertical=5.dp),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            RoadSymbol(icon,color,Modifier.size(24.dp))
            Text(text,Modifier.weight(1f,fill=onMap),fontSize=if(meters!=null) 21.sp else 15.sp,fontWeight=FontWeight.SemiBold,color=rc.ink,maxLines=2,
                overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            if(onMap && meters==null && rideState=="recording" && progress.state==CourseState.ON_ROUTE) progress.remainingM?.let {Label("剩 "+courseDistanceLabel(it))}
            if(onMap && !locked)RoadSymbol(RoadIcon.ChevronRight,rc.muted,Modifier.size(16.dp))
        }
    }
}
