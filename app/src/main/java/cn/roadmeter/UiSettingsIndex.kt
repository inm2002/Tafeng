package cn.roadmeter

import android.content.SharedPreferences
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*

@Composable internal fun SettingsIndex(prefs:SharedPreferences, profile:()->Unit, maps:()->Unit, courses:()->Unit,
    diagnostics:()->Unit, battery:()->Unit,
    capabilities:()->Unit, debugEnabled:Boolean, open:(SettingsArea)->Unit) {
    var section by rememberSaveable { mutableIntStateOf(0) }
    var revision by remember { mutableIntStateOf(0) }
    DisposableEffect(prefs) {
        val listener=SharedPreferences.OnSharedPreferenceChangeListener {_,_-> revision++ }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose {prefs.unregisterOnSharedPreferenceChangeListener(listener)}
    }
    val config=LocalConfiguration.current
    val wide = config.screenWidthDp / LocalDensity.current.fontScale > 650 && config.screenWidthDp>config.screenHeightDp
    val rider = remember(revision){riderProfile(prefs)}
    val count = remember(revision){overviewFields(prefs).size}
    val auto = remember(revision){prefs.getBoolean("autoPause",false)}
    val ftp = remember(revision){prefs.getInt("ftp",0)}
    val settings:@Composable ()->Unit = {
        Column {
            RoadSectionTabs(listOf("骑行", "应用"), section.coerceIn(0,1)) { section = it }
            when(section) {
                0 -> {
                    FieldSetting("码表布局",if(count==4)"大字四格" else "紧凑六格",RoadIcon.Layers){open(SettingsArea.Layout)}
                    FieldSetting("路线库","路书与赛段",RoadIcon.Route,courses)
                    FieldSetting("导航与赛段弹窗","转弯、偏航与赛段提醒",RoadIcon.TurnRight){open(SettingsArea.Navigation)}
                    FieldSetting("语音播报","声音与骑行提醒",RoadIcon.Speaker){open(SettingsArea.Voice)}
                    FieldSwitch("自动暂停", RoadIcon.Pause, auto) {
                        prefs.edit().putBoolean("autoPause", it).apply()
                    }
                    FieldSetting("功能阈值功率",if(ftp>0)"$ftp W" else "未设置",RoadIcon.Power){open(SettingsArea.Ftp)}
                    FieldSetting("屏幕与显示","主题、常亮、免打扰",RoadIcon.Sun){open(SettingsArea.Ride)}
                }
                else -> {
                    FieldSetting("离线地图","管理各地的道路地图和高程",RoadIcon.Download,maps)
                    FieldSetting("手机能力与权限", "", RoadIcon.Settings, capabilities)
                    FieldSetting("电量分析", "骑行耗电", RoadIcon.Battery, battery)
                    FieldSetting("问题与反馈", if(debugEnabled) "调试模式已开启" else "诊断与日志", RoadIcon.Diagnostics, diagnostics)
                    FieldSetting("关于踏风", "版本与更新", RoadIcon.Info) { open(SettingsArea.About) }
                }
            }
        }
    }
    Column(Modifier.fillMaxSize().background(rc.bg).verticalScroll(rememberScrollState())
        .padding(horizontal=20.dp,vertical=14.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Text("设置",fontSize=29.sp,color=rc.ink,fontWeight=FontWeight.Bold)
        if(wide) Row(horizontalArrangement=Arrangement.spacedBy(24.dp)) {
            Box(Modifier.weight(.9f)){RiderCover(rider,profile)};Box(Modifier.weight(1.1f)){settings()}
        } else {RiderCover(rider,profile);settings()}
    }

}

@Composable private fun RiderCover(rider: RiderPhysicsProfile?, edit: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth().clip(RoadShape.control)
        .clickable(role = Role.Button, onClickLabel = "编辑骑手与车辆", onClick = edit)) {
        val textWidth = 146.dp * LocalDensity.current.fontScale
        val artWidth = minOf(maxWidth * .56f, maxWidth - textWidth, 238.dp)
        Row(Modifier.fillMaxWidth().heightIn(min = 126.dp).padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("骑手与车辆", color = rc.ink, fontSize = 21.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                if (rider == null) {
                    Text("体重与装备重量", color = rc.muted, fontSize = 13.sp)
                } else {
                    Text("骑手  ${decimal(rider.riderMassKg)} kg", color = rc.muted, fontSize = 13.sp)
                    Text("车与装备  ${decimal(rider.bikeMassKg)} kg", color = rc.muted, fontSize = 13.sp)
                }
                Spacer(Modifier.height(12.dp))
                Row(Modifier.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text("编辑资料", color = rc.green, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    RoadSymbol(RoadIcon.ArrowRight, rc.green, Modifier.size(15.dp))
                }
            }
            if (artWidth >= 84.dp) {
                Image(painterResource(R.drawable.bike_profile), contentDescription = null,
                    modifier = Modifier.size(artWidth, (artWidth / 1.5f).coerceAtMost(142.dp)),
                    contentScale = ContentScale.Fit, alignment = Alignment.CenterEnd,
                    colorFilter = if (rc.dark) ColorFilter.tint(rc.ink.copy(alpha = .24f), BlendMode.SrcAtop) else null)
            }
        }
    }
}

@Composable private fun FieldSetting(label: String, value: String, icon: RoadIcon, open: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = open)
        .heightIn(min = 56.dp).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        RoadSymbol(icon, rc.green, Modifier.size(20.dp))
        Column(Modifier.weight(1f)) {
            Text(label, color = rc.ink, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            if (value.isNotEmpty() && LocalDensity.current.fontScale > 1.2f) Label(value)
        }
        if (value.isNotEmpty() && LocalDensity.current.fontScale <= 1.2f)
            Text(value, color = rc.muted, fontSize = 13.sp)
        RoadSymbol(RoadIcon.ChevronRight, rc.muted, Modifier.size(15.dp))
    }
    HorizontalDivider(Modifier.padding(start = 32.dp), color = rc.line)
}

@Composable private fun FieldSwitch(label: String, icon: RoadIcon, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(value = checked, role = Role.Switch, onValueChange = change)
        .heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        RoadSymbol(icon, rc.green, Modifier.size(20.dp))
        Text(label, Modifier.weight(1f), color = rc.ink, fontSize = 16.sp, fontWeight = FontWeight.Medium)
        RoadSwitch(checked, onCheckedChange = null)
    }
    HorizontalDivider(Modifier.padding(start = 32.dp), color = rc.line)
}
