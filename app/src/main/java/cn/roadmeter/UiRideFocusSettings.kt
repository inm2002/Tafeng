package cn.roadmeter

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val FocusSystemSettings="android.settings.ZEN_MODE_SETTINGS"

@Composable internal fun RideFocusScreen(onBack:()->Unit) {
    val context=LocalContext.current
    val prefs=remember(context) {context.getSharedPreferences("settings",Context.MODE_PRIVATE)}
    val pages=rememberSaveableStateHolder()
    var apps by rememberSaveable {mutableStateOf(false)}
    var explain by rememberSaveable {mutableStateOf(false)}
    BackHandler(enabled=apps) {apps=false}
    Box(Modifier.fillMaxSize().pageEntrance(apps,if(apps)1 else 0)) {
        if(apps) FocusApps(prefs) {apps=false}
        else pages.SaveableStateProvider("focus") {
            SettingsFrame("骑行免打扰",onBack,action={
                IconButton(onClick={explain=true}) {
                    RoadSymbol(RoadIcon.Info,rc.green,contentDescription="了解骑行免打扰与消息隐私")
                }
            }) { Page { RideFocusSettings(prefs) {apps=true} } }
        }
    }
    if(explain) FocusExplanation {explain=false}
}

@Composable private fun RideFocusSettings(prefs:SharedPreferences,chooseApps:()->Unit) {
    val context=LocalContext.current
    val controller=remember(context.applicationContext) {RideFocus.get(context)}
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    var state by remember {mutableStateOf(controller.refresh())}
    var access by remember {mutableStateOf(rideNotificationAccess(context))}
    var failedAction by remember {mutableStateOf<String?>(null)}
    var messagesEnabled by remember {mutableStateOf(prefs.getBoolean("rideMessagesEnabled",false))}
    var showPreview by remember {mutableStateOf(prefs.getBoolean("rideMessagePreview",false))}
    var allowCalls by remember {mutableStateOf(prefs.getBoolean("rideFocusAllowCalls",true))}
    val selectedCount=remember(prefs) {prefs.getStringSet("rideMessageApps",emptySet()).orEmpty().size}
    fun launch(action:String) {
        failedAction=if(openFocusSettings(context,Intent(action))) null else action
    }
    DisposableEffect(controller,lifecycle,context) {
        val observer=LifecycleEventObserver {_,event -> if(event==Lifecycle.Event.ON_RESUME) {
            state=controller.refresh();access=rideNotificationAccess(context)
        }}
        lifecycle.addObserver(observer)
        onDispose {lifecycle.removeObserver(observer)}
    }
    Panel {
        if(controller.supported || state.enabled) {
            PermissionControl("减少通知打扰","查看码表时启用整机免打扰，锁屏或离开后退出。",state.enabled,
                state.accessGranted,"允许使用免打扰",{launch(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)}) {
                controller.setEnabled(it);state=controller.snapshot()
            }
            if(failedAction==Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
                Label("无法打开授权页面，请在系统设置中搜索「免打扰权限」。",color=rc.warning)
            else if(state.accessGranted) state.error?.let {Label(it,color=rc.warning)}
            HorizontalDivider(color=rc.line)
            Toggle("允许来电","免打扰期间仍接收来电提醒",allowCalls) {
                allowCalls=it;controller.setAllowCalls(it);state=controller.snapshot()
            }
        } else {
            Section("减少通知打扰")
            Label("自动免打扰需要 Android 10 或更新版本。")
        }
        HorizontalDivider(color=rc.line)
        SettingLink("系统通知例外","前往系统设置管理免打扰例外",{launch(FocusSystemSettings)})
        if(failedAction==FocusSystemSettings)Label("请在系统设置中搜索「免打扰」。",color=rc.warning)
    }
    Panel {
        PermissionControl("码表消息提示","所选应用的新消息会在码表上显示约 5 秒。",messagesEnabled,
            access,"开启通知访问",{launch(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)}) {
            messagesEnabled=it;prefs.edit().putBoolean("rideMessagesEnabled",it).apply();RideMessages.clear()
        }
        if(failedAction==Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            Label("无法打开授权页面，请在系统设置中搜索「通知访问」。",color=rc.warning)
        HorizontalDivider(color=rc.line)
        SettingLink("允许提示的应用",when {
            selectedCount>0 -> "已选择 $selectedCount 个应用"
            messagesEnabled && access -> "尚未选择应用，当前不会提示"
            else -> "可提前选择，开启消息提示后生效"
        },chooseApps)
        HorizontalDivider(color=rc.line)
        Toggle("显示消息摘要",if(showPreview)"在码表上显示发件人和内容" else "仅提示应用名称，隐藏消息内容",showPreview) {
            showPreview=it;prefs.edit().putBoolean("rideMessagePreview",it).apply();RideMessages.clear()
        }
    }
}

/** Access and preference are independent. A revoked permission must never trap an enabled preference. */
@Composable private fun PermissionControl(title:String,description:String,enabled:Boolean,granted:Boolean,
                                          permission:String,authorize:()->Unit,change:(Boolean)->Unit) {
    if(granted || enabled) Toggle(title,description,enabled,change)
    else {
        Section(title)
        Label(description)
    }
    if(!granted) {
        SettingLink(permission,if(enabled)"授权已失效，恢复后生效" else "在系统中授权后，返回这里开启",authorize)
    }
}

@Composable private fun FocusExplanation(close:()->Unit) {
    AlertDialog(onDismissRequest=close,shape=RoadShape.sheet,
        title={Text("骑行免打扰与消息提示")},
        text={Column(Modifier.heightIn(max=420.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(16.dp)) {
            Text("查看正在骑行的码表时启用，暂停时保持。切换应用、锁屏、离开码表或结束骑行，就退出踏风的免打扰规则。")
            Text("系统免打扰在生效期间影响整机通知。踏风只管理自己的规则，不会关闭你手动开启的免打扰。闹钟和媒体保留，原通知仍在通知栏。系统特许通知和部分厂商横幅仍可能出现。")
            Text("通知访问是另一项独立授权。所选应用的新消息只在码表内短暂显示，连续消息合并。不删除、不标记已读，也不保存或导出消息正文。进入码表前已有系统免打扰时，不额外显示消息。")
            Text("应用选择只控制踏风内的提示。来电由系统处理，系统隐藏的敏感内容可能无法显示。")
        }},confirmButton={TextButton(onClick=close) {Text("知道了")}})
}

internal data class FocusApp(val name:String?,val packageName:String)

internal fun filterFocusApps(apps:List<FocusApp>,selected:Set<String>,selectedOnly:Boolean,query:String):List<FocusApp> {
    val source=if(!selectedOnly) apps else {
        val visible=apps.filter {it.packageName in selected}
        // A removed or hidden package may still be in the user's allowlist. It must remain removable.
        val missing=selected-visible.map {it.packageName}.toSet()
        visible+missing.sorted().map {FocusApp(null,it)}
    }
    val term=query.trim()
    return if(term.isEmpty()) source else source.filter {
        it.name?.contains(term,ignoreCase=true)==true || it.packageName.contains(term,ignoreCase=true)
    }
}

@Suppress("DEPRECATION")
private fun readFocusApps(context:Context):List<FocusApp> {
    val pm=context.packageManager
    return pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),0)
        .distinctBy {it.activityInfo.packageName}.filterNot {it.activityInfo.packageName==context.packageName}
        .map {info ->
            val id=info.activityInfo.packageName
            val label=try {info.loadLabel(pm).toString()} catch(_:RuntimeException) {id}
            FocusApp(label.ifBlank {id},id)
        }.sortedBy {it.name}
}

@Composable private fun FocusApps(prefs:SharedPreferences,onClose:()->Unit) {
    val context=LocalContext.current
    val focus=LocalFocusManager.current
    var query by rememberSaveable {mutableStateOf("")}
    var selectedOnly by rememberSaveable {mutableStateOf(false)}
    var confirmClear by rememberSaveable {mutableStateOf(false)}
    var selected by remember(prefs) {mutableStateOf(prefs.getStringSet("rideMessageApps",emptySet()).orEmpty().toSet())}
    var attempt by remember {mutableIntStateOf(0)}
    val result by key(attempt) {
        produceState<Result<List<FocusApp>>?>(null) {
            value=withContext(Dispatchers.IO) {runCatching {readFocusApps(context)}}
        }
    }
    val apps=result?.getOrNull().orEmpty()
    val duplicates=remember(apps) {apps.groupingBy {it.name}.eachCount().filterValues {it>1}.keys}
    val filtered=remember(apps,query,selectedOnly,selected) {filterFocusApps(apps,selected,selectedOnly,query)}
    val scroll=rememberLazyListState()
    val scope=rememberCoroutineScope()
    fun filter(text:String,onlyChosen:Boolean) {
        query=text.take(100)
        selectedOnly=onlyChosen
        scope.launch {scroll.scrollToItem(0)}
    }
    fun save(packages:Set<String>) {
        selected=packages
        prefs.edit().putStringSet("rideMessageApps",packages).apply()
        RideMessages.clear()
    }
    SettingsFrame("允许提示的应用",onClose,action={
        if(selected.isNotEmpty()) TextButton(onClick={focus.clearFocus();confirmClear=true}) {
            Text("清空",color=rc.warning)
        }
    }) {
        SettingsFilteredList(state=scroll,contentPadding=PaddingValues(bottom=24.dp),filters={
            OutlinedTextField(query,{filter(it,selectedOnly)},singleLine=true,placeholder={Text("搜索应用或包名",maxLines=1,overflow=TextOverflow.Ellipsis)},
                shape=RoadShape.control,modifier=Modifier.fillMaxWidth().padding(horizontal=18.dp,vertical=8.dp),
                leadingIcon={RoadSymbol(RoadIcon.Search,rc.muted,Modifier.size(20.dp))},
                trailingIcon=if(query.isEmpty()) null else ({IconButton(onClick={filter("",selectedOnly)}) {
                    RoadSymbol(RoadIcon.Close,rc.muted,Modifier.size(18.dp),"清除搜索")
                }}),
                keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),
                keyboardActions=KeyboardActions(onSearch={focus.clearFocus()}))
            RoadSectionTabs(listOf("全部","已选 ${selected.size}"),if(selectedOnly)1 else 0) {
                focus.clearFocus()
                filter(query,it==1)
            }
        }) {
            when {
                result==null -> item {LinearProgressIndicator(Modifier.fillMaxWidth())}
                result?.isFailure==true && !selectedOnly -> item {
                    FocusEmpty("无法读取应用列表","重试") {attempt++}
                }
                filtered.isEmpty() -> item {
                    when {
                        query.isNotBlank() -> FocusEmpty("没有找到匹配的应用","清除搜索") {filter("",selectedOnly);focus.clearFocus()}
                        selectedOnly -> FocusEmpty("尚未选择应用","查看全部应用") {filter("",false);focus.clearFocus()}
                        else -> FocusEmpty("系统未提供可选应用","重新读取") {attempt++}
                    }
                }
                else -> {
                    item {Label("勾选后自动保存，仅控制码表内的提示。",Modifier.padding(horizontal=18.dp,vertical=12.dp))}
                    items(filtered,key={it.packageName}) {app ->
                        FocusAppRow(app,app.packageName in selected,app.name in duplicates) {checked ->
                            save(if(checked) selected+app.packageName else selected-app.packageName)
                        }
                    }
                    item {Label("仅列出系统允许踏风看到的应用。已选但暂不可见的应用仍可移除。",Modifier.padding(start=18.dp,end=18.dp,top=12.dp))}
                }
            }
        }
    }
    if(confirmClear) AlertDialog(onDismissRequest={confirmClear=false},shape=RoadShape.sheet,
        title={Text("清空已选应用？")},
        text={Text("全部 ${selected.size} 个应用都会取消选择，码表将不再提示新消息。其他应用的系统通知设置保持不变。")},
        confirmButton={TextButton(onClick={save(emptySet());confirmClear=false}) {Text("全部清空",color=rc.warning)}},
        dismissButton={TextButton(onClick={confirmClear=false}) {Text("取消")}})
}

@Composable private fun FocusEmpty(message:String,action:String,click:()->Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal=18.dp,vertical=24.dp),horizontalAlignment=Alignment.CenterHorizontally) {
        Label(message)
        TextButton(onClick=click) {Text(action)}
    }
}

@Composable private fun FocusAppRow(app:FocusApp,checked:Boolean,duplicate:Boolean,change:(Boolean)->Unit) {
    val pm=LocalContext.current.packageManager
    // Loading only visible icons keeps the picker responsive on phones with many installed apps.
    val icon by produceState<ImageBitmap?>(null,app,pm) {
        if(app.name!=null) value=withContext(Dispatchers.IO) {
            runCatching {pm.getApplicationIcon(app.packageName).toBitmap(72,72).asImageBitmap()}.getOrNull()
        }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal=18.dp).clip(RoadShape.control).background(rc.surface)
        .toggleable(value=checked,role=Role.Checkbox,onValueChange=change)
        .heightIn(min=58.dp).padding(horizontal=14.dp,vertical=8.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        val image=icon
        if(image!=null) Image(image,null,Modifier.size(36.dp))
        else Box(Modifier.size(36.dp).clip(RoadShape.small).background(rc.bg),contentAlignment=Alignment.Center) {
            Text(app.name?.take(1) ?: "?",color=rc.muted)
        }
        Column(Modifier.weight(1f)) {
            Text(app.name ?: "暂不可见",color=rc.ink,fontSize=16.sp,fontWeight=FontWeight.Medium,maxLines=2,overflow=TextOverflow.Ellipsis)
            if(app.name==null || duplicate)Label(app.packageName)
        }
        Checkbox(checked=checked,onCheckedChange=null)
    }
}

private fun openFocusSettings(context:Context,intent:Intent):Boolean = try {
    context.startActivity(intent);true
} catch(_:ActivityNotFoundException) {
    if(intent.action==FocusSystemSettings)openFocusSettings(context,Intent(Settings.ACTION_SOUND_SETTINGS)) else false
} catch(_:SecurityException) {false}
