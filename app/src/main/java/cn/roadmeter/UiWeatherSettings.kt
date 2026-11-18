package cn.roadmeter

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable internal fun WeatherSettingsScreen(onBack: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val settings = remember(app) { WeatherProviderSettings(app) }
    var config by remember(settings) { mutableStateOf(settings.config()) }
    var usage by remember(settings) { mutableStateOf(settings.usage()) }
    var edit by rememberSaveable { mutableStateOf(false) }
    var remove by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    DisposableEffect(settings) {
        val stop = settings.observeUsage { config = settings.config(); usage = settings.usage() }
        config = settings.config()
        usage = settings.usage()
        onDispose(stop)
    }
    val back = { if (!busy) { if (edit) { edit = false; status = null } else onBack() } }
    BackHandler(onBack = back)
    fun change(operation: () -> Boolean) {
        if (busy) return
        busy = true
        status = null
        scope.launch {
            try {
                if (withContext(Dispatchers.IO) { operation() }) {
                    config = settings.config()
                    usage = settings.usage()
                    edit = false
                } else status = "未能保存设置，请检查输入后重试。"
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                status = "手机未能安全保存凭据，请重试。"
            } finally { busy = false }
        }
    }
    SettingsFrame(if (edit) "配置和风天气" else "天气数据源", back) {
        Page {
            if (edit) WeatherSettingsForm(config, busy) { host, key, interval, daily, monthly ->
                change { settings.save(host, key, interval, daily, monthly) }
            } else {
                Panel {
                    Section(if (config.configured) "和风天气" else "Open-Meteo")
                    Label(if (config.configured) "骑行时每 ${config.intervalMinutes} 分钟更新 · 备用 Open-Meteo"
                        else "当前使用默认在线天气")
                    HorizontalDivider(color=rc.line)
                    SettingLink(if (config.configured) "编辑和风配置" else "配置和风天气",
                        if (config.configured) "服务地址、刷新间隔与本机限额" else "使用自己的开发者账号",
                        { status = null; edit = true })
                }
                if (config.configured) {
                    Panel {
                        Section("本机和风用量")
                        QuotaRow("今天", usage.dayUsed, usage.dailyLimit)
                        QuotaRow("本月", usage.monthUsed, usage.monthlyLimit)
                        usage.notice?.let { Text(it, color=rc.warning) }
                        Label("按北京时间统计本机发出的请求。其他设备使用同一账号的次数请查看和风控制台。")
                    }
                    TextButton(enabled = !busy, onClick = { remove = true }) { Text("移除和风配置") }
                }
            }
            status?.let { Text(it, color=rc.warning) }
        }
    }
    if (remove) AlertDialog(onDismissRequest = { remove = false }, title = { Text("移除和风配置？") },
        text = { Text("踏风将删除本机保存的密钥，恢复使用 Open-Meteo。") },
        confirmButton = { TextButton(onClick = { remove = false; change(settings::remove) }) { Text("移除") } },
        dismissButton = { TextButton(onClick = { remove = false }) { Text("取消") } })
}

@Composable private fun QuotaRow(title: String, used: Int, limit: Int) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(title, color=rc.ink)
        Text("$used / $limit 次", color=rc.ink)
    }
    LinearProgressIndicator(progress = { (used.toFloat() / limit).coerceIn(0f, 1f) },
        modifier = Modifier.fillMaxWidth(), color = if (used.toLong() * 5 >= limit.toLong() * 4) rc.warning else rc.green)
}

@Composable private fun WeatherSettingsForm(config: WeatherProviderConfig, busy: Boolean,
    save: (String, String?, Int, Int, Int) -> Unit) {
    var host by rememberSaveable { mutableStateOf(config.host) }
    // Credentials never enter the saved instance state or Android's recent activity snapshots via plain text.
    var key by remember { mutableStateOf("") }
    var interval by rememberSaveable { mutableIntStateOf(config.intervalMinutes) }
    var daily by rememberSaveable { mutableStateOf(config.dailyLimit.toString()) }
    var monthly by rememberSaveable { mutableStateOf(config.monthlyLimit.toString()) }
    val normalized = normalizeQWeatherHost(host)
    val kept = config.configured && normalized == config.host && key.isEmpty()
    val dailyValue = daily.toIntOrNull()?.takeIf { it in 1..maxWeatherLimit }
    val monthValue = monthly.toIntOrNull()?.takeIf { it in 1..maxWeatherLimit }
    Panel {
        Section("开发者凭据")
        OutlinedTextField(host, { host = it.trim().take(260) }, Modifier.fillMaxWidth(), enabled = !busy,
            singleLine = true, label = { Text("专属 API Host") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            isError = host.isNotBlank() && normalized == null,
            supportingText = { Text("在和风控制台 → 设置中复制专属地址。") })
        OutlinedTextField(key, { key = it.trim().take(129) }, Modifier.fillMaxWidth(), enabled = !busy, singleLine = true,
            label = { Text("API Key") }, visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrect = false),
            isError = key.isNotEmpty() && !validWeatherApiKey(key),
            supportingText = { Text(if (config.configured && normalized == config.host) "已安全保存在此手机，留空沿用。"
                else "填写 API Key 类型凭据中的密钥。") })
    }
    Panel {
        Section("骑行刷新间隔")
        Choices(listOf("10 分钟", "15 分钟"), if (interval == 10) 0 else 1, { interval = if (it == 0) 10 else 15 })
        HorizontalDivider(color=rc.line)
        Section("本机请求上限")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            LimitField("每天", daily, !busy, Modifier.weight(1f)) { daily = it }
            LimitField("每月", monthly, !busy, Modifier.weight(1f)) { monthly = it }
        }
        Label("达到 80% 时提醒。任一上限用完，自动切换到备用天气。")
    }
    Button(onClick = { save(host, key.ifEmpty { null }, interval, dailyValue!!, monthValue!!) },
        enabled = !busy && normalized != null && (kept || validWeatherApiKey(key)) &&
            dailyValue != null && monthValue != null,
        modifier = Modifier.fillMaxWidth().heightIn(min=48.dp), shape = RoadShape.control) {
        Text(if (busy) "正在保存…" else "保存")
    }
}

@Composable private fun LimitField(label: String, value: String, enabled: Boolean, modifier: Modifier, set: (String) -> Unit) {
    OutlinedTextField(value, { if (it.length <= 8 && it.all { ch -> ch in '0'..'9' }) set(it) }, modifier,
        enabled = enabled, singleLine = true, label = { Text(label) }, suffix = { Text("次") },
        isError = value.isNotEmpty() && value.toIntOrNull()?.let { it in 1..maxWeatherLimit } != true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
}
