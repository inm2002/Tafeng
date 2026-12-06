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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable internal fun RideRow(r:Ride,open:()->Unit) {
    Row(Modifier.fillMaxWidth().clip(round).background(rc.surface).clickable(role=Role.Button,onClick=open)
        .padding(14.dp), verticalAlignment=Alignment.CenterVertically, horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        Column(Modifier.width(47.dp).clip(round).background(rc.bg).padding(vertical=7.dp),
            horizontalAlignment=Alignment.CenterHorizontally) {
            Caption(dateText(r.startMs,"M月"),11,rc.muted)
            ReportNumber(dateText(r.startMs,"dd"),24,rc.ink)
        }
        Column(Modifier.weight(1f), verticalArrangement=Arrangement.spacedBy(2.dp)) {
            Text(rideDisplayTitle(r),color=if(r.isSimulated)rc.warning else rc.ink,fontSize=15.sp,
                fontWeight=FontWeight.SemiBold,maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            Caption(dateText(r.startMs,"yyyy年 EEE  HH:mm"),12,rc.muted)
            Row(verticalAlignment=Alignment.Bottom,horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                if(r.recordedDistanceKm!=null) {
                    ReportNumber(decimal(r.recordedDistanceKm,2),27,rc.ink)
                    Caption("km",12,rc.green,Modifier.padding(bottom=3.dp),bold=true)
                } else Caption("距离未记录",15,rc.muted)
            }
            Label("计时 "+clockText(r.movingSec)+(r.avgPower?.let { "   ·   平均实测功率 "+decimal(it,0)+" W" } ?: ""))
        }
        RoadChevron(rc.muted,Modifier.size(20.dp).rotate(-90f))
    }
}
@Composable internal fun HistoryDetail(store: Store, id: Long, ftp: Int, onBack: () -> Unit, onExport: () -> Unit, onDelete: () -> Unit,
                                      onChanged:()->Unit={},summary:Ride?=null) {
    var review by remember(id) { mutableStateOf<TrainingReview?>(null) }
    var error by remember(id) { mutableStateOf<String?>(null) }
    var remove by rememberSaveable(id) { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    var renaming by rememberSaveable(id) {mutableStateOf(false)}
    var titleInput by rememberSaveable(id) {mutableStateOf("")}
    var savingTitle by remember {mutableStateOf(false)}
    var titleError by remember {mutableStateOf<String?>(null)}
    var batterySamples by remember(id) {mutableStateOf(emptyList<BatterySample>())}
    val scope = rememberCoroutineScope()
    val context=androidx.compose.ui.platform.LocalContext.current.applicationContext
    LaunchedEffect(id, ftp) {
        try {
            val started=android.os.SystemClock.elapsedRealtime()
            review = withContext(Dispatchers.IO) {
                store.ride(id)?.let { ride ->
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
            if (review == null) error = "找不到这次骑行。"
            batterySamples = withContext(Dispatchers.IO) {store.batterySamples(id)}
        } catch (_: android.database.SQLException) { error = "骑行记录读取失败。" }
    }
    val data = review
    if (data == null) {
        Column(Modifier.fillMaxSize()) {
            SettingsHeader(summary?.let(::rideDisplayTitle) ?: "骑行详情",onBack)
            Page {
                if(summary!=null && error==null) {
                    Text(dateText(summary.startMs),color=rc.muted,fontSize=14.sp)
                    Text(summary.recordedDistanceKm?.let { "${decimal(it,2)} km" } ?: "距离未记录",color=rc.ink,fontSize=28.sp,fontWeight=FontWeight.SemiBold)
                }
                Label(error ?: "正在读取路线和骑行分析…")
            }
        }
    } else {
        TrainingDetail(data, onBack, onExport, onRemove = { remove = true },batterySamples=batterySamples,
            onRename={titleInput=rideDisplayTitle(data.ride);titleError=null;renaming=true})
    }
    if(renaming)AlertDialog(onDismissRequest={if(!savingTitle)renaming=false},shape=RoadShape.sheet,
        title={Text("骑行名称")},text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(titleInput,{titleInput=it.take(60);titleError=null},singleLine=true,
                label={Text("例如：周末环湖")},supportingText={Text(titleError ?: "留空使用默认名称")},
                isError=titleError!=null,enabled=!savingTitle,shape=RoadShape.control)
        }},confirmButton={TextButton(enabled=!savingTitle,onClick={
            savingTitle=true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {store.setRideTitle(id,titleInput)}
                    review=review?.let {it.copy(ride=it.ride.copy(title=titleInput.trim().ifBlank {null}))}
                    renaming=false;onChanged()
                } catch(_:android.database.SQLException) {titleError="暂时无法保存，请重试"}
                finally {savingTitle=false}
            }
        }) {Text(if(savingTitle)"保存中…" else "保存")}},dismissButton={TextButton(enabled=!savingTitle,onClick={renaming=false}) {Text("取消")}})
    if (remove) AlertDialog(onDismissRequest = { if (!removing) remove = false },
        title = { Text("删除这次骑行？") }, text = { Text(error ?: "将删除本次骑行的轨迹、分圈和传感器记录。") },
        confirmButton = { TextButton(enabled = !removing, onClick = {
            removing = true
            scope.launch {
                try { withContext(Dispatchers.IO) { store.delete(id) }; remove = false; onDelete() }
                catch (_: android.database.SQLException) { error = "删除失败，请稍后重试。" }
                finally { removing = false }
            }
        }) { Text("删除") } },
        dismissButton = { TextButton(enabled = !removing, onClick = { remove = false }) { Text("取消") } })
}

@Composable internal fun TrainingDetail(data: TrainingReview, onBack: () -> Unit, onExport: () -> Unit,
                                       onRemove: () -> Unit, initialTab: Int = 0,
                                       batterySamples:List<BatterySample> = emptyList(),onRename:(()->Unit)?=null) {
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
    val shareCourse=rememberCourseShare(courseTitle) {recordedCourse()}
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
    var menu by remember { mutableStateOf(false) }
    var createSegment by rememberSaveable(ride.id) { mutableStateOf(false) }
    val reports = rememberSaveableStateHolder()
    if (createSegment) {
        HistorySegmentEditor(courseTitle, data.samples, data.pauses, Engine.get(context).course.segments,
            prepared={recordedCourse()}) { createSegment = false }
        return
    }
    val header: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth().heightIn(min = 58.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { RoadSymbol(RoadIcon.ChevronLeft,contentDescription="返回骑行历史") }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Caption(rideDisplayTitle(ride), 17, rc.ink, bold = true)
                Caption(dateText(ride.startMs,"M月d日 EEE  HH:mm"), 12, rc.muted)
            }
            if(segmentView) {
                if(hasCourse) IconButton(onClick = { createSegment = true }) {
                    RoadSymbol(RoadIcon.Plus, rc.green, contentDescription = "从本次骑行截取赛段")
                } else Spacer(Modifier.width(48.dp))
            } else Box {
                IconButton(onClick = { menu = true }) { RoadSymbol(RoadIcon.More,rc.muted,contentDescription="更多骑行操作") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if(onRename!=null)DropdownMenuItem(text = { Text("修改名称") }, onClick = {menu=false;onRename()})
                    DropdownMenuItem(text = { Text("导出骑行 FIT") }, onClick = { menu = false; onExport() })
                    if(hasCourse) {
                        DropdownMenuItem(enabled=!savingCourse,text={Text("存为我的路书")},onClick={
                            menu=false
                            storeCourse()
                        })
                        DropdownMenuItem(text={Text("导出 GPX 文件")},onClick={menu=false;exportGpx(courseTitle)})
                        DropdownMenuItem(text={Text("分享 GPX 路书")},onClick={menu=false;shareCourse()})
                    }
                    DropdownMenuItem(text = { Text("删除骑行") }, onClick = { menu = false; onRemove() })
                }
            }
        }
        RoadSectionTabs(listOf("全程数据", "赛段数据"), if (segmentView) 1 else 0) { segmentView = it == 1 }
    }
    if (segmentView) reports.SaveableStateProvider("segments") {
        SegmentHistory(data, segments, header)
    } else reports.SaveableStateProvider("entireRide") {
        HistoryReport(data, header, phases = segments?.phases.orEmpty(), batterySamples = batterySamples,
            initialData = initialTab == 1, onWarmupChanged = { phaseEdits++ })
    }
}

/** Both history tabs render this same map, draggable sheet and set of recorded metrics. */
@Composable internal fun HistoryReport(
    data: TrainingReview,
    header: @Composable () -> Unit,
    attempts: HistoryAttemptSelection? = null,
    selectAttempt: (HistoryAttempt) -> Unit = {},
    phases: List<HistoryPhase> = emptyList(),
    batterySamples: List<BatterySample> = emptyList(),
    initialData: Boolean = false,
    onWarmupChanged: (() -> Unit)? = null
) {
    val ride = data.ride
    val context = androidx.compose.ui.platform.LocalContext.current
    var editingRange by rememberSaveable { mutableStateOf(false) }
    var showReplay by rememberSaveable(ride.id) { mutableStateOf(false) }
    var focusFrom by rememberSaveable(ride.id) { mutableLongStateOf(0L) }
    var focusTo by rememberSaveable(ride.id) { mutableLongStateOf(data.endSec) }
    var focusName by rememberSaveable(ride.id) { mutableStateOf("") }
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
    val hasWeather = remember(data.samples) {
        data.samples.any { it.windSpeedMps != null || it.windFromDegrees != null || it.weatherCode != null }
    }
    val focusedSamples = remember(data, focusLap, focusFrom, focusTo, wallFrom, wallUntil) {
        if(wallFrom!=null && wallUntil!=null) return@remember data.samples.filter {it.timeMs >= wallFrom!! && it.timeMs < wallUntil!!}
        val lap = focusLap?.let { number -> data.laps.firstOrNull { it.lap.number == number } }
        analysisSamplesInRange(data.samples, focusFrom, focusTo, lap)
    }
    if (editingRange) {
        HistorySegmentEditor(rideDisplayTitle(ride), focusedSamples, data.pauses, Engine.get(context).course.segments) { editingRange = false }
        return
    }
    fun focus(label: String, from: Long, to: Long, lapNumber: Int? = null, showPowerFirst: Boolean = false) {
        focusFrom = from.coerceIn(0, data.endSec)
        focusTo = to.coerceIn(focusFrom, data.endSec)
        wallFrom=null; wallUntil=null
        focusName = label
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
            onWarmupChanged=onWarmupChanged,saveSegment={editingRange=true},openRange={from,to->focus("时段分析",from,to)}) {focusName=""}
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
                    TextButton(onClick={showReplay=true},modifier=Modifier.heightIn(min=48.dp),
                        shape=RoadShape.control,contentPadding=PaddingValues(horizontal=14.dp)) {
                        RoadSymbol(RoadIcon.Play,rc.ink,Modifier.size(18.dp))
                        Spacer(Modifier.width(7.dp))
                        Text("播放轨迹",color=rc.ink,fontSize=13.sp,fontWeight=FontWeight.SemiBold)
                    }
                }
            }
        }) {
            item(key = "overview",contentType="overview") {
                HistoryOverview(data, analysisCache, attempt = attempts?.selected)
                RidePhases(ride,phases) {phase ->
                    focus(phase.kind.title,(phase.start-ride.startMs)/1000,(phase.end-ride.startMs)/1000)
                    wallFrom=phase.start
                    wallUntil=if(phase.end==ride.endMs) phase.end+1 else phase.end
                }
            }
            if (attempts != null) historyAttemptRows(attempts, selectAttempt)
            if(data.endSec>0) item(key="selectRange",contentType="tool") {
                SettingLink("选时段","查看这段时间的曲线和数据",{focus("时段分析",0,data.endSec)},RoadIcon.History)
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
            if(data.laps.isNotEmpty()) {
                item(key="lapsHeader",contentType="header") {
                    Row(Modifier.fillMaxWidth().padding(horizontal=4.dp),verticalAlignment=Alignment.CenterVertically) {
                        Text("分圈记录",Modifier.weight(1f),color=rc.ink,fontSize=17.sp,fontWeight=FontWeight.SemiBold)
                        Text("${data.laps.size} 圈",color=rc.muted,fontSize=12.sp)
                    }
                }
                items(if(lapsExpanded)data.laps else data.laps.take(3),key={"lap-${it.lap.number}"},contentType={"lap"}) {row->
                    TrainingLapCard(row) {
                        focus("第 ${row.lap.number} 圈",(row.lap.startMs-ride.startMs)/1000,
                            (row.lap.endMs-ride.startMs)/1000,row.lap.number)
                    }
                }
                if(data.laps.size>3)item(key="moreLaps",contentType="tool") {
                    TextButton(onClick={lapsExpanded=!lapsExpanded},shape=RoadShape.control,
                        modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)) {
                        Text(if(lapsExpanded)"收起更多分圈" else "查看其余 ${data.laps.size-3} 圈")
                        Spacer(Modifier.width(6.dp));RoadChevron(rc.green,up=lapsExpanded)
                    }
                }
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
    if (showReplay && data.route.isNotEmpty()) RideReplay(data,initialPanelAnchor=.25f,initialPlaying=true) { showReplay = false }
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

internal fun hasAnalysisReadings(samples:List<Sample>,metrics:List<TrainingMetric>,hasWeather:Boolean):Boolean =
    samples.any { sample -> metrics.any { it.measurement(sample)!=null } ||
        (hasWeather && (sample.weatherCode!=null || sample.windFromDegrees?.isFinite()==true ||
            sample.windSpeedMps?.let { it.isFinite() && it>=0 }==true)) }

@Composable private fun AnalysisDetail(data:TrainingReview,samples:List<Sample>,title:String,start:Long,end:Long,
    cache:ReportTraceCache,metrics:List<TrainingMetric>,environmentMetrics:List<TrainingMetric>,hasWeather:Boolean,
    showPowerFirst:Boolean,selection:List<String>,selectMetrics:(List<String>)->Unit,onWarmupChanged:(()->Unit)?,saveSegment:()->Unit,openRange:(Long,Long)->Unit,back:()->Unit) {
    val hasReadings = remember(data,samples) {
        if(samples===data.samples) data.metrics.isNotEmpty() || hasWeather
        else hasAnalysisReadings(samples,data.metrics,hasWeather)
    }
    val ctx=androidx.compose.ui.platform.LocalContext.current
    var warmupConfirm by remember {mutableStateOf(false)}
    var savingWarmup by remember {mutableStateOf(false)}
    var warmupError by remember {mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    if(warmupConfirm) AlertDialog(onDismissRequest={if(!savingWarmup)warmupConfirm=false},shape=RoadShape.sheet,
        title={Text("将热身终点设在 "+clockText(end)+"？")},
        text={Text(if(warmupError)"保存失败，请重试。" else "此时刻之前的赛段外骑行将标记为热身。")},
        confirmButton={TextButton(enabled=!savingWarmup,onClick={
            savingWarmup=true;warmupError=false
            scope.launch {
                try {
                    val store=Engine.get(ctx).store
                    withContext(Dispatchers.IO) {store.setWarmupEnd(data.ride.id,data.ride.startMs+end*1000)}
                    onWarmupChanged?.invoke()
                    warmupConfirm=false
                    back()
                } catch(_:android.database.SQLException) {warmupError=true}
                finally {savingWarmup=false}
            }
        }) {Text(if(savingWarmup)"正在保存…" else "保存")}},
        dismissButton={TextButton(enabled=!savingWarmup,onClick={warmupConfirm=false;warmupError=false}) {Text("取消")}})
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
            if(title=="时段分析" && data.endSec>0)item(key="rangeControl"){
                HistoryRangeSelection(data.ride.id,0,data.endSec,start,end,
                    originLabel=if(onWarmupChanged==null)"从赛段起点计时" else "从骑行开始计时",open=openRange)
            }
            item {
                val canSave = remember(samples) { routeSegments(samples).any { it.size > 1 } }
                Row {
                    if(canSave) TextButton(onClick=saveSegment) {Text("截取赛段")}
                    if(onWarmupChanged != null && end in 1 until data.endSec) TextButton(onClick={warmupConfirm=true}) {Text("设为热身终点")}
                }
            }
            if(!hasReadings) {
                item(key="emptyRange",contentType="empty") {
                    if(choosingRange) HistoryRangeSelection(data.ride.id,0,data.endSec,start,end,
                        originLabel = if (onWarmupChanged == null) "从赛段起点计时" else "从骑行开始计时") {from,to->
                        choosingRange=false
                        openRange(from,to)
                    }
                    else Panel {
                        Section("这段时间没有可分析的数据")
                        Label("暂停骑行或设备未记录读数时，这里会留空。")
                        if(data.endSec>0 && title!="时段分析") OutlinedButton(onClick={choosingRange=true},shape=RoadShape.control,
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

@Composable internal fun SlimStat(title: String, value: String, unit: String, modifier: Modifier, darkPanel: Boolean = false) {
    val main = if (darkPanel) Color.White else rc.ink
    val muted = if (darkPanel) instrumentMuted else rc.muted
    Column(modifier) {
        Caption(title,12,muted)
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            ReportNumber(value,22,main)
            if (value != "—" && unit.isNotEmpty()) Caption(unit,10,muted,Modifier.padding(bottom=2.dp))
        }
    }
}

@Composable private fun TrainingLapCard(item: TrainingLap,focus: () -> Unit) {
    val lap = item.lap
    Surface(shape=RoadShape.card,color=rc.surface) {
        Column(Modifier.fillMaxWidth().clickable(role=Role.Button,onClickLabel="打开第 ${lap.number} 圈分析",onClick=focus)
            .padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                Text("第 ${lap.number} 圈",Modifier.weight(1f),color=rc.ink,fontSize=16.sp,fontWeight=FontWeight.SemiBold)
                Text(clockText(lap.movingSec),color=rc.muted,fontSize=13.sp)
                RoadChevron(rc.muted,Modifier.size(20.dp).rotate(-90f))
            }
            val summary=listOfNotNull(decimal(lap.distanceM/1000,2)+" km",
                item.power?.let { "平均实测功率 "+decimal(it,0)+" W" },
                item.heart?.let { "平均心率 "+decimal(it,0)+" bpm" })
            Text(summary.joinToString(" · "),
                color=rc.muted,fontSize=12.sp,lineHeight=18.sp)
        }
    }
}
