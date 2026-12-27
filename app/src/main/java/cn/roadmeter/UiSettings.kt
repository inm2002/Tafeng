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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal enum class SettingsArea(val title:String) {
    Layout("码表布局"),
    Ftp("功能阈值功率"),
    Ride("显示主题"),
    Library("声音库"),
    Weather("天气数据源"),
    Voice("语音播报"),
    Navigation("导航与赛段弹窗"),
    Backup("备份与恢复"),
    About("关于踏风")
}

internal val SettingsArea.isDialog get() = this == SettingsArea.Ride

// On hardware keyboards, clearing focus on key-down can send the key-up to the Back button.
internal fun Modifier.onSettingsEnter(action:()->Unit) = onPreviewKeyEvent { event ->
    if(event.key!=Key.Enter && event.key!=Key.NumPadEnter) return@onPreviewKeyEvent false
    if(event.type==KeyEventType.KeyUp) action()
    true
}

@Composable internal fun Settings(p:SharedPreferences,current:SettingsArea?,changeArea:(SettingsArea?)->Unit,onMaps:()->Unit,onCourses:()->Unit,onProfile:()->Unit,
    onDiagnostics:()->Unit,debugEnabled:Boolean,onBattery:()->Unit,onCapabilities:()->Unit,onFocus:()->Unit) {
    val pageStates = rememberSaveableStateHolder()
    BackHandler(enabled = current != null) { changeArea(null) }
    Box(Modifier.fillMaxSize().pageEntrance(current, if (current == null) 0 else 1)) {
        when {
            current == null || current.isDialog -> pageStates.SaveableStateProvider("index") {
                SettingsIndex(p, onProfile, onMaps, onCourses, onDiagnostics,
                    onBattery, onCapabilities, onFocus, debugEnabled) { changeArea(it) }
            }
            current == SettingsArea.Ftp -> FtpEditor(p,fromPreparation=false) {changeArea(null)}
            current == SettingsArea.Library -> VoiceSettings(p,libraryOnlyBack={changeArea(null)})
            current == SettingsArea.Weather -> WeatherSettingsScreen {changeArea(null)}
            current == SettingsArea.Layout -> DashboardLayoutEditor(p,onSaved={changeArea(null)},close={changeArea(null)})
            current == SettingsArea.About -> AboutScreen { changeArea(null) }
            current == SettingsArea.Backup -> LocalBackupScreen { changeArea(null) }
            else -> key(current) {
                SettingsFrame(current.title, { changeArea(null) }) {
                    Page {
                        when(current) {
                            SettingsArea.Voice -> VoiceSettings(p)
                            SettingsArea.Navigation -> NavigationDisplaySettings(p)
                            else -> Unit
                        }
                    }
                }
            }
        }
        if (current==SettingsArea.Ride) ThemePicker(p) {changeArea(null)}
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
        Text(title,Modifier.weight(1f),color=rc.ink,fontSize=21.sp,fontWeight=FontWeight.SemiBold,
            maxLines=2,overflow=TextOverflow.Ellipsis)
        action?.invoke()
    }
    HorizontalDivider(color=rc.line)
}

internal val themeNames=linkedMapOf("system" to "跟随系统","light" to "日间","dark" to "夜间")

@Composable private fun ThemePicker(p:SharedPreferences,close:()->Unit) {
    val selected=p.getString("theme","system")
    AlertDialog(onDismissRequest=close, title={Text("显示主题")}, text={
        Column(Modifier.selectableGroup()) {
            themeNames.forEach { (key,label) ->
                val active=selected==key
                Row(Modifier.fillMaxWidth().heightIn(min=52.dp).selectable(selected=active,role=Role.RadioButton) {
                    if(!active)p.edit().putString("theme",key).apply()
                    close()
                },verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                    RadioButton(selected=active,onClick=null)
                    Text(label,color=rc.ink,fontSize=16.sp)
                }
            }
        }
    },confirmButton={TextButton(onClick=close){Text("取消")}})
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
            if (desc.isNotBlank()) Label(desc)
        }
        RoadSwitch(checked=on,onCheckedChange=null)
    }
}
