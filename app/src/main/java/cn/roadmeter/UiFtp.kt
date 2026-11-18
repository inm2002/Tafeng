package cn.roadmeter

import android.content.SharedPreferences
import android.database.SQLException
import androidx.compose.foundation.layout.*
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
import kotlin.math.roundToLong

private fun saveFtp(prefs: SharedPreferences, watts: Int, source: String) {
    prefs.edit().putInt("ftp", watts).putString("ftpSource", source.takeIf { watts > 0 })
        .putBoolean("ftpPromptDismissed", watts > 0).apply()
}

@Composable internal fun FtpEditor(prefs: SharedPreferences, close: () -> Unit) {
    var mode by rememberSaveable { mutableStateOf("choose") }
    val current = prefs.getInt("ftp", 0)
    if (mode == "history") {
        FtpRidePicker(prefs, back = { mode = "choose" }, close)
        return
    }
    if (mode == "choose") {
        AlertDialog(onDismissRequest = close, title = { Text("设置 FTP") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (current > 0) Label("当前 $current W" + prefs.getString("ftpSource", null)?.let { " · $it" }.orEmpty())
                SettingLink("从骑行记录估算", "选择自己的 20 分钟功率片段", { mode = "history" })
                SettingLink("填写测试均功率", "用 20 分钟尽力测试结果换算", { mode = "test" })
                SettingLink("直接填写 FTP", "已知道自己的阈值功率", { mode = "direct" })
            }
        }, confirmButton = { TextButton(onClick = close) { Text("关闭") } })
        return
    }
    val test = mode == "test"
    var input by rememberSaveable(mode) { mutableStateOf(if (!test && current > 0) current.toString() else "") }
    val watts = input.toIntOrNull()?.takeIf { it in 1..2500 }
    val candidate = watts?.let { ftpFromTestAverage(it.toDouble()) }
    val valid = if (test) candidate != null else watts != null || input.isEmpty()
    AlertDialog(onDismissRequest = close, title = { Text(if (test) "用测试结果估算" else "直接填写 FTP") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(input, { if (it.length <= 4 && it.all(Char::isDigit)) input = it }, singleLine = true,
                label = { Text(if (test) "20 分钟测试均功率" else "FTP") }, suffix = { Text("W") },
                isError = input.isNotBlank() && watts == null, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            if (test) {
                if (candidate != null) Section("建议 FTP  $candidate W")
                Label("按 20 分钟尽力测试均功率的 95% 估算。")
            } else Label("1–2500 W，留空可清除。")
        }
    }, confirmButton = { TextButton(enabled = valid, onClick = {
        val result = if (test) requireNotNull(candidate) else watts ?: 0
        saveFtp(prefs, result, if (test) "20 分钟测试 · 均功率 ${watts} W" else "手动填写")
        close()
    }) { Text(if (test) "采用建议" else "保存") } }, dismissButton = {
        TextButton(onClick = { mode = "choose" }) { Text("上一步") }
    })
}

@Composable private fun FtpRidePicker(prefs: SharedPreferences, back: () -> Unit, close: () -> Unit) {
    val store = Engine.get(LocalContext.current).store
    var rides by remember { mutableStateOf<List<Ride>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var chosen by rememberSaveable { mutableStateOf<Long?>(null) }
    LaunchedEffect(store) {
        try {
            rides = withContext(Dispatchers.IO) {
                store.history().filter { !it.isSimulated && it.avgPower != null && it.elapsedSec >= ftpTestSeconds - 1 }
            }
        } catch (_: SQLException) { error = "读取历史失败，请重新打开。" }
    }
    val ride = rides?.firstOrNull { it.id == chosen }
    if (ride != null) {
        FtpRideWindow(ride, store, prefs, back = { chosen = null }, close)
        return
    }
    AlertDialog(onDismissRequest = close, title = { Text("选择骑行记录") }, text = {
        val available = rides
        when {
            error != null -> Label(error!!)
            available == null -> Label("正在读取骑行记录…")
            available.isEmpty() -> Label("还没有时长达到 20 分钟并带实测功率的骑行。")
            else -> LazyColumn(Modifier.heightIn(max = 400.dp)) {
                items(available, key = { it.id }) { item ->
                    SettingLink(rideDisplayTitle(item), dateText(item.startMs) + " · " + clockText(item.movingSec),
                        { chosen = item.id })
                }
            }
        }
    }, confirmButton = { TextButton(onClick = back) { Text("上一步") } })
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
        AlertDialog(onDismissRequest = close, title = { Text("选择测试片段") }, text = {
            Label(error ?: if (rows == null) "正在分析功率…" else "这条记录缺少连续 20 分钟的实测功率。")
        }, confirmButton = { TextButton(onClick = back) { Text("重新选骑行") } })
        return
    }
    var start by rememberSaveable(ride.id) { mutableLongStateOf(effort.startSec) }
    val lastStart = rows.last().elapsedSec - ftpTestSeconds + 1
    val end = start + ftpTestSeconds - 1
    val selected = remember(rows, start) { selectedFtpEffort(rows, start, end, ride.isSimulated) }
    FtpEstimateDialog(ride, selected, prefs, close, back) {
        Label("移动 20 分钟窗口，选中实际进行测试的那一段。")
        Text(clockText(start) + " – " + clockText(end))
        if (lastStart > rows.first().elapsedSec) {
            Slider(value = start.toFloat(), onValueChange = { start = it.roundToLong() },
                valueRange = rows.first().elapsedSec.toFloat()..lastStart.toFloat())
        }
        TextButton(onClick = { start = effort.startSec }, enabled = start != effort.startSec) { Text("定位最佳 20 分钟") }
    }
}

@Composable internal fun FtpEstimateDialog(ride: Ride, effort: PowerEffort?, prefs: SharedPreferences,
    close: () -> Unit, back: () -> Unit = close, content: @Composable ColumnScope.() -> Unit = {}) {
    val candidate = effort?.let { ftpFromTestAverage(it.watts) }
    AlertDialog(onDismissRequest = close, title = { Text("从骑行估算 FTP") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            content()
            if (effort != null && candidate != null) {
                Section("建议 FTP  $candidate W")
                Label(dateText(ride.startMs, "M月d日") + " · " + clockText(effort.startSec) + " 起 · 连续 20 分钟")
                Label("实测均功率 ${decimal(effort.watts, 1)} W × 95%。如果这段是尽力测试，可采用此值。")
            } else Label("该片段缺少连续有效的测试功率，请调整时段。")
        }
    }, confirmButton = { TextButton(enabled = candidate != null, onClick = {
        if (effort != null && candidate != null) {
            saveFtp(prefs, candidate, dateText(ride.startMs, "yyyy-MM-dd") + " · " + clockText(effort.startSec) +
                " 起 20 分钟 · 均功率 ${decimal(effort.watts, 1)} W")
            close()
        }
    }) { Text("采用建议") } }, dismissButton = { TextButton(onClick = back) { Text("返回") } })
}
