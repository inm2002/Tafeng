package cn.roadmeter

import android.content.SharedPreferences
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.*

internal val LocalRoadColors = staticCompositionLocalOf { RoadColors(false) }
internal val rc:RoadColors @Composable get() = LocalRoadColors.current
internal val round = RoadShape.card
internal fun decimal(v:Double?, digits:Int=1):String {
    if(v==null || !v.isFinite()) return "—"
    val text=String.format(Locale.US,"%." + digits + "f",v)
    // Remove negative zero only at the displayed precision, never from the reading.
    return if(text.startsWith("-") && text.none { it in '1'..'9' }) text.substring(1) else text
}
internal fun clockText(s:Long):String {
    val t=s.coerceAtLeast(0)
    return if(t>=3600) String.format(Locale.US,"%d:%02d:%02d",t/3600,t/60%60,t%60)
    else String.format(Locale.US,"%02d:%02d",t/60,t%60)
}
internal fun dateText(ms:Long, format:String="M月d日  HH:mm") = SimpleDateFormat(format,Locale.CHINA).format(Date(ms))
internal fun gradeText(v:Double?) = if(v!=null && v>=0.05) "+" + decimal(v) else decimal(v)
@Composable internal fun Head(title:String, sub:String?=null) {
    Column(verticalArrangement=Arrangement.spacedBy(4.dp)) {
        Text(title,color=rc.ink,fontWeight=FontWeight.SemiBold,fontSize=26.sp)
        if(sub!=null) Text(sub,color=rc.muted,fontSize=14.sp)
    }
}
@Composable internal fun Label(text:String,modifier:Modifier=Modifier,color:Color=rc.muted) =
    Text(text,modifier,color=color,fontSize=13.sp,fontWeight=FontWeight.Medium)
@Composable internal fun Digits(text:String,size:Int,modifier:Modifier=Modifier,color:Color=rc.ink) =
    Text(text,modifier,color=color,fontSize=size.sp,lineHeight=(size+3).sp,fontWeight=FontWeight.Bold,
        fontFamily=FontFamily.SansSerif,maxLines=1,softWrap=false,letterSpacing=(-0.4).sp,
        style=androidx.compose.ui.text.TextStyle(fontFeatureSettings="tnum"))
@Composable internal fun Panel(modifier:Modifier=Modifier,content:@Composable ColumnScope.()->Unit) {
    Column(modifier.fillMaxWidth().clip(round).background(rc.surface).padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp),content=content)
}
@Composable internal fun Action(text:String,onClick:()->Unit,modifier:Modifier=Modifier,primary:Boolean=false) {
    val bg=if(primary) rc.green else rc.surface
    val fg=if(primary) rc.onGreen else rc.ink
    Box(modifier.heightIn(min=48.dp).clip(RoadShape.control).background(bg)
        .border(1.dp,if(primary) bg else rc.line,RoadShape.control)
        .clickable(role=Role.Button,onClick=onClick).padding(horizontal=10.dp,vertical=8.dp),contentAlignment=Alignment.Center) {
        Text(text,color=fg,fontSize=15.sp,fontWeight=FontWeight.Bold,maxLines=1)
    }
}
@Composable internal fun Section(text:String) = Text(text,color=rc.ink,fontWeight=FontWeight.SemiBold,fontSize=17.sp)
@Composable internal fun ValueRow(label:String,value:String) {
    Row(Modifier.fillMaxWidth().heightIn(min=32.dp),verticalAlignment=Alignment.CenterVertically) {
        Label(label,Modifier.weight(1f))
        Text(value,color=rc.ink,fontWeight=FontWeight.SemiBold,fontSize=15.sp)
    }
}
@Composable internal fun Page(content:@Composable ColumnScope.()->Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal=18.dp,vertical=18.dp),
        verticalArrangement=Arrangement.spacedBy(16.dp),content=content)
}
@Composable internal fun Choices(items:List<String>, current:Int, changed:(Int)->Unit, modifier:Modifier=Modifier) {
    Row(modifier.fillMaxWidth().clip(RoadShape.control).background(rc.surface).selectableGroup().padding(3.dp)) {
        items.forEachIndexed { i,label ->
            val sel=i==current
            Box(Modifier.weight(1f).heightIn(min=48.dp).clip(RoadShape.small)
                .background(if(sel) rc.ink else rc.surface).selectable(selected=sel,role=Role.Tab,onClick={changed(i)}),contentAlignment=Alignment.Center) {
                Text(label,color=if(sel) rc.bg else rc.muted,fontWeight=if(sel) FontWeight.Bold else FontWeight.Medium,fontSize=14.sp)
            }
        }
    }
}

@Composable fun RoadApp(activity:MainActivity) {
    ObserveUiComposition("road_app")
    val e=remember { Engine.get(activity) }
    val updates=remember(activity){androidx.lifecycle.ViewModelProvider(activity)[ProjectUpdateModel::class.java]}
    val prefs=remember { activity.getSharedPreferences("settings",0) }
    var theme by remember { mutableStateOf(prefs.getString("theme","system") ?: "system") }
    var rev by remember { mutableIntStateOf(0) }
    var observeRealtime by remember { mutableStateOf(true) }
    var observeHome by remember { mutableStateOf(true) }
    DisposableEffect(e) {
        var previousState=e.live.state
        var previousRide=e.live.rideId
        var previousHome=homeDisplayKey(e.live,e.ble.powerName,e.ble.powerStatus,e.ble.hrName,e.ble.hrStatus)
        val changed:()->Unit={
            val current=e.live
            val nextHome=homeDisplayKey(current,e.ble.powerName,e.ble.powerStatus,e.ble.hrName,e.ble.hrStatus)
            if(activity.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) &&
                ((if(observeHome) nextHome!=previousHome else observeRealtime) || current.state!=previousState || current.rideId!=previousRide))rev++
            previousState=current.state;previousRide=current.rideId
            previousHome=nextHome
        }
        val lifecycleObserver=androidx.lifecycle.LifecycleEventObserver { _,event ->
            if(event==androidx.lifecycle.Lifecycle.Event.ON_START)rev++
        }
        activity.lifecycle.addObserver(lifecycleObserver)
        e.addListener(changed)
        val prefListener=SharedPreferences.OnSharedPreferenceChangeListener { _,k -> if(k=="theme") theme=prefs.getString("theme","system") ?: "system" }
        prefs.registerOnSharedPreferenceChangeListener(prefListener)
        onDispose { e.removeListener(changed); prefs.unregisterOnSharedPreferenceChangeListener(prefListener);activity.lifecycle.removeObserver(lifecycleObserver) }
    }
    val dark=when(theme) {"light"->false;"dark"->true;else->isSystemInDarkTheme()}
    val colors=remember(dark) { RoadColors(dark) }
    LaunchedEffect(dark) {
        val systemBars=androidx.core.view.WindowCompat.getInsetsController(activity.window,activity.window.decorView)
        systemBars.isAppearanceLightStatusBars=!dark
        systemBars.isAppearanceLightNavigationBars=!dark
    }
    val palette=remember(colors) { colors.materialScheme() }
    val live=remember(rev) { e.live }
    val debugEnabled=e.diagnostics.detailedMode
    val monitor=e.diagnostics.performance
    ObserveActivityPerformance(activity,monitor)
    val tabs=rememberSaveable(saver=MainTabNavigation.Saver){MainTabNavigation()}
    val tab=tabs.selected
    val panelSaver=remember(e) { MainPanels.saver { e.course.selected.value?.entry?.id } }
    val panels=rememberSaveable(saver=panelSaver){MainPanels()}
    val panel=panels.current
    val panelStates=rememberSaveableStateHolder()
    fun openPanel(next:String) {
        val old=panels.path
        panels.open(next)
        for(closed in old-panels.path.toSet()) panelStates.removeState(closed)
    }
    fun popPanel() {
        panels.current?.let(panelStates::removeState)
        panels.back()
    }
    fun clearPanels() {
        panels.path.forEach(panelStates::removeState)
        panels.clear()
    }
    var detail by rememberSaveable { mutableStateOf<Long?>(null) }
    var refresh by rememberSaveable { mutableIntStateOf(0) }
    var journal by remember { mutableStateOf(JournalSnapshot()) }
    fun refreshHistory(removed: Ride? = null) {
        journal = if (removed == null) journal.copy(read = JournalRead.Loading) else journal.without(removed)
        refresh++
    }
    var prevId by rememberSaveable { mutableStateOf<Long?>(null) }
    var editProfile by rememberSaveable { mutableStateOf(false) }
    var profileRevision by remember { mutableIntStateOf(0) }
    RideImmersiveMode(activity,enabled=live.state in setOf("recording","paused","autoPaused") &&
        panel==null && !editProfile)
    val scope=rememberCoroutineScope()
    var creatingDemo by remember { mutableStateOf(false) }
    var demoError by remember { mutableStateOf<String?>(null) }
    val openDemo:()->Unit={
        if(!creatingDemo) {
            creatingDemo=true
            val fromDebug=panels.current=="diagnostics"
            scope.launch {
                try {
                    val id=withContext(Dispatchers.IO) {DemoRides.create(e.store)}
                    e.diagnostics.event("user","demo_opened",mapOf("demoRideId" to id))
                    refreshHistory()
                    if(fromDebug) {
                        if(panels.current=="diagnostics")openPanel("debugDemo:$id")
                    } else detail=id
                } catch(cancel:CancellationException) { throw cancel }
                catch(_:Exception) {demoError="暂时无法打开示例，请稍后重试。"}
                finally {creatingDemo=false}
            }
        }
    }
    val pageStates=rememberSaveableStateHolder()
    var openAllHistory by rememberSaveable { mutableStateOf(false) }
    val tabKey="tab:$tab"
    fun openTab(next:Int) { tabs.select(next) }
    fun hasRootDialog()=editProfile || activity.incomingCourse!=null || creatingDemo || demoError!=null
    val rootDialogOpen=hasRootDialog()
    if (activity.focusSettingsRequested && !rootDialogOpen) {
        LaunchedEffect(Unit) {
            openPanel("focus")
            activity.focusSettingsOpened()
        }
    }
    SideEffect {
        observeHome=live.state=="idle" && panel==null && detail==null && tab==0
        observeRealtime=live.state!="idle" || panel in setOf("prepare","prepareDevices","gnss","weather") ||
            panel==null && detail==null && tab in 0..1
        monitor?.screen(when {
            panel!=null -> panel
            live.state!="idle" -> "riding"
            detail!=null -> "history_detail"
            else -> listOf("home","devices","history","settings").getOrElse(tab){"unknown"}
        },live.state,detail ?: live.rideId)
    }
    LaunchedEffect(tab,panel,detail) {
        rev++
        e.diagnostics.event("ui","navigation",mapOf("tab" to tab,"panel" to panel,"detailRideId" to detail))
    }
    LaunchedEffect(tab,detail,live.state,panel) {
        activity.setRidePreview(live.state=="idle" && (panel in setOf("prepare","prepareDevices","prepareCourses","gnss","weather") || panel==null && detail==null && tab==0),
            full=panel in setOf("prepare","prepareDevices","prepareCourses","gnss","weather"))
    }
    LaunchedEffect(panel) {
        if(panel=="prepare") {
            activity.prepareRide()
            withFrameNanos { }
            if(e.preparingRide && e.live.state=="idle") {
                val app = activity.applicationContext
                withContext(Dispatchers.IO) { prepareRideMapProvider(app) }
            }
        }
    }
    LaunchedEffect(live.state,live.rideId) {
        if(live.state!="idle") { prevId=live.rideId; detail=null;if(panel=="prepare")clearPanels() }
        else if(prevId!=null) {
            clearPanels()
            // Only a committed save opens history. The activity that requested a discard
            // may have been recreated while the write was in progress.
            val saved = prevId == e.lastSavedRideId
            detail = prevId.takeIf { saved }
            prevId = null
            if (saved) openAllHistory = true
            openTab(if (saved) 2 else 0)
            refreshHistory()
        }
    }
    val history=journal.rides
    val historyFailed=journal.read==JournalRead.Failed
    LaunchedEffect(refresh,live.state,BackupTransfers.restored) {
        if(live.state=="idle") {
            val request=refresh
            try {
                val rows=withContext(Dispatchers.IO){e.store.history()}
                // A delete may have invalidated this read before recomposition cancels the effect.
                if(request==refresh) journal=JournalSnapshot(rows,JournalRead.Ready)
            } catch(_:android.database.SQLException) {
                if(request==refresh) journal=journal.copy(read=JournalRead.Failed)
            }
        }
    }
    MaterialTheme(colorScheme=palette,shapes=RoadShape.material) {
        CompositionLocalProvider(LocalProjectUpdate provides updates,LocalRoadColors provides colors, LocalContentColor provides colors.ink) {
            val updateHome=live.state=="idle" && panel==null && tab==0 && detail==null && !rootDialogOpen
            LaunchedEffect(updateHome) { if(updateHome) updates.check(manual=false) }
            if(live.state=="idle" && !rootDialogOpen && panel==null && (updateHome || tabs.settingsArea==SettingsArea.About)) ProjectUpdateDialog(updates)
            val baseSemantics=if(panel==null)Modifier else Modifier.clearAndSetSemantics {}
            Column(Modifier.fillMaxSize().then(baseSemantics).background(colors.bg).safeDrawingPadding()) {
                if(live.state!="idle") {
                    // Recovery stops live updates. Recreate the dashboard on that boundary
                    // so a dismissed dialog cannot leave its paused controls on screen.
                    key(live.rideId,live.startMs,live.state=="recovery") {
                        RideScreen(e,live,prefs,onGnss={openPanel("gnss")},onEnvironment={openPanel("weather")},mapActive=panel==null,
                            onCourses={openPanel("courses")},onOpenDebug={openPanel("diagnostics")},onDiscard=e::discard)
                    }
                } else {
                    BackHandler(enabled=tab!=0 && tabs.showBar(detail,panel,rootDialogOpen)) { openTab(0) }
                    BackHandler(enabled=detail!=null && panel==null && !rootDialogOpen) { detail=null }
                    if(historyFailed && detail==null && tab in setOf(0,2)) {
                        Row(Modifier.fillMaxWidth().background(rc.tint).padding(horizontal=16.dp),
                            verticalAlignment=Alignment.CenterVertically) {
                            Text(if(journal.available)"记录未能刷新，显示上次结果" else "未能读取骑行记录",
                                Modifier.weight(1f),color=rc.warning,fontSize=14.sp)
                            TextButton(onClick={refreshHistory()}) { Text("重试") }
                        }
                    }
                    Box(Modifier.weight(1f).pageEntrance(detail ?: tab, if (detail == null) 0 else 1)) {
                        val visibleId=detail
                        if(visibleId!=null) key(visibleId) {
                            HistoryDetail(e.store,visibleId,prefs.getInt("ftp",0),
                                onBack={detail=null},onExport=activity::exportFit,onDelete={refreshHistory(it);detail=null},onChanged={refreshHistory()},
                                repeatRide=RepeatRideAction(e.course,stillHere={
                                    detail==visibleId && panels.current==null && !hasRootDialog() &&
                                        activity.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) &&
                                        e.live.state=="idle" && e.live.rideId==null && !e.live.operationPending
                                },prepare={openPanel("prepare")}),
                                summary=remember(history,visibleId) {history.firstOrNull { it.id==visibleId }})
                        } else pageStates.SaveableStateProvider(tabKey) {
                            when(tab) {
                                0 -> {
                                    val selectedCourse by e.course.selected.collectAsState()
                                    val target by e.course.segments.selectedChallenge.collectAsState()
                                    val supportsSensors=rememberSensorSupport()
                                    CyclingHome(e.ble.powerName,e.ble.powerStatus,e.ble.hrName,e.ble.hrStatus,live,history,
                                        {if(supportsSensors)tabs.openHomePairing() else openTab(1)},
                                        {openPanel("prepare")}, {detail=it},{openPanel("gnss")},{openPanel("weather")},
                                        onConnectSaved=if(e.ble.hasReconnectableDevice) activity::connectSavedSensors else null,
                                        energyStore=e.store,allHistory={openAllHistory=true;openTab(2)},
                                        onDevice={tabs.openHomeSensor(it,e.ble.selectedAddress(it)!=null)},
                                        lowBatteryThreshold=prefs.getInt("peripheralBatteryLimit",20),
                                        course=selectedCourse?.entry,hasTarget=target!=null,onCourses={openPanel("homeCourses")},
                                        onClearSelection={if(selectedCourse!=null)e.course.clear() else e.course.segments.pendingChallenge=null},
                                        historyAvailable=journal.available,supportsSensors=supportsSensors)
                                }
                                1 -> DeviceScreen(e.ble,rev,{activity.requestSensors()},{openTab(0)},activity::connectSavedSensors,navigation=tabs.devices)
                                2 -> HistoryScreen(history,{detail=it},onDemo=openDemo,loaded=journal.available,readFailed=historyFailed,store=e.store,
                                    openAll=openAllHistory,onOpenAllHandled={openAllHistory=false},onScores={openPanel("scores")})
                                else -> Settings(prefs,tabs.settingsArea,{tabs.settingsArea=it},onMaps={openPanel("maps")},onCourses={openPanel("courses")},onProfile={editProfile=true},onDiagnostics={openPanel("diagnostics")},debugEnabled=debugEnabled,onBattery={openPanel("battery")},onCapabilities={openPanel("capabilities")},onFocus={openPanel("focus")})
                            }
                        }
                    }
                    // Keep covered pages at their normal height. Growing the viewport under
                    // a dialog clamps the settings scroll position by one bottom bar.
                    val settingsBehindOverlay = tab == 3 && detail == null && tabs.settingsArea?.isDialog != false
                    if(settingsBehindOverlay || tabs.showBar(detail,panel?.takeUnless { it=="prepare" || it=="scores" },rootDialogOpen)) {
                        HorizontalDivider(color=colors.line)
                        Row(Modifier.fillMaxWidth().background(rc.bg).selectableGroup(),horizontalArrangement=Arrangement.SpaceEvenly) {
                            listOf("骑行","设备","历史","设置").forEachIndexed { i,t ->
                                Column(Modifier.weight(1f).heightIn(min=56.dp).selectable(selected=i==tab,role=Role.Tab,onClick={openTab(i)}).padding(vertical=4.dp),
                                    horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center) {
                                    NavIcon(i,i==tab)
                                    Text(t,fontSize=12.sp,color=if(i==tab) rc.ink else rc.muted,fontWeight=if(i==tab) FontWeight.Bold else FontWeight.Normal)
                                }
                            }
                        }
                    }
                }
            }
            val panelMotion = Modifier.pageEntrance(panel,panels.path.size)
            panel?.let {visiblePanel -> key(visiblePanel) {
              val closePanel:()->Unit={
                if(panels.current==visiblePanel) {
                    if(visiblePanel=="prepare")activity.cancelRidePreparation()
                    popPanel()
                }
              }
              if(visiblePanel=="prepare") {
                panelStates.SaveableStateProvider(visiblePanel) {
                    RidePreparationSheet(e,live,rev,activity::startRide,
                        activity::retryPreparationSensors,activity::requestPrecision,activity::openLocationSettings,
                        onDevices={openPanel("prepareDevices")},onBack=closePanel,canRecord=activity.canStartRide(),
                        onCourses={openPanel("prepareCourses")},onGnss={openPanel("gnss")})
                }
              } else ActivityFullscreenLayer(activity,onDismiss=closePanel,screenName=visiblePanel,immersive=false) {
                panelStates.SaveableStateProvider(visiblePanel) {
                Box(Modifier.fillMaxSize().background(colors.bg).then(panelMotion).safeDrawingPadding().imePadding()) {
                    if(visiblePanel in setOf("courses","prepareCourses","homeCourses")) CoursesScreen(
                        e.course, riding=live.rideId!=null, pickingForRide=visiblePanel!="courses" || live.rideId!=null,
                        onBack=closePanel,
                        onPrepareRide={openPanel("prepare")}
                    )
                    else if(visiblePanel=="scores") ScoreBrowser(e.course,e.store,closePanel)
                    else if(visiblePanel=="prepareDevices") DeviceScreen(e.ble,rev,activity::requestSensors,closePanel,
                        activity::connectSavedSensors,onFinishPreparation=closePanel)
                    else if(visiblePanel=="gnss") GnssScreen(e,rev,activity::requestPrecision,closePanel)
                    else if(visiblePanel=="capabilities") DeviceCapabilitiesScreen(closePanel)
                    else if(visiblePanel=="focus") RideFocusScreen(closePanel)
                    else if(visiblePanel=="weather") EnvironmentScreen(live,remember(profileRevision,live.rideId){e.physicsProfile()},
                        refresh={e.refreshWeather()},editProfile={editProfile=true},close=closePanel)
                    else if(visiblePanel=="battery") BatteryAnalysisScreen(e.store,closePanel)
                    else if(visiblePanel=="diagnostics") DiagnosticsScreen(e,live,activity.diagnosticExportBusy,activity.diagnosticExportStatus,
                        debugEnabled=debugEnabled, onDebugMode=e::setDebugMode,
                        onExport=activity::exportDiagnostics,onDemo=openDemo,close=closePanel)
                    else if(visiblePanel.startsWith("debugDemo:")) {
                        val id=visiblePanel.substringAfter(':').toLong()
                        HistoryDetail(e.store,id,prefs.getInt("ftp",0),onBack=closePanel,
                            onExport=activity::exportFit,onDelete={refreshHistory(it);closePanel()},onChanged={refreshHistory()})
                    }
                    else OfflineMapManager(closePanel)
                }
              }
              }
            }}
            activity.incomingCourse?.let { uri -> key(uri) {
                IncomingCourseDialog(uri, e.course, live.rideId != null, activity::closeIncomingCourse)
            } }
            if(editProfile) RiderProfileEditor(prefs){editProfile=false;profileRevision++}
            if(creatingDemo) AlertDialog(onDismissRequest={},title={Text("正在准备示例")},
                text={Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {LinearProgressIndicator(Modifier.fillMaxWidth());Text("体验一次完整骑行的路线与分析。示例不会计入你的骑行统计。")}},confirmButton={})
            demoError?.let { error -> AlertDialog(onDismissRequest={demoError=null},title={Text("示例暂未打开")},
                text={Text(error)},confirmButton={TextButton(onClick={demoError=null}) {Text("知道了")} }) }
        }
    }
}
