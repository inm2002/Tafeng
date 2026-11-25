package cn.roadmeter

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.SharedPreferences
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.Locale
import kotlin.math.roundToInt

private const val RIDE_VOICE_SAMPLE = "已骑行五公里，均速二十六公里每小时。"

private data class VoiceSample(val source:String,val id:String?=null)

private enum class VoiceLibraryPage(val title:String) {
    Choose("声音库"), Manage("声音管理"), System("系统声音"), Recordings("原录音"), Packs("语音包")
}

@Composable internal fun VoiceSettings(p:SharedPreferences) {
    val context=LocalContext.current
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val activity=checkNotNull(context.voiceSettingsActivity())
    val voice=remember(context.applicationContext) { RideVoice(context.applicationContext) }
    var interval by remember { mutableIntStateOf(readVoiceDistanceMeters(p)) }
    var customDistance by rememberSaveable { mutableStateOf(false) }
    var selection by remember(p) {mutableStateOf(RideVoiceSelection.active(p))}
    var preferences by remember(p) {mutableStateOf(voicePreferences(p))}
    var catalog by remember {mutableStateOf(VoiceCatalog())}
    var loading by remember {mutableStateOf(true)}
    var returningFromSystemSettings by rememberSaveable {mutableStateOf(false)}
    var playback by remember {mutableStateOf(VoicePlayback.Idle)}
    var sample by remember {mutableStateOf<VoiceSample?>(null)}
    var feedback by remember {mutableStateOf("")}
    var showVoices by rememberSaveable {mutableStateOf(false)}
    var showAdjustment by rememberSaveable {mutableStateOf(false)}
    var libraryOpen by rememberSaveable {mutableStateOf(false)}
    var libraryPage by rememberSaveable {mutableStateOf(VoiceLibraryPage.Choose)}
    val packs by remember(activity) {lazy {ViewModelProvider(activity)[VoicePackLibraryViewModel::class.java]}}
    val recordings by remember(activity) {lazy {ViewModelProvider(activity)[LegacyRecordingsModel::class.java]}}
    var showMigration by remember(p) {mutableStateOf(p.getString("voiceUpgradeNotice",null)=="recordings")}
    val selectedSystem=catalog.selected(preferences)
    val systemName=selectedSystem?.let {voiceDisplayName(it,catalog.voices)}
    val systemDetail=when {
        selectedSystem!=null -> "$systemName · ${selectedSystem.availability}"
        loading -> if(preferences.name==null) "自动选择中文声线" else "使用已选的系统声线"
        else -> "尚无可用的中文声线"
    }
    val current=VoiceSample(selection.first,selection.second)
    val playing=playback==VoicePlayback.Preparing || playback==VoicePlayback.Speaking
    val activeSample=sample.takeIf {playing}

    fun stopSample() {
        sample=null
        voice.stop()
        playback=VoicePlayback.Idle
        feedback=""
    }
    fun audition(target:VoiceSample) {
        val stopOnly=sample==target && (playback==VoicePlayback.Preparing || playback==VoicePlayback.Speaking)
        stopSample()
        if(stopOnly)return
        sample=target
        val status:(VoicePlayback)->Unit={if(sample==target) playback=it}
        val message:(String)->Unit={if(sample==target) feedback=it}
        when(target.source) {
            "pack" -> target.id?.let {voice.sayPack(it,feedback=message,onPlayback=status)}
            else -> {
                voice.loadCatalog {result -> catalog=result;loading=false}
                voice.saySystemPreview(RIDE_VOICE_SAMPLE,message,status)
            }
        }
    }
    fun openLibrary() {stopSample();libraryPage=VoiceLibraryPage.Choose;libraryOpen=true}
    fun openPage(next:VoiceLibraryPage) {stopSample();libraryPage=next}
    fun systemSettings() {
        stopSample();showVoices=false
        try {
            context.startActivity(Intent("com.android.settings.TTS_SETTINGS"))
            returningFromSystemSettings=true
        }
        catch(_:ActivityNotFoundException) {feedback="请在手机设置里搜索「文字转语音」。"}
        catch(_:SecurityException) {feedback="请在手机设置里打开「文字转语音」。"}
    }
    DisposableEffect(p,voice) {
        val listener=SharedPreferences.OnSharedPreferenceChangeListener {_,key ->
            when(key) {
                "voiceBackend","voicePackId","customVoiceId" -> {
                    val next=RideVoiceSelection.active(p)
                    if(next!=selection) {stopSample();selection=next}
                }
                "voiceEngine","voiceName","voiceRate","voicePitch" -> preferences=voicePreferences(p)
            }
        }
        p.registerOnSharedPreferenceChangeListener(listener)
        onDispose {p.unregisterOnSharedPreferenceChangeListener(listener)}
    }
    val needsCatalog=selection.first=="system" || showVoices || libraryOpen && libraryPage==VoiceLibraryPage.System
    DisposableEffect(lifecycle,voice,needsCatalog) {
        val observer=LifecycleEventObserver {_,event ->
            when(event) {
                Lifecycle.Event.ON_RESUME -> if(needsCatalog || returningFromSystemSettings) {
                    loading=true
                    val ready:(VoiceCatalog)->Unit={result -> catalog=result;loading=false}
                    if(returningFromSystemSettings) {
                        returningFromSystemSettings=false
                        voice.refreshCatalog(ready)
                    } else voice.loadCatalog(ready)
                }
                Lifecycle.Event.ON_STOP -> {stopSample();voice.releaseEngine();loading=true}
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {lifecycle.removeObserver(observer)}
    }
    DisposableEffect(voice) {onDispose {voice.close()}}

    Panel {
        Row(Modifier.fillMaxWidth().clip(RoadShape.control).clickable(role=Role.Button,onClick=::openLibrary)
            .heightIn(min=64.dp),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                Label("声音库")
                if(selection.first=="pack") SelectedVoicePackSummary(packs,selection.second)
                else VoiceSelectionSummary("系统声音",systemDetail)
            }
            Text("更换",color=rc.green,fontWeight=FontWeight.SemiBold,fontSize=15.sp)
            RoadSymbol(RoadIcon.ChevronRight,rc.green,Modifier.size(18.dp))
        }
        val isCurrent=activeSample==current
        OutlinedButton(onClick={audition(current)},modifier=Modifier.fillMaxWidth().heightIn(min=50.dp),
            shape=RoadShape.control) {
            if(isCurrent && playback==VoicePlayback.Preparing) CircularProgressIndicator(Modifier.size(18.dp),strokeWidth=2.dp)
            else RoadSymbol(if(isCurrent)RoadIcon.Stop else RoadIcon.Play,rc.green,Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(if(isCurrent) "停止试听" else "试听当前声音")
        }
        if(!libraryOpen && feedback.isNotBlank()) VoiceFeedback(feedback)
        if(!libraryOpen && selection.first=="system" && !loading && selectedSystem==null) {
            TextButton(onClick=::systemSettings) {Text("打开系统语音设置")}
        }
    }
    if(showMigration) {
        Panel {
            Label("骑行播报已切换为系统声音。原录音可以在声音库的「管理」中导出。")
            TextButton(onClick={p.edit().remove("voiceUpgradeNotice").apply();showMigration=false}) {Text("知道了")}
        }
    }
    val options=listOf(0,1000,5000,10000)
    fun setDistance(meters:Int) {
        p.edit().putInt("voiceDistanceMeters",meters).apply()
        interval=meters
    }
    Panel {
        Section("里程播报")
        Label("按距离播报均速，以及有记录的功率和心率。")
        Choices(listOf("关闭","1 公里","5 公里","10 公里"),options.indexOf(interval),{setDistance(options[it])})
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Label(if(interval==0) "已关闭里程播报" else voiceDistanceLabel(interval),Modifier.weight(1f))
            TextButton(onClick={customDistance=true},shape=RoadShape.control) {Text("自定义距离")}
        }
    }
    CadenceAlertSettings(p)
    if(customDistance) VoiceDistanceDialog(interval,onDismiss={customDistance=false},onSave={
        setDistance(it);customDistance=false
    })
    if(libraryOpen) {
        val close={stopSample();libraryOpen=false}
        val back:()->Unit={
            when(libraryPage) {
                VoiceLibraryPage.Choose -> close()
                VoiceLibraryPage.Manage -> openPage(VoiceLibraryPage.Choose)
                else -> openPage(VoiceLibraryPage.Manage)
            }
        }
        val importFile=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {uri ->
            if(uri!=null) {openPage(VoiceLibraryPage.Packs);packs.importPack(uri)}
        }
        val importPack={stopSample();importFile.launch(arrayOf("*/*"))}
        val system=VoiceSample("system")
        val quick=libraryPage==VoiceLibraryPage.Choose
        Dialog(onDismissRequest=back,properties=DialogProperties(usePlatformDefaultWidth=false,decorFitsSystemWindows=false)) {
            val packState by packs.state.collectAsState()
            ObserveDialogPerformance("voice_library")
            Column(Modifier.fillMaxSize().background(rc.bg).safeDrawingPadding().imePadding()) {
                SettingsFrame(libraryPage.title,back,action={
                    when(libraryPage) {
                        VoiceLibraryPage.Choose -> Row(verticalAlignment=Alignment.CenterVertically) {
                            TextButton(enabled=!packState.busy,onClick=importPack) {Text("导入语音包")}
                            TextButton(onClick={openPage(VoiceLibraryPage.Manage)}) {Text("管理")}
                        }
                        VoiceLibraryPage.Packs -> TextButton(enabled=!packState.busy,onClick=importPack) {Text("导入语音包")}
                        else -> Unit
                    }
                }) {
                    key(libraryPage) {
                        Page {
                            when(libraryPage) {
                                VoiceLibraryPage.Manage -> VoiceManagementCategories(
                                    systemDetail=systemDetail,recordings=recordings,
                                    packs=packState.packs.size,current=current.source,open=::openPage)
                                VoiceLibraryPage.Recordings -> LegacyRecordingsPage(recordings)
                                VoiceLibraryPage.System -> {
                                    Panel {
                                        SettingLink("系统声线",systemDetail,{stopSample();showVoices=true})
                                        HorizontalDivider(color=rc.line)
                                        SettingLink("语速与音高","语速 ${voiceNumber(preferences.rate)}× · 音高 ${voiceNumber(preferences.pitch)}×",
                                            {stopSample();showAdjustment=true})
                                        HorizontalDivider(color=rc.line)
                                        SettingLink("系统语音设置","管理手机的语音引擎和语言",::systemSettings)
                                    }
                                    OutlinedButton(onClick={audition(system)},shape=RoadShape.control,
                                        modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)) {
                                        Text(if(activeSample==system)"停止试听" else "试听系统声音")
                                    }
                                    if(feedback.isNotBlank())VoiceFeedback(feedback)
                                }
                                else -> Panel {
                                    if(quick)Section("里程播报声音")
                                    Column(if(quick) Modifier.fillMaxWidth().selectableGroup() else Modifier.fillMaxWidth(),
                                        verticalArrangement=Arrangement.spacedBy(6.dp)) {
                                        if(quick) {
                                            VoiceLibraryRow("系统声音",systemDetail,selection.first=="system",true,activeSample==system,
                                                onSelect={stopSample();RideVoiceSelection.useSystem(p)},onPreview={audition(system)},
                                                preparing=playback==VoicePlayback.Preparing)
                                            if(!loading && selectedSystem==null && (selection.first=="system" || sample==system)) {
                                                TextButton(onClick=::systemSettings) {Text("打开系统语音设置")}
                                            }
                                            if((sample==system || sample==null) && feedback.isNotBlank()) VoiceFeedback(feedback)
                                        }
                                        if(quick || libraryPage==VoiceLibraryPage.Packs) {
                                            if(!quick && packState.packs.isEmpty() && !packState.busy) {
                                                Section("还没有语音包")
                                                Label("点右上角「导入语音包」，选择电脑工作室导出的 .tfvoice 文件。")
                                            }
                                            VoicePackLibrary(packs,packState,selection.second.takeIf {selection.first=="pack"},::stopSample,
                                                onPreview={audition(VoiceSample("pack",it))},previewId=activeSample?.takeIf {it.source=="pack"}?.id,
                                                previewFeedback=feedback.takeIf {sample?.source=="pack"}.orEmpty(),
                                                preparing=playback==VoicePlayback.Preparing,managing=!quick)
                                        }

                                    }
                                }
                            }
                        }
                    }

                }
            }
        }
    }
    if(showVoices) VoiceChoiceDialog(catalog,preferences,loading,onDismiss={showVoices=false},
        onSystemSettings=::systemSettings,onSelect={choice ->
            stopSample()
            RideVoiceSelection.setSystemVoice(p,if(choice==null) null else catalog.engine,choice?.name)
            showVoices=false
        })
    if(showAdjustment) VoiceAdjustmentDialog(preferences,onDismiss={showAdjustment=false},onSave={changed ->
        val values=changed.bounded()
        stopSample()
        p.edit().putFloat("voiceRate",values.rate).putFloat("voicePitch",values.pitch).apply()
        showAdjustment=false
    })
}

private tailrec fun Context.voiceSettingsActivity():ComponentActivity?=when(this) {
    is ComponentActivity -> this
    is ContextWrapper -> if(baseContext===this) null else baseContext.voiceSettingsActivity()
    else -> null
}

@Composable private fun SelectedVoicePackSummary(model:VoicePackLibraryViewModel,id:String?) {
    val state by model.state.collectAsState()
    val pack=state.packs.firstOrNull {it.id==id}
    VoiceSelectionSummary(pack?.name ?: "语音包",pack?.let {"${voicePackLanguageName(it.locale)} · 离线语音包"} ?: "离线语音包")
}

@Composable private fun VoiceSelectionSummary(title:String,detail:String) {
    Text(title,color=rc.ink,fontWeight=FontWeight.SemiBold,fontSize=22.sp)
    Label(detail)
}

@Composable private fun VoiceManagementCategories(systemDetail:String,recordings:LegacyRecordingsModel,packs:Int,current:String,
    open:(VoiceLibraryPage)->Unit) {
    val originals by recordings.profiles.collectAsState()
    fun summary(source:String,detail:String)=if(current==source) "$detail · 使用中" else detail
    Column(Modifier.fillMaxWidth().clip(RoadShape.card).background(rc.surface)) {
        SettingLink("系统声音",summary("system",systemDetail),{open(VoiceLibraryPage.System)},RoadIcon.Speaker)
        HorizontalDivider(Modifier.padding(start=68.dp),color=rc.line)
        SettingLink("语音包",summary("pack",if(packs==0) "导入离线语音包" else "已导入 $packs 个语音包"),
            {open(VoiceLibraryPage.Packs)},RoadIcon.Layers)
        if(originals.isNotEmpty()) {
            HorizontalDivider(Modifier.padding(start=68.dp),color=rc.line)
            SettingLink("原录音","${originals.size} 段 · 可导出到电脑工作室",{open(VoiceLibraryPage.Recordings)},RoadIcon.Microphone)
        }
    }
}

@Composable internal fun VoiceManageRow(title:String,subtitle:String,active:Boolean,playing:Boolean,
    onOpen:()->Unit,onPreview:()->Unit,previewEnabled:Boolean=true,openEnabled:Boolean=true,menu:@Composable ()->Unit) {
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        Column(Modifier.weight(1f).clip(RoadShape.control).clickable(enabled=openEnabled,role=Role.Button,onClick=onOpen)
            .heightIn(min=64.dp).padding(start=4.dp,end=8.dp,top=8.dp,bottom=8.dp),
            verticalArrangement=Arrangement.Center) {
            Text(title,color=rc.ink,fontWeight=FontWeight.SemiBold,fontSize=16.sp)
            Label(if(active)"使用中 · $subtitle" else subtitle)
        }
        IconButton(onClick=onPreview,enabled=previewEnabled) {
            RoadSymbol(if(playing)RoadIcon.Stop else RoadIcon.Play,rc.green,
                contentDescription=if(playing)"停止试听 $title" else "试听 $title")
        }
        menu()
    }
}

@Composable internal fun VoiceFeedback(message:String) {
    Label(message,Modifier.semantics {liveRegion=LiveRegionMode.Polite}.padding(vertical=4.dp),color=rc.warning)
}

@Composable internal fun VoiceLibraryRow(title:String,subtitle:String,selected:Boolean,enabled:Boolean,
    previewing:Boolean,onSelect:()->Unit,onPreview:()->Unit,preparing:Boolean=false) {
    Row(Modifier.fillMaxWidth().clip(RoadShape.control)
        .background(if(selected) rc.green.copy(alpha=.08f) else Color.Transparent),
        verticalAlignment=Alignment.CenterVertically) {
        Row(Modifier.weight(1f).selectable(selected=selected,enabled=enabled,role=Role.RadioButton,onClick=onSelect)
            .heightIn(min=64.dp).padding(horizontal=8.dp,vertical=8.dp),
            horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically) {
            RadioButton(selected,onClick=null,enabled=enabled,modifier=Modifier.size(20.dp),
                colors=RadioButtonDefaults.colors(selectedColor=rc.green,unselectedColor=rc.muted))
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                Text(title,color=if(enabled)rc.ink else rc.muted,fontSize=16.sp,fontWeight=FontWeight.SemiBold)
                Label(if(!previewing) subtitle else if(preparing) "正在准备试听…" else "正在试听")
            }
        }
        IconButton(enabled=enabled,onClick=onPreview,modifier=Modifier.size(48.dp)) {
            RoadSymbol(if(previewing)RoadIcon.Stop else RoadIcon.Play,rc.green,
                contentDescription=if(previewing) "停止试听 $title" else "试听 $title")
        }
    }
}

@Composable private fun VoiceDistanceDialog(current:Int,onDismiss:()->Unit,onSave:(Int)->Unit) {
    var input by remember { mutableStateOf(if(current>0) formatVoiceDistanceKm(current) else "5") }
    val meters=parseVoiceDistanceKm(input)
    AlertDialog(onDismissRequest=onDismiss,shape=RoadShape.sheet,title={Text("播报距离")},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            Label("每达到设定距离，播报一次当前骑行数据。")
            OutlinedTextField(value=input,onValueChange={input=it.take(12)},label={Text("每隔")},
                suffix={Text("公里")},singleLine=true,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal),
                modifier=Modifier.fillMaxWidth(),shape=RoadShape.control,isError=input.isNotBlank() && meters==null,
                supportingText={Text("0.1–100 公里，最多 1 位小数")})
            if(meters!=null) Label("约每 ${formatVoiceDistanceKm(meters)} 公里播报；修改后从当前里程继续，不补播之前的数据。")
        }
    },confirmButton={TextButton(enabled=meters!=null,onClick={meters?.let(onSave)}) {Text("保存")}},
        dismissButton={TextButton(onClick=onDismiss) {Text("取消")}})
}

@Composable private fun VoiceChoiceDialog(catalog:VoiceCatalog,preferences:VoicePreferences,loading:Boolean,
    onDismiss:()->Unit,onSystemSettings:()->Unit,onSelect:(VoiceChoice?)->Unit) {
    val current=catalog.selected(preferences)
    val manual=current?.name==preferences.name && preferences.name!=null && preferences.engine==catalog.engine
    val listMaxHeight=minOf(420.dp,LocalConfiguration.current.screenHeightDp.dp*.6f)
    AlertDialog(onDismissRequest=onDismiss,title={Text("系统声线")},text={
        // One bounded viewport keeps long explanations and voices reachable on short, large-font windows.
        LazyColumn(Modifier.fillMaxWidth().heightIn(max=listMaxHeight).selectableGroup(),
            verticalArrangement=Arrangement.spacedBy(8.dp),contentPadding=PaddingValues(bottom=4.dp)) {
            item(key="header:engine") { Label(catalog.engineLabel) }
            if(loading) item(key="loading") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            item(key="automatic") {
                VoiceChoiceRow("自动选择","优先使用已安装的中文离线声音",!manual,true) { onSelect(null) }
            }
            items(catalog.voices,key={"voice:${it.name}"}) { choice ->
                VoiceChoiceRow(voiceDisplayName(choice,catalog.voices),choice.availability,
                    manual && current?.name==choice.name,choice.installed) { onSelect(choice) }
            }
            if(!loading && catalog.voices.isEmpty()) item(key="empty") {
                Label(catalog.error ?: "此引擎没有提供中文声线，可在系统语音设置中添加或更换引擎。",
                    Modifier.padding(vertical=14.dp))
            }
        }
    },confirmButton={TextButton(onClick=onDismiss) { Text("关闭") }},
        dismissButton={TextButton(onClick=onSystemSettings) { Text("系统语音设置") }})
}

@Composable private fun VoiceChoiceRow(title:String,subtitle:String,selected:Boolean,enabled:Boolean,onClick:()->Unit) {
    Row(Modifier.fillMaxWidth().clip(RoadShape.control).background(if(selected) rc.green.copy(alpha=.08f) else Color.Transparent)
        .selectable(selected=selected,enabled=enabled,role=Role.RadioButton,onClick=onClick)
        .heightIn(min=48.dp).padding(horizontal=10.dp,vertical=12.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)) {
            Text(title,color=if(enabled) rc.ink else rc.muted,fontSize=15.sp,fontWeight=FontWeight.Medium)
            Text(subtitle,color=rc.muted,fontSize=12.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
        }
        if(selected) RoadSymbol(RoadIcon.Check,rc.green,Modifier.size(20.dp))
    }
}

@Composable private fun VoiceAdjustmentDialog(preferences:VoicePreferences,onDismiss:()->Unit,onSave:(VoicePreferences)->Unit) {
    var rate by remember { mutableFloatStateOf(preferences.rate) }
    var pitch by remember { mutableFloatStateOf(preferences.pitch) }
    AlertDialog(onDismissRequest=onDismiss,title={Text("声音调整")},text={
        Column(Modifier.heightIn(max=320.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            VoiceSlider("语速",rate,.8f..1.2f,7,"舒缓","稍快") { rate=(it*20).roundToInt()/20f }
            VoiceSlider("音高",pitch,.85f..1.15f,5,"低沉","明亮") { pitch=(it*20).roundToInt()/20f }
            Label("1.00× 为原始声音。调整会用于试听和骑行播报。")
            TextButton(onClick={rate=1f;pitch=1f}) { Text("恢复标准") }
        }
    },confirmButton={TextButton(onClick={onSave(preferences.copy(rate=rate,pitch=pitch))}) { Text("保存") }},
        dismissButton={TextButton(onClick=onDismiss) { Text("取消") }})
}

@Composable private fun VoiceSlider(title:String,value:Float,range:ClosedFloatingPointRange<Float>,steps:Int,
    low:String,high:String,onChange:(Float)->Unit) {
    Column {
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
            Text(title,color=rc.ink,fontSize=15.sp,fontWeight=FontWeight.Medium)
            Text("${voiceNumber(value)}×",color=rc.green,fontSize=15.sp)
        }
        Slider(value,onValueChange=onChange,valueRange=range,steps=steps)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) { Label(low);Label(high) }
    }
}

private fun voiceNumber(value:Float)=String.format(Locale.ROOT,"%.2f",value)

@Composable internal fun VoiceNameDialog(initial:String,onDismiss:()->Unit,onSave:(String)->Unit,maxLength:Int=24) {
    var name by rememberSaveable(initial) {mutableStateOf(initial)}
    AlertDialog(onDismissRequest=onDismiss,shape=RoadShape.sheet,title={Text("重命名声音")},text={
        Column(Modifier.verticalScroll(rememberScrollState())) {
            OutlinedTextField(name,{name=it.take(maxLength)},singleLine=true,label={Text("声音名称")},
                shape=RoadShape.control,modifier=Modifier.fillMaxWidth(),supportingText={Text("1–$maxLength 个字")})
        }
    },confirmButton={TextButton(enabled=name.trim().length in 1..maxLength,onClick={onSave(name.trim())}) {Text("保存")}},
        dismissButton={TextButton(onClick=onDismiss) {Text("取消")}})
}


@Composable private fun CadenceAlertSettings(p: SharedPreferences) {
    var enabled by remember { mutableStateOf(p.getBoolean("cadenceAlertEnabled", false)) }
    var low by remember { mutableIntStateOf(p.getInt("cadenceAlertLow", 70)) }
    var high by remember { mutableIntStateOf(p.getInt("cadenceAlertHigh", 95)) }
    var editing by rememberSaveable { mutableStateOf(false) }
    Panel {
        Toggle("踏频提醒", "持续踩踏时，超出目标区间 5 秒后播报。暂停和滑行时静音。", enabled) {
            enabled = it
            p.edit().putBoolean("cadenceAlertEnabled", it).apply()
        }
        TextButton(onClick = { editing = true }) { Text("目标区间  $low–$high rpm") }
    }
    if (editing) {
        var lower by rememberSaveable { mutableStateOf(low.toString()) }
        var upper by rememberSaveable { mutableStateOf(high.toString()) }
        val a = lower.toIntOrNull()
        val b = upper.toIntOrNull()
        val valid = a != null && b != null && a in 1..299 && b in (a + 1)..300
        AlertDialog(onDismissRequest = { editing = false }, title = { Text("目标踏频") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                AlertNumberField("下限（rpm）", lower) { lower = it }
                AlertNumberField("上限（rpm）", upper) { upper = it }
                Label("范围 1–300 rpm，上限须高于下限。")
            }
        }, confirmButton = { TextButton(enabled = valid, onClick = {
            low = requireNotNull(a)
            high = requireNotNull(b)
            p.edit().putInt("cadenceAlertLow", low).putInt("cadenceAlertHigh", high).apply()
            editing = false
        }) { Text("保存") } }, dismissButton = { TextButton(onClick = { editing = false }) { Text("取消") } })
    }
}

@Composable private fun AlertNumberField(title: String, value: String, change: (String) -> Unit) {
    OutlinedTextField(value, { if (it.length <= 3 && it.all { c -> c in '0'..'9' }) change(it) },
        modifier = Modifier.fillMaxWidth(), label = { Text(title) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
}

@Composable internal fun PeripheralBatterySettings(p: SharedPreferences) {
    var limit by remember { mutableIntStateOf(p.getInt("peripheralBatteryLimit", 20)) }
    var editing by rememberSaveable { mutableStateOf(false) }
    Panel {
        Section("低电量提醒")
        Label("骑行中，功率计或心率设备达到设定电量时播报一次。")
        TextButton(onClick = { editing = true }) { Text(if (limit == 0) "已关闭 · 更改" else "提醒阈值  $limit%") }
    }
    if (editing) {
        var input by rememberSaveable { mutableStateOf(limit.toString()) }
        val value = input.toIntOrNull()
        AlertDialog(onDismissRequest = { editing = false }, title = { Text("设备低电量提醒") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AlertNumberField("电量阈值（%）", input) { input = it }
                Label("输入 1–99，或输入 0 关闭提醒。")
            }
        }, confirmButton = { TextButton(enabled = value != null && value in 0..99, onClick = {
            limit = requireNotNull(value)
            p.edit().putInt("peripheralBatteryLimit", limit).apply()
            editing = false
        }) { Text("保存") } }, dismissButton = { TextButton(onClick = { editing = false }) { Text("取消") } })
    }
}
