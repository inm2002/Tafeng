package cn.roadmeter

import android.content.SharedPreferences
import android.view.HapticFeedbackConstants
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.pager.PagerState
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val RaceFont = FontFamily(Font(R.font.barlow_condensed_semibold_italic))
// The primary dial stays on its own dark face in both modes. The readout grid follows rc.surface.
internal val ember = fieldOrange
internal val ice = Color(0xFFB6D0A9)
internal val instrument = Color(0xFF1B2B23)
internal val instrumentMuted = Color(0xFFC0CBBD)

@Composable internal fun Caption(value:String, size:Int, color:Color, modifier:Modifier=Modifier,
                                bold:Boolean=false) {
    Text(value, modifier, color=color, fontSize=size.sp, lineHeight=(size+3).sp,
        maxLines=1, softWrap=false, overflow=TextOverflow.Ellipsis,
        fontWeight=if(bold) FontWeight.Bold else FontWeight.Medium)
}

@Composable internal fun Numeral(value:String, size:Float, color:Color, modifier:Modifier=Modifier) {
    Text(value, modifier, color=color, style=TextStyle(fontFamily=RaceFont, fontSize=size.sp,
        lineHeight=(size*1.06f).sp, fontFeatureSettings="tnum", letterSpacing=0.sp),
        maxLines=1, softWrap=false)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun RideScreen(e:Engine,l:Live,p:SharedPreferences, onGnss:()->Unit,onEnvironment:()->Unit,
                                    mapActive:Boolean=true,onCourses:(()->Unit)?=null,onOpenDebug:(()->Unit)?=null,
                                    onDiscard:(()->Unit)?=null) {
    var overviewRequest by remember(l.rideId,l.state) { mutableIntStateOf(0) }
    var showBattery by remember(l.rideId) {mutableStateOf(false)}
    val meterVisible=mapActive && !showBattery
    RideFocusVisibility(meterVisible)
    val quotaNotice=l.weatherQuotaRideNotice
    var lastQuotaNotice by rememberSaveable(l.rideId) {mutableStateOf(quotaNotice)}
    val context=LocalContext.current
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(l.rideId,quotaNotice) {
        if(quotaNotice!=lastQuotaNotice && quotaNotice!=null && l.rideId!=null &&
            meterVisible && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            Toast.makeText(context,quotaNotice,Toast.LENGTH_SHORT).show()
        }
        lastQuotaNotice=quotaNotice
    }
    val navigation = rememberDashboardGuidance(e.course, l, p)
    val serviceNotice by e.riderNotice.collectAsState()
    val riderNotice=serviceNotice?.takeUnless { navigation.hasNotice || navigation.urgent || l.recordingError!=null ||
        if(it.type==RiderNoticeType.Paused) !l.pausedMotion else l.state!="recording" || !l.navigationFixReady
    }
    val layout = remember(l.rideId, l.startMs, p) {
        val equipment = DashboardEquipment(e.ble.powerName != null, e.ble.hrName != null, e.physicsProfile() != null)
        DashboardLayout(
            equipment = equipment,
            startingPage = initialRidePage(p),
            overview = overviewFields(p, equipment.powerMeter, equipment.heartRate),
            secondary = overviewSecondary(p)
        )
    }
    val app = context.applicationContext
    val recording = remember(e, app, onDiscard) {
        RecordingActions(
            pause = e::pause, resume = e::resume, lap = e::lap, restart = e::restart,
            discard = onDiscard, latestLive = { e.live },
            finish = { e.finish { Toast.makeText(app, "骑行已保存", Toast.LENGTH_SHORT).show() } }
        )
    }
    var courseUp by remember(p) { mutableStateOf(p.getBoolean("rideMapCourseUp", true)) }
    val tools = remember(e, p, l.rideId, l.state, onGnss, onEnvironment, onCourses, onOpenDebug) {
        DashboardTools(
            gnss = onGnss, environment = onEnvironment, courses = onCourses, openDebug = onOpenDebug,
            battery = { showBattery = true }, markIssue = { markRideIssue(e, it) },
            openRoute = { overviewRequest++ },
            returnGuidance = e.course,
            changeOrientation = {
                courseUp = !courseUp
                p.edit().putBoolean("rideMapCourseUp", courseUp).apply()
            }
        )
    }
    RideDashboard(
        live = l, ftp = p.getInt("ftp", 0), layout = layout, recording = recording,
        powerStatus = e.ble.powerStatus, hrStatus = e.ble.hrStatus,
        tools = tools, courseUp = courseUp, navigation = navigation, riderNotice = riderNotice,
        guidanceBanner = { locked, showMap ->
            if (onCourses != null) CourseBanner(e.course, l.state, locked, showMap)
        }
    ) { map ->
        LiveRideMap(
            store = e.store, live = l, locked = map.locked, wide = map.wide, active = map.active && meterVisible,
            nextSampleInMs = e::nextSampleInMs,
            onBrowsingChanged = map.onBrowsingChanged, plannedCourse = navigation.course, guidePoint = navigation.guidePoint,
            overviewRequest = overviewRequest, onOverviewShown = { overviewRequest = 0 }, equipment = layout.equipment,
            progress = navigation.progress, onMeter = map.onMeter, lapNotice = map.lapNotice, onGnss = onGnss,
            courseUp = courseUp, toolsVisible = map.toolsVisible, onMapTap = map.onTap
        ) {
            RideDirectionsCard(
                l, navigation.progress, map.locked, onCourses, turn = navigation.turn, segment = navigation.segment,
                deviation = navigation.deviation, compact = map.wide, dismiss = navigation.dismiss, onGnss = onGnss, riderNotice = riderNotice
            )
        }
    }
    val id = l.rideId
    if(showBattery) {
        val readings by produceState<List<BatterySample>?>(null,id,l.battery?.monotonicMs) {
            value=withContext(Dispatchers.IO) {id?.let(e.store::batterySamples).orEmpty()}
        }
        ModalBottomSheet(onDismissRequest={showBattery=false},sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true),
            containerColor=rc.bg,shape=RoadShape.sheet) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start=18.dp,end=18.dp,bottom=28.dp),
                verticalArrangement=Arrangement.spacedBy(12.dp)) {
                val current=readings
                if(current==null)Label("正在读取电池记录…")
                else if(current.isEmpty())Panel {Section("电池使用");Label("开始骑行后记录手机电量变化。")}
                else BatteryUsageCard(current,live=true,endurance=l.endurance,etaMinutes=l.finishMinutes(navigation.progress))
                TextButton(onClick={showBattery=false},modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)) {Text("返回码表")}
            }
        }
    }
}

internal class DashboardLayout(
    val equipment: DashboardEquipment,
    val startingPage: Int,
    val overview: List<String>,
    val secondary: OverviewSecondary
)

internal class DashboardTools(
    val gnss: () -> Unit,
    val environment: () -> Unit,
    val battery: () -> Unit,
    val courses: (() -> Unit)?,
    val openDebug: (() -> Unit)?,
    val openRoute: () -> Unit,
    val changeOrientation: () -> Unit,
    val markIssue: (Live) -> Unit,
    val returnGuidance: RideCourse? = null
)

internal class DashboardMapPage(
    val locked: Boolean,
    val wide: Boolean,
    val active: Boolean,
    val toolsVisible: Boolean,
    val lapNotice: Int?,
    val onBrowsingChanged: (Boolean) -> Unit,
    val onMeter: () -> Unit,
    val onTap: () -> Unit
)

@Composable
private fun rememberShowAverage(live: Live, layout: DashboardLayout): Boolean {
    val target = layout.secondary.showsAverage(layout.equipment, live)
    if (layout.secondary != OverviewSecondary.Auto) return target

    // Keep the current label through a short dropout. The underlying readings are always live.
    var average by remember(live.rideId, live.startMs) { mutableStateOf(target) }
    LaunchedEffect(live.rideId, live.startMs, target) {
        if (average != target) {
            delay(3_000)
            average = target
        }
    }
    return average
}

@Composable
internal fun RideDashboard(
    live: Live,
    ftp: Int,
    powerStatus: String,
    hrStatus: String,
    layout: DashboardLayout,
    recording: RecordingActions,
    tools: DashboardTools,
    courseUp: Boolean,
    navigation: DashboardGuidance,
    guidanceBanner: @Composable (locked: Boolean, showMap: () -> Unit) -> Unit,
    riderNotice:RiderNotice?=null,
    mapContent: @Composable (DashboardMapPage) -> Unit
) {
    val showAverage = rememberShowAverage(live, layout)
    val lastPage = DashboardPage.Map.ordinal
    val pager = rememberPagerState(initialPage = layout.startingPage, pageCount = { lastPage + 1 })
    var mapBrowsing by remember {mutableStateOf(false)}
    val page=pager.settledPage
    val scope=rememberCoroutineScope()
    val selectPage:(Int)->Unit={target -> scope.launch {
        // A tap on navigation should show guidance immediately. Animating through
        // other instruments needlessly delays the first map frame. Swipes stay native.
        if(target == DashboardPage.Map.ordinal) pager.scrollToPage(target)
        else pager.animateScrollToPage(target,animationSpec=tween(RoadMotion.settle))
    }}
    // Remember the last settled instrument for every way into the map, including swipes
    // and route alerts. Pausing or resuming on the map must not lose the return target.
    var previousRidePage by rememberSaveable(live.rideId,live.startMs) { mutableIntStateOf(0) }
    LaunchedEffect(page) { if(page != DashboardPage.Map.ordinal) previousRidePage=page }
    var locked by rememberSaveable(live.rideId) { mutableStateOf(false) }
    // Restore across rotation only for the same ride and pause state.
    var confirmation by key(live.rideId,live.startMs,live.state,live.operationPending) {
        rememberSaveable { mutableStateOf<RideEndAction?>(null) }
    }
    var quickMenu by remember(live.rideId,live.state,locked) {mutableStateOf(false)}
    var showReturn by remember(live.rideId,live.startMs) { mutableStateOf(false) }
    val supplyCourse=navigation.course
    var supplyStart by key("supply-start",live.rideId,live.startMs,navigation.courseKey) {
        rememberSaveable { mutableStateOf<Double?>(null) }
    }
    val supplyLocation=supplyCourse?.let { course ->
        key(live.rideId,live.startMs,navigation.courseKey) {
            var lastM by rememberSaveable { mutableStateOf<Double?>(null) }
            val position=supplyPosition(course.distanceM,navigation.progress,live.navigationFixReady) { lastM }
            if(position!=null) {
                SideEffect { lastM=position.meters }
                supplyStart?.let { start ->
                    SupplySheet(course,start,position,guidance=tools.returnGuidance) { supplyStart=null }
                }
            }
            position
        }
    }
    var lapNotice by remember { mutableStateOf<Int?>(null) }
    var lastLap by remember(live.rideId) { mutableIntStateOf(live.lapNumber) }
    val view=LocalView.current
    val context=LocalContext.current
    val diagnostics=remember(context) { Diagnostics.get(context) }
    val control=RidePauseAction.forState(live.state)
    val canDiscard=recording.discard!=null && RideEndAction.Discard.allowed(live.state)
    val canRestart=RideEndAction.Restart.allowed(live.state)
    val markerMessage=remember(live.rideId){SnackbarHostState()}
    var markedAt by remember(live.rideId){mutableLongStateOf(0)}
    LaunchedEffect(markedAt,locked) {
        if(markedAt!=0L && !locked) {
            val response=markerMessage.showSnackbar("已记录问题时间 "+dateText(markedAt,"HH:mm:ss"),
                actionLabel=tools.openDebug?.let {"问题与反馈"},duration=SnackbarDuration.Short)
            if(response==SnackbarResult.ActionPerformed)tools.openDebug?.invoke()
        }
        markedAt=0L
    }
    val canViewRoute = live.state == "paused" && !locked && live.rideId != null &&
        live.distanceM > 0
    LaunchedEffect(live.state) { if(live.state=="recovery") locked=false }
    LaunchedEffect(live.rideId,page) {
        diagnostics.event("ui","dashboard_page",mapOf("rideId" to live.rideId,"page" to page,"title" to dashboardPageNames.getOrNull(page)))
    }
    LaunchedEffect(live.rideId,locked) {
        diagnostics.event("ui","touch_lock",mapOf("rideId" to live.rideId,"locked" to locked))
    }
    LaunchedEffect(live.lapNumber) {
        if(live.lapNumber > lastLap) {
            lapNotice=live.lapNumber-1
            lastLap=live.lapNumber
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            delay(2400)
            lapNotice=null
        } else lastLap=live.lapNumber
    }
    BackHandler(locked) {}
    // While browsing, let the map's own BackHandler restore follow mode first.
    BackHandler(page == DashboardPage.Map.ordinal && !locked && !mapBrowsing) {
        selectPage(previousRidePage)
    }
    if (showReturn && live.rideId != null && tools.returnGuidance != null) {
        ReturnRouteDialog(tools.returnGuidance, live, dismiss = { showReturn = false }) {
            showReturn = false
            selectPage(DashboardPage.Map.ordinal)
        }
    }
    val controls=rememberRideControls(live,locked,page,quickMenu || showReturn || live.operationPending)
    BoxWithConstraints(Modifier.fillMaxSize().background(rc.bg).rideControlTaps(controls)) {
        val scale=LocalDensity.current.fontScale
        val viewportWidth=this.maxWidth
        val wide=maxWidth>maxHeight && maxWidth>=520.dp
        val inlineHeader=wide && (maxWidth>=(520f+260f*(scale-1f).coerceAtLeast(0f)).dp ||
            (maxHeight<=360.dp && maxWidth>=600.dp && scale<=1.5f))
        val headerGuide:(@Composable ()->Unit)?=when {
            navigation.deviation!=null -> null
            page != DashboardPage.Map.ordinal && navigation.turn==null && navigation.urgent -> { { guidanceBanner(locked) { selectPage(DashboardPage.Map.ordinal) } } }
            navigation.segmentStatus.isNotBlank() -> { { Caption(navigation.segmentStatus,14,rc.green) } }
            else -> null
        }
        val onMap=page == DashboardPage.Map.ordinal
        val controlsVisible=controls.shown || quickMenu
        Column(Modifier.fillMaxSize().padding(horizontal=if(onMap)0.dp else if(wide)12.dp else 14.dp)) {
            if(!onMap && inlineHeader)Row(Modifier.fillMaxWidth().heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically) {
                RideHeader(live,powerStatus,hrStatus,Modifier.weight(1f),compact=true,onGnss=tools.gnss.takeUnless {locked},
                    showRideTiming=true,lapNotice=lapNotice,guide=headerGuide,notice=riderNotice)
                Spacer(Modifier.width(10.dp))
                PageTabs(pager,lastPage,locked,selectPage,Modifier.width((52f*scale.coerceAtMost(1.5f)*(lastPage+1)).dp))
            } else if(!onMap) {
                RideHeader(live,powerStatus,hrStatus,Modifier.fillMaxWidth().heightIn(min=48.dp),compact=false,onGnss=tools.gnss.takeUnless {locked},
                    showRideTiming=wide,lapNotice=lapNotice.takeIf {wide},guide=headerGuide,notice=riderNotice)
                PageTabs(pager,lastPage,locked,selectPage,Modifier.fillMaxWidth())
            }
            live.recordingError?.let { error ->
                Text(error,Modifier.fillMaxWidth().clip(RoadShape.control).background(rc.warning.copy(alpha=.12f))
                    .semantics {liveRegion=LiveRegionMode.Assertive}.padding(horizontal=12.dp,vertical=8.dp),
                    color=rc.warning,fontWeight=FontWeight.SemiBold,fontSize=14.sp,lineHeight=20.sp)
            }
            Box(Modifier.fillMaxWidth().weight(1f)) {
                // Reassign horizontal drags to the map only after the incoming swipe settles.
                HorizontalPager(state=pager,modifier=Modifier.fillMaxSize(),
                    userScrollEnabled=!locked && !onMap,beyondViewportPageCount=0,key={it}) {displayPage->
                    if (displayPage == DashboardPage.Map.ordinal) {
                        mapContent(DashboardMapPage(
                            locked = locked, wide = wide, active = onMap,
                            toolsVisible = controlsVisible && !locked, lapNotice = lapNotice,
                            onBrowsingChanged = { mapBrowsing = it },
                            onMeter = { selectPage(previousRidePage) },
                            onTap = {
                                controls.mapTap(pager.settledPage == DashboardPage.Map.ordinal && !pager.isScrollInProgress,
                                    quickMenu || confirmation != null)
                            }
                        ))
                    } else {
                        RideDataPage(
                            live, ftp, displayPage, layout.overview, wide, Modifier.fillMaxSize(), layout.equipment,
                            scrollEnabled = !locked, showAverage = showAverage,
                            planned = if (displayPage == DashboardPage.Climb.ordinal)
                                rememberPlannedClimb(navigation.terrain, navigation.climbProgress) else null
                        )
                    }
                }
                if (!onMap) RideNoticeOverlay(
                    navigation.turn, navigation.segment, wide, locked, navigation.dismiss,
                    if (wide) Modifier.align(Alignment.TopEnd).fillMaxWidth(.49f) else Modifier.align(Alignment.BottomCenter),
                    navigation.deviation, navigation.progress?.offRouteM, { selectPage(DashboardPage.Map.ordinal) }, compact = wide
                )
                if(!locked) SnackbarHost(markerMessage,Modifier.align(Alignment.BottomCenter).widthIn(max=420.dp)) { data ->
                    Snackbar(data,shape=RoadShape.control,containerColor=rc.ink,contentColor=rc.bg,actionColor=rc.bg)
                }
            }
            val actionHeight=(36f+20f*scale).dp.coerceAtLeast(if(wide)56.dp else 64.dp)
            @Composable fun MoreActions() {
                if(!locked)Box {
                    val target=if(wide)Modifier.size(48.dp) else Modifier.width(48.dp).fillMaxHeight()
                    Box(target.clickable(role=Role.Button) { quickMenu=true },contentAlignment=Alignment.Center) {
                        RoadSymbol(RoadIcon.More,rc.muted,contentDescription="骑行更多操作")
                    }
                    DropdownMenu(expanded=quickMenu,onDismissRequest={quickMenu=false}) {
                        if(control==RidePauseAction.KeepPaused)DropdownMenuItem(text={Text("立即继续计时")},
                            enabled = !live.operationPending, onClick={quickMenu=false;recording.resume()})
                        if(onMap) DropdownMenuItem(
                            text={Text(if(courseUp)"切换为北向上" else "切换为车头朝上")},
                            leadingIcon={RoadSymbol(RoadIcon.Straight)},onClick={quickMenu=false;tools.changeOrientation()})
                        tools.courses?.let { openCourses ->
                            DropdownMenuItem(text={Text("路线库")},leadingIcon={RoadSymbol(RoadIcon.Route)},
                                onClick={quickMenu=false;openCourses()})
                        }
                        if(canViewRoute)DropdownMenuItem(text={Text("查看已骑路线")},leadingIcon={RoadSymbol(RoadIcon.Route)},onClick={
                            quickMenu=false
                            tools.openRoute()
                            if(page != DashboardPage.Map.ordinal)selectPage(DashboardPage.Map.ordinal)
                        })
                        if (tools.returnGuidance != null && live.rideId != null && live.state != "recovery") {
                            val choice by tools.returnGuidance.selected.collectAsState()
                            DropdownMenuItem(text = { Text(if (choice?.returning != null) "结束原路返回" else "原路返回") },
                                leadingIcon = { RoadSymbol(RoadIcon.UTurn) }, enabled = !live.operationPending,
                                onClick = { quickMenu = false; showReturn = true })
                        }
                        DropdownMenuItem(text={Text("电池使用"+(live.battery?.levelPercent?.let {" · $it%"} ?: ""))},leadingIcon={RoadSymbol(RoadIcon.Battery)},onClick={quickMenu=false;tools.battery()})
                        if(supplyCourse!=null) {
                            DropdownMenuItem(text={Text("补给与途经点")},leadingIcon={RoadSymbol(RoadIcon.Water,LocalContentColor.current)},
                                enabled=supplyLocation!=null && supplyLocation.meters<supplyCourse.distanceM,onClick={
                                    quickMenu=false
                                    supplyStart=supplyLocation?.meters
                                })
                        }
                        DropdownMenuItem(text={Text("天气与风")},leadingIcon={RoadSymbol(RoadIcon.Wind)},onClick={quickMenu=false;tools.environment()})
                        DropdownMenuItem(text={Text("标记问题")},leadingIcon={RoadSymbol(RoadIcon.Info)},onClick={
                            quickMenu=false;tools.markIssue(live);markedAt=System.currentTimeMillis()
                        })
                        if(canDiscard || canRestart) HorizontalDivider(color=rc.line)
                        if(canRestart) DropdownMenuItem(text={Text("丢弃并重新开始")}, enabled = !live.operationPending,
                            onClick={quickMenu=false;confirmation=RideEndAction.Restart})
                        if(canDiscard) DropdownMenuItem(text={Text("丢弃并返回首页",color=MaterialTheme.colorScheme.error)},
                            enabled = !live.operationPending, onClick={quickMenu=false;confirmation=RideEndAction.Discard})
                    }
                }
            }
            if(!wide && !onMap) RideTiming(live,lapNotice,Modifier.fillMaxWidth().padding(top=4.dp,bottom=3.dp),stacked=viewportWidth.value/scale<300f)
            if(controlsVisible) Row(Modifier.fillMaxWidth().rideActionBar(controls).padding(horizontal=if(onMap)12.dp else 0.dp)
                .padding(top=if(onMap)8.dp else if(wide)4.dp else 0.dp,bottom=if(onMap)8.dp else 4.dp).height(actionHeight),
                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(if(wide)8.dp else 6.dp)) {
                // Cancel an in-flight press if an automatic transition swaps "计圈" and "保存".
                // Leave the touch lock outside this key so its hold survives auto-pause.
                if(!locked) key(live.state) {
                    RecordingButtons(live, control, recording) { confirmation = RideEndAction.Save }
                }
                RideLockControl(locked,{locked=it},Modifier.weight(1f).fillMaxHeight(),compact=true)
                MoreActions()
            }
        }
        if(riderNotice==null && live.recordingError==null && !navigation.hasNotice && !navigation.urgent) {
            RideMessageStrip(Modifier.align(if(onMap && wide) Alignment.TopEnd else Alignment.TopCenter)
                .fillMaxWidth(if(onMap && wide).48f else 1f)
                .padding(top=if(onMap && !wide)216.dp else 0.dp).padding(horizontal=if(wide)12.dp else 14.dp),locked=locked)
        }
    }
    confirmation?.takeIf { it.allowed(live.state) }?.let { action ->
        RideEndConfirmation(action, live, onDismiss = { confirmation = null }) {
            confirmation = null
            recording.confirm(action, live)
        }
    }
}

@Composable
private fun RowScope.RecordingButtons(
    live: Live,
    control: RidePauseAction,
    recording: RecordingActions,
    confirmSave: () -> Unit
) {
    // Block repeat taps immediately. Only a slow write should replace the controls visually.
    if (live.operationPending) {
        var slow by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            delay(350)
            slow = true
        }
        if (slow) {
            Row(
                Modifier.weight(2f).fillMaxHeight().semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(Modifier.size(18.dp), color = rc.green, strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Caption("正在保存记录", 14, rc.ink)
            }
            return
        }
    }
    val resume = control == RidePauseAction.Resume
    val save = RideEndAction.Save.allowed(live.state)
    val size = Modifier.weight(1f).fillMaxHeight()
    RideButton(
        control.label, if (resume) RoadIcon.Play else RoadIcon.Pause,
        if (resume) recording.resume else recording.pause,
        size, primary = true, enabled = !live.operationPending,
        clickLabel = if (control == RidePauseAction.KeepPaused) "改为手动暂停，起步后仍保持暂停" else null
    )
    RideButton(
        if (save) "保存" else "计圈", if (save) RoadIcon.Check else RoadIcon.Flag,
        if (save) confirmSave else recording.lap, size,
        enabled = !live.operationPending && (save || live.state == "recording"),
        clickLabel = if (save) "确认结束并保存骑行" else null
    )
}

@Composable private fun PageTabs(pager:PagerState,lastPage:Int,locked:Boolean,select:(Int)->Unit,modifier:Modifier) {
    BoxWithConstraints(modifier.height(48.dp)) {
        val tabWidth=maxWidth/(lastPage+1)
        Row(Modifier.fillMaxSize(),verticalAlignment=Alignment.CenterVertically) {
            dashboardPageNames.take(lastPage+1).forEachIndexed { index,title ->
                val active=pager.currentPage==index
                Box(Modifier.weight(1f).fillMaxHeight().selectable(active,enabled=!locked,role=Role.Tab,
                    onClick={select(index)}),contentAlignment=Alignment.Center) {
                    Caption(title,if(active)16 else 14,if(active)rc.ink else rc.muted,bold=active)
                }
            }
        }
        Box(Modifier.align(Alignment.BottomStart)
            .offset(x=tabWidth*(pager.currentPage+pager.currentPageOffsetFraction)+(tabWidth-22.dp)/2)
            .padding(bottom=3.dp).size(22.dp,3.dp).background(rc.accent,CircleShape))
    }
}

@Composable private fun RideHeader(l:Live,powerStatus:String,hrStatus:String,modifier:Modifier,compact:Boolean,onGnss:(()->Unit)?,
    showRideTiming:Boolean=false,lapNotice:Int?=null,guide:(@Composable ()->Unit)?=null,notice:RiderNotice?=null) {
    if(notice!=null) {
        // Reuse the status area. Tabs, speed and pause controls stay in their usual positions.
        val tone=if(notice.direction.warning)rc.warning else rc.green
        Row(modifier.heightIn(min=48.dp).semantics(mergeDescendants=true){liveRegion=LiveRegionMode.Polite},
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            RoadSymbol(notice.direction.icon,tone,Modifier.size(24.dp))
            Column(Modifier.weight(1f)) {
                Text(notice.title,fontSize=17.sp,lineHeight=20.sp,color=rc.ink,fontWeight=FontWeight.Bold,
                    maxLines=1,overflow=TextOverflow.Ellipsis)
                Text(notice.detail,fontSize=14.sp,lineHeight=18.sp,color=tone,maxLines=1,overflow=TextOverflow.Ellipsis)
            }
        }
        return
    }
    val running=l.state=="recording"
    val title=when(l.state) {"recovery"->"待恢复";"autoPaused"->"自动暂停";"paused"->"已暂停";else->"记录中"}
    val good=rc.green
    val statusColor=animateColorAsState(if(running)good else rc.accent,tween(RoadMotion.feedback),label="骑行状态")
    BoxWithConstraints(modifier.heightIn(min=48.dp)) {
        val scale=LocalDensity.current.fontScale
        val concise=compact || maxWidth.value/scale<360f
        val showTiming=showRideTiming && maxWidth.value/scale>=420f
        val iconOnlySensors=maxWidth.value/scale<300f
        val minimal=maxWidth.value/scale<180f
        val iconOnlyGps=maxWidth.value/scale<160f
        val visibleTitle=if(minimal)when(l.state) {
            "recording"->"记录";"autoPaused","paused"->"暂停";else->title
        } else title
        Row(Modifier.fillMaxWidth().heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(if(minimal)4.dp else 6.dp)) {
            Box(Modifier.size(7.dp).drawBehind {drawCircle(statusColor.value)})
            val showingLapNotice=showRideTiming && lapNotice!=null && !showTiming
            Column {
                Caption(if(showingLapNotice)"已计圈" else visibleTitle,12,
                    if(showRideTiming && lapNotice!=null)good else rc.ink,
                    Modifier.clearAndSetSemantics {contentDescription=if(showingLapNotice)"第 $lapNotice 圈已记录" else title},bold=true)
                l.autoPauseHint?.let { Caption(it,10,rc.muted) }
            }
            Numeral(clockText(l.movingSec),if(concise)23f else 26f,rc.ink)
            if(showTiming && guide==null) {
                Spacer(Modifier.width(6.dp))
                Column(verticalArrangement=Arrangement.spacedBy(1.dp)) {
                    Caption(lapNotice?.let {"第 $it 圈已记录"} ?: "本圈 ${l.lapNumber}  "+clockText(l.lapMovingSec),11,
                        if(lapNotice!=null)good else rc.muted)
                    Caption(if(l.state=="recovery")"上次记录待恢复" else "总用时  "+clockText(l.elapsedSec),11,rc.muted)
                }
            }
            Spacer(Modifier.weight(1f))
            if(guide!=null) { guide(); return@Row }
            val gps=if(l.state=="recovery") "已停止" else l.gpsStatus
            val gpsLabel=if(l.state=="recovery") "已停" else l.gps.compactLabel
            Box(Modifier.then(if(onGnss!=null)Modifier.clickable(role=Role.Button,onClickLabel="卫星定位",onClick=onGnss) else Modifier)
                .then(if(iconOnlyGps)Modifier.widthIn(min=48.dp).semantics(mergeDescendants=true) {contentDescription="卫星定位：$gps"} else Modifier)
                .heightIn(min=48.dp).padding(horizontal=3.dp),contentAlignment=Alignment.Center) {
                StatusMark("gps",if(iconOnlyGps)"" else gpsLabel,if(l.state!="recovery" && l.navigationFixReady) good else rc.muted)
            }
            if(powerStatus!="未选择")SensorMark("bolt","功率",powerStatus,l.power!=null,good,concise,iconOnlySensors)
            if(hrStatus!="未选择")SensorMark("heart","心率",hrStatus,l.hr!=null,good,concise,iconOnlySensors)
        }
    }
}

@Composable private fun SensorMark(icon:String,label:String,status:String,fresh:Boolean,good:Color,compact:Boolean,iconOnly:Boolean=false) {
    val suffix=when {
        fresh -> ""
        status=="未选择" -> "—"
        status.contains("中断") || status.contains("重连") || status.contains("失败") -> "断"
        else -> "待连"
    }
    val tint=if(fresh) good else if(suffix=="断") rc.warning else rc.muted
    if(iconOnly)RideIcon(icon,tint,Modifier.size(13.dp).clearAndSetSemantics {
        contentDescription="$label："+if(fresh)"正在接收数据" else status
    }) else StatusMark(icon,(if(compact) "" else label)+suffix,tint)
}

@Composable private fun StatusMark(icon:String,label:String,color:Color) {
    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(2.dp)) {
        RideIcon(icon,color,Modifier.size(13.dp)); Caption(label,10,color)
    }
}

@Composable private fun RideTiming(live:Live,notice:Int?,modifier:Modifier,stacked:Boolean) {
    val lap=notice?.let {"第 $it 圈已记录"} ?: "第 ${live.lapNumber} 圈  "+clockText(live.lapMovingSec)
    val elapsed=if(live.state=="recovery")"上次记录待恢复" else "总用时  "+clockText(live.elapsedSec)
    if(stacked)Column(modifier,verticalArrangement=Arrangement.spacedBy(1.dp)) {
        Caption(lap,12,if(notice!=null)rc.green else rc.muted)
        Caption(elapsed,12,rc.muted)
    } else Row(modifier,horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
        Caption(lap,12,if(notice!=null)rc.green else rc.muted)
        Caption(elapsed,12,rc.muted)
    }
}

@Composable private fun RideButton(text:String,icon:RoadIcon,action:()->Unit,modifier:Modifier,
                                  primary:Boolean=false,enabled:Boolean=true,clickLabel:String?=null) {
    val bg=if(primary)rc.ink else rc.surface
    val fg=if(primary)rc.bg else rc.ink.copy(alpha=if(enabled)1f else .45f)
    BoxWithConstraints(modifier.heightIn(min=48.dp).clip(RoadShape.control).background(bg)
        .border(1.dp,if(primary)bg else rc.line,RoadShape.control)
        .clickable(enabled=enabled,role=Role.Button,onClickLabel=clickLabel,onClick=action),contentAlignment=Alignment.Center) {
        RideControlLabel(text,icon,fg,maxWidth)
    }
}

internal enum class RideControlLayout { Inline, Stacked, TwoLines }

internal fun rideControlLayout(width:Dp,fontScale:Float,label:String):RideControlLayout {
    val labelWidth=label.length*14f*fontScale
    return when {
        width.value>=labelWidth+35f -> RideControlLayout.Inline
        label.length>2 && width.value<labelWidth+6f -> RideControlLayout.TwoLines
        else -> RideControlLayout.Stacked
    }
}

@Composable internal fun RideControlLabel(text:String,icon:RoadIcon,fg:Color,width:Dp) {
    when(rideControlLayout(width,LocalDensity.current.fontScale,text)) {
        RideControlLayout.Inline -> Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            RoadSymbol(icon,fg,Modifier.size(18.dp));Caption(text,14,fg,bold=true)
        }
        RideControlLayout.Stacked -> Column(horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(2.dp)) {
            RoadSymbol(icon,fg,Modifier.size(16.dp));Caption(text,14,fg,bold=true)
        }
        RideControlLayout.TwoLines -> Column(Modifier.clearAndSetSemantics { contentDescription=text },
            horizontalAlignment=Alignment.CenterHorizontally) {
            Caption(text.take(2),14,fg,bold=true)
            Caption(text.drop(2),14,fg,bold=true)
        }
    }
}

internal fun rideDataMinimumHeight(width:Dp,fontScale:Float,wide:Boolean,fieldCount:Int):Dp {
    val columns=rideReadoutColumns(fieldCount,wide,width,fontScale)
    val readouts=rideReadoutRowHeight(fontScale)*((fieldCount+columns-1)/columns)
    val instrument=(60f+138f*fontScale).dp
    return if(wide)maxOf(instrument,readouts) else instrument+readouts+8.dp
}

// A compact landscape grid can give up its footer. Keep the editor's normal minimum for tap targets.
internal fun rideDataCollapse(normalHeight:Dp,available:Dp,instrumentHeight:Dp,scale:Float,wide:Boolean):Dp {
    if(available>=normalHeight)return 0.dp
    val limit=if(wide)normalHeight-instrumentHeight else instrumentHeight-(50f+88f*scale).dp
    return (normalHeight-available).coerceAtMost(limit.coerceAtLeast(0.dp))
}

/** Fits long numeric values after the layout has reserved space for labels and units. */
@Composable internal fun FittedRideNumeral(value:String,preferredSize:Float,color:Color,modifier:Modifier=Modifier,
    alignment:Alignment=Alignment.BottomStart) {
    val density=LocalDensity.current
    val measurer=rememberTextMeasurer()
    BoxWithConstraints(modifier,contentAlignment=alignment) {
        val widthPx=constraints.maxWidth.coerceAtLeast(1)
        val heightPx=constraints.maxHeight.coerceAtLeast(1)
        val fit=remember(value,preferredSize,widthPx,heightPx,density.fontScale,density.density) {
            val measured=measurer.measure(AnnotatedString(value),TextStyle(fontFamily=RaceFont,fontSize=preferredSize.sp,
                lineHeight=(preferredSize*1.06f).sp,fontFeatureSettings="tnum"),maxLines=1,softWrap=false).size
            val ratio=minOf(1f,(widthPx-2).coerceAtLeast(1).toFloat()/measured.width.coerceAtLeast(1),
                (heightPx-2).coerceAtLeast(1).toFloat()/measured.height.coerceAtLeast(1))
            (preferredSize*ratio).coerceAtLeast(1f)
        }
        Numeral(value,fit,color)
    }
}

/** Shared by the live pager and the layout editor. Minimum content height protects labels at large font scales. */
@Composable internal fun RideDataPage(live:Live,ftp:Int,page:Int,overview:List<String>,wide:Boolean,
    modifier:Modifier=Modifier,equipment:DashboardEquipment,onReadoutClick:((Int)->Unit)?=null,selectedReadout:Int?=null,scrollEnabled:Boolean=true,planned:PlannedClimb?=null,showAverage:Boolean=false) {
    val lapTraining=page==DashboardPage.Training.ordinal && equipment.lapTraining
    val instrumentPage=if(lapTraining)DashboardPage.Overview.ordinal else page
    val scale=LocalDensity.current.fontScale
    BoxWithConstraints(modifier) {
        val normalInstrument=(60f+138f*scale).dp
        val normalHeight=rideDataMinimumHeight(maxWidth,scale,wide,DashboardPage.entries[page].readoutCount(overview.size))
        val collapse=rideDataCollapse(normalHeight,maxHeight,normalInstrument,scale,wide)
        val minimumInstrument=normalInstrument-collapse
        val minHeight=normalHeight-collapse
        val contentHeight=if(maxHeight==Dp.Infinity)minHeight else maxOf(maxHeight,minHeight)
        Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState(),enabled=scrollEnabled)) {
            if(wide)Row(Modifier.fillMaxWidth().height(contentHeight),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                MainInstrument(live,ftp,instrumentPage,Modifier.weight(1.02f).fillMaxHeight(),planned,inspectEnabled=scrollEnabled,showAverage=showAverage,lapTraining=lapTraining)
                RideReadouts(live,page,Modifier.weight(1f).fillMaxHeight(),true,overview,equipment,onReadoutClick,selectedReadout)
            } else Column(Modifier.fillMaxWidth().height(contentHeight),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                val surplus=(contentHeight-minHeight).coerceAtLeast(0.dp)
                MainInstrument(live,ftp,instrumentPage,Modifier.fillMaxWidth().height(minimumInstrument+surplus*.38f),planned,inspectEnabled=scrollEnabled,showAverage=showAverage,lapTraining=lapTraining)
                RideReadouts(live,page,Modifier.fillMaxWidth().weight(1f),false,overview,equipment,onReadoutClick,selectedReadout)
            }
        }
    }
}
