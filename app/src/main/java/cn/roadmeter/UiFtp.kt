package cn.roadmeter

import android.content.SharedPreferences
import android.database.SQLException
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private fun saveFtp(prefs: SharedPreferences, watts: Int, source: String) {
    prefs.edit().putInt("ftp", watts).putString("ftpSource", source.takeIf { watts > 0 })
        .putBoolean("ftpPromptDismissed", watts > 0).apply()
}

/** The same inclusive integer cutoffs as powerZone, including FTP values below 10 W. */
internal fun ftpZoneWatts(ftp:Int,index:Int):IntRange {
    require(ftp in 1..2500 && index in 0..zoneUpperPercent.size)
    val low=if(index==0) 0 else ftp*zoneUpperPercent[index-1]/100+1
    val high=zoneUpperPercent.getOrNull(index)?.let {ftp*it/100} ?: Int.MAX_VALUE
    return low..high
}

internal fun ftpInputResult(input:String,test:Boolean):Int? {
    val watts=input.toIntOrNull()?.takeIf {it in 1..2500} ?: return null
    return if(test) ftpFromTestAverage(watts.toDouble()) else watts
}

@Composable internal fun FtpEditor(prefs: SharedPreferences, fromPreparation:Boolean=true, close: () -> Unit) {
    var mode by rememberSaveable { mutableIntStateOf(0) }
    val current = prefs.getInt("ftp", 0)
    val currentInput=current.takeIf {it>0}?.toString().orEmpty()
    var directInput by rememberSaveable { mutableStateOf(currentInput) }
    var testInput by rememberSaveable { mutableStateOf("") }
    var clearing by rememberSaveable {mutableStateOf(false)}
    val test = mode == 1
    val input = if (test) testInput else directInput
    val candidate = if(mode==2)null else ftpInputResult(input,test)
    val mass = riderProfile(prefs)?.riderMassKg
    val rideScroll=rememberLazyListState()
    val content:@Composable ()->Unit = {
        val focus = LocalFocusManager.current
        SettingsFrame("功能阈值功率",close,action={
            if (mode!=2) TextButton(enabled=candidate!=null && (test || candidate!=current),onClick={
                if(candidate!=null) {
                    saveFtp(prefs,candidate,if(test)"20 分钟测试 · 平均功率 ${input.toInt()} W" else "手动填写")
                    close()
                }
            }) { Text("保存") }
        }) {
            Column(Modifier.fillMaxSize().imePadding()) {
                RoadSectionTabs(listOf("直接填写","20 分钟","骑行记录"),mode) {
                    focus.clearFocus()
                    mode=it
                }
                if(mode==2) FtpRidePicker(prefs,rideScroll,close) {mode=1}
                else key(mode) {
                    Page {
                        Panel {
                            OutlinedTextField(input,{value->
                                if(value.length<=4 && value.all {it in '0'..'9'}) {
                                    if(test)testInput=value else directInput=value
                                }
                            },modifier=Modifier.fillMaxWidth().onSettingsEnter {focus.clearFocus()},
                                singleLine=true,shape=RoadShape.control,
                                label={Text(if(test)"20 分钟测试平均功率" else "FTP")},suffix={Text("W")},
                                isError=input.isNotEmpty() && candidate==null,
                                keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number,imeAction=ImeAction.Done),
                                keyboardActions=KeyboardActions(onDone={focus.clearFocus()}))
                            when {
                                input.isNotEmpty() && candidate==null -> Label("请输入 1–2500 W",color=rc.warning)
                                test -> Label("用连续 20 分钟全力测试的平均功率 × 95% 估算 FTP。")
                                else -> Label("填写 1–2500 W。没有测试结果时，可以从骑行记录中选择实测片段。")
                            }
                            if(current>0) {
                                HorizontalDivider(color=rc.line)
                                ValueRow("当前 FTP","$current W")
                                prefs.getString("ftpSource",null)?.takeIf {it.isNotBlank()}?.let { Label(it) }
                            }
                        }
                        if(candidate!=null) FtpZones(candidate,mass,test)
                        if(!test && current>0) TextButton(onClick={clearing=true}) {
                            Text("清除 FTP",color=rc.warning)
                        }
                    }
                }
            }
        }
    }
    // Preparation lives in a modal window. Keep that window and its sensor state underneath.
    if(fromPreparation) Dialog(onDismissRequest=close,properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(Modifier.fillMaxSize(),color=rc.bg) {content()}
    } else content()
    if(clearing) RoadConfirmation("清除 FTP？","清除后，新骑行将不再划分功率区间。已保存的骑行记录不会被删除。",
        "清除",destructive=true,onDismiss={clearing=false},onConfirm={saveFtp(prefs,0,"");close()})
}

@Composable private fun FtpZones(watts:Int,mass:Double?,test:Boolean) {
    Panel {
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            RoadSymbol(RoadIcon.Power,rc.green)
            Text(if(test)"估算 FTP" else "FTP",Modifier.weight(1f),color=rc.ink,fontWeight=FontWeight.SemiBold)
            Text("$watts W",color=rc.green,fontWeight=FontWeight.Bold,fontSize=21.sp)
        }
        if(mass!=null) ValueRow("功率体重比","${decimal(watts/mass,2)} W/kg")
        HorizontalDivider(color=rc.line)
        Section("功率区间预览")
        Column {
            zoneNames.forEachIndexed { i,name->
                val range=ftpZoneWatts(watts,i)
                val label=when {
                    range.isEmpty() -> "—"
                    range.last==Int.MAX_VALUE -> "≥ ${range.first} W"
                    else -> "${range.first}–${range.last} W"
                }
                Row(Modifier.fillMaxWidth().heightIn(min=32.dp),verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                    Spacer(Modifier.size(10.dp).background(trainingZoneColor(i,rc.dark),RoadShape.small))
                    Label("Z${i+1}  $name",Modifier.weight(1f),rc.ink)
                    Text(label,fontSize=14.sp,color=rc.ink,fontWeight=FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable private fun FtpRidePicker(prefs: SharedPreferences, state:LazyListState, close: () -> Unit, enterTest:()->Unit) {
    val store = Engine.get(LocalContext.current).store
    var rides by remember { mutableStateOf<List<Ride>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    var chosen by rememberSaveable { mutableStateOf<Long?>(null) }
    LaunchedEffect(store,retry) {
        failed=false
        try {
            rides = withContext(Dispatchers.IO) {
                store.history().filter { !it.isSimulated && it.avgPower != null && it.elapsedSec >= ftpTestSeconds - 1 }
            }
        } catch (_: SQLException) { failed=true }
    }
    val ride = rides?.firstOrNull { it.id == chosen }
    LazyColumn(Modifier.fillMaxSize(),state=state,contentPadding=PaddingValues(18.dp)) {
        item {
            Panel {
                when {
                    failed -> {
                        Section("暂时无法读取骑行记录")
                        TextButton(onClick={retry++}) {Text("重试")}
                    }
                    rides==null -> Label("正在读取骑行记录…")
                    rides.isNullOrEmpty() -> {
                        Section("还没有符合条件的骑行")
                        Label("需要连续 20 分钟的实测功率。示例活动和估算功率不参与计算。")
                        TextButton(onClick=enterTest) { Text("填写 20 分钟成绩") }
                    }
                    else -> Label("选择进行过全力测试的骑行，再核对连续 20 分钟的实测片段。")
                }
            }
        }
        items(rides.orEmpty(), key = { it.id }) { item ->
            SettingLink(rideDisplayTitle(item), dateText(item.startMs,"yyyy年M月d日 HH:mm") + " · " + clockText(item.movingSec),
                { chosen = item.id })
            HorizontalDivider(color=rc.line)
        }
    }
    if (ride != null) FtpRideWindow(ride, store, prefs, back = { chosen = null }, close)
}

@Composable private fun FtpRideWindow(ride: Ride, store: Store, prefs: SharedPreferences,
    back: () -> Unit, close: () -> Unit) {
    var samples by remember(ride.id) { mutableStateOf<List<Sample>?>(null) }
    var best by remember(ride.id) { mutableStateOf<PowerEffort?>(null) }
    var error by remember(ride.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(ride.id) {
        try {
            val loaded = withContext(Dispatchers.IO) {
                val rows = store.samples(ride.id)
                rows to bestPowerEfforts(rows, listOf(ftpTestSeconds)).singleOrNull()
            }
            best = loaded.second
            samples = loaded.first
        } catch (_: SQLException) { error = "读取功率数据失败，请重新打开。" }
    }
    val effort = best
    val rows = samples
    if (effort == null || rows == null) {
        AlertDialog(onDismissRequest = back, title = { Text("选择测试片段") }, text = {
            Label(error ?: if (rows == null) "正在分析功率…" else "这条记录缺少连续 20 分钟的实测功率。")
        }, confirmButton = { TextButton(onClick = back) { Text("重新选骑行") } })
        return
    }
    var start by rememberSaveable(ride.id) { mutableLongStateOf(effort.startSec) }
    val bounds = rows.first().elapsedSec..rows.last().elapsedSec
    val window = ftpWindow(bounds, start)
    val overview = rememberTimeOverview(rows, 0L..maxOf(ride.elapsedSec, bounds.last), powerOnly = true)
    val selected = remember(rows, window) {
        selectedFtpEffort(rows, window.first, window.last, ride.isSimulated)
    }
    FtpEstimateDialog(ride, selected, prefs, close, back) {
        TimeSelection(bounds, window, TimeEdit.Fixed, overview = overview) { start = it.first }
        if (bounds != window) {
            TextButton(onClick = { start = effort.startSec }, enabled = window.first != effort.startSec) {
                Text("定位最佳 20 分钟")
            }
        }
    }
}

@Composable internal fun FtpEstimateDialog(ride: Ride, effort: PowerEffort?, prefs: SharedPreferences,
    close: () -> Unit, back: () -> Unit = close, content: @Composable ColumnScope.() -> Unit = {}) {
    val candidate = effort?.let { ftpFromTestAverage(it.watts) }
    AlertDialog(onDismissRequest = back, title = { Text("FTP 估算") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            content()
            if (effort != null && candidate != null) {
                Section("FTP 估算值  $candidate W")
                Label(dateText(ride.startMs, "M月d日") + " · " + clockText(effort.startSec) + " 起 · 连续 20 分钟")
                Label("按平均实测功率 ${decimal(effort.watts, 1)} W 的 95% 计算。适用于连续 20 分钟的全力测试。")
            } else Label("该片段缺少连续有效的测试功率，请调整时段。")
        }
    }, confirmButton = { TextButton(enabled = candidate != null, onClick = {
        if (effort != null && candidate != null) {
            saveFtp(prefs, candidate, dateText(ride.startMs, "yyyy-MM-dd") + " · " + clockText(effort.startSec) +
                " 起 20 分钟 · 平均功率 ${decimal(effort.watts, 1)} W")
            close()
        }
    }) { Text("使用此估算值") } }, dismissButton = { TextButton(onClick = back) { Text("返回") } })
}
