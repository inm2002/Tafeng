package cn.roadmeter

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class RepeatRideAction(val guidance:RideCourse,val stillHere:()->Boolean,val prepare:()->Unit)

@Composable internal fun HistoryDetail(store: Store, id: Long, ftp: Int, onBack: () -> Unit, onExport: (Ride) -> Unit, onDelete: (Ride) -> Unit,
                                      onChanged:()->Unit={},summary:Ride?=null,repeatRide:RepeatRideAction?=null) {
    var review by remember(id) { mutableStateOf<TrainingReview?>(null) }
    var error by remember(id) { mutableStateOf<String?>(null) }
    var readAttempt by remember(id) { mutableIntStateOf(0) }
    var expectedStart by rememberSaveable(id) { mutableStateOf(summary?.startMs) }
    var remove by rememberSaveable(id) { mutableStateOf(false) }
    var removing by remember(id) { mutableStateOf(false) }
    var deleteError by remember(id) { mutableStateOf<String?>(null) }
    var renaming by rememberSaveable(id) {mutableStateOf(false)}
    var titleInput by rememberSaveable(id) {mutableStateOf("")}
    var savingTitle by remember {mutableStateOf(false)}
    var titleError by remember {mutableStateOf<String?>(null)}
    var batterySamples by remember(id) {mutableStateOf(emptyList<BatterySample>())}
    val scope = rememberCoroutineScope()
    val context=androidx.compose.ui.platform.LocalContext.current.applicationContext
    // A confirmed edit can finish after a rotation. Sync the reference even if this screen has left.
    suspend fun editRide(ride:Ride,removed:Boolean=false,write:()->Boolean):Boolean =
        withContext(Dispatchers.IO + NonCancellable) {
            val saved=write()
            if(saved || removed)withContext(Dispatchers.Main.immediate) {
                repeatRide?.guidance?.recordedRideChanged(ride,removed)
            }
            saved
        }
    LaunchedEffect(id, ftp, readAttempt) {
        error = null
        val originalStart = expectedStart
        try {
            val started=android.os.SystemClock.elapsedRealtime()
            review = withContext(Dispatchers.IO) {
                store.ride(id)?.takeIf { it.status == "saved" && (originalStart == null || it.startMs == originalStart) }?.let { ride ->
                    val samples=store.samples(id)
                    val laps=store.laps(id)
                    val profile=store.physicsProfile(id)
                    val loaded=android.os.SystemClock.elapsedRealtime()
                    val result=trainingReview(ride,samples,laps,ride.ftpAtStart ?: ftp,profile)
                        .copy(pauses=replayPauses(ride,store.events(id)))
                    Diagnostics.get(context).event("ui","history_analysis_ready",mapOf("ride" to id,
                        "samples" to samples.size,"readMs" to loaded-started,"analysisMs" to android.os.SystemClock.elapsedRealtime()-loaded))
                    result
                }
            }
            if (review == null) {
                error = "找不到这次骑行。"
                onChanged()
                return@LaunchedEffect
            }
            expectedStart = review?.ride?.startMs
        } catch (_: android.database.SQLException) { error = "骑行记录读取失败。" }
        if (review != null) {
            try { batterySamples = withContext(Dispatchers.IO) { store.batterySamples(id) } }
            catch (_: android.database.SQLException) { batterySamples = emptyList() }
        }
    }
    val data = review
    if (data == null) {
        Column(Modifier.fillMaxSize()) {
            SettingsHeader(summary?.let(::rideDisplayTitle) ?: "骑行详情",onBack)
            Page {
                if(summary!=null && error==null) {
                    Text(dateText(summary.startMs),color=rc.muted,fontSize=14.sp)
                    Text(summary.recordedDistanceKm?.let { "${decimal(it,2)} km" } ?: "骑行计时 "+clockText(summary.movingSec),
                        color=rc.ink,fontSize=28.sp,fontWeight=FontWeight.SemiBold)
                }
                Label(error ?: "正在读取路线和骑行分析…")
                if (error != null) OutlinedButton(onClick = { readAttempt++ }, shape = RoadShape.control) { Text("重新读取") }
            }
        }
    } else {
        TrainingDetail(store, data, onBack, { onExport(data.ride) }, onRemove = { deleteError = null; remove = true },batterySamples=batterySamples,
            onRename={titleInput=data.ride.title.orEmpty();titleError=null;renaming=true},repeatRide=repeatRide)
    }
    if(renaming && data != null)AlertDialog(onDismissRequest={if(!savingTitle)renaming=false},shape=RoadShape.sheet,
        title={Text("骑行名称")},text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(titleInput,{titleInput=it.take(60);titleError=null},singleLine=true,
                label={Text("例如：周末环湖")},supportingText={Text(titleError ?: "留空使用默认名称「${rideDisplayTitle(null, data.ride.isSimulated, data.ride.startMs)}」")},
                isError=titleError!=null,enabled=!savingTitle,shape=RoadShape.control)
        }},confirmButton={TextButton(enabled=!savingTitle,onClick={
            savingTitle=true
            val newTitle = titleInput.trim().ifBlank { null }
            scope.launch {
                try {
                    val renamed=data.ride.copy(title=newTitle)
                    val saved = editRide(renamed) { store.setRideTitle(id, newTitle, data.ride.startMs) }
                    if (saved) {
                        review = data.copy(ride = renamed)
                        renaming = false
                    } else titleError = "原记录已变更或不存在，未保存名称"
                    onChanged()
                } catch(_:android.database.SQLException) {titleError="暂时无法保存，请重试"}
                finally {savingTitle=false}
            }
        }) {Text(if(savingTitle)"保存中…" else "保存")}},dismissButton={TextButton(enabled=!savingTitle,onClick={renaming=false}) {Text("取消")}})
    if (remove && data != null) AlertDialog(onDismissRequest = { if (!removing) remove = false }, shape = RoadShape.sheet,
        title = { Text("删除这次骑行？") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(rideDisplayTitle(data.ride), color = rc.ink, fontWeight = FontWeight.SemiBold)
                Label(dateText(data.ride.startMs, "yyyy 年 M 月 d 日 HH:mm") +
                    (data.ride.recordedDistanceKm?.let { " · ${decimal(it, 2)} km" } ?: ""))
                Text("轨迹、分圈、赛段成绩和传感器记录将一并删除，无法恢复。")
                deleteError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton(enabled = !removing,
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error), onClick = {
            removing = true
            deleteError = null
            scope.launch {
                try {
                    val deleted = editRide(data.ride,removed=true) { store.delete(id, data.ride.startMs) }
                    if (!deleted) android.widget.Toast.makeText(context, "原记录已变更或不存在，未执行删除", android.widget.Toast.LENGTH_LONG).show()
                    remove = false
                    onDelete(data.ride)
                }
                catch (_: android.database.SQLException) { deleteError = "删除失败，请稍后重试。" }
                finally { removing = false }
            }
        }) { Text(if (removing) "删除中…" else "永久删除") } },
        dismissButton = { TextButton(enabled = !removing, onClick = { remove = false }) { Text("取消") } })
}

@Composable internal fun TrainingDetail(store: Store, data: TrainingReview, onBack: () -> Unit, onExport: () -> Unit,
                                       onRemove: () -> Unit, initialTab: Int = 0,
                                       batterySamples:List<BatterySample> = emptyList(),onRename:(()->Unit)?=null,
                                       repeatRide:RepeatRideAction?=null) {
    val ride = data.ride
    val context=androidx.compose.ui.platform.LocalContext.current
    val courseScope=rememberCoroutineScope()
    var phaseEdits by remember(ride.id) { mutableIntStateOf(0) }
    val segments=rememberHistorySegments(data,phaseEdits)
    val hasCourse=remember(data.route){data.route.any {it.size>1}}
    val courseTitle=ride.title?.trim()?.takeIf {it.isNotEmpty()} ?: dateText(ride.startMs,"yyyy-MM-dd HH-mm")+" 骑行"
    val mapRevision by OfflineMaps.get(context).catalogRevision.collectAsState()
    val historyCourse=remember(data,courseTitle,mapRevision) {
        lazy { derivedRecordedCourse(context,courseTitle,data.samples,data.pauses) }
    }
    fun recordedCourse() = historyCourse.value
    val exportGpx=rememberCourseExporter {recordedCourse()}
    var sharePreview by rememberSaveable(ride.id,ride.startMs){mutableStateOf(false)}
    if(sharePreview) ShareRouteDialog(historyCourse) {sharePreview=false}
    var savingCourse by remember(ride.id){mutableStateOf(false)}
    fun storeCourse() {
        if(savingCourse)return
        savingCourse=true
        courseScope.launch {
            try {withContext(Dispatchers.IO){CourseLibrary(context).save(recordedCourse())};android.widget.Toast.makeText(context,"已存入我的路书",android.widget.Toast.LENGTH_SHORT).show()}
            catch(e:Exception){if(e is kotlinx.coroutines.CancellationException)throw e;android.widget.Toast.makeText(context,"路书未保存，请检查存储空间",android.widget.Toast.LENGTH_LONG).show()}
            finally {savingCourse=false}
        }
    }
    var segmentView by rememberSaveable(ride.id) { mutableStateOf(false) }
    var createSegment by rememberSaveable(ride.id) { mutableStateOf(false) }
    val availability = rememberSegmentAvailability(data.samples, data.pauses, data.route, historyCourse)
    val startSegment: () -> Unit = { createSegment = true }
    val reports = rememberSaveableStateHolder()
    if (createSegment) {
        HistorySegmentEditor(courseTitle, data.samples, data.pauses, Engine.get(context).course.segments,
            prepared={recordedCourse()}, forSegment = segmentView) { createSegment = false }
        return
    }
    val source=if(hasCourse && repeatRide!=null)RecordedRoute.from(ride) else null
    var pending by remember(historyCourse) { mutableStateOf<RepeatRequest?>(null) }
    fun askToRepeat() {
        if(source==null || repeatRide==null || pending!=null || savingCourse)return
        pending=RepeatRequest.forRoute(source,repeatRide.guidance.selected.value)
    }
    val request=pending
    if(request!=null && source!=null && repeatRide!=null) {
        if(!request.confirmed) AlertDialog(onDismissRequest={pending=null},shape=RoadShape.sheet,
            title={Text("更换本次路线？")},text={Text("将沿这次骑行的轨迹出发，替换已选的「${request.previous?.entry?.name}」。")},
            confirmButton={TextButton(onClick={pending=request.copy(confirmed=true)}) {Text("更换路线")}},
            dismissButton={TextButton(onClick={pending=null}) {Text("取消")}})
        else LaunchedEffect(request) {
            try {
                val guidance=repeatRide.guidance
                if(guidance.selectRecorded(source,historyCourse) {
                    repeatRide.stillHere() && request.canApply(guidance.selected.value) && !sharePreview && !createSegment
                })repeatRide.prepare()
            } catch(cancel:kotlinx.coroutines.CancellationException) {
                throw cancel
            } catch(_:Exception) {
                android.widget.Toast.makeText(context,"无法读取骑行路线，请重新打开这次骑行",android.widget.Toast.LENGTH_LONG).show()
            } finally { pending=null }
        }
    }
    val header: @Composable () -> Unit = {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
            // Reserve space for the title and date before offering the shortcut outside the menu.
            val hasRoom=maxWidth >= 112.dp + with(LocalDensity.current) { 208.sp.toDp() }
            val showRepeat=hasRoom && source!=null && !segmentView
            val showSegment=hasRoom && !showRepeat && availability==SegmentAvailability.Available
            Row(Modifier.fillMaxWidth().heightIn(min = 58.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { RoadSymbol(RoadIcon.ChevronLeft,contentDescription="返回骑行历史") }
                Column(Modifier.weight(1f)) {
                    Caption(rideDisplayTitle(ride), 17, rc.ink, bold = true)
                    Caption(dateText(ride.startMs,"M月d日 EEE  HH:mm"), 12, rc.muted)
                }
                if (showRepeat) TextButton(onClick=::askToRepeat,enabled=pending==null && !savingCourse,modifier=Modifier.heightIn(min=48.dp)) {
                    Text(if(request?.confirmed==true)"准备中…" else "再骑一次",maxLines=1)
                } else if (showSegment) TextButton(onClick = startSegment, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("截取赛段", color = rc.green, maxLines = 1)
                }
                LibraryItemMenu("更多骑行操作",enabled=pending==null) { dismiss ->
                    // Even on the segment tab these actions use the full activity, not the selected attempt.
                    Label("整次骑行", Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                    if (!showRepeat && source!=null) DropdownMenuItem(text={Text("再骑一次")},enabled=!savingCourse,
                        onClick={dismiss();askToRepeat()})
                    if (onRename != null) DropdownMenuItem(text = { Text("修改名称") }, onClick = { dismiss(); onRename() })
                    if (!showSegment && hasCourse) {
                        DropdownMenuItem(text = { Text("截取路线") }, onClick = { dismiss(); startSegment() })
                    }
                    DropdownMenuItem(text = { Text("导出骑行 FIT") }, onClick = { dismiss(); onExport() })
                    if (hasCourse) {
                        DropdownMenuItem(enabled = !savingCourse, text = { Text("存为我的路书") }, onClick = { dismiss(); storeCourse() })
                        DropdownMenuItem(text = { Text("导出 GPX 文件") }, onClick = { dismiss(); exportGpx(courseTitle) })
                        DropdownMenuItem(text = { Text("分享 GPX 路书") }, onClick = { dismiss(); sharePreview = true })
                    }
                    HorizontalDivider(color = rc.line)
                    DropdownMenuItem(text = { Text("删除整次骑行", color = MaterialTheme.colorScheme.error) },
                        onClick = { dismiss(); onRemove() })
                }
            }
        }
        RoadSectionTabs(listOf("全程数据", "赛段数据"), if (segmentView) 1 else 0) { segmentView = it == 1 }
    }
    if (segmentView) reports.SaveableStateProvider("segments") {
        SegmentHistory(data, segments, header, availability, startSegment)
    } else reports.SaveableStateProvider("entireRide") {
        HistoryReport(data, header, onScores = rememberMatchedRideComparison(store, data),
            phases = segments?.phases.orEmpty(), batterySamples = batterySamples,
            availability = availability,
            initialData = initialTab == 1, onWarmupChanged = { phaseEdits++ })
    }
}

/** A new selection must never inherit the previous selection's enabled action. */
@Composable private fun rememberSegmentAvailability(
    samples: List<Sample>, pauses: List<ReplayPause>, route: List<List<RoutePoint>>? = null,
    prepared: Lazy<BikeCourse>? = null
): SegmentAvailability {
    if (samples.size < 2) return SegmentAvailability.TooShort
    val context = LocalContext.current.applicationContext
    val course = prepared ?: run {
        val revision by OfflineMaps.get(context).catalogRevision.collectAsState()
        remember(samples, pauses, revision) { lazy { derivedRecordedCourse(context, "骑行轨迹", samples, pauses) } }
    }
    return key(course) {
        produceState(SegmentAvailability.Checking) {
            value = try {
                val valid = withContext(Dispatchers.IO) {
                    val lines = route ?: routeSegments(samples)
                    lines.any { it.size > 1 } && canExtractHistorySegment(lines, pauses) { course.value }
                }
                if (valid) SegmentAvailability.Available else SegmentAvailability.TooShort
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                throw cancel
            } catch (_: Exception) {
                SegmentAvailability.ReadFailed
            }
        }.value
    }
}

private enum class AnalysisMode { Fixed, Window, Climb }

/** Both history tabs render this same map, draggable sheet and set of recorded metrics. */
@Composable internal fun HistoryReport(
    data: TrainingReview,
    header: @Composable () -> Unit,
    attempts: HistoryAttemptSelection? = null,
    selectAttempt: (HistoryAttempt) -> Unit = {},
    onScores: (() -> Unit)? = null,
    phases: List<HistoryPhase> = emptyList(),
    batterySamples: List<BatterySample> = emptyList(),
    availability: SegmentAvailability? = null,
    initialData: Boolean = false,
    onWarmupChanged: (() -> Unit)? = null
) {
    val ride = data.ride
    val context = androidx.compose.ui.platform.LocalContext.current
    var editingRange by rememberSaveable { mutableStateOf(false) }
    var markingWarmup by rememberSaveable(ride.id) { mutableStateOf(false) }
    var showReplay by rememberSaveable(ride.id) { mutableStateOf(false) }
    var replayStart by rememberSaveable(ride.id) { mutableStateOf<Long?>(null) }
    fun replay(second: Long? = null) {
        replayStart = second
        showReplay = true
    }
    val highlights = if (attempts == null && data.route.isNotEmpty()) rememberRideHighlights(data) else null
    var focusFrom by rememberSaveable(ride.id) { mutableLongStateOf(0L) }
    var focusTo by rememberSaveable(ride.id) { mutableLongStateOf(data.endSec) }
    var focusName by rememberSaveable(ride.id) { mutableStateOf("") }
    var focusMode by rememberSaveable(ride.id) { mutableStateOf(AnalysisMode.Fixed) }
    var focusLap by rememberSaveable(ride.id) { mutableStateOf<Int?>(null) }
    var wallFrom by rememberSaveable(ride.id) { mutableStateOf<Long?>(null) }
    var wallUntil by rememberSaveable(ride.id) { mutableStateOf<Long?>(null) }
    var focusPower by rememberSaveable(ride.id) { mutableStateOf(false) }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = if (initialData && data.metrics.isNotEmpty()) 1 else 0)
    val detailStates=rememberSaveableStateHolder()
    var trainingExpanded by rememberSaveable(ride.id) {mutableStateOf(false)}
    var lapsExpanded by rememberSaveable(ride.id) {mutableStateOf(false)}
    var comparedMetrics by rememberSaveable(ride.id) { mutableStateOf(
        listOfNotNull(TrainingMetric.POWER.takeIf {it in data.metrics} ?: data.powerEstimate?.metric,
            TrainingMetric.HEART,TrainingMetric.SPEED,TrainingMetric.ALTITUDE)
            .filter {it in data.metrics}.take(2).ifEmpty {data.metrics.take(2)}.map {it.name}) }
    val analysisCache=remember(data.ride.id,data.samples) { ReportTraceCache(data.samples) }
    val environmentMetrics = remember(data.metrics) {data.metrics.filter {it.isEnvironment}}
    val hasPower=TrainingMetric.POWER in data.metrics
    val hasHeart=TrainingMetric.HEART in data.metrics
    val coreMetrics=remember(data.metrics) {listOfNotNull(TrainingMetric.SPEED,TrainingMetric.POWER,data.powerEstimate?.metric,TrainingMetric.HEART,
        TrainingMetric.CADENCE,TrainingMetric.ALTITUDE,TrainingMetric.GRADE).filter {it in data.metrics}}
    val hasWeather = remember(data.samples) { data.samples.any { it.hasHistoryWeather() } }
    val canExtract = (availability ?: rememberSegmentAvailability(data.samples, data.pauses, data.route)) == SegmentAvailability.Available
    val rangeHint = data.historyRangeHint(hasWeather, canExtract)
    val warmupEnd = phases.lastOrNull { it.kind == HistoryPhaseKind.WARMUP }?.end
    if (markingWarmup && onWarmupChanged != null && data.endSec > 1) {
        HistoryWarmupDialog(data, warmupEnd?.let { (it-ride.startMs)/1000 } ?: minOf(600L, data.endSec/2),
            adjustable=true, dismiss={markingWarmup=false}, saved={markingWarmup=false; onWarmupChanged()})
    }
    val focusedSamples = remember(data, focusLap, focusFrom, focusTo, wallFrom, wallUntil) {
        if(wallFrom!=null && wallUntil!=null) return@remember data.samples.filter {it.timeMs >= wallFrom!! && it.timeMs < wallUntil!!}
        val lap = focusLap?.let { number -> data.laps.firstOrNull { it.lap.number == number } }
        analysisSamplesInRange(data.samples, focusFrom, focusTo, lap)
    }
    // Reuse the prepared route for both the time selection and the map editor.
    val selectedCourse = if (focusName.isNotEmpty() || editingRange) {
        val revision by OfflineMaps.get(context).catalogRevision.collectAsState()
        remember(ride, focusedSamples, data.pauses, revision) {
            lazy { derivedRecordedCourse(context, rideDisplayTitle(ride), focusedSamples, data.pauses) }
        }
    } else null
    val canSaveRange = when {
        selectedCourse == null -> false
        focusedSamples === data.samples -> data.route.any { it.size > 1 }
        else -> key(selectedCourse) {
            produceState(false) {
                value = withContext(Dispatchers.Default) { routeSegments(focusedSamples).any { it.size > 1 } }
            }.value
        }
    }
    if (editingRange && selectedCourse != null) {
        HistorySegmentEditor(rideDisplayTitle(ride), focusedSamples, data.pauses, Engine.get(context).course.segments,
            prepared={selectedCourse.value}, forSegment = focusMode == AnalysisMode.Climb) { editingRange = false }
        return
    }
    fun focus(label: String, from: Long, to: Long, lapNumber: Int? = null, showPowerFirst: Boolean = false,
              mode: AnalysisMode = AnalysisMode.Fixed) {
        focusFrom = from.coerceIn(0, data.endSec)
        focusTo = to.coerceIn(focusFrom, data.endSec)
        wallFrom=null; wallUntil=null
        focusName = label
        focusMode = mode
        focusLap = lapNumber
        focusPower = showPowerFirst
    }
    ComparisonFullscreenHost(data,analysisCache,comparedMetrics,{comparedMetrics=it}) {
    val fullscreenVisible=LocalComparisonFullscreenVisible.current
    val openComparison=LocalComparisonFullscreenOpen.current
    BackHandler(focusName.isNotEmpty() && !showReplay) { focusName="" }
    AnimatedContent(targetState=focusName,transitionSpec={hierarchyMotion(targetState.isNotEmpty())},label="骑行分析层级") { analysis ->
    detailStates.SaveableStateProvider(if(analysis.isEmpty()) "overview" else "analysis-$analysis") {
    if(analysis.isNotEmpty()) key(analysis,focusLap) {
        AnalysisDetail(data,focusedSamples,analysis,focusFrom,focusTo,analysisCache,coreMetrics,
            environmentMetrics,hasWeather,focusPower,comparedMetrics,{comparedMetrics=it},
            onWarmupChanged=onWarmupChanged,canSave=canSaveRange,saveSegment={editingRange=true},
            mode = focusMode, replayAt={replay(it)},
            openRange={from,to->
                if (focusMode == AnalysisMode.Climb) focus("坡段分析",from,to,mode=AnalysisMode.Climb)
                else focus("时段分析",from,to,mode=AnalysisMode.Window)
            }) {focusName=""}
    }
    else Column(Modifier.fillMaxSize()) {
        header()
        Box(Modifier.weight(1f).fillMaxWidth()) {
        HistoryMapSheet(ride.id, data.route.isNotEmpty(), listState, initialData,
            !showReplay && !fullscreenVisible && focusName.isEmpty(),
            title = attempts?.selected?.title ?: "骑行概览", map={obscured,mapActive->
            Box(Modifier.fillMaxSize()) {
                MapSurface("full",data.route,Modifier.fillMaxSize(),samples=data.samples,pauses=data.pauses,
                    active=mapActive,interactive=true,bottomObscuredFraction=obscured)
                Surface(Modifier.align(Alignment.TopStart).padding(16.dp),shape=RoadShape.control,
                    color=rc.surface.copy(alpha=.96f),shadowElevation=1.dp) {
                    TextButton(onClick={replay()},modifier=Modifier.heightIn(min=48.dp),
                        shape=RoadShape.control,contentPadding=PaddingValues(horizontal=14.dp)) {
                        RoadSymbol(RoadIcon.Play,rc.ink,Modifier.size(18.dp))
                        Spacer(Modifier.width(7.dp))
                        Text("播放轨迹",color=rc.ink,fontSize=13.sp,fontWeight=FontWeight.SemiBold)
                    }
                }
            }
        }) {
            item(key = "overview",contentType="overview") {
                HistoryOverview(data, analysisCache, attempt = attempts?.selected, onScores = onScores) {
                    if (highlights != null) RideHighlightRows(highlights,
                        showClimb={focus("坡段分析",it.fromSec,it.toSec,mode=AnalysisMode.Climb)},
                        showGap={replay(it.fromSec)})
                }
                RidePhases(ride,phases) {phase ->
                    focus(phase.kind.title,(phase.start-ride.startMs)/1000,(phase.end-ride.startMs)/1000)
                    wallFrom=phase.start
                    wallUntil=if(phase.end==ride.endMs) phase.end+1 else phase.end
                }
            }
            if (attempts != null) historyAttemptRows(attempts, selectAttempt)
            fun LazyListScope.lapRows() {
                items(data.laps,key={"lap-${it.lap.number}"},contentType={"lap"}) {row->
                    TrainingLapCard(row, data, hasWeather, canExtract) {
                        focus("第 ${row.lap.number} 圈",(row.lap.startMs-ride.startMs)/1000,
                            (row.lap.endMs-ride.startMs)/1000,row.lap.number)
                    }
                }
            }
            if(data.laps.size>1) {
                item(key="lapsHeader",contentType="disclosure") {
                    HistoryDisclosure("分圈记录","共 ${data.laps.size} 圈",lapsExpanded) {
                        lapsExpanded=!lapsExpanded
                    }
                }
                if(lapsExpanded) lapRows()
            }
            if(rangeHint!=null) item(key="selectRange",contentType="tool") {
                SettingLink("选时段",rangeHint,{focus("时段分析",0,data.endSec,mode=AnalysisMode.Window)},RoadIcon.History)
            } else if(onWarmupChanged!=null && data.endSec>1) item(key="markWarmup",contentType="tool") {
                SettingLink(if(warmupEnd==null)"标记热身" else "调整热身终点",
                    warmupEnd?.let { "当前终点 "+clockText((it-ride.startMs)/1000) } ?: "按骑行总用时选择热身终点",
                    {markingWarmup=true},RoadIcon.History)
            }
            if(data.metrics.isNotEmpty())item(key="comparisonTool",contentType="tool") {
                HistoryComparisonEntry(comparedMetrics) {
                    openComparison?.invoke(ComparisonFullscreenRequest(0,data.endSec,0,data.samples.size,null,
                        comparedMetrics.firstOrNull().orEmpty(),true))
                }
            }
            if(hasPower || hasHeart) {
                item(key="trainingHeader",contentType="disclosure") {
                    HistoryDisclosure("深入分析",listOfNotNull(if(hasPower)"最佳持续功率" else null,
                        if(hasHeart)"心率分布" else null).joinToString(" · "),trainingExpanded) {trainingExpanded=!trainingExpanded}
                }
                if(trainingExpanded) {
                    if(hasPower)item(key="efforts", contentType="efforts") {
                        PowerDurationCard(data, analysisCache) { effort ->
                            focus(effortTitle(effort.seconds) + "最高平均功率", effort.startSec, effort.endSec, showPowerFirst = true)
                        }
                    }
                    if(hasPower) {
                        item(key="output",contentType="output") {TrainingOutputSummary(data.samples,analysisCache)}
                    }
                    if(hasHeart)item(key="heartDistribution",contentType="heartDistribution") {HeartDistributionCard(data.samples,analysisCache)}
                }
            }
            items(coreMetrics,key={"metric-${it.name}"},contentType={"metric"}) {metric->
                HistoryMetricCard(data,data.samples,metric,0,data.endSec,analysisCache,
                    showPowerZones=metric==TrainingMetric.POWER)
            }
            if(hasWeather)item(key="weather",contentType="weather") {WeatherPeriodCard(data.samples,0,data.endSec,analysisCache)}
            if(environmentMetrics.isNotEmpty())item(key="environmentMetric",contentType="metric") {
                HistoryMetricDetail(data,data.samples,environmentMetrics,0,data.endSec,analysisCache,"环境数据")
            }
            if(data.laps.size==1) {
                item(key="lapsHeader",contentType="header") {
                    Text("分圈记录",Modifier.padding(horizontal=4.dp),color=rc.ink,fontSize=17.sp,fontWeight=FontWeight.SemiBold)
                }
                lapRows()
            }
            if(batterySamples.isNotEmpty())item(key="batteryUsage",contentType="battery") {BatteryUsageCard(batterySamples)}
            if(ride.isSimulated && attempts == null)item(key="simulationNote",contentType="note") {
                Text("示例活动包含停车、分圈和设备断开连接的模拟数据。此活动不计入骑行统计，轨迹和海拔仅供演示。",
                    color=rc.muted,fontSize=12.sp,lineHeight=18.sp,modifier=Modifier.padding(horizontal=2.dp))
            }
        }
        }
    }
    }
    }
    if (showReplay && data.route.isNotEmpty()) RideReplay(data,initialSecond=replayStart,initialPanelAnchor=.25f,
        initialPlaying=replayStart==null) { showReplay = false }
    }
}

/** Both endpoint seconds belong to the selected window. A lap retains its recorder-owned boundary. */
internal fun analysisSamplesInRange(samples:List<Sample>,start:Long,end:Long,lap:TrainingLap?=null):List<Sample> {
    val available = if(lap==null) samples else samples.subList(lap.firstSample,lap.afterLastSample)
    if(available.isEmpty() || start>end) return emptyList()
    if(start<=available.first().elapsedSec && end>=available.last().elapsedSec) return available
    fun boundary(second:Long, after:Boolean):Int {
        var low=0
        var high=available.size
        while(low<high) {
            val mid=low+(high-low)/2
            val elapsed=available[mid].elapsedSec
            if(elapsed<second || (after && elapsed==second)) low=mid+1 else high=mid
        }
        return low
    }
    return available.subList(boundary(start,false),boundary(end,true))
}

internal fun TrainingReview.historyRangeHint(hasWeather:Boolean,canExtract:Boolean):String? = when {
    endSec<=0 -> null
    metrics.isNotEmpty() || hasWeather -> "查看这段时间的曲线和数据"
    canExtract -> "截取路线，保存为路书或赛段"
    else -> null
}

internal fun Sample.hasHistoryWeather():Boolean =
    windSpeedMps?.let { it.isFinite() && it>=0 }==true ||
        windFromDegrees?.let { it in 0.0..360.0 }==true || weatherKind(weatherCode,weatherText)!=null

internal fun hasAnalysisReadings(samples:List<Sample>,metrics:List<TrainingMetric>,hasWeather:Boolean):Boolean =
    samples.any { sample -> metrics.any { it.measurement(sample)!=null } ||
        (hasWeather && sample.hasHistoryWeather()) }

@Composable private fun HistoryWarmupDialog(data:TrainingReview,initial:Long,adjustable:Boolean,
                                            dismiss:()->Unit,saved:()->Unit) {
    val ctx=LocalContext.current
    val last=data.endSec-1
    var end by rememberSaveable(data.ride.id, initial) {mutableLongStateOf(initial.coerceIn(1L,last))}
    var savingWarmup by remember {mutableStateOf(false)}
    var warmupError by remember {mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    AlertDialog(onDismissRequest={if(!savingWarmup)dismiss()},shape=RoadShape.sheet,
        title={Text(if(adjustable)"热身终点" else "将热身终点设在 "+clockText(end)+"？")},
        text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            if(adjustable) {
                TimeSelection(1L..last,1L..end,TimeEdit.EndOnly,enabled=!savingWarmup) { end=it.last }
            }
            Label(if(warmupError)"保存失败，请重试。" else "仅将此前的非赛段骑行标记为热身。",
                color=if(warmupError)rc.warning else rc.muted)
        }},
        confirmButton={TextButton(enabled=!savingWarmup,onClick={
            savingWarmup=true;warmupError=false
            scope.launch {
                try {
                    val store=Engine.get(ctx).store
                    withContext(Dispatchers.IO) {store.setWarmupEnd(data.ride.id,data.ride.startMs,data.ride.startMs+end*1000)}
                    saved()
                } catch(_:android.database.SQLException) {warmupError=true}
                finally {savingWarmup=false}
            }
        }) {Text(if(savingWarmup)"正在保存…" else "保存")}},
        dismissButton={TextButton(enabled=!savingWarmup,onClick=dismiss) {Text("取消")}})
}

@Composable private fun AnalysisDetail(data:TrainingReview,samples:List<Sample>,title:String,start:Long,end:Long,
    cache:ReportTraceCache,metrics:List<TrainingMetric>,environmentMetrics:List<TrainingMetric>,hasWeather:Boolean,
    showPowerFirst:Boolean,selection:List<String>,selectMetrics:(List<String>)->Unit,onWarmupChanged:(()->Unit)?,
    canSave:Boolean,saveSegment:()->Unit,mode:AnalysisMode,replayAt:(Long)->Unit,
    openRange:(Long,Long)->Unit,back:()->Unit) {
    val hasReadings = remember(data,samples) {
        if(samples===data.samples) data.metrics.isNotEmpty() || hasWeather
        else hasAnalysisReadings(samples,data.metrics,hasWeather)
    }
    val canMarkWarmup = mode != AnalysisMode.Climb && onWarmupChanged != null && end in 1 until data.endSec
    var warmupConfirm by remember {mutableStateOf(false)}
    if(warmupConfirm && canMarkWarmup) HistoryWarmupDialog(data,end,adjustable=false,
        dismiss={warmupConfirm=false},saved={warmupConfirm=false;onWarmupChanged?.invoke();back()})
    var choosingRange by rememberSaveable(start,end) {mutableStateOf(false)}
    val testEffort=remember(samples,start,end,data.ride.isSimulated) {
        selectedFtpEffort(samples,start,end,data.ride.isSimulated)
    }
    var showFtp by rememberSaveable(start,end) { mutableStateOf(false) }
    if(showFtp && testEffort!=null) {
        val prefs=androidx.compose.ui.platform.LocalContext.current.getSharedPreferences("settings",android.content.Context.MODE_PRIVATE)
        FtpEstimateDialog(data.ride,testEffort,prefs,{showFtp=false})
    }
    Column(Modifier.fillMaxSize()) {
        Surface(color=rc.surface,shadowElevation=2.dp) {
            Row(Modifier.fillMaxWidth().heightIn(min=64.dp).padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically) {
                TextButton(onClick=back,modifier=Modifier.heightIn(min=48.dp)) {Text("‹ 返回",color=rc.green)}
                Column(Modifier.weight(1f).padding(vertical=8.dp)) {
                    Text(title.ifEmpty {"时段分析"},color=rc.ink,fontSize=18.sp,fontWeight=FontWeight.SemiBold,maxLines=2)
                    Caption(clockText(start)+" – "+clockText(end),12,rc.muted)
                }
            }
        }
        LazyColumn(state=rememberLazyListState(),contentPadding=PaddingValues(18.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
            if (mode == AnalysisMode.Climb) item(key="climbSummary") {
                RecordedClimbSummary(samples, cache, start, end, replayAt)
            }
            if(mode != AnalysisMode.Fixed && data.endSec>0)item(key="rangeControl"){
                HistoryRangeSelection(data.ride.id,0,data.endSec,start,end,recordedSeconds=data.recordedSeconds,samples=data.samples,
                    originLabel=if(onWarmupChanged==null)"当趟用时" else "骑行总用时",open=openRange)
            }
            if (canSave || canMarkWarmup) item(key="rangeActions") {
                Row {
                    if(canSave) TextButton(onClick=saveSegment) {Text(if(mode==AnalysisMode.Climb)"存为赛段" else "截取路线")}
                    if(canMarkWarmup) TextButton(onClick={warmupConfirm=true}) {Text("设为热身终点")}
                }
            }
            if(!hasReadings) {
                item(key="emptyRange",contentType="empty") {
                    if(choosingRange) HistoryRangeSelection(data.ride.id,0,data.endSec,start,end,recordedSeconds=data.recordedSeconds,samples=data.samples,
                        originLabel = if (onWarmupChanged == null) "当趟用时" else "骑行总用时") {from,to->
                        choosingRange=false
                        openRange(from,to)
                    }
                    else Panel {
                        Section(if(canSave)"这段时间仅记录了轨迹" else "这段时间没有可分析的数据")
                        if(data.endSec>0 && mode==AnalysisMode.Fixed && (canSave || data.metrics.isNotEmpty() || hasWeather))
                            OutlinedButton(onClick={choosingRange=true},shape=RoadShape.control,
                            modifier=Modifier.heightIn(min=48.dp)) {Text("重新选择时段")}
                    }
                }
                return@LazyColumn
            }
            if(showPowerFirst)item(key="effortPower",contentType="metric") {
                MetricReportCard(data,samples,TrainingMetric.POWER,start,end,cache)
            }
            if(testEffort!=null)item(key="ftpTest",contentType="ftp") {
                OutlinedButton(onClick={showFtp=true},modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)) {
                    Text("用这 20 分钟估算 FTP")
                }
            }
            if(data.metrics.isNotEmpty())item(key="comparison",contentType="comparison") {ComparisonCanvas(data,samples,start,end,cache,selection,selectMetrics)}
            items(if(showPowerFirst)metrics - TrainingMetric.POWER else metrics,key={"metric-${it.name}"},contentType={"metric"}) {metric->
                HistoryMetricCard(data,samples,metric,start,end,cache)
            }
            if(hasWeather)item(key="weather",contentType="weather") {WeatherPeriodCard(samples,start,end,cache)}
            if(environmentMetrics.isNotEmpty())item(key="environmentMetric",contentType="metric") {
                HistoryMetricDetail(data,samples,environmentMetrics,start,end,cache,"环境数据")
            }

        }
    }
}

@Composable internal fun SlimStat(title: String, value: String, unit: String, modifier: Modifier) {
    Column(modifier) {
        Caption(title,12,rc.muted)
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            ReportNumber(value,22)
            if (value != "—" && unit.isNotEmpty()) Caption(unit,10,rc.muted,Modifier.padding(bottom=2.dp))
        }
    }
}

internal data class LapDetails(val distanceM: Double?, val canOpen: Boolean)

/** canExtract refers to the selected lap, not the enclosing ride. */
internal fun historyLapDetails(item: TrainingLap, data: TrainingReview, hasWeather: Boolean, canExtract: Boolean): LapDetails {
    val points = data.samples.subList(item.firstSample, item.afterLastSample)
    val distance = item.lap.distanceM.takeIf { it > 0 || points.any { point -> TrainingMetric.SPEED.measurement(point) != null } }
    val canOpen = (canExtract && points.size >= 2) || hasAnalysisReadings(points, data.metrics, hasWeather)
    return LapDetails(distance, canOpen)
}

@Composable private fun TrainingLapCard(item: TrainingLap, data: TrainingReview, hasWeather: Boolean,
                                        canExtract: Boolean, focus: () -> Unit) {
    val lap = item.lap
    val points = remember(item, data) { data.samples.subList(item.firstSample, item.afterLastSample) }
    // A lap with readings opens immediately. A track-only one needs its own 60 m section.
    val needsTrack = canExtract && points.size >= 2 && remember(points, data.metrics, hasWeather) {
        !hasAnalysisReadings(points, data.metrics, hasWeather)
    }
    val lapCanExtract = needsTrack && rememberSegmentAvailability(points, data.pauses) == SegmentAvailability.Available
    val details = remember(item, data, hasWeather, lapCanExtract) { historyLapDetails(item, data, hasWeather, lapCanExtract) }
    val action = if (details.canOpen) Modifier.clickable(role=Role.Button,
        onClickLabel="打开第 ${lap.number} 圈分析",onClick=focus) else Modifier
    Surface(shape=RoadShape.card,color=rc.surface) {
        Column(Modifier.fillMaxWidth().then(action).padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                Text("第 ${lap.number} 圈",Modifier.weight(1f),color=rc.ink,fontSize=16.sp,fontWeight=FontWeight.SemiBold)
                Text(clockText(lap.movingSec),color=rc.muted,fontSize=13.sp)
                if (details.canOpen) RoadChevron(rc.muted,Modifier.size(20.dp).rotate(-90f))
            }
            val summary=listOfNotNull(
                details.distanceM?.let { if (it < 1000) courseDistanceLabel(it) else decimal(it/1000,2)+" km" },
                if (lap.elapsedSec > lap.movingSec) "总用时 "+clockText(lap.elapsedSec) else null,
                item.power?.let { "平均实测功率 "+decimal(it,0)+" W" },
                item.heart?.let { "平均心率 "+decimal(it,0)+" bpm" })
            if(summary.isNotEmpty()) Text(summary.joinToString(" · "),
                color=rc.muted,fontSize=12.sp,lineHeight=18.sp)
        }
    }
}
