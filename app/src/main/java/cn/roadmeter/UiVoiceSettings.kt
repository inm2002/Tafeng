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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.Locale
import kotlin.math.roundToInt

private const val RIDE_VOICE_SAMPLE = "已骑行五公里，平均时速二十六公里。"

private data class VoiceSample(val source:String,val id:String?=null)

@Composable internal fun VoiceSettings(p:SharedPreferences,libraryOnlyBack:(()->Unit)?=null) {
    val context=LocalContext.current
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val activity=checkNotNull(context.voiceSettingsActivity())
    val voice=remember(context.applicationContext) { RideVoice(context.applicationContext) }
    var selection by remember(p) {mutableStateOf(RideVoiceSelection.active(p))}
    var preferences by remember(p) {mutableStateOf(voicePreferences(p))}
    var catalog by remember {mutableStateOf(VoiceCatalog())}
    var loading by remember {mutableStateOf(true)}
    var returningFromSystemSettings by rememberSaveable {mutableStateOf(false)}
    var playback by remember {mutableStateOf(VoicePlayback.Idle)}
    var sample by remember {mutableStateOf<VoiceSample?>(null)}
    var feedback by remember {mutableStateOf("")}
    var examplesOpen by rememberSaveable {mutableStateOf(false)}
    var showVoices by rememberSaveable {mutableStateOf(false)}
    var showAdjustment by rememberSaveable {mutableStateOf(false)}
    var libraryOpen by rememberSaveable {mutableStateOf(false)}
    val packs by remember(activity) {lazy {ViewModelProvider(activity)[VoicePackLibraryViewModel::class.java]}}
    val recordings by remember(activity) {lazy {ViewModelProvider(activity)[LegacyRecordingsModel::class.java]}}
    val selectedSystem=catalog.selected(preferences)
    val systemName=selectedSystem?.let {voiceDisplayName(it,catalog.voices)}
    val canChooseSystem=!loading && catalog.voices.any { it.installed }
    val canPlaySystem=!loading && selectedSystem!=null
    val systemDetail=when {
        loading -> "正在检查中文声线…"
        selectedSystem!=null -> "$systemName · ${selectedSystem.availability}"
        canChooseSystem -> "选择联网声线后即可试听"
        else -> "尚无可用的中文声线"
    }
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
    fun openLibrary() {stopSample();libraryOpen=true}
    fun openExamples() {stopSample();examplesOpen=true}
    fun launchSystemSettings():String? {
        stopSample();showVoices=false
        return try {
            context.startActivity(Intent("com.android.settings.TTS_SETTINGS"))
            returningFromSystemSettings=true
            null
        }
        catch(_:ActivityNotFoundException) {"请在手机设置里搜索「文字转语音」。"}
        catch(_:SecurityException) {"请在手机设置里打开「文字转语音」。"}
    }
    fun systemSettings() {feedback=launchSystemSettings().orEmpty()}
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
    val needsCatalog=libraryOnlyBack!=null || examplesOpen || selection.first=="system" || showVoices || libraryOpen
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

    if(libraryOnlyBack==null) {
        var segmentVoice by remember {mutableStateOf(p.getBoolean("segmentVoiceEnabled",true))}
        var rideEvents by remember(p) {mutableStateOf(p.getBoolean(RideVoiceEvent.Start.setting,true))}
        var disconnections by remember(p) {mutableStateOf(p.getBoolean(RideVoiceEvent.PowerDisconnected.setting,true))}
        var showMigration by remember(p) {mutableStateOf(p.getString("voiceUpgradeNotice",null)=="recordings")}
        val current=VoiceSample(selection.first,selection.second)
        val guidance=remember(context.applicationContext) { Engine.get(context.applicationContext).course }
        val navigationVoice by guidance.spoken.collectAsState()
        val guidanceFeedback by guidance.voiceStatus.collectAsState()
        val packState=if(selection.first=="pack") packs.state.collectAsState().value else null
        val pack=packState?.packs?.firstOrNull { it.id==selection.second }
        val previewing=activeSample==current
        val canPreview=if(packState!=null)pack!=null && !packState.busy else canPlaySystem
        Panel {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f).clip(RoadShape.control)
                    .clickable(role=Role.Button,onClickLabel="打开声音库",onClick=::openLibrary)
                    .heightIn(min=52.dp),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text(if(packState!=null)pack?.name ?: "语音包" else "系统声音",
                            Modifier.weight(1f,fill=false),color=rc.ink,fontWeight=FontWeight.SemiBold,
                            fontSize=17.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                        Spacer(Modifier.width(6.dp))
                        Text("声音库",color=rc.green,fontSize=13.sp)
                        RoadSymbol(RoadIcon.ChevronRight,rc.green,Modifier.size(16.dp))
                    }
                    Label(when {
                        previewing -> if(playback==VoicePlayback.Preparing) "正在准备试听…" else "正在试听"
                        packState==null -> systemDetail
                        pack!=null -> "${voicePackLanguageName(pack.locale)} · 离线语音包"
                        packState.busy -> "正在读取语音包…"
                        else -> "请在声音库检查所选语音包"
                    })
                }
                if(canPreview || previewing) {
                    FilledTonalButton(onClick={audition(current)},shape=RoadShape.control,
                        modifier=Modifier.heightIn(min=48.dp),contentPadding=PaddingValues(horizontal=12.dp)) {
                        RoadSymbol(if(previewing)RoadIcon.Stop else RoadIcon.Play,rc.green,Modifier.size(18.dp))
                        Spacer(Modifier.width(5.dp))
                        Text(if(previewing) "停止" else "试听",color=rc.green)
                    }
                }
            }
            if(!libraryOpen && feedback.isNotBlank()) VoiceFeedback(feedback)
            if(selection.first=="system" && !loading) {
                HorizontalDivider(color=rc.line)
                if(canPlaySystem) {
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val choose={stopSample();showVoices=true}
                        val adjust={stopSample();showAdjustment=true}
                        if(maxWidth>=244.dp*LocalDensity.current.fontScale) {
                            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                                VoiceOption("系统声线",Modifier.weight(1f),choose)
                                VerticalDivider(Modifier.height(22.dp),color=rc.line)
                                VoiceOption("语速与音高",Modifier.weight(1f),adjust)
                            }
                        } else Column {
                            VoiceOption("系统声线",open=choose)
                            VoiceOption("语速与音高",open=adjust)
                        }
                    }
                } else if(canChooseSystem) VoiceOption("选择系统声线") {stopSample();showVoices=true}
                else VoiceOption("系统语音设置",open=::systemSettings)
            }
        }
        MilestoneSettings(p,::stopSample)
        Panel {
            VoiceOption("播报清单与试听",open=::openExamples)
            HorizontalDivider(color=rc.line)
            Toggle("导航播报","跟随路书时播报转弯、偏航和到达",navigationVoice,guidance::setSpoken)
            if(navigationVoice && guidanceFeedback.isNotBlank()) Label(guidanceFeedback)
            HorizontalDivider(color=rc.line)
            Toggle("赛段语音","自动匹配赛段时播报开始和完成",segmentVoice) {
                segmentVoice=it;p.edit().putBoolean("segmentVoiceEnabled",it).apply()
            }
            HorizontalDivider(color=rc.line)
            Toggle("骑行状态","开始、暂停、继续、结束和计圈时播报",rideEvents) {
                rideEvents=it;p.edit().putBoolean(RideVoiceEvent.Start.setting,it).apply()
            }
            HorizontalDivider(color=rc.line)
            Toggle("设备断开","骑行中功率计或心率设备意外断开时提醒",disconnections) {
                disconnections=it;p.edit().putBoolean(RideVoiceEvent.PowerDisconnected.setting,it).apply()
            }
        }
        CadenceAlertSettings(p,::stopSample)
        if(showMigration) {
            Panel {
                Label("骑行播报已切换为系统声音。原录音可在声音库底部导出。")
                TextButton(onClick={p.edit().remove("voiceUpgradeNotice").apply();showMigration=false}) {Text("知道了")}
            }
        }
    }
    if(libraryOnlyBack!=null || libraryOpen) {
        val close:()->Unit={
            stopSample()
            if(libraryOnlyBack!=null)libraryOnlyBack() else libraryOpen=false
        }
        val importFile=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {uri ->
            if(uri!=null) packs.importPack(uri)
        }
        val importPack={stopSample();importFile.launch(arrayOf("*/*"))}
        val system=VoiceSample("system")
        val library:@Composable ()->Unit={
            val packState by packs.state.collectAsState()
            val originals by recordings.profiles.collectAsState()
            SettingsFrame("声音库",close,action={
                TextButton(enabled=!packState.busy,onClick=importPack) {Text("导入语音包")}
            }) {
                Page {
                    Panel {
                        VoiceLibraryRow("系统声音",systemDetail,selection.first=="system",!packState.busy && canPlaySystem,activeSample==system,
                            onSelect={stopSample();RideVoiceSelection.useSystem(p)},onPreview={audition(system)},
                            preparing=playback==VoicePlayback.Preparing,showPreview=canPlaySystem) {
                            if(canPlaySystem)LibraryItemMenu("系统声音的更多选项") { dismiss ->
                                DropdownMenuItem(text={Text("选择系统声线")},onClick={dismiss();stopSample();showVoices=true})
                                DropdownMenuItem(text={Text("语速与音高")},onClick={dismiss();stopSample();showAdjustment=true})
                                DropdownMenuItem(text={Text("系统语音设置")},onClick={dismiss();systemSettings()})
                            }
                        }
                        if(!loading && !canPlaySystem) {
                            if(canChooseSystem)VoiceOption("选择系统声线") {stopSample();showVoices=true}
                            else VoiceOption("系统语音设置",open=::systemSettings)
                        }
                        if((sample==system || sample==null) && feedback.isNotBlank()) VoiceFeedback(feedback)
                    }
                    Panel {
                        Section("已安装语音包")
                        if(packState.packs.isEmpty() && !packState.busy && packState.error==null)
                            Label("点右上角「导入语音包」，选择 .tfvoice 文件。")
                        VoicePackLibrary(packs,packState,selection.second.takeIf {selection.first=="pack"},::stopSample,
                            onPreview={audition(VoiceSample("pack",it))},previewId=activeSample?.takeIf {it.source=="pack"}?.id,
                            previewFeedback=feedback.takeIf {sample?.source=="pack"}.orEmpty(),
                            preparing=playback==VoicePlayback.Preparing)
                    }
                    VoiceOption("播报清单与试听",open=::openExamples)
                    if(originals.isNotEmpty()) LegacyRecordingsPage(recordings)
                }
            }
        }
        if(libraryOnlyBack!=null) {
            library()
        } else ActivityFullscreenLayer(activity,onDismiss=close,screenName="voice_library",immersive=false) {
            Box(Modifier.fillMaxSize().background(rc.bg).safeDrawingPadding().imePadding()) {library()}
        }
    }
    // Place the checklist above its caller, including the library opened from the voice settings.
    if(examplesOpen) {
        val packState by packs.state.collectAsState()
        VoiceExamples(p,selection,voice,catalog,loading,packState.packs,::launchSystemSettings) {
            stopSample();examplesOpen=false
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

@Composable private fun VoiceOption(title:String,modifier:Modifier=Modifier,open:()->Unit) {
    Row(modifier.fillMaxWidth().clip(RoadShape.control).clickable(role=Role.Button,onClick=open)
        .heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        Text(title,Modifier.weight(1f),color=rc.ink,fontSize=16.sp,fontWeight=FontWeight.Medium)
        RoadSymbol(RoadIcon.ChevronRight,rc.muted,Modifier.size(18.dp))
    }
}

@Composable internal fun VoiceFeedback(message:String) {
    Label(message,Modifier.semantics {liveRegion=LiveRegionMode.Polite}.padding(vertical=4.dp),color=rc.warning)
}

@Composable internal fun VoiceLibraryRow(title:String,subtitle:String,selected:Boolean,enabled:Boolean,
    previewing:Boolean,onSelect:()->Unit,onPreview:()->Unit,preparing:Boolean=false,showPreview:Boolean=true,menu:@Composable ()->Unit) {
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
        if(showPreview || previewing) IconButton(enabled=enabled || previewing,onClick=onPreview,modifier=Modifier.size(48.dp)) {
            RoadSymbol(if(previewing)RoadIcon.Stop else RoadIcon.Play,if(enabled)rc.green else rc.muted,
                contentDescription=if(previewing) "停止试听 $title" else "试听 $title")
        }
        menu()
    }
}

@Composable private fun MilestoneSettings(p:SharedPreferences,stopSample:()->Unit) {
    var interval by remember(p) { mutableIntStateOf(readVoiceDistanceMeters(p)) }
    var customDistance by rememberSaveable { mutableStateOf(false) }
    var cadence by remember(p) {mutableStateOf(p.getBoolean(MILESTONE_CADENCE,false))}
    var duration by remember(p) {mutableStateOf(p.getBoolean(MILESTONE_DURATION,false))}
    val options=listOf(0,1000,5000,10000)
    val labels=listOf("关闭","1 公里","5 公里","10 公里")
    fun setDistance(meters:Int) {
        p.edit().putInt(VOICE_DISTANCE_KEY,meters).apply()
        interval=meters
    }
    Panel {
        Row(verticalAlignment=Alignment.CenterVertically) {
            Text("里程播报",Modifier.weight(1f),color=rc.ink,fontSize=17.sp,fontWeight=FontWeight.SemiBold)
            TextButton(onClick={stopSample();customDistance=true},shape=RoadShape.control) {
                Text(if(interval in options) "自定义距离" else voiceDistanceLabel(interval))
                RoadSymbol(RoadIcon.ChevronRight,rc.green,Modifier.size(16.dp))
            }
        }
        Label("播报平均时速，以及有记录的功率和心率。")
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val columns=if(maxWidth>=250.dp*LocalDensity.current.fontScale) 4 else 2
            Column {
                labels.chunked(columns).forEachIndexed { i,row ->
                    val start=i*columns
                    Choices(row,options.indexOf(interval)-start,{setDistance(options[start+it])})
                }
            }
        }
        if(interval>0) {
            HorizontalDivider(color=rc.line)
            Toggle("附报踏频","",cadence) {
                cadence=it;p.edit().putBoolean(MILESTONE_CADENCE,it).apply()
            }
            HorizontalDivider(color=rc.line)
            Toggle("附报骑行时长","",duration) {
                duration=it;p.edit().putBoolean(MILESTONE_DURATION,it).apply()
            }
        }
    }
    if(customDistance) VoiceDistanceDialog(interval,onDismiss={customDistance=false},onSave={
        setDistance(it);customDistance=false
    })
}

@Composable private fun VoiceDistanceDialog(current:Int,onDismiss:()->Unit,onSave:(Int)->Unit) {
    var input by rememberSaveable(current) { mutableStateOf(if(current>0) formatVoiceDistanceKm(current) else "5") }
    val meters=parseVoiceDistanceKm(input)
    AlertDialog(onDismissRequest=onDismiss,shape=RoadShape.sheet,title={Text("播报距离")},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(value=input,onValueChange={input=it.take(12)},label={Text("每隔")},
                suffix={Text("公里")},singleLine=true,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal),
                modifier=Modifier.fillMaxWidth(),shape=RoadShape.control,isError=input.isNotBlank() && meters==null,
                supportingText={Text("0.1–100 公里，最多 1 位小数")})
        }
    },confirmButton={TextButton(enabled=meters!=null,onClick={meters?.let(onSave)}) {Text("保存")}},
        dismissButton={TextButton(onClick=onDismiss) {Text("取消")}})
}

@Composable private fun VoiceChoiceDialog(catalog:VoiceCatalog,preferences:VoicePreferences,loading:Boolean,
    onDismiss:()->Unit,onSystemSettings:()->Unit,onSelect:(VoiceChoice?)->Unit) {
    val current=catalog.selected(preferences)
    val manual=current?.name==preferences.name && preferences.name!=null && preferences.engine==catalog.engine
    val listMaxHeight=minOf(420.dp,LocalConfiguration.current.screenHeightDp.dp*.6f)
    AlertDialog(onDismissRequest=onDismiss,shape=RoadShape.sheet,title={Text("系统声线")},text={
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
        dismissButton={if(!loading) TextButton(onClick=onSystemSettings) { Text("系统语音设置") }})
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
    var rate by rememberSaveable { mutableFloatStateOf(preferences.rate) }
    var pitch by rememberSaveable { mutableFloatStateOf(preferences.pitch) }
    AlertDialog(onDismissRequest=onDismiss,shape=RoadShape.sheet,title={Text("语速与音高")},text={
        Column(Modifier.heightIn(max=320.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            VoiceSlider("语速",rate,.8f..1.2f,7,"舒缓","稍快") { rate=(it*20).roundToInt()/20f }
            VoiceSlider("音高",pitch,.85f..1.15f,5,"低沉","明亮") { pitch=(it*20).roundToInt()/20f }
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


@Composable private fun CadenceAlertSettings(p: SharedPreferences,stopSample:()->Unit) {
    var enabled by remember { mutableStateOf(p.getBoolean("cadenceAlertEnabled", false)) }
    var low by remember { mutableIntStateOf(p.getInt("cadenceAlertLow", 70)) }
    var high by remember { mutableIntStateOf(p.getInt("cadenceAlertHigh", 95)) }
    var editing by rememberSaveable { mutableStateOf(false) }
    Panel {
        Toggle("踏频提醒", "持续踩踏时，超出目标区间 5 秒后播报。暂停和滑行时静音。", enabled) {
            enabled = it
            p.edit().putBoolean("cadenceAlertEnabled", it).apply()
        }
        HorizontalDivider(color=rc.line)
        VoiceOption("目标区间  $low–$high rpm") {stopSample();editing=true}
    }
    if (editing) {
        var lower by rememberSaveable { mutableStateOf(low.toString()) }
        var upper by rememberSaveable { mutableStateOf(high.toString()) }
        val a = lower.toIntOrNull()
        val b = upper.toIntOrNull()
        val valid = a != null && b != null && a in 1..299 && b in (a + 1)..300
        AlertDialog(onDismissRequest = { editing = false },shape=RoadShape.sheet,title = { Text("目标踏频") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
        modifier = Modifier.fillMaxWidth(), label = { Text(title) }, singleLine = true, shape=RoadShape.control,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
}
