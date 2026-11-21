package cn.roadmeter

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val FocusSystemSettings="android.settings.ZEN_MODE_SETTINGS"

@Composable internal fun RideFocusScreen(onBack:()->Unit) {
    SettingsFrame("骑行免打扰",onBack) { Page {
        RideFocusSettings()
    } }
}

@Composable internal fun RideFocusSettings() {
    val context=LocalContext.current
    val controller=remember(context.applicationContext) {RideFocus.get(context)}
    val prefs=remember {context.getSharedPreferences("settings",Context.MODE_PRIVATE)}
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    var state by remember {mutableStateOf(controller.refresh())}
    var access by remember {mutableStateOf(rideNotificationAccess(context))}
    var message by remember {mutableStateOf<String?>(null)}
    var apps by remember {mutableStateOf(false)}
    var explain by remember {mutableStateOf(false)}
    var messagesEnabled by remember {mutableStateOf(prefs.getBoolean("rideMessagesEnabled",false))}
    var showPreview by remember {mutableStateOf(prefs.getBoolean("rideMessagePreview",false))}
    var allowCalls by remember {mutableStateOf(prefs.getBoolean("rideFocusAllowCalls",true))}
    var selectedApps by remember {mutableStateOf(prefs.getStringSet("rideMessageApps",emptySet()).orEmpty().toSet())}
    fun launch(action:String) {
        message=if(openFocusSettings(context,Intent(action))) null else "此手机未提供这个入口，请在系统设置中搜索对应权限。"
    }
    DisposableEffect(controller,lifecycle,prefs) {
        val observer=LifecycleEventObserver {_,event -> if(event==Lifecycle.Event.ON_RESUME) {
            state=controller.refresh();access=rideNotificationAccess(context)
        }}
        val listener=SharedPreferences.OnSharedPreferenceChangeListener {_,key ->
            if(key=="rideMessageApps")selectedApps=prefs.getStringSet(key,emptySet()).orEmpty().toSet()
        }
        lifecycle.addObserver(observer);prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose {lifecycle.removeObserver(observer);prefs.unregisterOnSharedPreferenceChangeListener(listener)}
    }
    Panel {
        FocusToggle("减少通知打扰","仅查看骑行码表时启用",state.enabled,
            state.enabled || controller.supported && state.accessGranted) {
            controller.setEnabled(it);state=controller.snapshot()
        }
        Label("生效期间使用系统免打扰，影响整机通知；离开码表后自动退出踏风的规则。")
        when {
            !controller.supported -> Label("此功能需要 Android 10 或更新版本。",color=rc.warning)
            !state.accessGranted -> {
                OutlinedButton(onClick={launch(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)},shape=RoadShape.control,
                    modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)) {Text("允许使用免打扰")}
            }
            else -> state.error?.let {Label(it,color=rc.warning)}
        }
        HorizontalDivider(color=rc.line)
        FocusToggle("允许来电","保留系统来电提醒",allowCalls,controller.supported) {
            allowCalls=it;controller.setAllowCalls(it);state=controller.snapshot()
        }
        FocusLink("系统通知例外","管理系统允许打扰的通知") {launch(FocusSystemSettings)}
        TextButton(onClick={explain=true},shape=RoadShape.control) {Text("了解工作方式")}
    }
    Panel {
        FocusToggle("码表消息提示","显示所选应用的新消息",messagesEnabled,access || messagesEnabled) {
            messagesEnabled=it;prefs.edit().putBoolean("rideMessagesEnabled",it).apply();RideMessages.clear()
        }
        if(!access) {
            OutlinedButton(onClick={launch(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)},shape=RoadShape.control,
                modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)) {Text("开启通知访问")}
        }
        HorizontalDivider(color=rc.line)
        FocusLink("允许提示的应用",if(selectedApps.isEmpty()) "尚未选择应用" else "已选择 ${selectedApps.size} 个应用") {apps=true}
        FocusToggle("显示消息摘要","关闭后仅提示应用名称",showPreview,true) {
            showPreview=it;prefs.edit().putBoolean("rideMessagePreview",it).apply();RideMessages.clear()
        }
        Label("提示约 5 秒后收起，连续消息合并。应用选择仅控制码表内提示。")
    }
    message?.let {Label(it,color=rc.warning)}
    if(apps) FocusAppsDialog(prefs,onClose={apps=false})
    if(explain) AlertDialog(onDismissRequest={explain=false},shape=RoadShape.sheet,
        title={Text("骑行专注如何工作")},
        text={Column(Modifier.heightIn(max=420.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(16.dp)) {
            Text("查看正在骑行的码表时启用，暂停时保持。切换应用、锁屏、离开码表或结束骑行，就退出踏风的免打扰规则。")
            Text("系统免打扰在生效期间影响整机通知。踏风只管理自己的规则，不会关闭你手动开启的免打扰；闹钟和媒体保留，原通知仍在通知栏。系统特许通知和部分厂商横幅仍可能出现。")
            Text("通知访问是另一项独立授权。所选应用的新消息只在码表内短暂显示，不删除、不标记已读，也不保存或导出消息正文。进入码表前已有系统免打扰时，不额外显示消息。")
            Text("应用选择只控制踏风内的提示。来电由系统处理；系统隐藏的敏感内容可能无法显示。")
        }},confirmButton={TextButton(onClick={explain=false}) {Text("知道了")}})
}

@Composable private fun FocusToggle(title:String,subtitle:String,checked:Boolean,enabled:Boolean,changed:(Boolean)->Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min=64.dp),verticalAlignment=Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end=12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
            Text(title,color=rc.ink,fontSize=16.sp,fontWeight=FontWeight.SemiBold);Label(subtitle)
        }
        RoadSwitch(checked=checked,enabled=enabled,onCheckedChange=changed)
    }
}

@Composable private fun FocusLink(title:String,subtitle:String,onClick:()->Unit) {
    Row(Modifier.fillMaxWidth().clip(RoadShape.control).clickable(role=Role.Button,onClick=onClick)
        .heightIn(min=64.dp),verticalAlignment=Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end=10.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
            Text(title,color=rc.ink,fontSize=15.sp,fontWeight=FontWeight.Medium);Label(subtitle)
        }
        RoadSymbol(RoadIcon.ChevronRight,rc.muted,Modifier.size(20.dp))
    }
}

private data class FocusApp(val name:String,val packageName:String,val icon:ImageBitmap?)

@Composable private fun FocusAppsDialog(prefs:SharedPreferences,onClose:()->Unit) {
    val context=LocalContext.current
    var query by remember {mutableStateOf("")}
    var selected by remember {mutableStateOf(prefs.getStringSet("rideMessageApps",emptySet()).orEmpty().toSet())}
    var failed by remember {mutableStateOf(false)}
    val apps by produceState<List<FocusApp>?>(null) {
        val result=withContext(Dispatchers.IO) {
            runCatching {
                val pm=context.packageManager
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),0)
                    .distinctBy {it.activityInfo.packageName}.filter {it.activityInfo.packageName!=context.packageName}
                    .map {info -> FocusApp(info.loadLabel(pm).toString(),info.activityInfo.packageName,
                        runCatching {info.loadIcon(pm).toBitmap(72,72).asImageBitmap()}.getOrNull())}.sortedBy {it.name}
            }
        }
        failed=result.isFailure;value=result.getOrDefault(emptyList())
    }
    val filtered=remember(apps,query) {apps.orEmpty().filter {query.isBlank() || it.name.contains(query,true) || it.packageName.contains(query,true)}}
    fun select(pack:String) {
        selected=if(pack in selected) selected-pack else selected+pack
        prefs.edit().putStringSet("rideMessageApps",selected).apply();RideMessages.clear()
    }
    Dialog(onDismissRequest=onClose,properties=DialogProperties(usePlatformDefaultWidth=false,decorFitsSystemWindows=false)) {
        Column(Modifier.fillMaxSize().background(rc.bg).safeDrawingPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal=6.dp),verticalAlignment=Alignment.CenterVertically) {
                IconButton(onClick=onClose) {RoadSymbol(RoadIcon.ChevronLeft,contentDescription="返回骑行专注")}
                Text("允许提示的应用",Modifier.weight(1f),color=rc.ink,fontSize=21.sp,fontWeight=FontWeight.SemiBold)
                TextButton(onClick=onClose) {Text("完成")}
            }
            OutlinedTextField(query,{query=it.take(100)},singleLine=true,label={Text("搜索应用")},shape=RoadShape.control,
                modifier=Modifier.fillMaxWidth().padding(horizontal=18.dp,vertical=8.dp))
            Row(Modifier.fillMaxWidth().padding(horizontal=18.dp),verticalAlignment=Alignment.CenterVertically) {
                Label("已选择 ${selected.size} 个 · 即时保存",Modifier.weight(1f))
                TextButton(enabled=selected.isNotEmpty(),onClick={selected=emptySet();prefs.edit().putStringSet("rideMessageApps",selected).apply();RideMessages.clear()}) {Text("清空")}
            }
            LazyColumn(Modifier.fillMaxWidth().weight(1f),contentPadding=PaddingValues(start=18.dp,end=18.dp,top=8.dp,bottom=24.dp),
                verticalArrangement=Arrangement.spacedBy(2.dp)) {
                if(apps==null)item {LinearProgressIndicator(Modifier.fillMaxWidth())}
                items(filtered,key={it.packageName}) {app ->
                    Row(Modifier.fillMaxWidth().clip(RoadShape.control).background(rc.surface)
                        .clickable(role=Role.Checkbox) {select(app.packageName)}.padding(horizontal=14.dp,vertical=8.dp),
                        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                        if(app.icon!=null)Image(app.icon,null,Modifier.size(38.dp))
                        else Box(Modifier.size(38.dp).clip(RoadShape.small).background(rc.bg),contentAlignment=Alignment.Center) {Text(app.name.take(1),color=rc.muted)}
                        Text(app.name,Modifier.weight(1f),color=rc.ink,fontSize=16.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                        Checkbox(checked=app.packageName in selected,onCheckedChange=null)
                    }
                }
                if(apps!=null && filtered.isEmpty())item {Label(if(failed) "无法读取应用列表，请关闭后重试。" else "没有找到匹配的应用。",Modifier.padding(vertical=16.dp))}
                item {Label("仅列出系统允许踏风看到的应用。勾选控制码表内的消息提示，不会修改其他应用的通知权限。",Modifier.padding(top=16.dp))}
            }
        }
    }
}

private fun openFocusSettings(context:Context,intent:Intent):Boolean = try {
    context.startActivity(intent);true
} catch(_:ActivityNotFoundException) {
    if(intent.action==FocusSystemSettings)openFocusSettings(context,Intent(Settings.ACTION_SOUND_SETTINGS)) else false
} catch(_:SecurityException) {false}
