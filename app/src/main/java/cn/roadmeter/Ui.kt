package cn.roadmeter

import android.content.SharedPreferences
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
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
internal fun decimal(v:Double?, digits:Int=1) = if(v==null || !v.isFinite()) "—" else String.format(Locale.US,"%." + digits + "f",v)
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
@Composable internal fun Digits(text:String,size:Int,color:Color=rc.ink,modifier:Modifier=Modifier) =
    Text(text,modifier,color=color,fontSize=size.sp,lineHeight=(size+3).sp,fontWeight=FontWeight.Bold,
        fontFamily=FontFamily.SansSerif,maxLines=1,softWrap=false,letterSpacing=(-0.4).sp,
        style=androidx.compose.ui.text.TextStyle(fontFeatureSettings="tnum"))
@Composable internal fun Panel(m:Modifier=Modifier,content:@Composable ColumnScope.()->Unit) {
    Column(m.fillMaxWidth().clip(round).background(rc.surface).padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp),content=content)
}
@Composable internal fun Action(text:String,onClick:()->Unit,m:Modifier=Modifier,primary:Boolean=false) {
    val bg=if(primary) rc.green else rc.surface
    val fg=if(primary) rc.onGreen else rc.ink
    Box(m.heightIn(min=48.dp).clip(RoadShape.control).background(bg)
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
@Composable internal fun Choices(items:List<String>, current:Int, changed:(Int)->Unit, m:Modifier=Modifier) {
    Row(m.fillMaxWidth().clip(RoadShape.control).background(rc.surface).selectableGroup().padding(3.dp)) {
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
    val panels=rememberSaveable(saver=MainPanels.Saver){MainPanels()}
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
                    refresh++
                    if(fromDebug) {
                        if(panels.current=="diagnostics")openPanel("debugDemo:$id")
                    } else detail=id
                } catch(error:Exception) {demoError=error.localizedMessage ?: "暂时无法打开示例，请重试"}
                finally {creatingDemo=false}
            }
        }
    }
    val pageStates=rememberSaveableStateHolder()
    val tabKey="tab:$tab"
    fun openTab(next:Int) { tabs.select(next) }
    val rootDialogOpen=editProfile || activity.incomingCourse!=null || creatingDemo || demoError!=null
    SideEffect {
        observeHome=live.state=="idle" && panel==null && detail==null && tab==0
        observeRealtime=live.state!="idle" || panel in setOf("prepare","prepareDevices","gnss","weather") ||
            panel==null && detail==null && tab in 0..1
        monitor?.screen(when {
            panel!=null -> panel!!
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
        if(panel=="prepare")activity.prepareRide()
    }
    LaunchedEffect(live.state,live.rideId) {
        if(live.state!="idle") { prevId=live.rideId; detail=null;if(panel=="prepare")clearPanels() }
        else if(prevId!=null) { clearPanels();detail=prevId;prevId=null;openTab(2);refresh++ }
    }
    var history by remember { mutableStateOf(emptyList<Ride>()) }
    var historyLoaded by remember { mutableStateOf(false) }
    LaunchedEffect(refresh,live.state) {
        if(live.state=="idle") {
            history=withContext(Dispatchers.IO){e.store.history()}
            historyLoaded=true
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
                    RideScreen(e,live,prefs,onGnss={openPanel("gnss")},onEnvironment={openPanel("weather")},mapActive=panel==null,
                        onCourses={openPanel("courses")},onOpenDebug={openPanel("diagnostics")})
                } else {
                    BackHandler(enabled=tab!=0 && tabs.showBar(detail,panel,rootDialogOpen)) { openTab(0) }
                    BackHandler(enabled=detail!=null && panel==null && !rootDialogOpen) { detail=null }
                    Box(Modifier.weight(1f).pageEntrance(detail ?: tab, if (detail == null) 0 else 1)) {
                        val visibleId=detail
                        if(visibleId!=null) key(visibleId) {
                            HistoryDetail(e.store,visibleId,prefs.getInt("ftp",0),
                                onBack={detail=null},onExport={activity.exportFit(visibleId)},onDelete={detail=null;refresh++},onChanged={refresh++},
                                summary=remember(history,visibleId) {history.firstOrNull { it.id==visibleId }})
                        } else pageStates.SaveableStateProvider(tabKey) {
                            when(tab) {
                                0 -> CyclingHome(e.ble.powerName,e.ble.powerStatus,e.ble.hrName,e.ble.hrStatus,live,history,{openTab(1);tabs.devices.requestScan()}, {openPanel("prepare")}, {detail=it},{openPanel("gnss")},{openPanel("weather")},onConnectSaved=activity::connectSavedSensors,energyStore=e.store,allHistory={openTab(2)},
                                    onDevice={openTab(1);tabs.devices.openDevice(it)},lowBatteryThreshold=prefs.getInt("peripheralBatteryLimit",20))
                                1 -> DeviceScreen(e.ble,rev,{activity.requestSensors()},{openTab(0)},activity::connectSavedSensors,navigation=tabs.devices)
                                2 -> HistoryScreen(history,{detail=it},onDemo=openDemo,loaded=historyLoaded,store=e.store)
                                else -> Settings(prefs,tabs.settingsArea,{tabs.settingsArea=it},onMaps={openPanel("maps")},onCourses={openPanel("courses")},onProfile={editProfile=true},onDiagnostics={openPanel("diagnostics")},debugEnabled=debugEnabled,onBattery={openPanel("battery")},onCapabilities={openPanel("capabilities")},onFocus={openPanel("focus")})
                            }
                        }
                    }
                    if(tabs.showBar(detail,panel,rootDialogOpen)) {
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
                if(visiblePanel=="prepare")activity.cancelRidePreparation()
                popPanel()
              }
              ActivityFullscreenLayer(activity,onDismiss=closePanel,screenName=visiblePanel,immersive=false) {
                panelStates.SaveableStateProvider(visiblePanel) {
                Box(Modifier.fillMaxSize().background(colors.bg).then(panelMotion).safeDrawingPadding().imePadding()) {
                    if(visiblePanel=="prepare") RidePreparationScreen(e,live,rev,activity::startRide,
                        activity::retryPreparationSensors,activity::requestPrecision,activity::openLocationSettings,
                        onDevices={openPanel("prepareDevices")},onBack=closePanel,canRecord=activity.canStartRide(),onCourses={openPanel("prepareCourses")})
                    else if(visiblePanel in setOf("courses","prepareCourses")) CoursesScreen(
                        e.course, riding=live.rideId!=null, pickingForRide=visiblePanel=="prepareCourses" || live.rideId!=null,
                        onBack=closePanel,
                        onPrepareRide={openPanel("prepare")}
                    )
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
                            onExport={activity.exportFit(id)},onDelete={closePanel();refresh++},onChanged={refresh++})
                    }
                    else OfflineMapManager(closePanel)
                }
              }
              }
            }}
            activity.incomingCourse?.let { uri -> key(uri) {
                IncomingCourseDialog(uri, e.course, live.rideId != null, activity::closeIncomingCourse)
            } }
            if(editProfile) RiderProfileDialog(prefs){editProfile=false;profileRevision++}
            if(creatingDemo) AlertDialog(onDismissRequest={},title={Text("正在准备示例")},
                text={Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {LinearProgressIndicator(Modifier.fillMaxWidth());Text("体验一次完整骑行的路线与分析。示例不会计入你的骑行统计。")}},confirmButton={})
            demoError?.let { error -> AlertDialog(onDismissRequest={demoError=null},title={Text("示例暂未打开")},
                text={Text(error)},confirmButton={TextButton(onClick={demoError=null}) {Text("知道了")} }) }
        }
    }
}

@Composable private fun Home(powerName:String?,powerStatus:String,hrName:String?,hrStatus:String,live:Live,last:Ride?,devices:()->Unit,start:()->Unit,view:(Long)->Unit,onGnss:()->Unit) {
    Page {
        Head("踏风",dateText(System.currentTimeMillis(),"M月d日  EEEE"))
        Box(Modifier.fillMaxWidth().heightIn(min=190.dp).clip(round).background(rc.hero)) {
            RideContours(Modifier.matchParentSize())
            Column(Modifier.fillMaxWidth().padding(20.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                Text("准备出发",color=Color.White,fontSize=28.sp,fontWeight=FontWeight.SemiBold)
                Row(Modifier.fillMaxWidth().heightIn(min=48.dp).clip(RoundedCornerShape(8.dp))
                    .clickable(role=Role.Button,onClick=onGnss).padding(horizontal=3.dp),
                    horizontalArrangement=Arrangement.spacedBy(7.dp),verticalAlignment=Alignment.CenterVertically) {
                    RideIcon("gps",ice,Modifier.size(17.dp))
                    Text(live.gpsStatus,Modifier.weight(1f),color=Color.White,fontSize=14.sp)
                    Text("卫星状态  ›",color=ice,fontSize=14.sp,fontWeight=FontWeight.Bold)
                }
                Spacer(Modifier.height(7.dp))
                Action("开始骑行",start,Modifier.fillMaxWidth(),true)
            }
        }
        Section("传感器")
        Panel {
            DeviceSummary("功率计",powerName,powerStatus,live.power?.let { it.toString()+" W" })
            HorizontalDivider(color=rc.line)
            DeviceSummary("心率",hrName,hrStatus,live.hr?.let { it.toString()+" bpm" })
            Action(if(powerName==null && hrName==null) "添加骑行设备" else "管理与检测设备",devices,Modifier.fillMaxWidth())
        }
        if(last!=null) {
            Section("最近骑行")
            RideRow(last){view(last.id)}
        }
    }
}
@Composable internal fun DeviceSummary(role:String,name:String?,status:String,value:String?) {
    Row(verticalAlignment=Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(role,color=rc.ink,fontSize=17.sp,fontWeight=FontWeight.Bold)
            Label(listOfNotNull(name,status.takeIf { it.isNotBlank() }).joinToString(" · ").ifBlank { "未配对" })
        }
        if(value!=null) Digits(value,20,rc.green)
    }
}
