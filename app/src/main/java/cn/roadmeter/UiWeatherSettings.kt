package cn.roadmeter

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class WeatherConfirmation { Leave, Collapse, Remove }

private fun String.limitValue() = toIntOrNull()?.takeIf { it in 1..maxWeatherLimit }

// Keep the key out of the result, including its generated toString().
internal data class WeatherDraftCheck(val changed: Boolean, val ready: Boolean)

internal fun checkWeatherDraft(config: WeatherProviderConfig, host: String, key: String, keyLost: Boolean,
                               interval: Int, day: String, month: String): WeatherDraftCheck {
    val normalized = normalizeQWeatherHost(host)
    val reuse = config.configured && normalized == config.host && key.isEmpty() && !keyLost
    val changed = host != config.host || key.isNotEmpty() || keyLost || interval != config.intervalMinutes ||
        day.limitValue() != config.dailyLimit || month.limitValue() != config.monthlyLimit
    val ready = changed && normalized != null && (reuse || validWeatherApiKey(key)) &&
        interval in listOf(10, 15) && day.limitValue() != null && month.limitValue() != null
    return WeatherDraftCheck(changed, ready)
}

@Composable internal fun WeatherSettingsScreen(onBack: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val settings = remember(app) { WeatherProviderSettings(app) }
    var config by remember(settings) { mutableStateOf(settings.config()) }
    var usage by remember(settings) { mutableStateOf(settings.usage()) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    DisposableEffect(settings) {
        val stop = settings.observeUsage { config = settings.config(); usage = settings.usage() }
        config = settings.config()
        usage = settings.usage()
        onDispose(stop)
    }
    fun change(operation: () -> Boolean) {
        if (busy) return
        busy = true
        status = null
        scope.launch {
            try {
                if (withContext(Dispatchers.IO) { operation() }) {
                    config = settings.config()
                    usage = settings.usage()
                } else status = "未能保存设置，请检查输入后重试。"
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                status = "手机未能安全保存凭据，请重试。"
            } finally { busy = false }
        }
    }
    // Usage ticks must not reset edits. Only a committed configuration change resets the form.
    key(config.revision) {
        WeatherSettingsForm(config, usage, busy, status, onBack, remove = { change(settings::remove) }) {
            host, key, interval, daily, monthly ->
            change { settings.save(host, key, interval, daily, monthly) }
        }
    }
}

@Composable private fun WeatherSettingsForm(
    config: WeatherProviderConfig, usage: WeatherQuotaUsage, busy: Boolean, status: String?,
    onBack: () -> Unit, remove: () -> Unit, save: (String, String?, Int, Int, Int) -> Unit
) {
    val focus = LocalFocusManager.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    var confirmation by rememberSaveable { mutableStateOf<WeatherConfirmation?>(null) }
    // Persist only the fact that a credential was being edited, never its contents.
    var editingHost by rememberSaveable { mutableStateOf(false) }
    var editingKey by rememberSaveable { mutableStateOf(false) }
    var host by remember { mutableStateOf(if (editingHost) "" else config.host) }
    var key by remember { mutableStateOf("") }
    var interval by rememberSaveable { mutableIntStateOf(config.intervalMinutes) }
    var daily by rememberSaveable { mutableStateOf(config.dailyLimit.toString()) }
    var monthly by rememberSaveable { mutableStateOf(config.monthlyLimit.toString()) }
    val keyLost = editingKey && key.isEmpty()
    val draft = checkWeatherDraft(config, host, key, keyLost, interval, daily, monthly)
    val editing = config.configured || expanded

    fun collapse() {
        focus.clearFocus()
        editingHost = false
        editingKey = false
        host = config.host
        key = ""
        expanded = false
        if (!config.configured) {
            interval = config.intervalMinutes
            daily = config.dailyLimit.toString()
            monthly = config.monthlyLimit.toString()
        }
    }
    fun back() {
        if (busy) return
        if (draft.changed || editingHost) confirmation = WeatherConfirmation.Leave else onBack()
    }
    BackHandler { back() }
    SettingsFrame("天气数据源", ::back, action = {
        if (editing) TextButton(enabled = !busy && draft.ready, onClick = {
            focus.clearFocus()
            save(host, key.ifEmpty { null }, interval, daily.toInt(), monthly.toInt())
        }) { Text(if (busy) "保存中…" else "保存") }
    }) {
        Page {
            status?.let { Text(it, color=rc.warning) }
            ProviderSummary(config, usage)
            if (config.configured) RefreshSettings(interval, daily, monthly, busy,
                { interval = it }, { daily = it }, { monthly = it })
            Panel {
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp)
                    .semantics { stateDescription = if (expanded) "已展开" else "已收起" }
                    .clickable(enabled = !busy, role = Role.Button) {
                        when {
                            !expanded -> expanded = true
                            editingHost || editingKey || (!config.configured && draft.changed) ->
                                confirmation = WeatherConfirmation.Collapse
                            else -> collapse()
                        }
                    }, verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    RoadSymbol(RoadIcon.Lock, rc.green)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Section(if (config.configured) "和风天气凭据" else "配置和风天气")
                        if (!expanded) Label(if (config.configured) "更换服务地址或密钥" else "可选，需和风天气开发者账号")
                    }
                    RoadSymbol(if (expanded) RoadIcon.ChevronUp else RoadIcon.ChevronDown, rc.muted)
                }
                if (expanded) {
                    val domain = normalizeQWeatherHost(host)
                    val badHost = (host.isNotEmpty() || editingHost) && domain == null
                    val badKey = keyLost || (key.isNotEmpty() && !validWeatherApiKey(key))
                    OutlinedTextField(host, {
                        host = it.trim().take(265)
                        editingHost = host != config.host
                    }, Modifier.fillMaxWidth(), enabled = !busy, singleLine = true, shape = RoadShape.control,
                        label = { Text("专属 API Host") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        isError = badHost, supportingText = { Text(if (badHost) "请填写控制台提供的专属域名。"
                            else "从和风控制台的设置中复制地址。") })
                    OutlinedTextField(key, {
                        key = it.trim().take(129)
                        editingKey = key.isNotEmpty()
                    }, Modifier.fillMaxWidth(), enabled = !busy, singleLine = true, shape = RoadShape.control,
                        label = { Text("API Key") }, visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                        isError = badKey, supportingText = { Text(when {
                            keyLost -> "为保护密钥，请重新输入。"
                            badKey -> "请检查密钥的长度和格式。"
                            config.configured && domain == config.host -> "已保存在此手机，留空沿用。"
                            config.configured -> "更换地址后需重新输入密钥。"
                            else -> "填写 API Key 类型凭据中的密钥。"
                        }) })
                }
            }
            if (!config.configured && expanded) RefreshSettings(interval, daily, monthly, busy,
                { interval = it }, { daily = it }, { monthly = it })
            if (config.configured) TextButton(enabled = !busy, onClick = { confirmation = WeatherConfirmation.Remove }) {
                Text("移除和风配置", color = MaterialTheme.colorScheme.error)
            }
        }
    }
    val dismiss = { confirmation = null }
    when (confirmation) {
        WeatherConfirmation.Leave -> RoadConfirmation("放弃天气设置修改？", "未保存的修改将丢失。",
            "放弃修改", "继续编辑", destructive = true, onDismiss = dismiss, onConfirm = { dismiss(); onBack() })
        WeatherConfirmation.Collapse -> RoadConfirmation("放弃未保存的修改？",
            if (config.configured) "只撤销地址和密钥的修改，保留刷新间隔与上限的编辑。" else "收起后会清空本次和风天气配置。",
            "放弃修改", "继续编辑", destructive = true, onDismiss = dismiss, onConfirm = { dismiss(); collapse() })
        WeatherConfirmation.Remove -> RoadConfirmation("移除和风配置？",
            "将删除本机保存的和风密钥，恢复使用 Open-Meteo。" + if (draft.changed) "未保存的修改也会丢失。" else "",
            "移除", destructive = true, onDismiss = dismiss, onConfirm = { dismiss(); remove() })
        null -> Unit
    }
}

@Composable private fun ProviderSummary(config: WeatherProviderConfig, usage: WeatherQuotaUsage) {
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            RoadSymbol(RoadIcon.Cloud, rc.green)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Section(if (config.configured) "和风天气" else "Open-Meteo")
                Label(if (config.configured) "每 ${config.intervalMinutes} 分钟更新 · 备用 Open-Meteo"
                    else "默认来源 · 无需账号")
            }
        }
        if (config.configured) {
            HorizontalDivider(color = rc.line)
            Section("本机和风用量")
            QuotaRow("今天", usage.dayUsed, usage.dailyLimit)
            QuotaRow("本月", usage.monthUsed, usage.monthlyLimit)
            usage.notice?.let { Text(it, color=rc.warning) }
            Label("按北京时间统计本机请求。其他设备的用量请在和风控制台查看。")
        } else Label("骑行时每 15 分钟更新天气，也可在骑行环境页手动刷新。")
    }
}

@Composable private fun QuotaRow(title: String, used: Int, limit: Int) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(title, color = rc.ink)
        Text("$used / $limit 次", color = rc.ink)
    }
    LinearProgressIndicator(progress = { (used.toFloat() / limit).coerceIn(0f, 1f) },
        modifier = Modifier.fillMaxWidth(), color = if (used.toLong() * 5 >= limit.toLong() * 4) rc.warning else rc.green)
}

@Composable private fun RefreshSettings(interval: Int, daily: String, monthly: String, busy: Boolean,
                                        changeInterval: (Int) -> Unit, changeDaily: (String) -> Unit,
                                        changeMonthly: (String) -> Unit) {
    Panel {
        Section("骑行刷新间隔")
        Choices(listOf("10 分钟", "15 分钟"), if (interval == 10) 0 else 1,
            { if (!busy) changeInterval(if (it == 0) 10 else 15) })
        HorizontalDivider(color = rc.line)
        Section("本机请求上限")
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (maxWidth.value / LocalDensity.current.fontScale < 310f) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    LimitField("每天", daily, !busy, Modifier.fillMaxWidth(), changeDaily)
                    LimitField("每月", monthly, !busy, Modifier.fillMaxWidth(), changeMonthly)
                }
            } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                LimitField("每天", daily, !busy, Modifier.weight(1f), changeDaily)
                LimitField("每月", monthly, !busy, Modifier.weight(1f), changeMonthly)
            }
        }
        Label("达到 80% 时提醒。任一上限用完，自动切换到备用天气。")
    }
}

@Composable private fun LimitField(label: String, value: String, enabled: Boolean, modifier: Modifier, set: (String) -> Unit) {
    val invalid = value.limitValue() == null
    OutlinedTextField(value, { if (it.length <= 8 && it.all { ch -> ch in '0'..'9' }) set(it) }, modifier,
        enabled = enabled, shape = RoadShape.control, singleLine = true, label = { Text(label) }, suffix = { Text("次") },
        isError = invalid, supportingText = if (invalid) ({ Text("请输入 1–$maxWeatherLimit") }) else null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
}
