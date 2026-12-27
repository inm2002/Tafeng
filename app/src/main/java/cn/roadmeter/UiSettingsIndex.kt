package cn.roadmeter

import android.content.SharedPreferences
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.*

@Composable internal fun SettingsIndex(prefs:SharedPreferences, profile:()->Unit, maps:()->Unit, courses:()->Unit,
    diagnostics:()->Unit, battery:()->Unit, capabilities:()->Unit, focus:()->Unit,
    debugEnabled:Boolean, open:(SettingsArea)->Unit) {
    var searching by rememberSaveable {mutableStateOf(false)}
    var query by rememberSaveable {mutableStateOf("")}
    var requestKeyboard by remember {mutableStateOf(false)}
    val focusManager=LocalFocusManager.current
    val scroll=rememberScrollState()
    // A different query starts at the top. Returning from a setting restores the current results.
    val resultsScroll=key(query) { rememberScrollState() }
    val visible=remember(query){ matchingSettings(query) }
    var revision by remember(prefs) {mutableIntStateOf(0)}
    DisposableEffect(prefs) {
        val listener=SharedPreferences.OnSharedPreferenceChangeListener {_,_-> revision++ }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose {prefs.unregisterOnSharedPreferenceChangeListener(listener)}
    }
    val context=LocalContext.current
    val version=remember(context) {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(context.packageName,0).versionName.orEmpty()
    }
    val rider=remember(prefs,revision){riderProfile(prefs)}
    val weather=remember(context){WeatherProviderSettings(context)}
    val provider=remember(weather) {if(weather.config().configured) "和风天气" else "Open-Meteo"}
    val offline=rememberMapSources(prefs).preferOffline
    val values=remember(prefs,revision,offline,debugEnabled,provider,version){
        val interval=readVoiceDistanceMeters(prefs)
        val ftp=prefs.getInt("ftp",0)
        val sounds=prefs.getString("voiceBackend","system")=="pack"
        val quiet=prefs.getBoolean("rideFocusEnabled",false)
        val messages=prefs.getBoolean("rideMessagesEnabled",false)
        mapOf(
            SettingItem.Layout to if(overviewFields(prefs).size==4)"大字四格" else "紧凑六格",
            SettingItem.Theme to (themeNames[prefs.getString("theme","system")] ?: "跟随系统"),
            SettingItem.Ftp to if(ftp>0)"$ftp W" else "未设置",
            SettingItem.Voice to if(interval>0) voiceDistanceLabel(interval) else "里程播报关闭",
            SettingItem.Library to if(sounds)"语音包" else "系统声音",
            SettingItem.Focus to when {
                quiet && messages -> "免打扰与消息"
                quiet -> "免打扰已开"
                messages -> "消息已开"
                else -> "未开启"
            },
            SettingItem.Courses to "路书与赛段",
            SettingItem.Maps to if(offline)"离线优先" else "在线优先",
            SettingItem.Navigation to "转弯与偏航",
            SettingItem.Weather to provider,
            SettingItem.Backup to "换机迁移",
            SettingItem.Feedback to if(debugEnabled)"调试已开启" else "诊断与日志",
            SettingItem.About to version
        )
    }
    fun closeSearch() {
        focusManager.clearFocus()
        searching=false
        query=""
    }
    BackHandler(enabled=searching) {closeSearch()}
    fun route(item:SettingItem) {
        focusManager.clearFocus()
        when(item) {
            SettingItem.Profile -> profile()
            SettingItem.Layout -> open(SettingsArea.Layout)
            SettingItem.Theme -> open(SettingsArea.Ride)
            SettingItem.Ftp -> open(SettingsArea.Ftp)
            SettingItem.Voice -> open(SettingsArea.Voice)
            SettingItem.Library -> open(SettingsArea.Library)
            SettingItem.Focus -> focus()
            SettingItem.Courses -> courses()
            SettingItem.Maps -> maps()
            SettingItem.Navigation -> open(SettingsArea.Navigation)
            SettingItem.Weather -> open(SettingsArea.Weather)
            SettingItem.Capabilities -> capabilities()
            SettingItem.Battery -> battery()
            SettingItem.Backup -> open(SettingsArea.Backup)
            SettingItem.Feedback -> diagnostics()
            SettingItem.About -> open(SettingsArea.About)
            SettingItem.Pause,SettingItem.Screen -> Unit
        }
    }
    @Composable fun Group(group:SettingsGroup) {
        val items=visible.filter {it.group==group}
        if(items.isEmpty())return
        Text(group.label,Modifier.padding(start=3.dp,top=16.dp,bottom=7.dp).semantics {heading()},
            color=rc.green,fontSize=14.sp,fontWeight=FontWeight.SemiBold)
        Column(Modifier.fillMaxWidth().clip(RoadShape.inset).background(rc.surface)) {
            items.forEachIndexed {index,item->
                if(index>0)HorizontalDivider(Modifier.padding(start=46.dp,end=14.dp),color=rc.line,thickness=Dp.Hairline)
                when(item) {
                    SettingItem.Pause -> FieldSwitch(item,prefs,"autoPause",false,revision)
                    SettingItem.Screen -> FieldSwitch(item,prefs,"keepScreen",true,revision)
                    else -> FieldSetting(item,values[item].orEmpty()) {route(item)}
                }
            }
        }
    }
    Column(Modifier.fillMaxSize().background(rc.bg)) {
        if(searching) {
            SettingsSearch(query,{query=it},requestKeyboard,{requestKeyboard=false},::closeSearch)
        } else {
            Row(Modifier.fillMaxWidth().padding(start=20.dp,end=12.dp,top=6.dp).heightIn(min=54.dp),
                verticalAlignment=Alignment.CenterVertically) {
                Text("设置",Modifier.weight(1f).semantics {heading()},fontSize=29.sp,color=rc.ink,fontWeight=FontWeight.Bold)
                TextButton(onClick={requestKeyboard=true;searching=true},shape=RoadShape.control) {
                    RoadSymbol(RoadIcon.Search,rc.green,Modifier.size(19.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("搜索设置",color=rc.green,fontSize=14.sp)
                }
            }
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val wide=maxWidth.value/LocalDensity.current.fontScale>=660 && !searching
            Column(Modifier.fillMaxSize().verticalScroll(if(searching)resultsScroll else scroll)
                .padding(start=18.dp,end=18.dp,bottom=24.dp)) {
                if(visible.isEmpty()) {
                    Column(Modifier.fillMaxWidth().padding(vertical=28.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                        RoadSymbol(RoadIcon.Search,rc.muted,Modifier.size(28.dp))
                        Text("没有找到相关设置",Modifier.padding(top=10.dp),color=rc.ink,fontWeight=FontWeight.SemiBold)
                        Label("试试「常亮」「路书」或「FTP」")
                        TextButton(onClick={query="";requestKeyboard=true}) {Text("清空搜索")}
                    }
                } else if(wide) {
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(22.dp)) {
                        Column(Modifier.weight(1f)) {
                            RiderCover(rider,profile)
                            Group(SettingsGroup.Ride)
                            Group(SettingsGroup.Sound)
                        }
                        Column(Modifier.weight(1f)) {
                            Group(SettingsGroup.Routes)
                            Group(SettingsGroup.App)
                        }
                    }
                } else {
                    if(searching)Group(SettingsGroup.Rider) else RiderCover(rider,profile)
                    Group(SettingsGroup.Ride)
                    Group(SettingsGroup.Sound)
                    Group(SettingsGroup.Routes)
                    Group(SettingsGroup.App)
                }
            }
        }
    }
}

@Composable private fun SettingsSearch(query:String,update:(String)->Unit,requestKeyboard:Boolean,requested:()->Unit,close:()->Unit) {
    val focus=remember {FocusRequester()}
    val manager=LocalFocusManager.current
    LaunchedEffect(requestKeyboard) {
        if(requestKeyboard) {
            focus.requestFocus()
            requested()
        }
    }
    Row(Modifier.fillMaxWidth().padding(start=16.dp,end=8.dp,top=8.dp,bottom=4.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(4.dp)) {
        BasicTextField(query,update,singleLine=true,modifier=Modifier.weight(1f).focusRequester(focus)
            .semantics {contentDescription="搜索设置"},
            textStyle=TextStyle(color=rc.ink,fontSize=16.sp),cursorBrush=SolidColor(rc.green),
            keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),
            keyboardActions=KeyboardActions(onSearch={manager.clearFocus()}),
            decorationBox={field->
                Row(Modifier.fillMaxWidth().clip(RoadShape.control).background(rc.surface).heightIn(min=48.dp)
                    .padding(start=12.dp),verticalAlignment=Alignment.CenterVertically) {
                    RoadSymbol(RoadIcon.Search,rc.muted,Modifier.size(19.dp))
                    Box(Modifier.weight(1f).padding(horizontal=8.dp)) {
                        if(query.isEmpty()) Text("搜索设置",color=rc.muted,fontSize=16.sp)
                        field()
                    }
                    if(query.isNotEmpty()) IconButton(onClick={update("");focus.requestFocus()}) {
                        RoadSymbol(RoadIcon.Close,rc.muted,Modifier.size(18.dp),"清除关键词")
                    }
                }
            })
        TextButton(onClick=close){Text("取消",fontSize=15.sp)}
    }
}

@Composable private fun RiderCover(rider:RiderPhysicsProfile?,edit:()->Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth().clip(RoadShape.inset)
        .clickable(role=Role.Button,onClickLabel="编辑骑手与车辆",onClick=edit)) {
        val artWidth=minOf(maxWidth*.41f,maxWidth-160.dp*LocalDensity.current.fontScale,148.dp)
        Row(Modifier.fillMaxWidth().heightIn(min=82.dp).padding(horizontal=3.dp,vertical=4.dp),
            verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Text("骑手与车辆",Modifier.weight(1f,fill=false),color=rc.ink,fontSize=19.sp,fontWeight=FontWeight.Bold)
                    Spacer(Modifier.width(6.dp))
                    RoadSymbol(RoadIcon.ChevronRight,rc.green,Modifier.size(16.dp))
                }
                if(rider==null)Label("设置体重与装备重量")
                else {
                    Label("骑手  ${decimal(rider.riderMassKg)} kg")
                    Label("车辆与装备  ${decimal(rider.bikeMassKg)} kg")
                }
            }
            if(artWidth>=72.dp) BikeIllustration(Modifier.size(artWidth,artWidth/1.5f))
        }
    }
}

@Composable private fun FieldSetting(item:SettingItem,value:String,open:()->Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth().clickable(role=Role.Button,onClick=open)) {
        val scale=LocalDensity.current.fontScale
        val stacked=value.isNotEmpty() && maxWidth < 96.dp + (item.label.length*16+value.length*13).dp*scale
        Row(Modifier.fillMaxWidth().heightIn(min=54.dp).padding(horizontal=14.dp,vertical=7.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            RoadSymbol(item.icon,rc.green,Modifier.size(21.dp))
            Column(Modifier.weight(1f)) {
                Text(item.label,color=rc.ink,fontSize=16.sp,fontWeight=FontWeight.Medium)
                if(stacked)Label(value)
            }
            if(value.isNotEmpty() && !stacked)Text(value,color=rc.muted,fontSize=13.sp)
            RoadSymbol(RoadIcon.ChevronRight,rc.muted,Modifier.size(16.dp))
        }
    }
}

@Composable private fun FieldSwitch(item:SettingItem,prefs:SharedPreferences,key:String,default:Boolean,revision:Int) {
    val checked=remember(prefs,key,revision){prefs.getBoolean(key,default)}
    Row(Modifier.fillMaxWidth().toggleable(value=checked,role=Role.Switch) {prefs.edit().putBoolean(key,it).apply()}
        .heightIn(min=54.dp).padding(start=14.dp,end=12.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        RoadSymbol(item.icon,rc.green,Modifier.size(21.dp))
        Text(item.label,Modifier.weight(1f),color=rc.ink,fontSize=16.sp,fontWeight=FontWeight.Medium)
        RoadSwitch(checked,onCheckedChange=null)
    }
}
