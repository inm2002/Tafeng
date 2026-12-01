package cn.roadmeter

import android.content.SharedPreferences
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal enum class SettingsArea(val title:String) {
    Ride("骑行与显示"),
    Voice("语音播报"),
    Rider("骑手与训练"),
    Map("地图与环境"),
    Support("手机与帮助"),
    About("关于踏风")
}

@Composable internal fun Settings(p:SharedPreferences,onGnss:()->Unit,onMaps:()->Unit,onProfile:()->Unit,
    onWeather:()->Unit,onDiagnostics:()->Unit,onDemo:()->Unit,onBattery:()->Unit,onCapabilities:()->Unit,onFocus:()->Unit,onCourses:(()->Unit)?=null) {
    var area by rememberSaveable { mutableStateOf<SettingsArea?>(null) }
    var weatherSettings by rememberSaveable { mutableStateOf(false) }
    val pageStates=rememberSaveableStateHolder()
    val current=area
    val depth = when { weatherSettings -> 2; current != null -> 1; else -> 0 }
    BackHandler(enabled = current != null && !weatherSettings) { area = null }
    Box(Modifier.fillMaxSize().pageEntrance(if (weatherSettings) "weather" else current, depth)) {
        when {
            weatherSettings -> WeatherSettingsScreen { weatherSettings = false }
            current == null -> pageStates.SaveableStateProvider("index") {
                SettingsIndex(p,onProfile,onMaps,onCourses,onWeather,onDiagnostics,onBattery) { area = it }
            }
            current == SettingsArea.About -> AboutScreen { area = null }
            else -> key(current) {
                SettingsFrame(current.title, { area = null }) {
                    Page {
                        when(current) {
                            SettingsArea.Ride -> RideDisplaySettings(p,onFocus)
                            SettingsArea.Voice -> VoiceSettings(p)
                            SettingsArea.Rider -> RiderSettings(p,onProfile)
                            SettingsArea.Map -> MapSettings(p,onMaps,onGnss,onWeather,onCourses) {weatherSettings=true}
                            SettingsArea.Support -> Panel {
                                SettingLink("手机能力与权限","CPU、GPU、NPU 与骑行传感器",onCapabilities)
                                HorizontalDivider(color=rc.line)
                                SettingLink("电量分析","查看骑行耗电，估算可用时长",onBattery)
                                HorizontalDivider(color=rc.line)
                                SettingLink("问题反馈","标记问题、导出诊断文件",onDiagnostics)
                                HorizontalDivider(color=rc.line)
                                SettingLink("查看示例活动","体验一次骑行的路线与分析",onDemo)
                            }
                            SettingsArea.About -> Unit
                        }
                    }
                }
            }
        }
    }
}

@Composable internal fun SettingsFrame(title:String,back:()->Unit,action:(@Composable ()->Unit)?=null,
    content:@Composable ()->Unit) {
    Column(Modifier.fillMaxSize()) {
        SettingsHeader(title,back,action)
        Box(Modifier.weight(1f)) { content() }
    }
}

@Composable internal fun SettingsHeader(title:String,back:()->Unit) = SettingsHeader(title,back,null)

@Composable private fun SettingsHeader(title:String,back:()->Unit,action:(@Composable ()->Unit)?) {
    Row(Modifier.fillMaxWidth().background(rc.surface).heightIn(min=56.dp)
        .padding(start=4.dp,end=16.dp),verticalAlignment=Alignment.CenterVertically) {
        IconButton(onClick=back) {RoadSymbol(RoadIcon.ChevronLeft,contentDescription="返回")}
        Text(title,Modifier.weight(1f),color=rc.ink,fontSize=21.sp,fontWeight=FontWeight.SemiBold)
        action?.invoke()
    }
    HorizontalDivider(color=rc.line)
}

@Composable private fun RideDisplaySettings(p:SharedPreferences,onFocus:()->Unit) {
    var keep by remember {mutableStateOf(p.getBoolean("keepScreen",true))}
    var auto by remember {mutableStateOf(p.getBoolean("autoPause",false))}
    var theme by remember {mutableStateOf(p.getString("theme","system"))}
    Panel {
        DashboardLayoutSettings(p)
        HorizontalDivider(color=rc.line)
        Text("显示主题",color=rc.ink,fontWeight=FontWeight.SemiBold)
        val keys=listOf("system","light","dark")
        Choices(listOf("跟随系统","日间","夜间"),keys.indexOf(theme),{
            theme=keys[it];p.edit().putString("theme",theme).apply()
        })
    }
    Panel {
        Toggle("屏幕常亮","骑行时保持亮屏，手动锁屏后继续记录",keep) {
            keep=it;p.edit().putBoolean("keepScreen",it).apply()
        }
        HorizontalDivider(color=rc.line)
        Toggle("自动暂停","停车时暂停计时，起步后自动恢复",auto) {
            auto=it;p.edit().putBoolean("autoPause",it).apply()
        }
        HorizontalDivider(color=rc.line)
        SettingLink("骑行免打扰","查看码表时减少通知打扰",onFocus)
    }
}

@Composable private fun RiderSettings(p:SharedPreferences,onProfile:()->Unit) {
    var ftp by remember {mutableIntStateOf(p.getInt("ftp",0))}
    var editFtp by rememberSaveable {mutableStateOf(false)}
    Panel {
        SettingLink("骑手与车辆","体重、装备与骑行姿势",onProfile)
        HorizontalDivider(color=rc.line)
        SettingLink("功能阈值功率（FTP）",if(ftp>0) "$ftp W" else "设置 FTP 以查看功率分区",{editFtp=true})
    }
    if(editFtp) FtpEditor(p) { ftp=p.getInt("ftp",0);editFtp=false }
}

@Composable private fun MapSettings(p:SharedPreferences,onMaps:()->Unit,onGnss:()->Unit,onWeather:()->Unit,onCourses:(()->Unit)?,weatherSettings:()->Unit) {
    val sources=rememberMapSources(p)
    Panel {
        if(onCourses!=null) {
            SettingLink("我的路书","导入、预览和导出骑行路线",onCourses,RoadIcon.Route)
            HorizontalDivider(color=rc.line)
        }
        SettingLink("离线地图","按地区下载，或导入手机里的地图",onMaps)
        HorizontalDivider(color=rc.line)
        Toggle("只使用离线底图","开启后使用已下载的区域，关闭时恢复上次使用的在线地图",sources.offlineOnly) {enabled->
            updateMapSources(p) { it.copy(offlineOnly=enabled) }
        }
    }
    Panel {
        SettingLink("卫星状态","查看当前位置的信号与定位精度",onGnss)
        HorizontalDivider(color=rc.line)
        SettingLink("天气与环境","气温、风向风速和气压",onWeather)
        HorizontalDivider(color=rc.line)
        SettingLink("天气数据源","和风天气、更新间隔和请求额度",weatherSettings)
    }
}

@Composable internal fun SettingLink(title:String,summary:String,open:()->Unit,icon:RoadIcon?=null,compact:Boolean=false) {
    val modifier=if(icon==null) Modifier else Modifier.padding(horizontal=16.dp)
    Row(Modifier.fillMaxWidth().clickable(role=Role.Button,onClick=open).then(modifier)
        .heightIn(min=when {icon==null->52.dp;compact->60.dp;else->72.dp}).padding(vertical=6.dp),
        horizontalArrangement=Arrangement.spacedBy(12.dp),verticalAlignment=Alignment.CenterVertically) {
        if(icon!=null) Box(Modifier.size(40.dp).clip(RoadShape.control).background(rc.green.copy(alpha=.09f)),
            contentAlignment=Alignment.Center) {RoadSymbol(icon,rc.green,Modifier.size(22.dp))}
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)) {
            Text(title,color=rc.ink,fontSize=16.sp,fontWeight=FontWeight.SemiBold)
            Label(summary)
        }
        RoadSymbol(RoadIcon.ChevronRight,rc.muted,Modifier.size(20.dp))
    }
}

@Composable internal fun Toggle(title:String,desc:String,on:Boolean,set:(Boolean)->Unit) {
    Row(Modifier.fillMaxWidth().toggleable(value=on,role=Role.Switch,onValueChange=set).heightIn(min=52.dp),
        verticalAlignment=Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end=12.dp)) {
            Text(title,color=rc.ink,fontWeight=FontWeight.SemiBold,fontSize=16.sp)
            Label(desc)
        }
        RoadSwitch(checked=on,onCheckedChange=null)
    }
}
