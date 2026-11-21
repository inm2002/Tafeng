package cn.roadmeter

import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*

@Composable internal fun SettingsIndex(prefs: SharedPreferences, open: (SettingsArea) -> Unit) {
    var editing by rememberSaveable { mutableStateOf(false) }
    var fields by remember(prefs) { mutableStateOf(overviewFields(prefs)) }
    var startPage by remember(prefs) { mutableIntStateOf(initialRidePage(prefs)) }
    val config = LocalConfiguration.current
    val twoColumns = config.screenWidthDp / LocalDensity.current.fontScale >= 650f
    Column(Modifier.fillMaxSize().background(rc.surface).verticalScroll(rememberScrollState())
        .padding(horizontal = 20.dp, vertical = 18.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Head("设置")
        if (twoColumns) {
            Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                Box(Modifier.weight(1f)) { InstrumentPreview(fields, startPage) { editing = true } }
                Column(Modifier.weight(1f)) { PreferenceRows(prefs, open) }
            }
        } else {
            InstrumentPreview(fields, startPage) { editing = true }
            PreferenceRows(prefs, open)
        }
    }
    if (editing) DashboardLayoutEditor(prefs, onSaved = {
        fields = overviewFields(prefs)
        startPage = it
        editing = false
    }, close = { editing = false })
}

@Composable private fun InstrumentPreview(fields: List<String>, startPage: Int, edit: () -> Unit) {
    val values = remember(fields) { rideReadoutValues(layoutExample, 0, fields) }
    val rule = Color(0xFF3B484C)
    Column(Modifier.fillMaxWidth().clip(RoadShape.control).background(instrument)
        .clickable(role = Role.Button, onClickLabel = "编辑码表布局", onClick = edit)
        .padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("码表布局", Modifier.weight(1f), color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
            Text("编辑", color = ice, fontSize = 13.sp)
            RoadSymbol(RoadIcon.ChevronRight, ice, Modifier.size(16.dp))
        }
        Spacer(Modifier.height(9.dp))
        HorizontalDivider(color = rule)
        BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
            val showDial = maxWidth.value / LocalDensity.current.fontScale >= 240f
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (showDial) {
                    Column(Modifier.weight(.82f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Caption("速度", 11, instrumentMuted)
                        Dial(layoutExample.speedKmh, 1, "km/h", 0.0, 60.0, ember,
                            Modifier.fillMaxWidth().height(72.dp))
                    }
                }
                Column(Modifier.weight(1.35f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    values.chunked(2).forEachIndexed { index, row ->
                        if (index > 0) HorizontalDivider(color = rule)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            row.forEach { field ->
                                Column(Modifier.weight(1f)) {
                                    Text(field.name, color = instrumentMuted, fontSize = 11.sp, lineHeight = 15.sp)
                                    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(field.value, Modifier.weight(1f, fill = false), color = Color.White,
                                            fontFamily = RaceFont, fontSize = 23.sp, lineHeight = 25.sp)
                                        Text(field.unit, color = instrumentMuted, fontSize = 9.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        HorizontalDivider(color = rule)
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("总览 · 示例读数", color = instrumentMuted, fontSize = 11.sp)
            Text("开骑默认页 · " + dashboardPageNames[startPage], color = ice, fontSize = 11.sp)
        }
    }
}

@Composable private fun PreferenceRows(prefs: SharedPreferences, open: (SettingsArea) -> Unit) {
    val context = LocalContext.current
    @Suppress("DEPRECATION")
    val version = remember(context) { context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty() }
    Column {
        SettingsGroupTitle("骑行偏好")
        IndexRow(SettingsArea.Ride, when (prefs.getString("theme", "system")) {
            "dark" -> "夜间"
            "light" -> "日间"
            else -> "跟随系统"
        }, open)
        IndexRow(SettingsArea.Voice, voiceDistanceLabel(readVoiceDistanceMeters(prefs)), open)
        val ftp = prefs.getInt("ftp", 0)
        IndexRow(SettingsArea.Rider, if (ftp > 0) "FTP  $ftp W" else "骑手与车辆", open)
        IndexRow(SettingsArea.Map, if (mapSources(prefs).offlineOnly) "离线底图" else "地图与路书", open)
        Spacer(Modifier.height(16.dp))
        SettingsGroupTitle("应用")
        IndexRow(SettingsArea.Support, "权限与诊断", open)
        IndexRow(SettingsArea.About, version, open)
    }
}

@Composable private fun SettingsGroupTitle(title: String) {
    Text(title, color = rc.green, fontSize = 12.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(bottom = 6.dp))
    HorizontalDivider(color = rc.ink)
}

@Composable private fun IndexRow(area: SettingsArea, value: String, open: (SettingsArea) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { open(area) }.heightIn(min = 48.dp)
        .padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(area.title, Modifier.weight(1f), color = rc.ink, fontSize = 16.sp, fontWeight = FontWeight.Medium)
        Text(value, color = rc.muted, fontSize = 13.sp)
        RoadSymbol(RoadIcon.ChevronRight, rc.muted, Modifier.size(15.dp))
    }
    HorizontalDivider(color = rc.line)
}
