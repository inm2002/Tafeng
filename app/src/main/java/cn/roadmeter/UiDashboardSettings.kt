package cn.roadmeter

import android.content.SharedPreferences
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private const val FieldsKey = "dashboard.overview.fields"
private const val CountKey = "dashboard.overview.count"
private const val PageKey = "dashboard.start.page"

private fun overviewCount(prefs: SharedPreferences): Int =
    dashboardOverviewCount(prefs.getInt(CountKey, 0), prefs.contains(FieldsKey))

internal fun overviewFields(prefs: SharedPreferences): List<String> =
    normalizedDashboardFields(prefs.getString(FieldsKey, null)).take(overviewCount(prefs))

internal fun initialRidePage(prefs: SharedPreferences): Int =
    prefs.getInt(PageKey, 0).takeIf { it in dashboardPageNames.indices } ?: 0

@Composable
internal fun DashboardLayoutSettings(prefs: SharedPreferences) {
    var open by rememberSaveable { mutableStateOf(false) }
    var savedPage by remember { mutableIntStateOf(initialRidePage(prefs)) }
    Row(
        Modifier.fillMaxWidth().clip(RoadShape.small)
            .clickable(role = Role.Button, onClickLabel = "预览并编辑码表布局") { open = true }
            .heightIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text("码表布局", color = rc.ink, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Label("开骑默认页 · " + dashboardPageNames[savedPage])
            Label("点预览中的格子，选择想看的指标")
        }
        RoadSymbol(RoadIcon.ChevronRight, rc.muted)
    }
    if (open) DashboardLayoutEditor(prefs, onSaved = {
        savedPage = it
        open = false
    }, close = { open = false })
}

@Composable
internal fun DashboardLayoutEditor(prefs: SharedPreferences, onSaved: (Int) -> Unit, close: () -> Unit) {
    val originalCsv = rememberSaveable { normalizedDashboardFields(prefs.getString(FieldsKey, null)).joinToString(",") }
    val originalCount = rememberSaveable { overviewCount(prefs) }
    var count by rememberSaveable { mutableIntStateOf(originalCount) }
    val originalPage = rememberSaveable { initialRidePage(prefs) }
    var draftCsv by rememberSaveable { mutableStateOf(originalCsv) }
    var draftPage by rememberSaveable { mutableIntStateOf(originalPage) }
    var widePreview by rememberSaveable { mutableStateOf(false) }
    var selectedSlot by rememberSaveable { mutableIntStateOf(-1) }
    var choosingField by rememberSaveable { mutableStateOf(false) }
    var confirmLeave by rememberSaveable { mutableStateOf(false) }
    var changeNote by rememberSaveable { mutableStateOf("") }
    val draft = remember(draftCsv) { normalizedDashboardFields(draftCsv) }
    val dirty = draftCsv != originalCsv || draftPage != originalPage || count != originalCount
    val dismiss = { if (dirty) confirmLeave = true else close() }

    val activity = checkNotNull(LocalActivity.current)
    ActivityFullscreenLayer(activity, onDismiss = dismiss, screenName = "dashboard_layout", immersive = false) {
        Column(Modifier.fillMaxSize().background(rc.bg).safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 8.dp, top = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text("码表布局", Modifier.weight(1f), color = rc.ink, fontSize = 23.sp, fontWeight = FontWeight.Bold)
                IconButton(onClick = dismiss) { RoadSymbol(RoadIcon.Close, contentDescription = "关闭布局编辑") }
            }
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Section("总览指标")
                Choices(listOf("大字四格", "紧凑六格"), if (count == 4) 0 else 1, {
                    count = if (it == 0) 4 else 6
                    selectedSlot = -1
                })
                Choices(listOf("竖屏预览", "横屏预览"), if (widePreview) 1 else 0, { widePreview = it == 1 })
                DashboardPreview(draft.take(count), widePreview, selectedSlot.takeIf { it >= 0 },
                    onSlotClick = { selectedSlot = it; choosingField = true })
                Text("示例数据 · 仅用于预览，不记录骑行", color = rc.muted, fontSize = 12.sp)
                if (changeNote.isNotEmpty()) Text(changeNote,
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = rc.green, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                if (selectedSlot in draft.indices) OutlinedButton(onClick = { choosingField = true },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text("继续更换「" + dashboardMetricNames.getValue(draft[selectedSlot]) + "」")
                }
                HorizontalDivider(color = rc.line)
                Section("开骑默认页")
                dashboardPageNames.chunked(2).forEachIndexed { row, names ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        names.forEachIndexed { column, name ->
                            val index = row * 2 + column
                            LayoutChoice(name, if (index == draftPage) "开骑时打开" else "设为默认页",
                                index == draftPage, Modifier.weight(1f)) { draftPage = index }
                        }
                    }
                }
                TextButton(onClick = {
                    draftCsv = defaultDashboardFields.joinToString(",")
                    draftPage = 0
                    count = 4
                    selectedSlot = -1
                    changeNote = "已恢复默认预览，保存后生效"
                }, enabled = draft != defaultDashboardFields || draftPage != 0 || count != 4,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text("恢复默认布局与默认页")
                }
            }
            HorizontalDivider(color = rc.line)
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Label(if (dirty) "有未保存修改 · 保存后下次开骑生效" else "保存后下次开骑生效")
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    val buttonPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                    OutlinedButton(onClick = dismiss, contentPadding = buttonPadding,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text("取消") }
                    Button(onClick = {
                        prefs.edit().putString(FieldsKey, draft.joinToString(",")).putInt(PageKey, draftPage).putInt(CountKey,count).apply()
                        onSaved(draftPage)
                    }, enabled = dirty, contentPadding = buttonPadding,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text("保存布局") }
                }
            }
        }
        if (choosingField && selectedSlot in 0 until count) DashboardFieldPicker(draft.take(count), selectedSlot,
            choose = { chosen ->
                val old = draft[selectedSlot]
                val previous = draft.indexOf(chosen)
                draftCsv = replaceDashboardField(draft, selectedSlot, chosen).joinToString(",")
                changeNote = when {
                    previous == selectedSlot -> "当前格为「" + dashboardMetricNames.getValue(chosen) + "」"
                    previous in 0 until count -> "已交换「" + dashboardMetricNames.getValue(old) + "」与「" + dashboardMetricNames.getValue(chosen) + "」"
                    else -> "已换为「" + dashboardMetricNames.getValue(chosen) + "」，预览已更新"
                }
                choosingField = false
            }, close = { choosingField = false })
        if (confirmLeave) AlertDialog(onDismissRequest = { confirmLeave = false },
            title = { Text("放弃这次布局修改？") },
            text = { Text("这次调整还没有保存。") },
            confirmButton = { TextButton(onClick = { confirmLeave = false; close() }) { Text("放弃修改") } },
            dismissButton = { TextButton(onClick = { confirmLeave = false }) { Text("继续编辑") } })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DashboardFieldPicker(fields: List<String>, slot: Int, choose: (String) -> Unit, close: () -> Unit) {
    val config = LocalConfiguration.current
    val columns = if (config.screenWidthDp >= 600) 3 else 2
    ModalBottomSheet(onDismissRequest = close, containerColor = rc.bg,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), shape = RoadShape.sheet) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
            Section("替换「" + dashboardMetricNames.getValue(fields[slot]) + "」")
            Label("选择已使用的指标，会交换这两个格子。", Modifier.padding(top = 6.dp, bottom = 12.dp))
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                dashboardMetricNames.keys.chunked(columns).forEach { ids ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ids.forEach { id ->
                            val existing = fields.indexOf(id)
                            LayoutChoice(dashboardMetricNames.getValue(id), when {
                                existing == slot -> "当前格"
                                existing >= 0 -> "已在总览 · 点按交换"
                                else -> "点按替换"
                            }, existing == slot, Modifier.weight(1f)) { choose(id) }
                        }
                        repeat(columns - ids.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
            TextButton(onClick = close, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .padding(vertical = 4.dp)) { Text("返回预览") }
        }
    }
}

@Composable
private fun LayoutChoice(name: String, hint: String, selected: Boolean, modifier: Modifier, click: () -> Unit) {
    Column(modifier.clip(RoadShape.control).background(if (selected) rc.green.copy(alpha = 0.09f) else rc.surface)
        .border(if (selected) 2.dp else 1.dp, if (selected) rc.green else rc.line, RoadShape.control)
        .selectable(selected = selected, role = Role.RadioButton, onClick = click)
        .heightIn(min = 68.dp).padding(horizontal = 10.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.Center) {
        Text(name, color = rc.ink, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold)
        Text(hint, color = rc.muted, fontSize = 12.sp, lineHeight = 16.sp)
    }
}
