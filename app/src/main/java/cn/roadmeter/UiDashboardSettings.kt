package cn.roadmeter

import android.content.SharedPreferences
import android.content.res.Configuration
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
import androidx.compose.ui.platform.LocalDensity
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
private const val SecondaryKey = "dashboard.overview.secondary"

internal fun overviewSecondary(prefs:SharedPreferences)=
    OverviewSecondary.entries.firstOrNull { it.name==prefs.getString(SecondaryKey,null) } ?: OverviewSecondary.Auto

private fun overviewCount(prefs: SharedPreferences): Int =
    dashboardOverviewCount(prefs.getInt(CountKey, 0), prefs.contains(FieldsKey))

internal fun overviewFields(prefs: SharedPreferences, powerMeter:Boolean=true, heartRate:Boolean=true): List<String> =
    (prefs.getString(FieldsKey, null)?.let(::normalizedDashboardFields)
        ?: recommendedDashboardFields(powerMeter,heartRate)).take(overviewCount(prefs))

internal fun initialRidePage(prefs: SharedPreferences): Int =
    prefs.getInt(PageKey, 0).takeIf { it in dashboardPageNames.indices } ?: 0

@Composable
internal fun DashboardLayoutEditor(prefs: SharedPreferences, onSaved: (Int) -> Unit, close: () -> Unit) {
    val app=checkNotNull(LocalActivity.current)
    val ble=remember(app){Engine.get(app).ble}
    val hasPower=ble.powerName!=null
    val equipment=DashboardEquipment(hasPower,ble.hrName!=null,riderProfile(prefs)!=null)
    val recommended=recommendedDashboardFields(hasPower,equipment.heartRate)
    val originalCsv = rememberSaveable { (prefs.getString(FieldsKey, null)?.let(::normalizedDashboardFields)
        ?: recommended).joinToString(",") }
    val originallyCustom=rememberSaveable {prefs.contains(FieldsKey)}
    var custom by rememberSaveable { mutableStateOf(originallyCustom) }
    val originalSecondary=rememberSaveable {overviewSecondary(prefs)}
    var secondary by rememberSaveable {mutableStateOf(originalSecondary)}
    val originalCount = rememberSaveable { overviewCount(prefs) }
    var count by rememberSaveable { mutableIntStateOf(originalCount) }
    val originalPage = rememberSaveable { initialRidePage(prefs) }
    var draftCsv by rememberSaveable { mutableStateOf(originalCsv) }
    var draftPage by rememberSaveable { mutableIntStateOf(originalPage) }
    var previewPage by rememberSaveable { mutableIntStateOf(originalPage) }
    val orientation = remember(app) { (app as? MainActivity)?.dashboardOrientation ?: DashboardOrientation() }
    val originalOrientation = rememberSaveable { app.requestedOrientation }
    val entryWide = rememberSaveable { app.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE }
    DisposableEffect(app) {
        // Release after the parent has left the editor, including save, discard and system Back.
        // Rotation itself recreates this Activity with its draft and orientation intact.
        onDispose {
            if (!app.isChangingConfigurations && !app.isFinishing && !app.isDestroyed) {
                val current = app.requestedOrientation
                val nowWide = app.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
                val turnBack = nowWide != entryWide && !app.isInMultiWindowMode
                val restored = orientation.leave(current, originalOrientation, entryWide.takeIf { turnBack })
                if (current != restored) app.requestedOrientation = restored
                // Fall back to system rotation even if the device ignores the reorientation request.
                if (turnBack && current != restored) app.window.decorView.postDelayed({
                    if (!app.isDestroyed && !app.isFinishing) {
                        val active = app.requestedOrientation
                        val released = orientation.releaseReturn(active)
                        if (active != released) app.requestedOrientation = released
                    }
                }, 1000L)
            }
        }
    }
    val config = LocalConfiguration.current
    val widePreview = orientation.wide ?: (config.screenWidthDp > config.screenHeightDp)
    val ftp = remember(prefs) { prefs.getInt("ftp", 0) }
    var selectedSlot by rememberSaveable { mutableIntStateOf(-1) }
    var choosingField by rememberSaveable { mutableStateOf(false) }
    var confirmLeave by rememberSaveable { mutableStateOf(false) }
    var confirmReset by rememberSaveable { mutableStateOf(false) }
    var changeNote by rememberSaveable { mutableStateOf("") }
    val draft = remember(draftCsv) { normalizedDashboardFields(draftCsv) }
    val dirty = draftCsv != originalCsv || draftPage != originalPage || count != originalCount ||
        custom!=originallyCustom || secondary!=originalSecondary
    val dismiss = { if (dirty) confirmLeave = true else close() }

    ActivityFullscreenLayer(app, onDismiss = dismiss, screenName = "dashboard_layout", immersive = false) {
        Box(Modifier.fillMaxSize().background(rc.bg).safeDrawingPadding()) {
            SettingsFrame("码表布局", dismiss, action = {
                TextButton(onClick = {
                    val edit=prefs.edit().putInt(PageKey,draftPage).putInt(CountKey,count).putString(SecondaryKey,secondary.name)
                    if(custom) edit.putString(FieldsKey,draft.joinToString(",")) else edit.remove(FieldsKey)
                    edit.apply()
                    onSaved(draftPage)
                }, enabled = dirty) { Text("保存布局") }
            }) {
                val page = DashboardPage.entries[previewPage]
                val overview = page == DashboardPage.Overview
                LayoutEditorContent(previewPage, widePreview, select = {
                    if (it != previewPage) { previewPage = it; changeNote = ""; selectedSlot = -1 }
                }, controls = {
                    PreviewControls(overview,widePreview,count,orientation={ wide ->
                        val current = app.requestedOrientation
                        val requested = orientation.select(wide, current)
                        if (current != requested) app.requestedOrientation = requested
                    }) {
                        if (count != it) {
                            count=it
                            changeNote=""
                            selectedSlot=-1
                        }
                    }
                    PreviewCaption(overview, draftPage == previewPage) { draftPage = previewPage }
                }, preview = {
                    DashboardPreview(page, draft.take(count), ftp, widePreview, selectedSlot.takeIf { it >= 0 },
                        onSlotClick = { selectedSlot = it; choosingField = true },
                        equipment=equipment,showAverage=secondary.showsAverage(equipment))
                }) {
                    if (changeNote.isNotEmpty()) Text(changeNote,
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        color = rc.green, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    if (overview) {
                        Section("速度表右侧读数")
                        Choices(OverviewSecondary.entries.map { it.label },secondary.ordinal,{secondary=OverviewSecondary.entries[it]})
                        if (secondary==OverviewSecondary.Auto) Label("优先显示功率，无功率时显示均速")
                    }
                    HorizontalDivider(color=rc.line)
                    TextButton(onClick = { confirmReset=true },
                        enabled = custom || secondary!=OverviewSecondary.Auto || draftPage != 0 || count != 4,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text("恢复默认布局与默认页")
                    }
                }
            }
        }
        if (choosingField && selectedSlot in 0 until count) DashboardFieldPicker(draft.take(count), selectedSlot,
            choose = { chosen ->
                val old = draft[selectedSlot]
                val previous = draft.indexOf(chosen)
                if(old!=chosen)custom=true
                draftCsv = replaceDashboardField(draft, selectedSlot, chosen).joinToString(",")
                changeNote = when {
                    previous == selectedSlot -> "当前格为「" + dashboardMetricNames.getValue(chosen) + "」"
                    previous in 0 until count -> "已交换「" + dashboardMetricNames.getValue(old) + "」与「" + dashboardMetricNames.getValue(chosen) + "」"
                    else -> "已换为「" + dashboardMetricNames.getValue(chosen) + "」，预览已更新"
                }
                choosingField = false
            }, close = { choosingField = false })
        if (confirmReset) RoadConfirmation("恢复默认布局？",
            "将替换当前草稿，恢复大字四格与自动副读数，开骑时显示总览。保存布局后才会生效。",
            "恢复默认",onDismiss={confirmReset=false},onConfirm={
                confirmReset=false
                draftCsv=recommended.joinToString(",")
                custom=false
                secondary=OverviewSecondary.Auto
                draftPage=0
                previewPage=0
                count=4
                selectedSlot=-1
                changeNote="已恢复默认预览，保存后生效"
            })
        if (confirmLeave) AlertDialog(onDismissRequest = { confirmLeave = false },
            title = { Text("放弃这次布局修改？") },
            text = { Text("这次调整还没有保存。") },
            confirmButton = { TextButton(onClick = { confirmLeave = false; close() }) { Text("放弃修改") } },
            dismissButton = { TextButton(onClick = { confirmLeave = false }) { Text("继续编辑") } })
    }
}

@Composable
private fun LayoutEditorContent(page:Int, wide:Boolean, select:(Int)->Unit,
    controls:@Composable ()->Unit, preview:@Composable ()->Unit, content:@Composable ColumnScope.()->Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val fontScale = LocalDensity.current.fontScale
        val split = wide && maxWidth > maxHeight && maxWidth >= 600.dp
        val controlWidth = (maxWidth * .27f).coerceIn(202.dp,264.dp)
        val pinTabs = split || maxHeight >= 260.dp * fontScale
        val scroll = key(page, split) { rememberScrollState() }
        Column(Modifier.fillMaxSize()) {
            if (pinTabs) RoadSectionTabs(dashboardPageNames, page, select=select)
            if (split) {
                // Keep the whole dial in view while editing the layout and changing pages.
                Row(Modifier.fillMaxWidth().weight(1f).padding(horizontal=12.dp,vertical=6.dp),
                    horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()),
                        contentAlignment=Alignment.Center) { preview() }
                    Column(Modifier.width(controlWidth)
                        .fillMaxHeight().verticalScroll(scroll),
                        verticalArrangement=Arrangement.spacedBy(10.dp)) {
                        controls()
                        content()
                    }
                }
            } else Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
                if (!pinTabs) RoadSectionTabs(dashboardPageNames, page, select=select)
                Column(Modifier.fillMaxWidth().padding(horizontal=18.dp,vertical=10.dp),
                    verticalArrangement=Arrangement.spacedBy(10.dp)) {
                    controls()
                    preview()
                    content()
                }
            }
        }
    }
}

@Composable
private fun PreviewCaption(overview:Boolean, isDefault:Boolean, setDefault:()->Unit) {
    val hint=if (overview) "示例 · 点格子换指标" else "示例 · 固定布局"
    val action:@Composable ()->Unit = {
        if (isDefault) Label("开骑默认页",color=rc.green)
        else TextButton(onClick=setDefault) {Text("设为开骑默认页")}
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth < (if(isDefault) 218.dp else 288.dp) * LocalDensity.current.fontScale) {
            Column(verticalArrangement=Arrangement.spacedBy(4.dp)) { Label(hint); action() }
        } else Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            Label(hint,Modifier.weight(1f))
            action()
        }
    }
}

@Composable
private fun PreviewControls(overview:Boolean, wide:Boolean, count:Int, orientation:(Boolean)->Unit, resize:(Int)->Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val direction: @Composable (Modifier) -> Unit = { modifier ->
            Choices(listOf("竖屏", "横屏"), if (wide) 1 else 0, { orientation(it==1) }, modifier)
        }
        val grid: @Composable (Modifier) -> Unit = { modifier ->
            Choices(listOf("大字四格", "紧凑六格"), if (count==4) 0 else 1, { resize(if (it==0) 4 else 6) }, modifier)
        }
        if (!overview) direction(Modifier)
        else if (maxWidth >= 270.dp * LocalDensity.current.fontScale) {
            Row(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                direction(Modifier.weight(2f))
                grid(Modifier.weight(3f))
            }
        } else Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            direction(Modifier)
            grid(Modifier)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DashboardFieldPicker(fields: List<String>, slot: Int, choose: (String) -> Unit, close: () -> Unit) {
    ModalBottomSheet(onDismissRequest = close, containerColor = rc.bg,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), shape = RoadShape.sheet) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
            val columns = ((maxWidth.value + 8f) / (127f * LocalDensity.current.fontScale + 8f)).toInt().coerceIn(1,3)
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {Section("替换「" + dashboardMetricNames.getValue(fields[slot]) + "」")}
                    IconButton(onClick=close) {RoadSymbol(RoadIcon.Close,rc.muted,contentDescription="关闭指标选择")}
                }
                dashboardMetricNames.keys.chunked(columns).forEach { ids ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ids.forEach { id ->
                            val existing = fields.indexOf(id)
                            LayoutChoice(dashboardMetricNames.getValue(id), when {
                                existing == slot -> "当前格"
                                existing >= 0 -> "与第 ${existing+1} 格交换"
                                else -> ""
                            }, existing == slot, Modifier.weight(1f)) { choose(id) }
                        }
                        repeat(columns - ids.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
                TextButton(onClick = close, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .padding(vertical = 4.dp)) { Text("返回预览") }
            }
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
        if (hint.isNotBlank()) Text(hint, color = rc.muted, fontSize = 12.sp, lineHeight = 16.sp)
    }
}
