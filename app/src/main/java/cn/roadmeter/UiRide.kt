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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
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
import kotlin.math.abs

internal val RaceFont = FontFamily(Font(R.font.barlow_condensed_semibold_italic))
internal val ember = fieldOrange
internal val ice = Color(0xFFB6D0A9)
internal val instrument = Color(0xFF1B2B23)
internal val instrumentMuted = Color(0xFFC0CBBD)
private val pages = listOf("总览","训练","爬坡","地图")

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
                                    onDiagnostics:(()->Unit)?=null,mapActive:Boolean=true,onCourses:(()->Unit)?=null) {
    var showRoute by remember(l.rideId, l.state) { mutableStateOf(false) }
    var showBattery by remember(l.rideId) {mutableStateOf(false)}
    val meterVisible=mapActive && !showRoute && !showBattery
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
    val selectedCourse by e.course.selected.collectAsState()
    RideDashboard(l,p.getInt("ftp",0),e.ble.powerStatus,e.ble.hrStatus,e::pause,e::resume,e::lap,e::finish,
        startingPage=remember(l.rideId){initialRidePage(p)}, overview=remember(l.rideId){overviewFields(p)},
        onOpenRoute = { showRoute = true }, onGnss=onGnss,onEnvironment=onEnvironment,
        onDiagnostics=onDiagnostics,onBattery={showBattery=true},onCourses=onCourses,
        guidanceBanner={locked,mapVisible,showMap->
            if(onCourses!=null)CourseBanner(e.course,l.state,locked,mapVisible,if(mapVisible)onCourses else showMap)
        },
        mapContent={locked,wide,active,browsingChanged -> LiveRideMap(e.store,l,locked,wide,active && mapActive && !showRoute && !showBattery,browsingChanged,selectedCourse?.course)})
    val id = l.rideId
    if (showRoute && l.state == "paused" && id != null) {
        PausedRideRoute(e.store, id, l.distanceM) { showRoute = false }
    }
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
                else BatteryUsageCard(current,live=true)
                TextButton(onClick={showBattery=false},modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)) {Text("返回码表")}
            }
        }
    }
}

@Composable
private fun PausedRideRoute(store: Store, id: Long, distanceM: Double, close: () -> Unit) {
    var route by remember(id) { mutableStateOf<List<List<RoutePoint>>?>(null) }
    var failed by remember(id) { mutableStateOf(false) }
    LaunchedEffect(id) {
        try {
            route = withContext(Dispatchers.IO) { routeSegments(store.samples(id)) }
        } catch (_: android.database.SQLException) {
            failed = true
        }
    }
    val points = route
    if (!points.isNullOrEmpty()) {
        RideMap(points, distanceM, close=close)
    } else {
        val message = when {
            failed -> "暂时无法读取本次骑行的记录。请返回码表后重试。"
            points == null -> "正在读取已记录的定位点…"
            else -> "本次骑行还没有有效的定位点。请检查手机定位和卫星信号后继续骑行。"
        }
        AlertDialog(onDismissRequest = close, title = { Text("已骑路线") },
            text = { Text(message) }, confirmButton = { TextButton(onClick = close) { Text("返回码表") } })
    }
}

@Composable internal fun RideDashboard(live:Live, ftp:Int, powerStatus:String, hrStatus:String,
                                       onPause:()->Unit, onResume:()->Unit, onLap:()->Unit, onFinish:()->Unit,
                                       startingPage:Int=0, overview:List<String> = defaultDashboardFields.take(4),
                                       onOpenRoute:(()->Unit)?=null,onGnss:(()->Unit)?=null,onEnvironment:(()->Unit)?=null,
                                       onDiagnostics:(()->Unit)?=null,
                                       onBattery:(()->Unit)?=null,onCourses:(()->Unit)?=null,
                                       guidanceBanner:(@Composable (Boolean,Boolean,()->Unit)->Unit)?=null,
                                       mapContent:(@Composable (Boolean,Boolean,Boolean,(Boolean)->Unit)->Unit)?=null) {
    val lastPage=if(mapContent==null) 2 else 3
    val pager=rememberPagerState(initialPage=startingPage.coerceIn(0,lastPage),pageCount={lastPage+1})
    var mapBrowsing by remember {mutableStateOf(false)}
    val page=pager.settledPage
    val scope=rememberCoroutineScope()
    val selectPage:(Int)->Unit={target -> scope.launch {pager.animateScrollToPage(target,animationSpec=tween(RoadMotion.settle))}}
    var locked by rememberSaveable(live.rideId) { mutableStateOf(false) }
    var confirmFinish by rememberSaveable { mutableStateOf(false) }
    var quickMenu by remember {mutableStateOf(false)}
    var lapNotice by remember { mutableStateOf<Int?>(null) }
    var lastLap by remember(live.rideId) { mutableIntStateOf(live.lapNumber) }
    val view=LocalView.current
    val context=LocalContext.current
    val diagnostics=remember(context) { Diagnostics.get(context) }
    val control=RidePauseAction.forState(live.state)
    val canSave=control!=RidePauseAction.Pause
    val canViewRoute = live.state == "paused" && !locked && page!=3 && live.rideId != null && onOpenRoute != null
    LaunchedEffect(live.state) { if(live.state=="recovery") locked=false }
    LaunchedEffect(live.rideId,page) {
        diagnostics.event("ui","dashboard_page",mapOf("rideId" to live.rideId,"page" to page,"title" to pages.getOrNull(page)))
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
    BoxWithConstraints(Modifier.fillMaxSize().background(rc.bg)) {
        val scale=LocalDensity.current.fontScale
        val viewportWidth=maxWidth
        val wide=maxWidth>maxHeight && maxWidth>=520.dp
        val inlineHeader=wide && maxWidth>=(520f+260f*(scale-1f).coerceAtLeast(0f)).dp
        val hasMore=control==RidePauseAction.KeepPaused || canViewRoute || onCourses!=null || onEnvironment!=null || onDiagnostics!=null || onBattery!=null
        Column(Modifier.fillMaxSize().padding(horizontal=if(wide)12.dp else 14.dp)) {
            if(inlineHeader)Row(Modifier.fillMaxWidth().heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically) {
                RideHeader(live,powerStatus,hrStatus,Modifier.weight(1f),compact=true,onGnss=onGnss.takeUnless {locked},
                    showRideTiming=true,lapNotice=lapNotice)
                Spacer(Modifier.width(10.dp))
                PageTabs(pager,lastPage,locked,selectPage,Modifier.width((52f*scale.coerceAtMost(1.5f)*(lastPage+1)).dp))
            } else {
                RideHeader(live,powerStatus,hrStatus,Modifier.fillMaxWidth().heightIn(min=48.dp),compact=false,onGnss=onGnss.takeUnless {locked},
                    showRideTiming=wide,lapNotice=lapNotice.takeIf {wide})
                PageTabs(pager,lastPage,locked,selectPage,Modifier.fillMaxWidth())
            }
            guidanceBanner?.invoke(locked,page==3,{selectPage(3)})
            HorizontalPager(state=pager,modifier=Modifier.fillMaxWidth().weight(1f),
                userScrollEnabled=!locked && !(pager.currentPage==3 && mapBrowsing),beyondViewportPageCount=0,key={it}) {displayPage->
                if(displayPage==3 && mapContent!=null) {
                    mapContent(locked,wide,pager.currentPage==3) {mapBrowsing=it}
                } else {
                    RideDataPage(live,ftp,displayPage,overview,wide,Modifier.fillMaxSize(),scrollEnabled=!locked)
                }
            }
            val actionHeight=(36f+20f*scale).dp.coerceAtLeast(56.dp)
            @Composable fun MoreActions() {
                if(hasMore && !locked)Box {
                    IconButton(onClick={quickMenu=true},modifier=Modifier.size(48.dp)) {
                        RoadSymbol(RoadIcon.More,rc.muted,contentDescription="骑行更多操作")
                    }
                    DropdownMenu(expanded=quickMenu,onDismissRequest={quickMenu=false}) {
                        if(control==RidePauseAction.KeepPaused)DropdownMenuItem(text={Text("立即继续计时")},onClick={quickMenu=false;onResume()})
                        if(onCourses!=null)DropdownMenuItem(text={Text("路书导航")},leadingIcon={RoadSymbol(RoadIcon.Route)},onClick={quickMenu=false;onCourses()})
                        if(canViewRoute && onOpenRoute!=null)DropdownMenuItem(text={Text("已骑路线")},leadingIcon={RoadSymbol(RoadIcon.Route)},onClick={quickMenu=false;onOpenRoute()})
                        if(onBattery!=null)DropdownMenuItem(text={Text("电池使用"+(live.battery?.levelPercent?.let {" · $it%"} ?: ""))},leadingIcon={RoadSymbol(RoadIcon.Battery)},onClick={quickMenu=false;onBattery()})
                        if(onEnvironment!=null)DropdownMenuItem(text={Text("天气与风")},leadingIcon={RoadSymbol(RoadIcon.Wind)},onClick={quickMenu=false;onEnvironment()})
                        if(onDiagnostics!=null)DropdownMenuItem(text={Text("标记问题与导出")},leadingIcon={RoadSymbol(RoadIcon.Info)},onClick={
                            quickMenu=false;diagnostics.event("ui","open_diagnostics",mapOf("from" to "dashboard","rideId" to live.rideId));onDiagnostics()
                        })
                    }
                }
            }
            if(wide) {
                Row(Modifier.fillMaxWidth().padding(vertical=4.dp).height(actionHeight),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    if(!locked) {
                        RideButton(control.label,if(control==RidePauseAction.Resume)"play" else "pause",if(control==RidePauseAction.Resume)onResume else onPause,
                            Modifier.weight(1f).fillMaxHeight(),primary=true)
                        RideButton(if(canSave)"保存" else "计圈",if(canSave)"save" else "flag",if(canSave)({confirmFinish=true}) else onLap,
                            Modifier.weight(1f).fillMaxHeight(),enabled=canSave || live.state=="recording")
                    }
                    RideLockControl(locked,{locked=it},Modifier.weight(1f).fillMaxHeight(),compact=true)
                    MoreActions()
                }
            } else {
                RideTiming(live,lapNotice,Modifier.fillMaxWidth().padding(top=4.dp,bottom=3.dp),stacked=viewportWidth.value/scale<300f)
                Row(Modifier.fillMaxWidth().padding(bottom=4.dp).height(actionHeight),horizontalArrangement=Arrangement.spacedBy(6.dp),verticalAlignment=Alignment.CenterVertically) {
                    if(!locked) {
                        RideButton(control.label,if(control==RidePauseAction.Resume)"play" else "pause",if(control==RidePauseAction.Resume)onResume else onPause,
                            Modifier.weight(1f).fillMaxHeight(),primary=true)
                        RideButton(if(canSave)"保存" else "计圈",if(canSave)"save" else "flag",if(canSave)({confirmFinish=true}) else onLap,
                            Modifier.weight(1f).fillMaxHeight(),enabled=canSave || live.state=="recording")
                    }
                    RideLockControl(locked,{locked=it},Modifier.weight(1f).fillMaxHeight(),compact=true)
                    MoreActions()
                }
            }
        }
        RideMessageStrip(Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(horizontal=if(wide)12.dp else 14.dp))
    }
    if(confirmFinish) AlertDialog(onDismissRequest={confirmFinish=false},title={Text("结束并保存骑行？")},
        text={Text(decimal(live.distanceM/1000,2)+" km   ·   计时 "+clockText(live.movingSec))},
        confirmButton={TextButton(onClick={confirmFinish=false;onFinish()}){Text("结束并保存")}},
        dismissButton={TextButton(onClick={confirmFinish=false}){Text("返回码表")}})
}

@Composable private fun PageTabs(pager:PagerState,lastPage:Int,locked:Boolean,select:(Int)->Unit,modifier:Modifier) {
    BoxWithConstraints(modifier.height(48.dp)) {
        val tabWidth=maxWidth/(lastPage+1)
        Row(Modifier.fillMaxSize(),verticalAlignment=Alignment.CenterVertically) {
            pages.take(lastPage+1).forEachIndexed { index,title ->
                val active=pager.currentPage==index
                Box(Modifier.weight(1f).fillMaxHeight().selectable(active,enabled=!locked,role=Role.Tab,
                    onClick={select(index)}),contentAlignment=Alignment.Center) {
                    Caption(title,if(active)16 else 14,if(active)rc.ink else rc.muted,bold=active)
                }
            }
        }
        Box(Modifier.align(Alignment.BottomStart)
            .offset(x=tabWidth*(pager.currentPage+pager.currentPageOffsetFraction)+(tabWidth-22.dp)/2)
            .padding(bottom=3.dp).size(22.dp,3.dp).background(ember,CircleShape))
    }
}

@Composable private fun RideHeader(l:Live,powerStatus:String,hrStatus:String,modifier:Modifier,compact:Boolean,onGnss:(()->Unit)?,
    showRideTiming:Boolean=false,lapNotice:Int?=null) {
    val running=l.state=="recording"
    val title=when(l.state) {"recovery"->"待恢复";"autoPaused"->"自动暂停";"paused"->"已暂停";else->"记录中"}
    val good=rc.green
    val statusColor=animateColorAsState(if(running)good else ember,tween(RoadMotion.feedback),label="骑行状态")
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
                if(l.state=="autoPaused") Caption(if((l.speedKmh ?: 0.0)>4.0) "检测到移动" else "起步后继续",10,rc.muted)
            }
            Numeral(clockText(l.movingSec),if(concise)23f else 26f,rc.ink)
            if(showTiming) {
                Spacer(Modifier.width(6.dp))
                Column(verticalArrangement=Arrangement.spacedBy(1.dp)) {
                    Caption(lapNotice?.let {"第 $it 圈已记录"} ?: "本圈 ${l.lapNumber}  "+clockText(l.lapMovingSec),11,
                        if(lapNotice!=null)good else rc.muted)
                    Caption(if(l.state=="recovery")"上次记录待恢复" else "总用时  "+clockText(l.elapsedSec),11,rc.muted)
                }
            }
            Spacer(Modifier.weight(1f))
            val gps=l.gpsStatus
            val gpsLabel=if(gps.contains("±")) gps.substringAfter("±").trim().let {"±"+it.replace(" ","")}
                else when {gps.contains("权限")->"权限";gps.contains("关闭")->"未开";gps.contains("中断")->"失联";else->"寻星"}
            Box(Modifier.then(if(onGnss!=null)Modifier.clickable(role=Role.Button,onClickLabel="卫星定位",onClick=onGnss) else Modifier)
                .then(if(iconOnlyGps)Modifier.widthIn(min=48.dp).semantics(mergeDescendants=true) {contentDescription="卫星定位：$gps"} else Modifier)
                .heightIn(min=48.dp).padding(horizontal=3.dp),contentAlignment=Alignment.Center) {
                StatusMark("gps",if(iconOnlyGps)"" else gpsLabel,if(gps.contains("±"))good else rc.muted)
            }
            if(!concise || powerStatus!="未选择")SensorMark("bolt","功率",powerStatus,l.power!=null,good,concise,iconOnlySensors)
            if(!concise || hrStatus!="未选择")SensorMark("heart","心率",hrStatus,l.hr!=null,good,concise,iconOnlySensors)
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

@Composable private fun RideButton(text:String,icon:String,action:()->Unit,modifier:Modifier,
                                  primary:Boolean=false,enabled:Boolean=true) {
    val bg=if(primary)rc.ink else rc.surface
    val fg=if(primary)rc.bg else rc.ink.copy(alpha=if(enabled)1f else .45f)
    BoxWithConstraints(modifier.heightIn(min=48.dp).clip(RoadShape.control).background(bg)
        .border(1.dp,if(primary)bg else rc.line,RoadShape.control)
        .clickable(enabled=enabled,role=Role.Button,onClick=action),contentAlignment=Alignment.Center) {
        val inline=maxWidth.value>=35f+text.length*14f*LocalDensity.current.fontScale
        if(inline)Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            RideIcon(icon,fg,Modifier.size(18.dp));Caption(text,14,fg,bold=true)
        } else Column(horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(2.dp)) {
            RideIcon(icon,fg,Modifier.size(16.dp));Caption(text,14,fg,bold=true)
        }
    }
}

internal fun rideDataMinimumHeight(width:Dp,fontScale:Float,wide:Boolean,fieldCount:Int):Dp {
    val columns=rideReadoutColumns(fieldCount,wide,width,fontScale)
    val readouts=rideReadoutRowHeight(fontScale)*((fieldCount+columns-1)/columns)
    val instrument=(60f+138f*fontScale).dp
    return if(wide)maxOf(instrument,readouts) else instrument+readouts+8.dp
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
    modifier:Modifier=Modifier,onReadoutClick:((Int)->Unit)?=null,selectedReadout:Int?=null,scrollEnabled:Boolean=true) {
    val scale=LocalDensity.current.fontScale
    BoxWithConstraints(modifier) {
        val minimumInstrument=(60f+138f*scale).dp
        val minHeight=rideDataMinimumHeight(maxWidth,scale,wide,if(page==0)overview.size else 6)
        val contentHeight=if(maxHeight==Dp.Infinity)minHeight else maxOf(maxHeight,minHeight)
        Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState(),enabled=scrollEnabled)) {
            if(wide)Row(Modifier.fillMaxWidth().height(contentHeight),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                MainInstrument(live,ftp,page,Modifier.weight(1.02f).fillMaxHeight())
                RideReadouts(live,page,Modifier.weight(1f).fillMaxHeight(),true,overview,onReadoutClick,selectedReadout)
            } else Column(Modifier.fillMaxWidth().height(contentHeight),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                val surplus=(contentHeight-minHeight).coerceAtLeast(0.dp)
                MainInstrument(live,ftp,page,Modifier.fillMaxWidth().height(minimumInstrument+surplus*.38f))
                RideReadouts(live,page,Modifier.fillMaxWidth().weight(1f),false,overview,onReadoutClick,selectedReadout)
            }
        }
    }
}
