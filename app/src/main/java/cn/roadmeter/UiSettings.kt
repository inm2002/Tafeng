package cn.roadmeter

import android.content.SharedPreferences
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal enum class SettingsArea(val title:String) {
    Layout("码表布局"),
    Ftp("功能阈值功率"),
    Ride("屏幕与显示"),
    Voice("语音播报"),
    Navigation("导航与赛段弹窗"),
    About("关于踏风")
}

@Composable internal fun Settings(p:SharedPreferences,current:SettingsArea?,changeArea:(SettingsArea?)->Unit,onMaps:()->Unit,onCourses:()->Unit,onProfile:()->Unit,
    onDiagnostics:()->Unit,debugEnabled:Boolean,onBattery:()->Unit,onCapabilities:()->Unit,onFocus:()->Unit) {
    val pageStates = rememberSaveableStateHolder()
    BackHandler(enabled = current != null) { changeArea(null) }
    Box(Modifier.fillMaxSize().pageEntrance(current, if (current == null) 0 else 1)) {
        when {
            current == null || current == SettingsArea.Ftp -> pageStates.SaveableStateProvider("index") {
                SettingsIndex(p, onProfile, onMaps, onCourses, onDiagnostics,
                    onBattery, onCapabilities, debugEnabled) { changeArea(it) }
            }
            current == SettingsArea.Layout -> DashboardLayoutEditor(p,onSaved={changeArea(null)},close={changeArea(null)})
            current == SettingsArea.About -> AboutScreen { changeArea(null) }
            else -> key(current) {
                SettingsFrame(current.title, { changeArea(null) }) {
                    Page {
                        when(current) {
                            SettingsArea.Ride -> RideDisplaySettings(p,onFocus)
                            SettingsArea.Voice -> VoiceSettings(p)
                            SettingsArea.Navigation -> NavigationDisplaySettings(p)
                            SettingsArea.Layout, SettingsArea.Ftp, SettingsArea.About -> Unit
                        }
                    }
                }
            }
        }
        if (current==SettingsArea.Ftp) FtpEditor(p) { changeArea(null) }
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

/** Keep the filters in reach while leaving enough room for the list, including above the keyboard. */
@OptIn(ExperimentalFoundationApi::class)
@Composable internal fun SettingsFilteredList(modifier:Modifier=Modifier, contentPadding:PaddingValues,
    state:androidx.compose.foundation.lazy.LazyListState=androidx.compose.foundation.lazy.rememberLazyListState(),
    filters:@Composable ColumnScope.()->Unit, content:LazyListScope.()->Unit) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val pinFilters=maxHeight >= 360.dp * LocalDensity.current.fontScale.coerceAtLeast(1f) && maxWidth >= 260.dp
        val filterBar:@Composable LazyItemScope.()->Unit = {
            Column(Modifier.fillMaxWidth().background(rc.bg)) {
                filters()
                HorizontalDivider(color=rc.line)
            }
        }
        LazyColumn(Modifier.fillMaxSize(),state=state,contentPadding=contentPadding,verticalArrangement=Arrangement.spacedBy(2.dp)) {
            if(pinFilters) stickyHeader(key="settings-filter-bar",content=filterBar)
            else item(key="settings-filter-bar",content=filterBar)
            content()
        }
    }
}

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
    var theme by remember {mutableStateOf(p.getString("theme","system"))}
    Panel {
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
        SettingLink("骑行免打扰","查看码表时减少通知打扰",onFocus)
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
