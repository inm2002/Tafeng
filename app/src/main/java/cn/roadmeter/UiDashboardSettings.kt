package cn.roadmeter

import android.content.SharedPreferences
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
internal fun DashboardLayoutEditor(prefs: SharedPreferences, onSaved: (Int) -> Unit, close: () -> Unit) {
    val originalCsv = rememberSaveable { normalizedDashboardFields(prefs.getString(FieldsKey, null)).joinToString(",") }
    val originalCount = rememberSaveable { overviewCount(prefs) }
    var count by rememberSaveable { mutableIntStateOf(originalCount) }
    val originalPage = rememberSaveable { initialRidePage(prefs) }
    var draftCsv by rememberSaveable { mutableStateOf(originalCsv) }
    var draftPage by rememberSaveable { mutableIntStateOf(originalPage) }
    var previewPage by rememberSaveable { mutableIntStateOf(originalPage) }
    var previewOrientation by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val config = LocalConfiguration.current
    val widePreview = previewOrientation ?: (config.screenWidthDp > config.screenHeightDp)
    val ftp = remember(prefs) { prefs.getInt("ftp", 0) }
    var selectedSlot by rememberSaveable { mutableIntStateOf(-1) }
    var choosingField by rememberSaveable { mutableStateOf(false) }
    var confirmLeave by rememberSaveable { mutableStateOf(false) }
    var changeNote by rememberSaveable { mutableStateOf("") }
    val draft = remember(draftCsv) { normalizedDashboardFields(draftCsv) }
    val dirty = draftCsv != originalCsv || draftPage != originalPage || count != originalCount
    val dismiss = { if (dirty) confirmLeave = true else close() }

    val activity = checkNotNull(LocalActivity.current)
    ActivityFullscreenLayer(activity, onDismiss = dismiss, screenName = "dashboard_layout", immersive = false) {
        Box(Modifier.fillMaxSize().background(rc.bg).safeDrawingPadding()) {
            SettingsFrame("码表布局", dismiss, action = {
                TextButton(onClick = {
                    prefs.edit().putString(FieldsKey, draft.joinToString(",")).putInt(PageKey, draftPage).putInt(CountKey, count).apply()
                    onSaved(draftPage)
                }, enabled = dirty) { Text("保存布局") }
            }) {
                Column(Modifier.fillMaxSize()) {
                    RoadSectionTabs(dashboardPageNames, previewPage) {
                        if (it != previewPage) { previewPage = it; changeNote = ""; selectedSlot = -1 }
                    }
                    HorizontalDivider(color = rc.line)
                    val pageScroll = key(previewPage) { rememberScrollState() }
                    Column(Modifier.fillMaxSize().verticalScroll(pageScroll)
                        .padding(horizontal = 18.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.weight(1f)) {
                                Choices(listOf("竖屏", "横屏"), if (widePreview) 1 else 0, { previewOrientation = it == 1 })
                            }
                            Spacer(Modifier.width(8.dp))
                            if (draftPage == previewPage)
                                Text("开骑默认页", color = rc.green, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 8.dp))
                            else TextButton(onClick = { draftPage = previewPage }) { Text("设为开骑默认页") }
                        }
                        val page = DashboardPage.entries[previewPage]
                        if (page == DashboardPage.Overview) Choices(listOf("大字四格", "紧凑六格"), if (count == 4) 0 else 1, {
                            count = if (it == 0) 4 else 6
                            changeNote = ""
                            selectedSlot = -1
                        })
                        Text(if (page == DashboardPage.Overview) "示例数据 · 点按读数格更换指标" else "示例数据 · 固定布局",
                            color = rc.muted, fontSize = 12.sp)
                        DashboardPreview(page, draft.take(count), ftp, widePreview, selectedSlot.takeIf { it >= 0 },
                            onSlotClick = { selectedSlot = it; choosingField = true })
                        if (changeNote.isNotEmpty()) Text(changeNote,
                            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            color = rc.green, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        TextButton(onClick = {
                            draftCsv = defaultDashboardFields.joinToString(",")
                            draftPage = 0
                            previewPage = 0
                            count = 4
                            selectedSlot = -1
                            changeNote = "已恢复默认预览，保存后生效"
                        }, enabled = draft != defaultDashboardFields || draftPage != 0 || count != 4,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Text("恢复默认布局与默认页")
                        }
                    }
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
