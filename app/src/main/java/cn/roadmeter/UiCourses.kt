package cn.roadmeter

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
    if(meters<999.5) "${meters.roundToInt().coerceAtLeast(0)} m" else decimal(meters/1000,1)+" km"

// A near-zero lateral offset does not establish that the rider is travelling the right way.
internal fun needsDirectionCheck(meters:Double?) = meters!=null && meters in 0.0..5.0

internal fun courseStatusText(progress:CourseProgress) = when(progress.state) {
    CourseState.WAITING -> "等待可靠定位"
    CourseState.JOINING -> "等待接入路书"
    CourseState.OFF_ROUTE -> if(progress.rejoinApproach && progress.maneuver!=null && progress.nextCueM!=null)
        courseDistanceLabel(progress.nextCueM)+" 后 · "+progress.maneuver.spoken
        else if(progress.confirmingRejoin) "正在确认路线"
        else if(needsDirectionCheck(progress.offRouteM)) "请核对方向" else "已偏离路书"
    CourseState.ARRIVED -> "已到达终点"
    CourseState.ON_ROUTE -> if(progress.matchPending) "正在确认路线" else progress.nextCueName?.let {name->
        progress.nextCueM?.let { courseDistanceLabel(it)+" 后 · "+name }
    } ?: "沿路书骑行"
}

@Composable private fun ScoreLookupHint(loading: Boolean, failed: Boolean, retry: () -> Unit) {
    if (failed) {
        TextButton(onClick = retry, modifier = Modifier.padding(horizontal = 6.dp)) {
            Text("成绩读取失败，重试")
        }
    } else if (loading) {
        var visible by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { delay(450); visible = true }
        if (visible) Label("正在核对成绩…", Modifier.padding(start = 14.dp, bottom = 10.dp))
    }
}

@Composable internal fun CoursesScreen(guidance:RideCourse,riding:Boolean,pickingForRide:Boolean,
                                      onBack:()->Unit,onPrepareRide:()->Unit) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    val manager=guidance.segments
    var segmentPage by rememberSaveable {
        mutableStateOf(pickingForRide && !riding && guidance.selected.value == null && manager.pendingChallenge != null)
    }
    val library=if(segmentPage)manager.library else guidance.library
    val routeStamps=remember(guidance.library) { CourseStampCache() }
    val segmentStamps=remember(manager.library) { CourseStampCache() }
    val stamps=if(segmentPage) segmentStamps else routeStamps
    val selected by guidance.selected.collectAsState()
    val progress by guidance.progress.collectAsState()
    val pendingChallenge by manager.selectedChallenge.collectAsState()
    val selection = CourseSelection(riding, selected?.entry?.id, pendingChallenge, manager.activeChallenge)
    val target = selection.target
    val resultsRevision by manager.resultsRevision.collectAsState()
    var detailId by rememberSaveable {mutableStateOf<String?>(null)}
    var scoreId by rememberSaveable {mutableStateOf<String?>(null)}
    var entries by remember(library) {mutableStateOf<List<CourseEntry>?>(null)}
    var readFailed by remember(library) {mutableStateOf(false)}
    val categories = remember(entries) { entries.orEmpty().map { it.category }.distinct().sorted() }
    var details by remember(library,detailId) {mutableStateOf<BikeCourse?>(null)}
    var revision by remember {mutableIntStateOf(0)}
    var scoreRetry by remember(library) { mutableIntStateOf(0) }
    var reading by remember(library,revision) {mutableStateOf(true)}
    var status by remember {mutableStateOf<String?>(null)}
    var working by remember {mutableStateOf(false)}
    var editId by rememberSaveable { mutableStateOf<String?>(null) }
    var reverseId by rememberSaveable { mutableStateOf<String?>(null) }
    var removeId by rememberSaveable { mutableStateOf<String?>(null) }
    val routeSearch = rememberSaveable { mutableStateOf("") }
    val segmentSearch = rememberSaveable { mutableStateOf("") }
    val routeCategory = rememberSaveable { mutableStateOf<String?>(null) }
    val segmentCategory = rememberSaveable { mutableStateOf<String?>(null) }
    val entry=entries?.firstOrNull {it.id==detailId}
    val routesToCheck = when {
        segmentPage -> emptyList()
        pickingForRide || detailId != null -> listOfNotNull(entry)
        else -> entries.orEmpty()
    }
    val completed = rememberCompletedRoutes(guidance, Engine.get(context).store, routesToCheck, revision + scoreRetry)
    val selectedHere=!segmentPage && detailId!=null && selected?.entry?.id==detailId
    val mapRevision by OfflineMaps.get(context).catalogRevision.collectAsState()
    val legacyReads=remember(library){Mutex()}
    LaunchedEffect(library,revision) {
        readFailed=false
        try {
            val result=withContext(Dispatchers.IO) {library.listing()}
            entries=result.entries
            readFailed=result.incomplete
        }
        catch(_:java.io.IOException){readFailed=true}
        catch(_:SecurityException){readFailed=true}
        finally {reading=false}
    }
    LaunchedEffect(library,detailId,mapRevision) {
        val id=detailId ?: return@LaunchedEffect
        details=try {withContext(Dispatchers.IO) {
            library.loadForNavigation(context,id,segmentPage)
        }} catch(_:java.io.IOException){null}
           catch(_:SecurityException){null}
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
    val chooseFile:()->Unit={
        createMenu=false
        importingSegment=segmentPage
        launchGpxPicker(context) { import.launch(arrayOf("*/*")) }
    }
    val export=rememberCourseExporter {
        // The file picker can outlive the activity. Detail loading may still be in flight
        // when its result arrives, so resolve the restored ID before opening the output.
        details ?: checkNotNull(detailId?.let { library.loadForNavigation(context, it, segmentPage) })
    }
    val routesState=androidx.compose.foundation.lazy.rememberLazyListState()
    val segmentsState=androidx.compose.foundation.lazy.rememberLazyListState()
    val back:()->Unit={if(detailId!=null) {detailId=null;details=null;status=null} else onBack()}
    val source=editingSource
    BackHandler(enabled=!drawing && source==null && !mapsPage,onBack=back)
    if (!segmentPage) entries?.firstOrNull { it.id == reverseId }?.let { original ->
        EditLibraryEntry(original, false, categories, reverseCopy = true, dismiss = { reverseId = null }) { name, group ->
            val saved = withContext(Dispatchers.IO) {
                val route = library.loadForNavigation(context, original.id) ?: throw java.io.IOException("找不到原路书。")
                library.saveReversed(original, route, name, group)
            }
            reverseId = null
            status = null
            detailId = saved.id
            revision++
            Toast.makeText(context, "反向路书已保存", Toast.LENGTH_SHORT).show()
        }
    }
    entries?.firstOrNull { it.id == editId }?.let { editing ->
        EditLibraryEntry(editing, segmentPage, categories, dismiss = { editId = null }) { name, group ->
            val updated = if (segmentPage) manager.updateDetails(editing.id, name, group)
                else guidance.updateDetails(editing.id, name, group)
            // Keep the open preview and GPX export in sync without reselecting navigation.
            if (detailId == updated.id && details?.name != updated.name) details = details?.copy(name=updated.name)
            revision++
            editId = null
        }
    }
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
        if(edit!=null) SegmentEditor(edit,manager,closeEdit,forSegment=source!="course") { isSegment, saved ->
            closeEdit()
            segmentPage = isSegment
            detailId = saved.id
        }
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
            SettingsFrame("截取路线",closeEdit) { Page {Label("正在读取轨迹…")} }
        }
    } else if(mapsPage) {
        val closeMaps:()->Unit={mapsPage=false}
        if(details!=null) OfflineMapsScreen(onBack=closeMaps,course=details,courseId=detailId)
        else {
            BackHandler(onBack=closeMaps)
            SettingsFrame("沿途离线地图",closeMaps) { Page {Label("正在读取路线…")} }
        }
    } else if(scoreId!=null) {
        val closeScores = { scoreId = null }
        val scoreEntry = entries?.firstOrNull { it.id == scoreId }
        if (scoreEntry != null) CourseScorePage(scoreEntry, segmentPage, closeScores)
        else {
            BackHandler(onBack = closeScores)
            SettingsFrame("历次成绩", closeScores) {
                if (reading) Page { Label("正在读取路线…") }
                else LibraryReadRetry { revision++ }
            }
        }
    } else if(detailId==null) {
        SettingsFrame("路线库",back,action={
            if (!entries.isNullOrEmpty() || working) Box {
                TextButton(enabled=!working,onClick={createMenu=true}) {
                    RoadSymbol(RoadIcon.Plus,rc.green,Modifier.size(17.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if(working)"导入中…" else "新建")
                }
                DropdownMenu(expanded=createMenu,onDismissRequest={createMenu=false}) {
                    DropdownMenuItem(text={Text("在地图上绘制")},leadingIcon={RoadSymbol(RoadIcon.Route)},onClick={createMenu=false;drawing=true})
                    DropdownMenuItem(text={Text("从 GPX 导入")},leadingIcon={RoadSymbol(RoadIcon.Download)},onClick=chooseFile)
                }
            }
        }) {
            Column(Modifier.fillMaxSize().padding(horizontal=16.dp)) {
                RoadSectionTabs(listOf("路书", "赛段"), if (segmentPage) 1 else 0) {
                    if (!working) {
                        segmentPage = it == 1
                        status = null
                    }
                }
                val rows = entries
                val search = if (segmentPage) segmentSearch else routeSearch
                val category = if (segmentPage) segmentCategory else routeCategory
                val listState = if (segmentPage) segmentsState else routesState
                val activeCategory = category.value?.takeIf { it in categories }
                LaunchedEffect(rows, category.value) {
                    if(rows!=null && category.value!=null && activeCategory==null)category.value=null
                }
                val chosenId = if (segmentPage) target else selected?.entry?.id
                val visible = remember(rows, search.value, activeCategory, chosenId) {
                    filterLibraryEntries(rows.orEmpty(), search.value, activeCategory, chosenId)
                }
                fun resetScroll() { scope.launch { listState.scrollToItem(0) } }
                val focus=androidx.compose.ui.platform.LocalFocusManager.current
                val scores = if (segmentPage) rememberSegmentScores(Engine.get(context).store, resultsRevision, scoreRetry).value else null
                SettingsFilteredList(state = listState, contentPadding = PaddingValues(bottom = 16.dp), filters = {
                    if (!rows.isNullOrEmpty()) LibraryFilters(search.value, activeCategory, categories, segmentPage,
                        onSearch = { search.value = it; resetScroll() },
                        onCategory = { category.value = it; resetScroll() })
                    if (visible.isNotEmpty()) ScoreLookupHint(
                        loading = if (segmentPage) scores == null else completed.loading,
                        failed = if (segmentPage) scores?.isFailure == true else completed.failed
                    ) { scoreRetry++ }
                }) {
                    status?.let { item { Label(it, color = rc.warning) } }
                    val fromHistory = pickingForRide && selected?.recorded != null
                    if ((riding || fromHistory) && !segmentPage && selected != null) item("guidance") {
                        Row(Modifier.fillMaxWidth().padding(start = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Caption(if (riding) "正在导航" else "本次路线 · 来自历史", 12, rc.muted)
                                Text(selected?.entry?.name.orEmpty(), color = rc.ink, fontWeight = FontWeight.SemiBold)
                            }
                            TextButton(onClick = { guidance.clear(); onBack() }) {
                                Text(if (riding) "结束导航" else "取消选择")
                            }
                        }
                    }
                    if (readFailed) item { LibraryReadRetry(partial=!rows.isNullOrEmpty()) { revision++ } }
                    if (rows == null || (rows.isEmpty() && readFailed)) {
                        if(!readFailed) item { Label("正在读取…") }
                    }
                    else if (rows.isEmpty()) item {
                        Panel {
                            Section(if (segmentPage) "暂无赛段" else if (fromHistory) "暂无已保存的路书" else "暂无路书")
                            Label(if (segmentPage) "从骑行记录中截取一段路，比较每次用时。" else "画一条新路线，也可以将骑行记录存为路书。")
                            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                                Button(onClick={drawing=true},enabled=!working,shape=RoadShape.control,
                                    modifier=Modifier.weight(1f).heightIn(min=48.dp),contentPadding=PaddingValues(8.dp)) {
                                    RoadSymbol(RoadIcon.Route,LocalContentColor.current,Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("地图绘制")
                                }
                                OutlinedButton(onClick=chooseFile,enabled=!working,shape=RoadShape.control,
                                    modifier=Modifier.weight(1f).heightIn(min=48.dp),contentPadding=PaddingValues(8.dp)) {
                                    RoadSymbol(RoadIcon.Download,LocalContentColor.current,Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("导入 GPX")
                                }
                            }
                        }
                    } else if (visible.isEmpty()) item {
                        Column(Modifier.fillMaxWidth().padding(vertical=24.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                            Label(if(segmentPage)"没有符合条件的赛段" else "没有符合条件的路书")
                            TextButton(onClick={
                                focus.clearFocus()
                                search.value=""
                                category.value=null
                                resetScroll()
                            }) { Text("清除筛选") }
                        }
                    }
                    items(visible, key = { it.id }, contentType = { "entry" }) { row ->
                        val best = scores?.getOrNull()?.get(row.id)
                        val record = best?.let { "完成 ${it.count} 趟 · 最佳 " + scoreTime(it.bestMs) }
                        val hasScores = if (segmentPage) best != null else row.id in completed.ids
                        val distance=if(row.legacyGeometry) produceState<Double?>(null,library,row.id,mapRevision) {
                            value=legacyReads.withLock { withContext(Dispatchers.IO) {
                                try {library.displayDistance(context,row,segmentPage)} catch(_:java.io.IOException){null}
                            } }
                        }.value else row.distanceM
                        val summary = listOfNotNull(distance?.let(::courseDistanceLabel) ?: "— km",
                            row.category.ifEmpty { null },record).joinToString(" · ")
                        val selectedLabel = when {
                            row.id != chosenId -> null
                            segmentPage -> "目标赛段"
                            riding -> "正在导航"
                            else -> "本次路书"
                        }
                        LibraryEntryRow(row, summary, segmentPage, canRemove = selection.canRemove(row.id, segmentPage),
                            selectedLabel=selectedLabel,
                            stamp={LibraryStamp(library,row.id,segmentPage,stamps,Modifier.size(62.dp,54.dp))},
                            open = { focus.clearFocus(); status = null; details = null; detailId = row.id },
                            scores = if (pickingForRide || !hasScores) null else ({ focus.clearFocus(); scoreId = row.id }),
                            edit = { editId = row.id }, remove = { removeId = row.id },
                            reverse = if (segmentPage) null else ({ reverseId = row.id }))
                    }
                }
                rows?.firstOrNull { it.id == removeId }?.let { doomed ->
                    val removingSegment = segmentPage
                    val kind = if (removingSegment) "赛段" else "路书"
                    RoadConfirmation("移除${kind}？",
                        if (segmentPage) "「${doomed.name}」将停止自动计时，历史成绩会保留。" else "从路线库移除「${doomed.name}」。",
                        "移除", destructive = true, onDismiss = { removeId = null }) {
                        removeId = null
                        scope.launch {
                            try {
                                if (!guidance.removeEntry(doomed.id, removingSegment)) {
                                    status = "移除失败，请重试。"
                                    return@launch
                                }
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
        var supplies by rememberSaveable { mutableStateOf(false) }
        val history=rememberCourseHistory(store,entry,null,active=segmentPage,segment=true,revision=resultsRevision)
        val openPass:(CoursePass)->Unit={ passRide=it.ride;passStart=it.result.start }
        val closePass:()->Unit={passStart=null;passRide=null}
        val chosenPass=history.rows?.firstOrNull {it.ride==passRide && it.result.start==passStart}
        if(passStart!=null){
            if(chosenPass!=null)CoursePassReport(store,chosenPass,closePass,route=!segmentPage)
            else {BackHandler(onBack=closePass);Column {SettingsHeader("历次成绩",closePass);Page {Label(if(history.error)"无法读取成绩。" else if(history.rows==null)"正在读取成绩…" else "找不到这一趟记录。")}}}
        } else {
            if(supplies && entry!=null)details?.let { course ->
                val location=if(selectedHere && riding)
                    supplyPosition(course.distanceM,progress,Engine.get(context).live.navigationFixReady){null} else null
                val from=rememberSaveable { location?.meters ?: 0.0 }
                SupplySheet(course,from,location,onMaps={supplies=false;mapsPage=true},guidance=guidance,
                    previewKey=entry.id,previewDuringRide=riding){supplies=false}
            }
            val route=details.takeUnless {segmentPage}
            val terrain=rememberTerrainInspection(route,detailId)
            val profile=cachedProfile(route,terrain)
            SettingsFrame(entry?.name ?: if(segmentPage) "赛段预览" else "路书预览",back,action={
                if(entry!=null && details!=null) {
                    if(segmentPage) TextButton(enabled=!working,onClick={editId=entry.id}) { Text("编辑") }
                    else LibraryActions("路书", entry, edit = { editId = entry.id }, reverse = { reverseId = entry.id })
                }
            }) {
                val course=details
                val row=entry
                if(!reading && row==null && (readFailed || course!=null)) LibraryReadRetry { revision++ }
                else if(course==null || row==null) Box(Modifier.padding(18.dp)){Label("正在读取路线…")}
                else Column(Modifier.fillMaxSize()) {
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
                                        CourseFileMenu(course, export)
                                    }
                                    if(!segmentPage) {
                                        val hasScores = row.id in completed.ids
                                        RouteTools(hasScores,{scoreId=row.id},{supplies=true})
                                        if (!hasScores) ScoreLookupHint(completed.loading, completed.failed) { scoreRetry++ }
                                    }
                                    if(!segmentPage) CourseTerrainPreview(course,embedded=false,profile=profile,selected=selectedClimb,select={
                                        selectedClimb=it;scope.launch{detailList.animateScrollToItem(0)}
                                    })
                                }
                            }
                        }
                        if(segmentPage) {
                            courseScores(store,history.rows,history.error,history.retry,true,openPass)
                        } else item {Surface(shape=RoadShape.card,color=rc.surface) {Column {
                            val roads=rememberRouteRoadInspection(course)
                            SettingLink("沿途离线地图","道路 · ${roads?.label ?: "正在检查"}　高程 · ${terrain.label}",
                                {mapsPage=true},RoadIcon.Layers)
                            HorizontalDivider(Modifier.padding(horizontal=16.dp),color=rc.line)
                            SettingLink("截取路线","另存为路书或赛段",{editingSource="course"},RoadIcon.Flag)
                            HorizontalDivider(Modifier.padding(horizontal=16.dp),color=rc.line)
                            CourseNavigationLink(course, riding, progress.takeIf { selectedHere }) {
                                guidance.externalGuidance = riding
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
                                    activeChoice && pickingForRide -> "保留选择并返回"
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

@Composable internal fun LibraryReadRetry(partial:Boolean=false,retry:()->Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically) {
        Text(if(partial)"部分路线读取失败" else "路线库读取失败",Modifier.weight(1f),color=rc.warning)
        TextButton(onClick=retry) {Text("重试")}
    }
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

private fun SegmentNotice.summary():String {
    val count=members.size
    return when(event) {
        SegmentEvent.START -> if(count>1) "${count} 个赛段开始计时" else "赛段开始计时"
        SegmentEvent.FINISH -> if(count>1) "${count} 个赛段完成" else "赛段完成 · "+clockText(timeSec)
        SegmentEvent.INTERRUPTED -> if(count>1) "${count} 个赛段计时中断" else "赛段计时中断"
    }
}

private fun deviationDistance(meters:Double) =
    if(meters<1000) "${kotlin.math.round(meters/5).toInt()*5} 米" else "${decimal(meters/1000,1)} 公里"

private fun RidingNotice.compactText():String = when {
    deviation==DeviationPhase.CONFIRMING -> "正在确认路线"
    deviation==DeviationPhase.OFF_ROUTE && needsDirectionCheck(deviationMeters) -> "请核对方向"
    deviation==DeviationPhase.OFF_ROUTE -> deviationMeters?.let { "已偏离路线 · ${deviationDistance(it)}" } ?: "已偏离路线"
    deviation==DeviationPhase.REJOINED -> "已回到路线"
    turn!=null -> (if(turn.prompt.stage==TurnStage.IMMINENT) "现在" else "${turn.meters} 米后") + " · " + turn.prompt.label
    segment!=null -> segment.summary() + " · " + segment.name
    else -> ""
}

@Composable internal fun RideNoticeOverlay(turn:TurnHint?,segment:SegmentNotice?,wide:Boolean,locked:Boolean,
                                         dismiss:()->Unit,modifier:Modifier=Modifier,
                                         deviation:DeviationPhase?=null,deviationMeters:Double?=null,openMap:(()->Unit)?=null,
                                         compact:Boolean=false) {
    val target=when {
        deviation==DeviationPhase.OFF_ROUTE || deviation==DeviationPhase.CONFIRMING -> RidingNotice(deviation=deviation,deviationMeters=deviationMeters?.takeIf { it.isFinite() && it>=0 })
        turn!=null -> RidingNotice(turn=turn)
        deviation==DeviationPhase.REJOINED -> RidingNotice(deviation=deviation)
        segment!=null -> RidingNotice(segment=segment)
        else -> null
    }
    AnimatedContent(targetState=target,contentKey={if(it?.deviation==DeviationPhase.CONFIRMING) DeviationPhase.OFF_ROUTE else it?.deviation ?: it?.turn?.prompt ?: it?.segment?.serial},
        modifier=modifier.then(if(compact) Modifier else Modifier.padding(horizontal=8.dp,vertical=6.dp))
            .widthIn(max=440.dp).fillMaxWidth(),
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
            val checkDirection=phase==DeviationPhase.OFF_ROUTE && needsDirectionCheck(notice.deviationMeters)
            val off=phase==DeviationPhase.OFF_ROUTE || confirming
            val tile=when {off -> fieldOrange; isTurn -> rc.accent.copy(alpha=.09f); else -> rc.tint}
            val tileInk=when {off -> onFieldOrange; isTurn -> rc.accent; else -> rc.green}
            val action=when {
                locked || notice!=target -> Modifier
                phase==null -> Modifier.clickable(role=Role.Button,onClickLabel="收起提示",onClick=dismiss)
                off && openMap!=null -> Modifier.clickable(role=Role.Button,onClickLabel="查看骑行地图",onClick=openMap)
                else -> Modifier
            }
            Surface(Modifier.fillMaxWidth(),shape=if(compact) RoadShape.control else RoadShape.inset,shadowElevation=if(compact) 0.dp else 3.dp,
                color=rc.surface,border=androidx.compose.foundation.BorderStroke(1.dp,rc.line)) {
                Row(Modifier.fillMaxWidth().then(action)
                    .padding(if(compact)4.dp else 8.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(if(compact)8.dp else 14.dp)) {
                    val icon=hint?.prompt?.turn?.icon ?: when {
                        off -> RoadIcon.OffRoute
                        phase==DeviationPhase.REJOINED || event?.event==SegmentEvent.FINISH -> RoadIcon.Check
                        event?.event==SegmentEvent.INTERRUPTED -> RoadIcon.Stop
                        else -> RoadIcon.Flag
                    }
                    val size=if(compact) 40.dp else if(!isTurn && phase==null) 54.dp else if(wide) 70.dp else 92.dp
                    Box(Modifier.size(size).background(tile,RoadShape.control),contentAlignment=Alignment.Center) {
                        RoadSymbol(icon,tileInk,Modifier.size(size*(if(isTurn) .81f else .55f)))
                    }
                    if(compact) {
                        Text(notice.compactText(),Modifier.weight(1f).padding(end=4.dp).semantics {liveRegion=LiveRegionMode.Polite},
                            color=if(off) rc.warning else rc.ink,fontWeight=FontWeight.Bold,
                            fontSize=if(event!=null) 16.sp else 19.sp,lineHeight=22.sp,maxLines=2,
                            overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    } else Column(Modifier.weight(1f).padding(end=6.dp),verticalArrangement=Arrangement.spacedBy(2.dp)) {
                        if(phase!=null) {
                            Text(when {
                                confirming -> "正在确认路线"
                                checkDirection -> "请核对方向"
                                off -> "已偏离路线"
                                else -> "已回到路线"
                            },
                                Modifier.semantics { liveRegion=LiveRegionMode.Polite },
                                color=rc.ink,fontSize=if(wide)24.sp else 28.sp,lineHeight=32.sp,
                                fontWeight=FontWeight.Bold)
                            val detail=if(checkDirection) "已接近原路线" else if(confirming) "已接近路书，继续沿线骑行" else if(off) notice.deviationMeters?.let {
                                "距路线 ${deviationDistance(it)}"
                            } ?: "请返回原路线" else "继续沿路书骑行"
                            Text(detail,color=if(off)rc.warning else rc.green,fontSize=16.sp,lineHeight=21.sp,fontWeight=FontWeight.Medium)
                        } else if(hint!=null) {
                            if(last) Caption("现在",15,rc.accent,bold=true)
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
                            Caption(event.summary(),15,rc.green,bold=true)
                            Caption(event.name,22,rc.ink,bold=true)
                        }
                    }
                }
            }
        }
    }
}

@Composable internal fun CourseBanner(guidance:RideCourse,rideState:String,locked:Boolean,open:()->Unit) {
    val active by guidance.selected.collectAsState()
    if(active==null)return
    val progress by guidance.progress.collectAsState()
    val cueName=progress.nextCueName
    val maneuver=progress.maneuver
    val meters=progress.nextCueM?.let { if(it>30) (it/10).roundToInt()*10 else it.roundToInt() }
    val text=when {
        rideState=="autoPaused" -> "自动暂停"
        rideState!="recording" -> "骑行已暂停"
        progress.state==CourseState.WAITING -> "等待可靠定位"
        meters!=null && cueName!=null -> if(maneuver!=null) "$meters 米" else "$meters 米 · $cueName"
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
        Row(Modifier.widthIn(max=160.dp).clickable(enabled=!locked,role=Role.Button,onClickLabel="查看骑行地图",onClick=open)
            .heightIn(min=48.dp).padding(horizontal=12.dp,vertical=5.dp),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            RoadSymbol(icon,color,Modifier.size(24.dp))
            Text(text,Modifier.weight(1f,fill=false),fontSize=if(meters!=null) 21.sp else 15.sp,fontWeight=FontWeight.SemiBold,color=rc.ink,maxLines=2,
                overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }
}
