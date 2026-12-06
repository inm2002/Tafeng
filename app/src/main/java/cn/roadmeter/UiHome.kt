package cn.roadmeter

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collect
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
    onDevice:(String)->Unit, lowBatteryThreshold:Int=20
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
                val value=ride.storedKcal ?: ride.avgPower?.let { energyStore.energyForSavedRide(ride.id) }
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
    LazyColumn(state=state,modifier=Modifier.fillMaxSize().background(rc.bg),contentPadding=PaddingValues(bottom=18.dp)) {
        item("start") { DepartureCover(dateLabel,week,start) {showCalendar=true} }
        item("readiness") {
            val sensors = listOfNotNull(
                HomeSensorInfo("功率计", RoadIcon.Power, powerName, powerStatus, readings.watts, "W", readings.powerBatteryPercent)
                    .takeIf { it.name != null || it.value != null },
                HomeSensorInfo("心率", RoadIcon.Heart, hrName, hrStatus, readings.heart?.takeIf { it > 0 }, "bpm", readings.heartBatteryPercent)
                    .takeIf { it.name != null || it.value != null }
            )
            val connect = onConnectSaved?.takeIf { sensors.any { it.name != null && it.value == null } }
            Column(Modifier.fillMaxWidth().padding(horizontal=20.dp)) {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).clickable(role=Role.Button,onClick=onGnss).heightIn(min=55.dp),
                        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)) {
                        RoadSymbol(RoadIcon.Location,rc.muted,Modifier.size(18.dp))
                        Text(readings.gpsStatus.replace("卫星定位 ±0 m","定位已就绪"),color=rc.ink,fontSize=13.sp)
                    }
                    if(sensors.isEmpty() || connect!=null) TextButton(onClick=connect ?: devices) {
                        RoadSymbol(RoadIcon.Bluetooth,rc.muted,Modifier.size(17.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if(sensors.isEmpty()) "添加设备" else "连接我的设备",color=rc.ink,fontSize=13.sp)
                    }
                }
                if (sensors.isNotEmpty()) BoxWithConstraints(Modifier.fillMaxWidth().padding(bottom=12.dp)) {
                    // Leave room for the title and a three-digit battery percentage at the actual text scale.
                    val minCardWidth = 72.dp + with(LocalDensity.current) { 12.sp.toDp() } * 6
                    if (sensors.size > 1 && maxWidth < minCardWidth * 2 + 8.dp) {
                        Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                            sensors.forEach { HomeSensor(it, lowBatteryThreshold, { onDevice(if(it.icon==RoadIcon.Power) "power" else "hr") }, Modifier.fillMaxWidth()) }
                        }
                    } else {
                        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            sensors.forEach { HomeSensor(it, lowBatteryThreshold, { onDevice(if(it.icon==RoadIcon.Power) "power" else "hr") }, Modifier.weight(1f)) }
                        }
                    }
                }
                HorizontalDivider(color=rc.line)
            }
        }
        item("weather") {
            Box(Modifier.fillMaxWidth().padding(horizontal=20.dp,vertical=6.dp)) { HomeWeather(readings.weatherDisplay(),onWeather) }
        }
        if(recent.isNotEmpty()) {
            item("recent_header") {
                Row(Modifier.padding(horizontal=20.dp).fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Text("最近骑行",Modifier.weight(1f),color=rc.ink,fontSize=21.sp,fontWeight=FontWeight.Bold)
                    if(allHistory!=null) TextButton(onClick=allHistory) {Text("全部",color=rc.muted);RoadSymbol(RoadIcon.ChevronRight,rc.muted,Modifier.size(15.dp))}
                }
            }
            items(recent,key={"recent_${it.id}"}) {ride->
                Column(Modifier.padding(horizontal=20.dp)) { FieldRideRow(ride,energyStore,view,energy[ride.id]);HorizontalDivider(color=rc.line) }
            }
        }
        item("week") {Box(Modifier.fillMaxWidth().padding(16.dp)){HomeWeekCard(weekModel,today.toEpochDay(),{showEnergyInfo=true})}}
    }
    if(showCalendar) ModalBottomSheet(onDismissRequest={showCalendar=false},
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

@Composable private fun DepartureCover(date: String, week: HomePeriod, start: () -> Unit, calendar: () -> Unit) {
    Column(Modifier.fillMaxWidth().background(rc.bg).padding(horizontal = 20.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("踏风", Modifier.weight(1f), color = rc.ink, fontSize = 30.sp, fontWeight = FontWeight.Black)
            Row(Modifier.clip(RoadShape.control).clickable(role = Role.Button, onClickLabel = "查看骑行日历", onClick = calendar)
                .heightIn(min = 48.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Text(date, color = rc.muted, fontSize = 12.sp)
                RoadSymbol(RoadIcon.Calendar, rc.ink, Modifier.size(17.dp))
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 14.dp)) {
            val fontScale = LocalDensity.current.fontScale
            // Reserve space for the actual reading and touch target before allocating room to artwork.
            val readingWidth = (158.dp * fontScale).coerceAtLeast(134.dp)
            val artWidth = (maxWidth - readingWidth).coerceIn(0.dp, 300.dp)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("本周骑行", color = rc.muted, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(decimal(week.distanceM / 1000), color = rc.ink, fontFamily = RaceFont,
                            fontSize = 46.sp, lineHeight = 48.sp, modifier = Modifier.weight(1f, fill = false))
                        Text("km", Modifier.padding(bottom = 4.dp), color = rc.muted, fontSize = 13.sp)
                    }
                    Text("${week.count} 次  ·  ${clockText(week.activeMs / 1000)}", color = rc.muted, fontSize = 12.sp)
                    Spacer(Modifier.height(6.dp))
                    Row(Modifier.clip(RoadShape.control).background(fieldOrange)
                        .clickable(role = Role.Button, onClick = start).heightIn(min = 48.dp).padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("开始骑行", color = onFieldOrange, fontSize = 15.sp, fontWeight = FontWeight.Bold)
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
        HorizontalDivider(color = rc.line)
    }
}

@Composable private fun HomeWeekCard(model:HomeWeekModel,todayEpoch:Long,energyInfo:()->Unit) {
    ObserveUiComposition("home_week")
    val week=model.value
    val today=remember(todayEpoch) {LocalDate.ofEpochDay(todayEpoch)}
    Panel {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Text("一周分布",Modifier.weight(1f),fontSize=15.sp,fontWeight=FontWeight.SemiBold,color=rc.ink)
            Text("${week.count} 次 · ${week.activeDays} 天",fontSize=12.sp,color=rc.muted)
        }
        if(week.count==0) {
            Text("本周还没有骑行记录",fontSize=13.sp,color=rc.muted,lineHeight=20.sp)
        } else {
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(16.dp)) {
                HomeStat("距离",decimal(week.distanceM/1000),"km",Modifier.weight(1f))
                HomeStat("骑行时间",clockText(week.activeMs/1000),"",Modifier.weight(1f))
            }
            val max=week.days.maxOfOrNull {it.distanceM}?.coerceAtLeast(1.0) ?: 1.0
            Row(Modifier.fillMaxWidth().height(40.dp),horizontalArrangement=Arrangement.spacedBy(9.dp)) {
                week.days.forEach {day->
                    Column(Modifier.weight(1f).semantics {
                        contentDescription="${day.date.monthValue}月${day.date.dayOfMonth}日，${day.rides.size}次骑行，${decimal(day.distanceM/1000)}公里"
                    },horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(4.dp)) {
                        Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.BottomCenter) {
                            Box(Modifier.fillMaxWidth().height(2.dp).clip(CircleShape).background(rc.line))
                            if(day.rides.isNotEmpty())Box(Modifier.fillMaxWidth(.65f).fillMaxHeight((day.distanceM/max).toFloat().coerceIn(.1f,1f))
                                .clip(RoundedCornerShape(topStart=3.dp,topEnd=3.dp)).background(if(day.date==today)rc.green else rc.green.copy(alpha=.4f)))
                        }
                        Text(listOf("一","二","三","四","五","六","日")[day.date.dayOfWeek.value-1],fontSize=10.sp,color=rc.muted)
                    }
                }
            }
            if(week.energyKcal!=null)Row(Modifier.fillMaxWidth().heightIn(min=44.dp).clip(RoadShape.small)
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
    Column(Modifier.fillMaxWidth().clickable(role=Role.Button,onClick=open).padding(vertical=7.dp),
        verticalArrangement=Arrangement.spacedBy(3.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min=36.dp),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            RoadSymbol(RoadIcon.Cloud,rc.muted,Modifier.size(20.dp))
            Column(Modifier.weight(1f)) {
                Text(readings.weatherPlace ?: "骑行天气",color=rc.ink,fontSize=14.sp,fontWeight=FontWeight.Medium,
                    maxLines=2,overflow=TextOverflow.Ellipsis)
                val subtitle=when {
                    readings.lastWeatherTime!=null -> "上次天气 · "+dateText(readings.lastWeatherTime,"M/d HH:mm")
                    fetched==null -> readings.weatherStatus
                    else -> listOfNotNull(readings.weatherCondition,readings.windSpeed?.let {
                        (homeWindFrom(readings.windFrom) ?: "风速")+" "+decimal(it)+" m/s"
                    }).joinToString("  ·  ")
                }
                if(subtitle.isNotBlank()) Text(subtitle,color=rc.muted,fontSize=12.sp)
            }
            if(readings.lastWeatherTime==null && readings.temperature!=null) {
                Text(decimal(readings.temperature,0)+"°C",color=rc.ink,fontSize=19.sp,fontWeight=FontWeight.SemiBold)
            }
            RoadSymbol(RoadIcon.ChevronRight,rc.muted,Modifier.size(16.dp))
        }
        if(fetched!=null) Row(Modifier.fillMaxWidth().padding(start=28.dp),verticalAlignment=Alignment.CenterVertically) {
            Text(dateText(fetched,if(readings.weatherOlderThanDay)"M/d HH:mm" else "HH:mm")+" 更新",Modifier.weight(1f),
                color=rc.muted,fontSize=11.sp)
            readings.weatherSource?.let {WeatherProviderCredit(it)}
        }
        readings.weatherQuotaNotice?.let {Text(it,color=rc.warning,fontSize=12.sp)}
    }
}

private data class HomeSensorInfo(
    val title: String, val icon: RoadIcon, val name: String?, val status: String,
    val value: Int?, val unit: String, val batteryPercent: Int?
)

@Composable private fun HomeSensor(sensor: HomeSensorInfo, lowThreshold: Int, open: () -> Unit, modifier: Modifier) {
    val name = sensor.name?.takeIf { it.isNotBlank() }
    val status = sensor.status.substringBefore(" · ").ifBlank { "等待数据" }
    val density = LocalDensity.current
    val muted = rc.muted
    Column(modifier.clip(RoadShape.inset).background(rc.surface)
        .clickable(role=Role.Button, onClickLabel="管理设备", onClick=open)
        .padding(horizontal=12.dp, vertical=11.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment=Alignment.CenterVertically) {
            RoadSymbol(sensor.icon, muted, Modifier.size(15.dp))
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
            fontSize=25.sp, fontWeight=FontWeight.SemiBold, color=rc.ink, maxLines=1, overflow=TextOverflow.Ellipsis,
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
            Text("按日期查看活动",Modifier.weight(1f),fontSize=12.sp,color=rc.muted)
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
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(bottomStart=20.dp,bottomEnd=20.dp))
        .background(rc.surface).padding(horizontal=16.dp,vertical=12.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        HorizontalDivider(color=rc.line)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
            Text("本月 ${model.summary.activeDays} 天骑行",fontSize=12.sp,color=rc.muted)
            Text("${decimal(model.summary.distanceM/1000)} km",fontSize=13.sp,color=rc.ink,fontWeight=FontWeight.SemiBold)
        }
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
            Row(verticalAlignment=Alignment.Bottom,horizontalArrangement=Arrangement.spacedBy(5.dp)) {
                HomeNumber(decimal(ride.distanceM/1000,2),26)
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

@Composable private fun HomeGlyph(kind:String,color:Color,modifier:Modifier=Modifier.size(22.dp)) {
    val icon=when(kind) {
        "next"->RoadIcon.ChevronRight
        "previous"->RoadIcon.ChevronLeft
        "start"->RoadIcon.ArrowRight
        "calendar"->RoadIcon.Calendar
        "location"->RoadIcon.Location
        "weather"->RoadIcon.Cloud
        else->RoadIcon.Power
    }
    RoadSymbol(icon,color,modifier)
}
