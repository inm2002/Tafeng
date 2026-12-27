package cn.roadmeter

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.distinctUntilChanged
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

// These wrappers contain only locally derived, never-mutated snapshots. Stable arguments allow
// the calendar and weekly chart to be skipped when the sensor readout changes.
@Immutable private class HomeWeekModel(val value:HomePeriod)
@Immutable private class HomeCalendarModel(val month:YearMonth,val today:LocalDate,
    val days:Map<LocalDate,HomeDay>,val summary:HomePeriod)

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun CyclingHome(
    powerName: String?, powerStatus: String, hrName: String?, hrStatus: String, live: Live,
    history: List<Ride>, devices: () -> Unit, start: () -> Unit, view: (Long) -> Unit,
    onGnss: () -> Unit, onWeather: () -> Unit, energyKcal: Map<Long, Double> = emptyMap(),
    nowMs: Long = System.currentTimeMillis(), onConnectSaved: (() -> Unit)? = null, energyStore:Store?=null, allHistory:(()->Unit)?=null,
    onDevice:(String)->Unit, lowBatteryThreshold:Int=20,
    course:CourseEntry?=null,hasTarget:Boolean=false,onCourses:(()->Unit)?=null,
    onClearSelection:(()->Unit)?=null,historyAvailable:Boolean=true,supportsSensors:Boolean=true
) {
    ObserveUiComposition("home")
    val monitor=rememberCompositionMonitor()
    val zoneId=ZoneId.systemDefault().id
    val zone=remember(zoneId) {ZoneId.of(zoneId)}
    val today=remember(nowMs/60_000,zone) {Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()}
    val dateLabel=remember(today) {today.format(DateTimeFormatter.ofPattern("M月d日  EEEE",Locale.CHINA))}
    val days=remember(history,zone) { homeDays(history,zone) }

    var monthValue by rememberSaveable { mutableStateOf(YearMonth.from(today).toString()) }
    var selectedEpoch by rememberSaveable { mutableLongStateOf(today.toEpochDay()) }
    val month=remember(monthValue) {YearMonth.parse(monthValue)}
    val selected=remember(selectedEpoch) {LocalDate.ofEpochDay(selectedEpoch)}
    val selectedDay=days[selected]
    var showCalendar by rememberSaveable { mutableStateOf(false) }
    val recent=remember(history) { history.filter { it.status=="saved" && !it.isSimulated }.sortedByDescending { it.startMs }.take(2) }
    val visibleRides=remember(days,today,month,showCalendar,recent) {
        val startOfWeek=today.minusDays((today.dayOfWeek.value-1).toLong())
        (recent+days.filterKeys { date ->
            (!date.isBefore(startOfWeek) && date.isBefore(startOfWeek.plusWeeks(1))) ||
                (showCalendar && YearMonth.from(date)==month)
        }.values.flatMap { it.rides }).distinctBy { it.id }
    }
    var visibleEnergy by remember(energyStore) {mutableStateOf(emptyMap<Long,Double>())}
    LaunchedEffect(energyStore,visibleRides) {
        if(energyStore!=null) visibleEnergy=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            visibleRides.mapNotNull { ride ->
                val value=ride.storedKcal ?: ride.avgPower?.let {
                    try {energyStore.energyForSavedRide(ride.id)} catch(_:android.database.SQLException) { null }
                }
                value?.takeIf { it>=0.0 }?.let { ride.id to it }
            }.toMap()
        }
    }
    val energy=if(energyStore==null) energyKcal else visibleEnergy
    val week=remember(days,today,energy) { homeWeek(days,today,energy) }
    val monthSummary=remember(days,month,energy) { homePeriod(days,month.atDay(1),month.plusMonths(1).atDay(1),energy) }
    val weekModel=remember(week) {HomeWeekModel(week)}
    val calendarModel=remember(days,month,monthSummary,today) {HomeCalendarModel(month,today,days,monthSummary)}
    val readings=homeDisplayKey(live,powerName,powerStatus,hrName,hrStatus,nowMs,zone)
    val state=rememberLazyListState()
    var returnToCalendar by rememberSaveable { mutableStateOf(false) }
    var showEnergyInfo by remember { mutableStateOf(false) }
    fun selectMonth(next: YearMonth) {
        monthValue=next.toString()
        selectedEpoch=(if(next==YearMonth.from(today)) today
            else days.keys.filter { YearMonth.from(it)==next }.maxOrNull() ?: next.atDay(1)).toEpochDay()
    }
    val calendarRows=remember(month) {homeMonthCells(month).chunked(7)}
    val previous=remember(month,days,today) {{selectMonth(month.minusMonths(1))}}
    val next=remember(month,days,today) {{selectMonth(month.plusMonths(1))}}
    val thisMonth=remember(days,today) {{selectMonth(YearMonth.from(today))}}
    val selectDate=remember {{date:LocalDate -> selectedEpoch=date.toEpochDay()}}
    LaunchedEffect(Unit) {
        if(returnToCalendar) {showCalendar=true;returnToCalendar=false}
    }
    LaunchedEffect(state,monitor) {
        if(monitor==null)return@LaunchedEffect
        snapshotFlow {state.isScrollInProgress}.distinctUntilChanged().collect {scrolling->
            val visible=state.layoutInfo.visibleItemsInfo
            monitor.homeScroll(scrolling,visible.firstOrNull()?.index,visible.lastOrNull()?.index,visible.size)
        }
    }
    val openCalendar: (LocalDate) -> Unit = remember {
        { date ->
            monthValue=YearMonth.from(date).toString()
            selectedEpoch=date.toEpochDay()
            showCalendar=true
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(rc.bg)) {
    val wide=maxWidth>maxHeight && maxWidth.value/LocalDensity.current.fontScale>=660
    val cover:@Composable ()->Unit={
        DepartureCover(dateLabel,week,start,course,hasTarget,onCourses,onClearSelection,historyAvailable) {showCalendar=true}
    }
    Row(Modifier.fillMaxSize()) {
    if(wide) {
        Column(Modifier.weight(.95f).verticalScroll(rememberScrollState()).padding(bottom=12.dp)) { cover() }
        VerticalDivider(Modifier.padding(vertical=16.dp),color=rc.line)
    }
    LazyColumn(state=state,modifier=Modifier.weight(1.05f).fillMaxHeight(),contentPadding=PaddingValues(top=if(wide)12.dp else 0.dp,bottom=18.dp)) {
        if(!wide)item("start") { cover() }
        item("readiness") {
            HomeReadiness(readings, lowBatteryThreshold, devices, onDevice, onConnectSaved, onGnss, onWeather, supportsSensors)
        }
        if(recent.isNotEmpty()) {
            item("recent_header") {
                Row(Modifier.padding(horizontal=20.dp).fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Text("最近骑行",Modifier.weight(1f),color=rc.ink,fontSize=21.sp,fontWeight=FontWeight.Bold)
                    if(allHistory!=null) TextButton(onClick=allHistory,contentPadding=PaddingValues(horizontal=0.dp)) {
                        Text("全部",color=rc.green)
                        RoadSymbol(RoadIcon.ChevronRight,rc.green,Modifier.size(16.dp))
                    }
                }
            }
            items(recent,key={"recent_${it.id}"}) {ride->
                Column(Modifier.padding(horizontal=20.dp)) { FieldRideRow(ride,energyStore,view,energy[ride.id]);HorizontalDivider(color=rc.line) }
            }
        }
        if(historyAvailable) {
            item("week") {
                Box(Modifier.fillMaxWidth().padding(16.dp)){
                    HomeWeekCard(weekModel,today.toEpochDay(),openCalendar) {showEnergyInfo=true}
                }
            }
        }
    }
    }
    }
    if(showCalendar && historyAvailable) ModalBottomSheet(onDismissRequest={showCalendar=false},
        sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true),
        containerColor=rc.bg,shape=RoadShape.sheet) {
        LazyColumn(Modifier.fillMaxWidth().fillMaxHeight(.88f),contentPadding=PaddingValues(start=18.dp,end=18.dp,bottom=32.dp)) {
            item("calendar_heading") {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Text("骑行日历",Modifier.weight(1f),fontSize=20.sp,color=rc.ink,fontWeight=FontWeight.SemiBold)
                    IconButton(onClick={showCalendar=false},modifier=Modifier.semantics {contentDescription="关闭日历"}) {
                        RoadSymbol(RoadIcon.Close,rc.muted)
                    }
                }
            }
            item("calendar") {HomeCalendarHeader(calendarModel,previous,next,thisMonth)}
            items(calendarRows.size,key={"calendar_week_$it"},contentType={"home_calendar_week"}) {weekIndex->
                val weekDates=calendarRows[weekIndex]
                val chosen=selectedEpoch.takeIf {epoch->weekDates.any {it?.toEpochDay()==epoch}} ?: Long.MIN_VALUE
                HomeCalendarWeek(calendarModel,weekIndex,chosen,selectDate)
            }
            item("calendar_footer") {HomeBlock {HomeCalendarFooter(calendarModel)}}
            item("day_header") {HomeBlock {Section(if(selected==today)"今天的骑行" else "${selected.monthValue}月${selected.dayOfMonth}日")}}
            if(selectedDay==null)item("day_empty") {
                Text("这一天没有骑行记录",color=rc.muted,fontSize=14.sp,modifier=Modifier.padding(bottom=24.dp))
            }
            items(selectedDay?.rides.orEmpty(),key={"day_${it.id}"},contentType={"home_activity"}) {ride->
                HomeBlock {HomeRideRow(ride,energy[ride.id],{id->showCalendar=false;returnToCalendar=true;view(id)})}
            }
        }
    }
    if(showEnergyInfo) AlertDialog(onDismissRequest={showEnergyInfo=false},title={Text("踩踏热量估算")},
        text={Text("仅统计有连续功率计读数的时段。踩踏热量由正向机械做功折算，人体效率按 22% 计算。")},
        confirmButton={TextButton(onClick={showEnergyInfo=false}) {Text("知道了")}})

}

@Composable private fun DepartureCover(date: String, week: HomePeriod, start: () -> Unit,
    course:CourseEntry?,hasTarget:Boolean,onCourses:(()->Unit)?,onClearSelection:(()->Unit)?,historyAvailable:Boolean,
    calendar: () -> Unit) {
    Column(Modifier.fillMaxWidth().background(rc.bg).padding(horizontal = 20.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(top=8.dp)) {
            val compact=maxWidth.value / LocalDensity.current.fontScale < 202f
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("踏风", color = rc.ink, fontSize = 30.sp, fontWeight = FontWeight.Black)
                Spacer(Modifier.weight(1f))
                Row(Modifier.clip(RoadShape.control).clickable(enabled=historyAvailable,role=Role.Button,onClickLabel="查看骑行日历",onClick=calendar)
                    .heightIn(min=48.dp).padding(horizontal=4.dp),verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(7.dp)) {
                    Text(if(compact)date.substringBefore("  ") else date, color=rc.muted, fontSize=12.sp)
                    RoadSymbol(RoadIcon.Calendar,if(historyAvailable)rc.ink else rc.muted,Modifier.size(17.dp))
                }
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 14.dp)) {
            val fontScale = LocalDensity.current.fontScale
            // Reserve space for the actual reading and touch target before allocating room to artwork.
            val totals=remember(week){JournalTotals(week.days)}
            val km=if(week.count==0)"0.0" else totals.distanceKm?.let {decimal(it)}
            val readingWidth = ((if((km?.length ?: 0)>5) 178.dp else 158.dp) * fontScale).coerceAtLeast(134.dp)
            val artWidth = (maxWidth - readingWidth).coerceIn(0.dp, 300.dp)
            val width=if(artWidth>=76.dp) readingWidth else maxWidth
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("本周骑行", color = rc.muted, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    if(!historyAvailable) Numeral("—",46f,rc.muted)
                    else if(km==null)Text("距离未记录",color=rc.ink,fontWeight=FontWeight.Bold,fontSize=20.sp)
                    else Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        val size=((width.value/fontScale-26f)/(km.length*.49f)).coerceIn(20f,46f)
                        Text(km,color=rc.ink,fontFamily=RaceFont,fontSize=size.sp,lineHeight=48.sp,
                            maxLines=1,softWrap=false,modifier=Modifier.weight(1f,fill=false))
                        Text("km", Modifier.padding(bottom = 4.dp), color = rc.muted, fontSize = 13.sp)
                    }
                    Text(if(historyAvailable)"${week.count} 次  ·  ${clockText(week.activeMs / 1000)}" else "暂无可用统计", color = rc.muted, fontSize = 12.sp)
                    if(totals.missing in 1 until totals.count)Text("${totals.missing} 次未记录距离",color=rc.muted,fontSize=12.sp)
                    Spacer(Modifier.height(6.dp))
                    Row(Modifier.clip(RoadShape.control).background(fieldOrange)
                        .clickable(role = Role.Button, onClick = start).heightIn(min = 48.dp).padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("准备出发", color = onFieldOrange, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        RoadSymbol(RoadIcon.ArrowRight, onFieldOrange, Modifier.size(16.dp))
                    }
                }
                if (artWidth >= 76.dp) {
                    Image(painterResource(R.drawable.departure_cover), contentDescription = null,
                        modifier = Modifier.size(artWidth, (artWidth / 1.5f).coerceAtMost(155.dp)),
                        contentScale = ContentScale.Fit)
                }
            }
        }
        if(course!=null || hasTarget) {
            Row(Modifier.fillMaxWidth().padding(bottom=8.dp).clip(RoadShape.control).background(rc.surface),
                verticalAlignment=Alignment.CenterVertically) {
                Row(Modifier.weight(1f).clip(RoadShape.control)
                    .clickable(enabled=onCourses!=null,role=Role.Button,onClickLabel="查看本次路线") { onCourses?.invoke() }
                    .heightIn(min=48.dp).padding(start=14.dp,end=8.dp,top=8.dp,bottom=8.dp),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                    RoadSymbol(if(course==null)RoadIcon.Flag else RoadIcon.Route,rc.green,Modifier.size(20.dp))
                    Column(Modifier.weight(1f)) {
                        Text(course?.name ?: "已选目标赛段",color=rc.ink,fontSize=15.sp,
                            fontWeight=FontWeight.SemiBold,maxLines=2,overflow=TextOverflow.Ellipsis)
                        if(course!=null)Text("本次路书 · "+courseDistanceLabel(course.distanceM)+
                            (if(hasTarget)" · 已选目标赛段" else ""),color=rc.green,fontSize=12.sp,lineHeight=18.sp)
                    }
                    RoadSymbol(RoadIcon.ChevronRight,rc.muted,Modifier.size(16.dp))
                }
                if(onClearSelection!=null) {
                    VerticalDivider(Modifier.height(24.dp),color=rc.line)
                    IconButton(onClick=onClearSelection) {
                        RoadSymbol(RoadIcon.Close,rc.muted,Modifier.size(18.dp),if(course==null)"取消目标赛段" else "取消本次路书")
                    }
                }
            }
        }
        HorizontalDivider(color=rc.line)
    }
}

@Composable private fun HomeWeekCard(model:HomeWeekModel,todayEpoch:Long,openDay:(LocalDate)->Unit,energyInfo:()->Unit) {
    ObserveUiComposition("home_week")
    val week=model.value
    val today=remember(todayEpoch) {LocalDate.ofEpochDay(todayEpoch)}
    val totals=remember(model){JournalTotals(week.days)}
    val byTime=totals.missing>0
    Panel {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Text(if(byTime)"本周时长分布" else "一周分布",Modifier.weight(1f),fontSize=15.sp,fontWeight=FontWeight.SemiBold,color=rc.ink)
            Text("${week.count} 次 · ${week.activeDays} 天",fontSize=12.sp,color=rc.muted)
        }
        if(week.count==0) {
            Text("本周还没有骑行记录",fontSize=13.sp,color=rc.muted,lineHeight=20.sp)
        } else {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val stack=maxWidth.value/LocalDensity.current.fontScale<236f
                val distance:@Composable (Modifier)->Unit={placement ->
                    val km=totals.distanceKm
                    if(km==null)Text("距离未记录",placement,color=rc.muted,fontSize=14.sp)
                    else HomeStat(if(byTime)"已记录距离" else "距离",decimal(km),"km",placement)
                }
                if(stack)Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    distance(Modifier.fillMaxWidth())
                    HomeStat("骑行时间",clockText(totals.seconds),"",Modifier.fillMaxWidth())
                } else Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(16.dp)) {
                    distance(Modifier.weight(1f))
                    HomeStat("骑行时间",clockText(totals.seconds),"",Modifier.weight(1f))
                }
            }
            // Each column uses the same metric. Timed-only activities have no meaningful distance.
            fun value(day:HomeDay)=if(byTime)day.activeMs.toDouble() else day.distanceM
            val peak=week.days.maxOf {value(it)}.coerceAtLeast(1.0)
            Row(Modifier.fillMaxWidth()) {
                week.days.forEach {day->
                    val current=day.date==today
                    val active=day.rides.isNotEmpty()
                    val caption=if(byTime)clockText(day.activeMs/1000) else "${decimal(day.distanceM/1000)}公里"
                    Column(Modifier.weight(1f).clip(RoadShape.small)
                        .background(if(current)rc.tint else Color.Transparent)
                        .clickable(enabled=day.date<=today || active,role=Role.Button,onClickLabel="查看当天骑行"){openDay(day.date)}
                        .semantics {
                            contentDescription="${day.date.monthValue}月${day.date.dayOfMonth}日，"+
                                if(active)"${day.rides.size}次骑行，$caption" else "无骑行"
                        }.padding(vertical=6.dp),
                        horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(5.dp)) {
                        Box(Modifier.height(42.dp).fillMaxWidth(),contentAlignment=Alignment.BottomCenter) {
                            Box(Modifier.fillMaxWidth(.65f).height(2.dp).clip(CircleShape).background(rc.line))
                            if(active)Box(Modifier.fillMaxWidth(.57f).fillMaxHeight((value(day)/peak).toFloat().coerceIn(.08f,1f))
                                .clip(RoundedCornerShape(topStart=4.dp,topEnd=4.dp)).background(if(current)rc.green else rc.green.copy(alpha=.64f)))
                        }
                        Text(if(current)"今" else "一二三四五六日"[day.date.dayOfWeek.value-1].toString(),
                            fontSize=12.sp,color=if(current)rc.green else rc.muted,fontWeight=if(current)FontWeight.Bold else FontWeight.Medium)
                    }
                }
            }
            if(week.energyKcal!=null)Row(Modifier.fillMaxWidth().heightIn(min=48.dp).clip(RoadShape.small)
                .clickable(role=Role.Button,onClick=energyInfo),verticalAlignment=Alignment.CenterVertically) {
                Text("踩踏热量估算",Modifier.weight(1f),fontSize=12.sp,color=rc.muted)
                HomeNumber(decimal(week.energyKcal,0),18)
                Text(" kcal",fontSize=11.sp,color=rc.muted)
                Spacer(Modifier.width(8.dp));RoadSymbol(RoadIcon.Info,rc.muted,Modifier.size(16.dp))
            }
        }
    }
}

@Composable private fun HomeWeather(readings:HomeWeatherDisplay,open:()->Unit) {
    ObserveUiComposition("home_weather")
    val fetched=readings.weatherFetchedAt
    val condition=readings.weatherCondition.orEmpty()
    val icon=when {
        "雨" in condition -> RoadIcon.Rain
        "晴" in condition -> RoadIcon.Sun
        else -> RoadIcon.Cloud
    }
    Column(Modifier.fillMaxWidth().clickable(role=Role.Button,onClickLabel="查看骑行天气",onClick=open)
        .padding(vertical=7.dp).heightIn(min=48.dp),verticalArrangement=Arrangement.spacedBy(3.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min=36.dp),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            RoadSymbol(icon,rc.muted,Modifier.size(20.dp))
            Column(Modifier.weight(1f)) {
                Text(readings.weatherPlace ?: "骑行天气",color=rc.ink,fontSize=14.sp,fontWeight=FontWeight.Medium,
                    maxLines=2,overflow=TextOverflow.Ellipsis)
                val subtitle=when {
                    readings.lastWeatherTime!=null -> "上次天气 · "+dateText(readings.lastWeatherTime,"M/d HH:mm")
                    fetched==null -> readings.weatherStatus
                    else -> listOfNotNull(readings.weatherCondition,readings.windSpeed?.let {
                        (homeWindFrom(readings.windFrom) ?: "风速")+" "+decimal(it)+"\u00A0m/s"
                    }).joinToString("  ·  ")
                }
                if(subtitle.isNotBlank()) Text(subtitle,color=rc.muted,fontSize=12.sp,lineHeight=18.sp)
            }
            if(readings.lastWeatherTime==null && readings.temperature!=null) {
                Text(decimal(readings.temperature,0)+"°C",color=rc.ink,fontSize=19.sp,fontWeight=FontWeight.SemiBold)
            }
            RoadSymbol(RoadIcon.ChevronRight,rc.muted,Modifier.size(16.dp))
        }
        if(fetched!=null) BoxWithConstraints(Modifier.fillMaxWidth()) {
            val compact=maxWidth.value / LocalDensity.current.fontScale < (if(readings.weatherOlderThanDay)302f else 264f)
            val updated=dateText(fetched,if(readings.weatherOlderThanDay)"M/d HH:mm" else "HH:mm")+" 更新"
            if(compact) Column {
                Text(updated,color=rc.muted,fontSize=11.sp)
                readings.weatherSource?.let {WeatherProviderCredit(it)}
            } else Row(Modifier.fillMaxWidth().padding(start=28.dp),verticalAlignment=Alignment.CenterVertically) {
                Text(updated,Modifier.weight(1f),color=rc.muted,fontSize=11.sp)
                readings.weatherSource?.let {WeatherProviderCredit(it)}
            }
        }
        readings.weatherQuotaNotice?.let {Text(it,color=rc.warning,fontSize=12.sp)}
    }
}

private data class HomeSensorInfo(
    val kind: String, val title: String, val icon: RoadIcon, val name: String?, val status: String,
    val value: Int?, val unit: String, val batteryPercent: Int?
) {
    val empty get() = name == null && value == null
}

@Composable private fun HomeReadiness(
    readings: HomeDisplayKey, lowBatteryThreshold: Int, manage: () -> Unit, onDevice: (String) -> Unit,
    connect: (() -> Unit)?, onGnss: () -> Unit, onWeather: () -> Unit, supportsSensors: Boolean
) {
    val power = HomeSensorInfo("power", "功率计", RoadIcon.Power, readings.powerName, readings.powerStatus,
        readings.watts, "W", readings.powerBatteryPercent)
    val heart = HomeSensorInfo("hr", "心率", RoadIcon.Heart, readings.heartName, readings.heartStatus,
        readings.heart?.takeIf { it > 0 }, "bpm", readings.heartBatteryPercent)
    val sensors=listOf(power,heart).filterNot {it.empty}
    val reconnect=connect?.takeIf { supportsSensors && sensors.isNotEmpty() }
    val missing=when {
        power.empty && !heart.empty -> power
        heart.empty && !power.empty -> heart
        else -> null
    }
    // A saved sensor owns its place even before its first packet.
    Column(Modifier.fillMaxWidth().padding(horizontal=20.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val showAction=reconnect!=null || sensors.size<2
            val stacked=showAction && maxWidth.value/LocalDensity.current.fontScale<245f
            val gps=readings.gps.label
            val issue=readings.gps.needsAttention
            val location:@Composable (Modifier)->Unit={ placement ->
                Row(placement.clip(RoadShape.control).clickable(role=Role.Button,onClickLabel="查看卫星定位",onClick=onGnss)
                    .heightIn(min=55.dp),verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(7.dp)) {
                    RoadSymbol(RoadIcon.Location,if(issue)rc.warning else rc.muted,Modifier.size(18.dp))
                    Text(gps,color=if(issue)rc.warning else rc.ink,fontSize=13.sp,lineHeight=19.sp)
                }
            }
            val action:@Composable ()->Unit={
                if(showAction) TextButton(onClick={
                    when {
                        reconnect!=null -> reconnect()
                        supportsSensors && missing!=null -> onDevice(missing.kind)
                        else -> manage()
                    }
                }) {
                    RoadSymbol(RoadIcon.Bluetooth,rc.muted,Modifier.size(17.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(when {
                        reconnect!=null -> "一键连接"
                        !supportsSensors -> "设备状态"
                        missing!=null -> "添加"+missing.title
                        else -> "添加设备"
                    },color=rc.ink,fontSize=13.sp)
                }
            }
            if(stacked)Column {location(Modifier.fillMaxWidth());action()}
            else Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                location(Modifier.weight(1f));action()
            }
        }
        if(sensors.isNotEmpty()) BoxWithConstraints(Modifier.fillMaxWidth().padding(bottom=12.dp)) {
            val gap=8.dp
            val minWidth=72.dp + with(LocalDensity.current) { 12.sp.toDp() } * 6
            if(sensors.size>1 && maxWidth < minWidth * 2 + gap) {
                Column(verticalArrangement=Arrangement.spacedBy(gap)) {
                    sensors.forEach { HomeSensor(it,lowBatteryThreshold,onDevice,Modifier.fillMaxWidth()) }
                }
            } else {
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(gap)) {
                    sensors.forEach { HomeSensor(it,lowBatteryThreshold,onDevice,Modifier.weight(1f)) }
                }
            }
        }
        HorizontalDivider(color=rc.line)
        Box(Modifier.fillMaxWidth().padding(vertical=6.dp)) {HomeWeather(readings.weatherDisplay(),onWeather)}
    }
}

@Composable internal fun sensorAccent(icon:RoadIcon) =
    if(icon!=RoadIcon.Heart) rc.green else if(rc.dark) Color(0xFFFFAA9E) else Color(0xFFA03D38)

@Composable private fun HomeSensor(sensor: HomeSensorInfo, lowThreshold: Int, open: (String) -> Unit, modifier: Modifier) {
    val name = sensor.name?.takeIf { it.isNotBlank() }
    val status = if(sensor.status.startsWith("已连接，")) "等待数据"
        else sensor.status.substringBefore(" · ").ifBlank { "等待数据" }
    val density = LocalDensity.current
    val muted = rc.muted
    Column(modifier.clip(RoadShape.inset).background(rc.surface)
        .clickable(role=Role.Button, onClickLabel="查看${sensor.title}详情", onClick={open(sensor.kind)})
        .padding(horizontal=12.dp, vertical=11.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment=Alignment.CenterVertically) {
            RoadSymbol(sensor.icon, sensorAccent(sensor.icon), Modifier.size(16.dp))
            Spacer(Modifier.width(5.dp))
            Text(sensor.title, Modifier.weight(1f), color=muted, fontSize=12.sp, lineHeight=17.sp,
                maxLines=1, overflow=TextOverflow.Ellipsis)
            sensor.batteryPercent?.let { HomeSensorBattery(it, lowThreshold) }
        }
        val readout = buildAnnotatedString {
            if (sensor.value == null) {
                withStyle(SpanStyle(fontSize=15.sp, fontWeight=FontWeight.Medium)) { append(status) }
            } else {
                append(sensor.value.toString())
                withStyle(SpanStyle(fontSize=13.sp, fontWeight=FontWeight.Normal, color=muted)) {
                    append(" " + sensor.unit)
                }
            }
        }
        Text(readout, Modifier.paddingFromBaseline(top=with(density) { 31.sp.toDp() }, bottom=with(density) { 8.sp.toDp() }),
            fontSize=25.sp, fontWeight=FontWeight.SemiBold, color=if(sensor.value==null && status!="等待数据" && !status.startsWith("正在")) rc.warning else rc.ink,
            maxLines=1, overflow=TextOverflow.Ellipsis,
            style=TextStyle(fontFeatureSettings="tnum"))
        Text(name ?: status, color=muted, fontSize=12.sp, lineHeight=17.sp,
            maxLines=1, overflow=TextOverflow.Ellipsis)
    }
}

@Composable private fun HomeSensorBattery(percent: Int, threshold: Int) {
    val low = threshold > 0 && percent <= threshold
    val color = if (low) rc.warning else rc.green
    val description = if (low) "设备电量低，剩余百分之$percent" else "设备电量百分之$percent"
    Row(Modifier.clearAndSetSemantics { contentDescription=description },
        verticalAlignment=Alignment.CenterVertically, horizontalArrangement=Arrangement.spacedBy(3.dp)) {
        Canvas(Modifier.size(width=19.dp, height=12.dp)) {
            val u = size.width / 21f
            val stroke = 1.5f * u
            val top = center.y - 4.75f * u
            drawRoundRect(color, Offset(u,top), Size(16.5f*u,9.5f*u),
                CornerRadius(2.2f*u), style=Stroke(stroke))
            drawLine(color, Offset(20f*u,center.y-1.75f*u), Offset(20f*u,center.y+1.75f*u),
                strokeWidth=stroke, cap=StrokeCap.Round)
            if (percent > 0) drawRoundRect(color, Offset(3f*u,top+2f*u),
                Size((12.5f*u*percent/100).coerceAtLeast(u),5.5f*u), CornerRadius(u))
        }
        Text("$percent%", color=color, fontSize=12.sp, lineHeight=17.sp, maxLines=1,
            style=TextStyle(fontFeatureSettings="tnum"))
    }
}

@Composable private fun HomeBlock(content:@Composable ()->Unit) {
    Column(Modifier.fillMaxWidth().padding(bottom=16.dp)) {content()}
}

@Composable private fun HomeCalendarHeader(model:HomeCalendarModel,previous:()->Unit,next:()->Unit,thisMonth:()->Unit) {
    ObserveUiComposition("home_calendar_header")
    val month=model.month;val today=model.today
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart=20.dp,topEnd=20.dp))
        .background(rc.surface).padding(top=12.dp,bottom=4.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal=16.dp),verticalAlignment=Alignment.CenterVertically) {
            Text("骑行日历",Modifier.weight(1f),fontSize=12.sp,color=rc.muted)
            if(month!=YearMonth.from(today))TextButton(onClick=thisMonth) {Text("回到本月",fontSize=12.sp)}
        }
        Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically) {
            IconButton(onClick=previous,modifier=Modifier.size(48.dp).semantics {contentDescription="上个月"}) {
                HomeGlyph("previous",rc.muted,Modifier.size(18.dp))
            }
            Text("${month.year}年 ${month.monthValue}月",Modifier.weight(1f),color=rc.ink,fontSize=16.sp,
                fontWeight=FontWeight.Medium,textAlign=androidx.compose.ui.text.style.TextAlign.Center)
            IconButton(onClick=next,enabled=month<YearMonth.from(today),
                modifier=Modifier.size(48.dp).semantics {contentDescription="下个月"}) {
                HomeGlyph("next",if(month<YearMonth.from(today))rc.muted else rc.line,Modifier.size(18.dp))
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal=8.dp)) {
            listOf("一","二","三","四","五","六","日").forEach {
                Text(it,Modifier.weight(1f).padding(vertical=4.dp),fontSize=11.sp,color=rc.muted,
                    textAlign=androidx.compose.ui.text.style.TextAlign.Center)
            }
        }
    }
}

@Composable private fun HomeCalendarWeek(model:HomeCalendarModel,index:Int,selectedEpoch:Long,select:(LocalDate)->Unit) {
    ObserveUiComposition("home_calendar_week")
    val dates=remember(model.month,index) {homeMonthCells(model.month).drop(index*7).take(7)}
    Row(Modifier.fillMaxWidth().background(rc.surface).padding(horizontal=8.dp,vertical=1.dp)) {
        dates.forEach {date->
            if(date==null)Spacer(Modifier.weight(1f).height(48.dp))
            else {
                val count=model.days[date]?.rides?.size ?: 0
                val chosen=date.toEpochDay()==selectedEpoch
                val future=date>model.today && count==0
                Column(Modifier.weight(1f).heightIn(min=48.dp).clip(RoadShape.control)
                    .background(if(chosen)rc.green else Color.Transparent)
                    .then(if(date==model.today && !chosen)Modifier.border(1.dp,rc.green.copy(alpha=.6f),RoadShape.control) else Modifier)
                    .clickable(enabled=!future,role=Role.Button){select(date)}
                    .semantics {contentDescription="${date.monthValue}月${date.dayOfMonth}日，${count}次骑行";this.selected=chosen}
                    .padding(vertical=6.dp),horizontalAlignment=Alignment.CenterHorizontally,
                    verticalArrangement=Arrangement.spacedBy(4.dp)) {
                    val on=if(chosen) rc.onGreen else if(future)rc.muted.copy(alpha=.4f) else rc.ink
                    Text(date.dayOfMonth.toString(),fontSize=14.sp,color=on,fontWeight=if(chosen)FontWeight.SemiBold else FontWeight.Medium)
                    Row(Modifier.height(4.dp),horizontalArrangement=Arrangement.spacedBy(2.dp)) {
                        repeat(count.coerceAtMost(3)) {Box(Modifier.size(4.dp).clip(CircleShape).background(if(chosen)on else rc.green))}
                    }
                }
            }
        }
    }
}

@Composable private fun HomeCalendarFooter(model:HomeCalendarModel) {
    ObserveUiComposition("home_calendar_footer")
    val totals=remember(model){JournalTotals(model.summary.days)}
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(bottomStart=20.dp,bottomEnd=20.dp))
        .background(rc.surface).padding(horizontal=16.dp,vertical=12.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        HorizontalDivider(color=rc.line)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            Text("${model.month.monthValue} 月骑行 ${model.summary.activeDays} 天",Modifier.weight(1f),fontSize=12.sp,color=rc.muted)
            val distance=if(totals.count==0)"0.0 km" else totals.distanceKm?.let {"${decimal(it)} km"} ?: "距离未记录"
            Text(distance,fontSize=13.sp,color=rc.ink,fontWeight=FontWeight.SemiBold)
        }
        if(totals.missing in 1 until totals.count)Text("其中 ${totals.missing} 次未记录距离",fontSize=12.sp,color=rc.muted)
    }
}

@Composable private fun HomeRideRow(ride: Ride, kcal: Double?, open: (Long) -> Unit, showDate: Boolean=false) {
    ObserveUiComposition("home_activity")
    Row(Modifier.fillMaxWidth().clip(round).background(rc.surface).clickable(role=Role.Button){open(ride.id)}
        .padding(16.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(5.dp)) {
            Text(rideDisplayTitle(ride),fontSize=15.sp,fontWeight=FontWeight.SemiBold,color=rc.ink,
                maxLines=1,overflow=TextOverflow.Ellipsis)
            Text(dateText(ride.startMs,if(showDate) "M月d日  HH:mm" else "HH:mm"),fontSize=12.sp,color=rc.muted)
            val distance=ride.recordedDistanceKm
            if(distance==null)Text("距离未记录",fontSize=14.sp,color=rc.muted)
            else Row(verticalAlignment=Alignment.Bottom,horizontalArrangement=Arrangement.spacedBy(5.dp)) {
                HomeNumber(decimal(distance,2),26)
                Text("km",fontSize=11.sp,color=rc.muted,modifier=Modifier.padding(bottom=4.dp))
            }
            Text(clockText(ride.timerMs/1000)+(kcal?.takeIf { it.isFinite() && it>=0 }?.let { "  ·  踩踏热量估算 ${decimal(it,0)} kcal" } ?: ""),
                fontSize=12.sp,color=rc.muted,maxLines=2)
        }
        HomeGlyph("next",rc.muted,Modifier.size(16.dp))
    }
}

@Composable private fun HomeStat(title: String, value: String, unit: String, modifier: Modifier, large: Boolean=false) {
    Column(modifier,verticalArrangement=Arrangement.spacedBy(3.dp)) {
        Text(title,fontSize=11.sp,color=rc.muted,maxLines=2)
        Row(verticalAlignment=Alignment.Bottom,horizontalArrangement=Arrangement.spacedBy(4.dp)) {
            HomeNumber(value,if(large) { if(value.length>7) 25 else 29 } else 25,modifier=Modifier.weight(1f,fill=false))
            if(unit.isNotEmpty()) Text(unit,fontSize=10.sp,color=rc.muted,modifier=Modifier.padding(bottom=4.dp))
        }
    }
}

@Composable private fun HomeNumber(value: String, size: Int, modifier: Modifier=Modifier) {
    Text(value,modifier,color=rc.ink,fontSize=size.sp,fontWeight=FontWeight.SemiBold,
        style=TextStyle(fontFeatureSettings="tnum"),maxLines=1,softWrap=false,overflow=TextOverflow.Ellipsis)
}

@Composable private fun HomeGlyph(kind:String,color:Color,modifier:Modifier=Modifier) {
    val icon=when(kind) {
        "next"->RoadIcon.ChevronRight
        "previous"->RoadIcon.ChevronLeft
        "start"->RoadIcon.ArrowRight
        "calendar"->RoadIcon.Calendar
        "location"->RoadIcon.Location
        "weather"->RoadIcon.Cloud
        else->RoadIcon.Power
    }
    RoadSymbol(icon,color,modifier.size(22.dp))
}
