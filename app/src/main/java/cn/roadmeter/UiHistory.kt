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
            Label("计时 "+clockText(r.movingSec)+(r.avgPower?.let { "   ·   均功率 "+decimal(it,0)+" W" } ?: ""))
        }
        RoadChevron(rc.muted,Modifier.size(20.dp).rotate(-90f))
    }
}
@Composable internal fun HistoryScreen(rides:List<Ride>,open:(Long)->Unit,onDemo:(()->Unit)?=null,loaded:Boolean=true) {
    val real=remember(rides) { rides.filterNot { it.isSimulated } }
    LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(18.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        item(key="historyTitle",contentType="header") {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { Head("骑行历史") }
            }
        }
        if(!loaded) item(key="loading") { Label("正在读取骑行记录…") }
        else if(real.isEmpty()) item(key="historyEmpty",contentType="empty") { Panel {
            RoadSymbol(RoadIcon.Route,rc.green,Modifier.size(32.dp))
            Section("从一次出发开始")
            Label("保存骑行后，路线与每一次进步都会留在这里。")
            if(onDemo!=null) TextButton(onClick=onDemo,shape=RoadShape.control) {Text("查看示例活动")}
        } }
        else {
            if(real.isNotEmpty())item(key="historyTotals",contentType="summary") {
                val distance = remember(real) { real.sumOf { it.distanceM } }
                val active = remember(real) { real.sumOf { it.movingSec } }
                Panel {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Caption("骑行积累", 15, rc.ink, bold = true)
                        Spacer(Modifier.weight(1f))
                        Caption("${real.size} 次骑行", 12, rc.muted)
                    }
                    Row(horizontalArrangement=Arrangement.spacedBy(16.dp)) {
                        SlimStat("累计距离",decimal(distance/1000),"km",Modifier.weight(1f))
                        SlimStat("累计计时",clockText(active),"",Modifier.weight(1f))
                    }
                }
            }
            items(real,key={it.id},contentType={"ride"}) { r -> RideRow(r){open(r.id)} }
        }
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
        title = { Text("删除这次骑行？") }, text = { Text(error ?: "路线、分圈和传感器样本将从手机移除。") },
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
    val hasCourse=remember(data.route){data.route.any {it.size>1}}
    val courseTitle=ride.title?.trim()?.takeIf {it.isNotEmpty()} ?: dateText(ride.startMs,"yyyy-MM-dd HH-mm")+" 骑行"
    fun recordedCourse()=BikeCourse(courseTitle.take(256),data.route.filter {it.size>1}.map { segment->
        segment.map {RoutePoint(it.lat,it.gpsLongitude())}
    })
    val exportGpx=rememberCourseExporter {recordedCourse()}
    var savingCourse by remember(ride.id){mutableStateOf(false)}
    var showReplay by rememberSaveable(ride.id) { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var focusFrom by rememberSaveable(ride.id) { mutableLongStateOf(0L) }
    var focusTo by rememberSaveable(ride.id) { mutableLongStateOf(data.endSec) }
    var focusName by rememberSaveable(ride.id) { mutableStateOf("") }
    var focusLap by rememberSaveable(ride.id) { mutableStateOf<Int?>(null) }
    var focusPower by rememberSaveable(ride.id) { mutableStateOf(false) }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = if (initialTab == 1 && data.metrics.isNotEmpty()) 1 else 0)
    val detailStates=rememberSaveableStateHolder()
    var trainingExpanded by rememberSaveable(ride.id) {mutableStateOf(false)}
    var lapsExpanded by rememberSaveable(ride.id) {mutableStateOf(false)}
    var comparedMetrics by rememberSaveable(ride.id) { mutableStateOf(
        listOf(TrainingMetric.POWER,TrainingMetric.HEART,TrainingMetric.SPEED,TrainingMetric.ALTITUDE)
            .filter {it in data.metrics}.take(2).ifEmpty {data.metrics.take(2)}.map {it.name}) }
    val analysisCache=remember(data.ride.id,data.samples) { ReportTraceCache(data.samples) }
    val reportMetrics = remember(data.metrics) {data.metrics.filterNot {it.isEnvironment}}
    val environmentMetrics = remember(data.metrics) {data.metrics.filter {it.isEnvironment}}
    val hasPower=TrainingMetric.POWER in data.metrics
    val hasHeart=TrainingMetric.HEART in data.metrics
    val coreMetrics=remember(data.metrics) {listOf(TrainingMetric.SPEED,TrainingMetric.POWER,TrainingMetric.HEART,
        TrainingMetric.CADENCE,TrainingMetric.ALTITUDE,TrainingMetric.GRADE).filter {it in data.metrics}}
    val hasWeather = remember(data.samples) {
        data.samples.any { it.windSpeedMps != null || it.windFromDegrees != null || it.weatherCode != null }
    }
    val focusedSamples = remember(data, focusLap, focusFrom, focusTo) {
        val lap = focusLap?.let { number -> data.laps.firstOrNull { it.lap.number == number } }
        analysisSamplesInRange(data.samples, focusFrom, focusTo, lap)
    }
    fun focus(label: String, from: Long, to: Long, lapNumber: Int? = null, showPowerFirst: Boolean = false) {
        focusFrom = from.coerceIn(0, data.endSec)
        focusTo = to.coerceIn(focusFrom, data.endSec)
        focusName = label
        focusLap = lapNumber
        focusPower = showPowerFirst
    }
    ComparisonFullscreenHost(data,analysisCache,comparedMetrics,{comparedMetrics=it}) {
    val fullscreenVisible=LocalComparisonFullscreenVisible.current
    val openComparison=LocalComparisonFullscreenOpen.current
    BackHandler(focusName.isNotEmpty() && !showReplay) { focusName="" }
    AnimatedContent(targetState=focusName,transitionSpec={hierarchyMotion(targetState.isNotEmpty())},label="骑行分析层级") { analysis ->
    detailStates.SaveableStateProvider(if(analysis.isEmpty()) "overview" else "analysis") {
    if(analysis.isNotEmpty()) key(analysis,focusFrom,focusTo,focusLap) {
        AnalysisDetail(data,focusedSamples,analysis,focusFrom,focusTo,analysisCache,reportMetrics,
            environmentMetrics,hasWeather,focusPower,comparedMetrics,{comparedMetrics=it},
            openRange={from,to->focus("时段分析",from,to)}) {focusName=""}
    }
    else Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 58.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { RoadSymbol(RoadIcon.ChevronLeft,contentDescription="返回骑行历史") }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Caption(rideDisplayTitle(ride), 17, rc.ink, bold = true)
                Caption(dateText(ride.startMs,"M月d日 EEE  HH:mm"), 12, rc.muted)
            }
            Box {
                IconButton(onClick = { menu = true }) { RoadSymbol(RoadIcon.More,rc.muted,contentDescription="更多骑行操作") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if(onRename!=null)DropdownMenuItem(text = { Text("修改名称") }, onClick = {menu=false;onRename()})
                    DropdownMenuItem(text = { Text("导出 FIT") }, onClick = { menu = false; onExport() })
                    if(hasCourse) {
                        DropdownMenuItem(enabled=!savingCourse,text={Text("存为我的路书")},onClick={
                            menu=false;savingCourse=true
                            courseScope.launch {
                                val message=try {
                                    withContext(Dispatchers.IO) {CourseLibrary(context).save(recordedCourse())}
                                    "已存入我的路书"
                                } catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
                                  catch(_:Exception) {"路书未保存，请检查轨迹和可用空间。"}
                                finally {savingCourse=false}
                                android.widget.Toast.makeText(context,message,android.widget.Toast.LENGTH_LONG).show()
                            }
                        })
                        DropdownMenuItem(text={Text("导出 GPX 路书")},onClick={menu=false;exportGpx(courseTitle)})
                    }
                    DropdownMenuItem(text = { Text("删除骑行") }, onClick = { menu = false; onRemove() })
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
        HistoryMapSheet(ride.id,data.route.isNotEmpty(),listState,initialTab==1,!showReplay && !fullscreenVisible && focusName.isEmpty(),map={obscured,mapActive->
            Box(Modifier.fillMaxSize()) {
                MapSurface("full",data.route,Modifier.fillMaxSize(),samples=data.samples,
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
                if(hasCourse) Surface(Modifier.align(Alignment.TopEnd).padding(16.dp),shape=RoadShape.control,
                    color=rc.surface.copy(alpha=.96f),shadowElevation=1.dp) {
                    CourseFileMenu(courseTitle,exportGpx) {recordedCourse()}
                }
            }
        }) {
            item(key = "overview",contentType="overview") {
                HistoryOverview(data,analysisCache)
            }
            if(data.metrics.isNotEmpty())item(key="comparisonTool",contentType="tool") {
                HistoryComparisonEntry(comparedMetrics) {
                    openComparison?.invoke(ComparisonFullscreenRequest(0,data.endSec,0,data.samples.size,null,
                        comparedMetrics.firstOrNull().orEmpty(),true))
                }
            }
            if(data.metrics.isNotEmpty()) {
                item(key="trainingHeader",contentType="disclosure") {
                    HistoryDisclosure("深入分析",listOfNotNull(if(hasPower)"最佳持续功率" else null,
                        if(hasHeart)"心率分布" else null,"时段回看").joinToString(" · "),trainingExpanded) {trainingExpanded=!trainingExpanded}
                }
                if(trainingExpanded) {
                    if(hasPower)item(key="efforts", contentType="efforts") {
                        PowerDurationCard(data, analysisCache) { effort ->
                            focus(effortTitle(effort.seconds) + "最佳均功率", effort.startSec, effort.endSec, showPowerFirst = true)
                        }
                    }
                    if(data.endSec>0)item(key="range",contentType="range") {
                        HistoryRangeSelection(data.ride.id,0,data.endSec) {from,to->focus("时段分析",from,to)}
                    }
                    if(hasPower) {
                        item(key="output",contentType="output") {TrainingOutputSummary(data.samples,analysisCache)}
                    }
                    if(hasHeart)item(key="heartDistribution",contentType="heartDistribution") {HeartDistributionCard(data.samples,analysisCache)}
                }
            }
            items(coreMetrics,key={"metric-${it.name}"},contentType={"metric"}) {metric->
                MetricReportCard(data,data.samples,metric,0,data.endSec,analysisCache,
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
            if(ride.isSimulated)item(key="simulationNote",contentType="note") {
                Text("这条记录为合成演示，包含补给停车、分圈和设备断联；不计入真实骑行积累。路线与海拔不用于导航。",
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
    showPowerFirst:Boolean,selection:List<String>,selectMetrics:(List<String>)->Unit,openRange:(Long,Long)->Unit,back:()->Unit) {
    val hasReadings = remember(data,samples) {
        if(samples===data.samples) data.metrics.isNotEmpty() || hasWeather
        else hasAnalysisReadings(samples,data.metrics,hasWeather)
    }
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
            if(!hasReadings) {
                item(key="emptyRange",contentType="empty") {
                    if(choosingRange) HistoryRangeSelection(data.ride.id,0,data.endSec,start,end) {from,to->
                        choosingRange=false
                        openRange(from,to)
                    }
                    else Panel {
                        Section("这段时间没有可分析的数据")
                        Label("暂停骑行或设备未记录读数时，这里会留空。")
                        if(data.endSec>0) OutlinedButton(onClick={choosingRange=true},shape=RoadShape.control,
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
                MetricReportCard(data,samples,metric,start,end,cache)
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
            Text(decimal(lap.distanceM/1000,2)+" km · 均功率 "+decimal(item.power,0)+" W · 均心率 "+decimal(item.heart,0)+" bpm",
                color=rc.muted,fontSize=12.sp,lineHeight=18.sp)
        }
    }
}
