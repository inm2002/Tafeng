package cn.roadmeter

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId

internal data class PhoneBatteryNow(val level:Int?,val temperature:Double?,val plugged:Boolean,val saver:Boolean)

/** Visible-page observer only: no service, polling, or additional background battery history. */
@Composable private fun currentPhoneBattery():PhoneBatteryNow? {
    val context=LocalContext.current.applicationContext
    val lifecycle=LocalView.current.findViewTreeLifecycleOwner()?.lifecycle
    var value by remember {mutableStateOf<PhoneBatteryNow?>(null)}
    DisposableEffect(context,lifecycle) {
        var registered=false
        fun update(intent:Intent?) {
            val level=intent?.getIntExtra(BatteryManager.EXTRA_LEVEL,-1) ?: -1
            val scale=intent?.getIntExtra(BatteryManager.EXTRA_SCALE,-1) ?: -1
            val temperature=intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE,Int.MIN_VALUE)
                ?.takeIf {it!=Int.MIN_VALUE}?.div(10.0)?.takeIf {it in -20.0..80.0}
            value=PhoneBatteryNow(if(scale>0 && level in 0..scale)(level*100.0/scale).toInt() else null,
                temperature,(intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED,0) ?: 0)!=0,
                context.getSystemService(PowerManager::class.java).isPowerSaveMode)
        }
        val receiver=object:BroadcastReceiver() {override fun onReceive(c:Context?,i:Intent?) {
            update(if(i?.action==Intent.ACTION_BATTERY_CHANGED)i else context.registerReceiver(null,IntentFilter(Intent.ACTION_BATTERY_CHANGED)))
        }}
        fun start() {if(!registered) {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            val sticky=context.registerReceiver(receiver,IntentFilter(Intent.ACTION_BATTERY_CHANGED).apply {addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)})
            registered=true;update(sticky)
        }}
        fun stop() {if(registered) {context.unregisterReceiver(receiver);registered=false}}
        val observer=LifecycleEventObserver {_,event->
            if(event==Lifecycle.Event.ON_START)start() else if(event==Lifecycle.Event.ON_STOP)stop()
        }
        lifecycle?.addObserver(observer)
        if(lifecycle==null || lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))start()
        onDispose {lifecycle?.removeObserver(observer);stop()}
    }
    return value
}

@Composable internal fun BatteryAnalysisScreen(store:Store,onBack:()->Unit) {
    var selected by rememberSaveable {mutableStateOf<Long?>(null)}
    var load by remember {mutableIntStateOf(0)}
    var failure by remember(store,load) {mutableStateOf(false)}
    val records by produceState<List<BatteryRideAnalysis>?>(null,store,load) {
        try {value=withContext(Dispatchers.IO) {
            val summaries=store.savedBatterySummaries()
            store.history().filterNot {it.isSimulated}.map {BatteryRideAnalysis(it,summaries[it.id] ?: summarizeBattery(emptyList()))}
        }} catch(_:android.database.SQLException) {failure=true}
    }
    val phone=currentPhoneBattery()
    val context=LocalContext.current
    var systemMessage by remember {mutableStateOf<String?>(null)}
    val back:()->Unit={if(selected!=null)selected=null else onBack()}
    val pageStates=rememberSaveableStateHolder()
    BackHandler(onBack=back)
    AnimatedContent(targetState=selected,transitionSpec={hierarchyMotion(targetState!=null)},label="电量分析层级") {id->
      pageStates.SaveableStateProvider(id?.let {"ride:$it"} ?: "overview") {
        if(id==null) {
            BatteryAnalysisContent(records,phone,onBack,select={selected=it},failure=failure,retry={load++},
                systemMessage=systemMessage,onSystem={
                    // Some OEMs expose the summary, others only the public battery settings page.
                    val opened=listOf("android.intent.action.POWER_USAGE_SUMMARY",Settings.ACTION_BATTERY_SAVER_SETTINGS).any {action->
                        try {context.startActivity(Intent(action));true}
                        catch(_:android.content.ActivityNotFoundException) {false}
                        catch(_:SecurityException) {false}
                    }
                    if(!opened)systemMessage="请在手机设置中打开「电池」，查看系统用电详情。"
                })
        } else {
            var attempt by remember(id) {mutableIntStateOf(0)}
            var detailFailed by remember(id,attempt) {mutableStateOf(false)}
            val readings by produceState<List<BatterySample>?>(null,id,attempt) {
                try {value=withContext(Dispatchers.IO) {store.batterySamples(id)}}
                catch(_:android.database.SQLException) {detailFailed=true}
            }
            SettingsFrame("单次骑行用电",back) { LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(18.dp),verticalArrangement=Arrangement.spacedBy(14.dp)) {
                item {records?.firstOrNull {it.ride.id==id}?.let {Head(rideDisplayTitle(it.ride),dateText(it.ride.startMs))}}
                item {val samples=readings
                    if(detailFailed) BatteryReadError {attempt++}
                    else if(samples==null)Label("正在读取…") else BatteryUsageCard(samples)
                }
            } }
        }
      }
    }
}

@Composable private fun BatteryReadError(retry:()->Unit) {
    Panel {
        Section("暂时无法读取电量记录")
        TextButton(onClick=retry) {Text("重试")}
    }
}

@Composable private fun BatterySummaryRow(primary:@Composable ()->Unit,secondary:@Composable ColumnScope.()->Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if(maxWidth.value / LocalDensity.current.fontScale < 272) {
            Column(verticalArrangement=Arrangement.spacedBy(6.dp)) {
                primary()
                Column(content=secondary)
            }
        } else {
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                Box(Modifier.weight(1f)) {primary()}
                Column(horizontalAlignment=Alignment.End,content=secondary)
            }
        }
    }
}

@Composable internal fun BatteryAnalysisContent(records:List<BatteryRideAnalysis>?,phone:PhoneBatteryNow?,
    onBack:()->Unit,select:(Long)->Unit,failure:Boolean=false,systemMessage:String?=null,retry:()->Unit={},onSystem:()->Unit={}) {
    var period by rememberSaveable {mutableIntStateOf(1)}
    val today=LocalDate.now()
    val since=remember(period,today) {if(period==2)Long.MIN_VALUE else today.minusDays(if(period==0)6 else 29)
        .atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()}
    val window=remember(records,since) {records.orEmpty().filter {it.ride.startMs>=since}}
    val observed=remember(window) {window.filter {it.summary.sampleCount>0}}
    val overview=remember(observed) {batteryOverview(observed)}
    SettingsFrame("电量分析",onBack) { LazyColumn(Modifier.fillMaxSize().semantics {contentDescription="电量分析内容"},contentPadding=PaddingValues(18.dp),
        verticalArrangement=Arrangement.spacedBy(14.dp)) {
        item {Panel {
            BatterySummaryRow(primary={
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                    RoadSymbol(RoadIcon.Battery,rc.green,Modifier.size(26.dp))
                    Column {
                        Label("当前手机")
                        Text(phone?.level?.let {"$it%"} ?: "—",color=rc.ink,fontSize=30.sp,fontWeight=FontWeight.SemiBold)
                    }
                }
            }) {
                Text(when(phone?.plugged){true->"外接电源";false->"使用电池";null->"正在读取…"},color=rc.ink,fontSize=14.sp)
                phone?.temperature?.let {Label("电池温度 "+decimal(it)+" °C")}
                if(phone?.saver==true)Label("系统省电模式已开启",color=rc.warning)
            }
            HorizontalDivider(color=rc.line)
            TextButton(onClick=onSystem,modifier=Modifier.fillMaxWidth(),contentPadding=PaddingValues(0.dp)) {
                Text("手机系统用电详情",Modifier.weight(1f),color=rc.green)
                RoadSymbol(RoadIcon.ChevronRight,rc.green,Modifier.size(20.dp))
            }
            systemMessage?.let {Label(it)}
        }}
        item {Section("骑行用电分析")}
        item {Choices(listOf("近 7 天","近 30 天","全部"),period,{period=it})}
        when {
            failure -> item {BatteryReadError(retry)}
            records==null -> item {LinearProgressIndicator(Modifier.fillMaxWidth())}
            observed.isEmpty() -> item {Panel {
                RoadSymbol(RoadIcon.Route,rc.green,Modifier.size(28.dp))
                val showAll=period!=2 && records.any { it.summary.sampleCount>0 }
                Section(if(showAll) "这段时间还没有电量记录" else "从下一次骑行开始积累")
                Label(if(window.isEmpty())"这段时间还没有已保存的骑行。" else "这段时间的骑行未记录电池数据，旧记录不会补算。")
                if(showAll) {
                    TextButton(onClick={period=2}) {Text("查看全部骑行")}
                } else Label("开骑后自动记录，保存后可在这里比较用电情况。")
            }}
            else -> {
                item {Panel {
                    BatterySummaryRow(primary={
                        Column {
                            Label("平均电量下降")
                            Row(verticalAlignment=Alignment.Bottom,horizontalArrangement=Arrangement.spacedBy(5.dp)) {
                                Text(decimal(overview.rate),color=rc.green,fontSize=34.sp,fontWeight=FontWeight.SemiBold)
                                Text("% / h",Modifier.padding(bottom=6.dp),color=rc.muted,fontSize=14.sp)
                            }
                        }
                    }) {
                        Text("${overview.rides} 次骑行",color=rc.ink,fontSize=16.sp,fontWeight=FontWeight.SemiBold)
                        Label("观测 "+clockText(overview.observedMs/1000))
                    }
                    if(overview.qualifiedRides==0) Label("单次骑行满 30 分钟且电量下降至少 3 个百分点后显示")
                    else if(overview.qualifiedRides<overview.rides) Label("有效骑行 ${overview.qualifiedRides} 次")
                    val fraction=if(overview.observedMs>0)(overview.screenOnMs.toFloat()/overview.observedMs).coerceIn(0f,1f) else 0f
                    Row(Modifier.fillMaxWidth().height(7.dp).clip(RoadShape.small).background(rc.line)) {
                        if(fraction>0)Box(Modifier.fillMaxHeight().fillMaxWidth(fraction).background(rc.green))
                    }
                    BatterySummaryRow(primary={
                        Label("亮屏 "+clockText(overview.screenOnMs/1000))
                    }) {
                        Label("熄屏 "+clockText((overview.observedMs-overview.screenOnMs).coerceAtLeast(0)/1000))
                    }
                    if(overview.pluggedMs>0)ValueRow("外接电源",clockText(overview.pluggedMs/1000))
                    overview.peakTemperatureC?.let {ValueRow("最高电池温度",decimal(it)+" °C")}
                    Label("整机用电 · 仅已保存骑行"+if(overview.gapRides>0)" · ${overview.gapRides} 次记录有间断" else "")
                }}
                val rates=observed.filter {it.summary.dropPerHour!=null}.take(8).reversed()
                if(rates.size>=2)item {BatteryRateChart(rates)}
                item {Section("单次骑行")}
                items(observed,key={it.ride.id}) {entry->Panel(Modifier.clickable(role=Role.Button) {select(entry.ride.id)}) {
                    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(rideDisplayTitle(entry.ride),color=rc.ink,fontSize=16.sp,fontWeight=FontWeight.SemiBold,maxLines=1,overflow=TextOverflow.Ellipsis)
                            Label(dateText(entry.ride.startMs)+" · "+clockText(entry.summary.observedMs/1000))
                        }
                        Text(entry.summary.dropPerHour?.let {decimal(it)+"%/h"} ?: "样本不足",color=rc.green,fontSize=15.sp)
                        RoadSymbol(RoadIcon.ChevronRight,rc.muted,Modifier.size(18.dp))
                    }
                    Label("${entry.summary.startPercent ?: "—"}% → ${entry.summary.endPercent ?: "—"}%"+
                        if(entry.summary.pluggedMs>0)" · 含外接电源时段" else "")
                }}
                if(window.size>observed.size)item {Label("另有 ${window.size-observed.size} 次骑行未采集电池数据。")}
            }
        }
        item {
            var tips by rememberSaveable { mutableStateOf(false) }
            TextButton(onClick={tips=true}) { Text("统计说明与省电建议") }
            if(tips) AlertDialog(onDismissRequest={tips=false},title={Text("骑行用电")},
                text={Text("统计骑行期间的整机用电，平均值按有效放电时长加权。\n\n长途骑行可调低屏幕亮度、预先下载离线地图。熄屏前请确认手机允许踏风在后台运行。")},
                confirmButton={TextButton(onClick={tips=false}) {Text("知道了")}})
        }
    } }
}

@Composable private fun BatteryRateChart(entries:List<BatteryRideAnalysis>) {
    val maximum=entries.maxOf {it.summary.dropPerHour ?: 0.0}.coerceAtLeast(1.0)
    val tint=rc.green
    val scale=LocalDensity.current.fontScale
    Panel {
        Section("近期下降速度")
        Label("每柱一次骑行 · 0 – ${decimal(maximum,1)} %/h")
        val scroll=rememberScrollState()
        var selected by remember(entries) {mutableStateOf<Int?>(null)}
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val columnWidth=maxOf((46f*scale).dp,maxWidth/entries.size)
            Box(Modifier.fillMaxWidth().horizontalScroll(scroll)) {
                Box(Modifier.width(columnWidth*entries.size).chartInspection(entries, consumeHorizontalDrag = false) { fraction ->
                    selected=fraction?.let {(it*entries.size).toInt().coerceIn(entries.indices)}
                }) {
                    Row {
                        entries.forEach {entry->
                            val rate=entry.summary.dropPerHour ?: 0.0
                            Column(Modifier.width(columnWidth).semantics {
                                contentDescription="${dateText(entry.ride.startMs,"M月d日 HH:mm")}，每小时下降${decimal(rate,1)}%"
                            },horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(5.dp)) {
                                Box(Modifier.fillMaxWidth().height(76.dp),contentAlignment=Alignment.BottomCenter) {
                                    Box(Modifier.width(24.dp).fillMaxHeight((rate/maximum).toFloat().coerceIn(0f,1f))
                                        .clip(RoadShape.small).background(tint.copy(alpha=.65f)))
                                }
                                Text(dateText(entry.ride.startMs,"M/d"),color=rc.muted,fontSize=10.sp,maxLines=1)
                            }
                        }
                    }
                    selected?.takeUnless { scroll.isScrollInProgress }?.let {index->
                        val entry=entries[index]
                        val fraction=(index+.5f)/entries.size
                        Canvas(Modifier.fillMaxWidth().height(76.dp)) {
                            drawLine(tint,Offset(size.width*fraction,0f),Offset(size.width*fraction,size.height),1.dp.toPx())
                        }
                        ChartReadout(fraction,dateText(entry.ride.startMs,"M/d HH:mm"),
                            listOf("平均下降 ${decimal(entry.summary.dropPerHour,1)} %/h"),Modifier.matchParentSize())
                    }
                }
            }
        }
        if(scroll.canScrollForward || scroll.canScrollBackward)Label("左右滑动查看更多骑行")
    }
}
