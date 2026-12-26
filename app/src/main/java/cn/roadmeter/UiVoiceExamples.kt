package cn.roadmeter

import android.content.SharedPreferences
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import java.util.Locale

internal data class SpokenExample(val group:String,val title:String,val text:String,val milestoneOption:String?=null) {
    val navigation get()=group=="路书导航" || group=="个人赛段"
    val needsSystem get()=navigation && !VoicePackComposer.supportsNavigationText(text)
}

internal val spokenExamples=buildList {
    fun group(name:String,vararg rows:Pair<String,String>) {
        rows.forEach { (title,text)->add(SpokenExample(name,title,text)) }
    }
    group("路书导航","从路线外接入" to "已进入路线。","路口直行" to "前方50米，直行。",
        "提前右转" to "前方100米，右转。","临近右转" to "右转。","提前左转" to "前方50米，左转。",
        "临近左转" to "左转。","沿路左弯" to "前方50米，沿路向左转弯。","沿路右弯" to "沿路向右转弯。",
        "向左急转" to "向左急转。","向右急转" to "前方50米，向右急转。",
        "掉头" to "前方100米，掉头。","岔路靠左" to "岔路口靠左。","岔路靠右" to "岔路口靠右。",
        "进入环岛" to "进入环岛。","环岛出口编号" to "前方50米，进入环岛，从第3个出口驶出。","驶出环岛" to "驶出环岛。",
        "带路名的转向" to "前方80米，右转进入滨河路。","途经地标" to "前方，桥头公园。","首次偏航" to "已偏离路线。","持续偏航" to "请返回原路线。",
        "回到路线" to "已回到原路线。","抵达终点" to "已到达终点。")
    group("个人赛段","匹配并开始计时" to SegmentEvent.START.phrase,"完成赛段" to SegmentEvent.FINISH.phrase,
        "计时中断" to SegmentEvent.INTERRUPTED.phrase)
    group("里程播报","里程播报示例" to "已骑行5公里，平均时速25公里，功率150瓦，心率每分钟140次。","骑行距离" to "已骑行5公里。","平均时速" to "平均时速25公里。","功率" to "功率150瓦。","心率" to "心率每分钟140次。")
    add(SpokenExample("里程播报","踏频读数","踏频每分钟80转。",MILESTONE_CADENCE))
    add(SpokenExample("里程播报","骑行时长","骑行时间十分钟。",MILESTONE_DURATION))
    group("踏频提醒","低于目标" to RideAlert.CadenceLow.phrase,"高于目标" to RideAlert.CadenceHigh.phrase)
    group("设备电量","功率计低电量" to RideAlert.PowerBattery.phrase,"心率设备低电量" to RideAlert.HeartBattery.phrase)
    group("骑行状态","开始骑行" to RideVoiceEvent.Start.phrase,"暂停骑行" to RideVoiceEvent.Pause.phrase,
        "继续骑行" to RideVoiceEvent.Resume.phrase,"结束骑行" to RideVoiceEvent.Finish.phrase,"计圈" to RideVoiceEvent.Lap.phrase)
    group("设备断开","功率计断开" to RideVoiceEvent.PowerDisconnected.phrase,"心率设备断开" to RideVoiceEvent.HeartDisconnected.phrase)
}

internal enum class SampleSource(val label:String,val enabled:Boolean) {
    PACK("语音包",true), DIRECTION_ONLY("仅播方向",true), SYSTEM("系统朗读",true), NETWORK("系统联网",true), FALLBACK("系统补播",true),
    ABSENT("待补录",false), NO_SYSTEM("需中文声线",false), UNREADABLE("无法读取",false), LOADING("检测中",false)
}

internal fun SpokenExample.needsRecording(source: SampleSource?) =
    !needsSystem && (source == SampleSource.FALLBACK || source == SampleSource.ABSENT)

@Composable internal fun VoiceExamples(p:SharedPreferences,selected:Pair<String,String?>,voice:RideVoice,
    catalog:VoiceCatalog,loading:Boolean,packs:List<VoicePackInfo>,systemSettings:()->String?,close:()->Unit) {
    val ctx=LocalContext.current
    val store=remember(ctx){VoicePackStore(ctx.applicationContext)}
    val navigationEnabled by remember(ctx.applicationContext) {Engine.get(ctx.applicationContext).course.spoken}.collectAsState()
    var packId by rememberSaveable(selected.first,selected.second) {mutableStateOf(selected.second.takeIf {selected.first=="pack"})}
    var menu by remember {mutableStateOf(false)}
    var gapsOnly by rememberSaveable {mutableStateOf(false)}
    var group by rememberSaveable {mutableStateOf("全部")}
    val categories=rememberLazyListState()
    var active by remember {mutableStateOf<SpokenExample?>(null)}
    var feedback by remember {mutableStateOf("")}
    var feedbackFor by remember {mutableStateOf<SpokenExample?>(null)}
    var token by remember {mutableLongStateOf(0L)}
    fun stop() {token++;active=null;feedbackFor=null;feedback="";voice.stop()}
    val life=LocalLifecycleOwner.current.lifecycle
    DisposableEffect(life,voice) {
        val observer=LifecycleEventObserver {_,event -> if(event==Lifecycle.Event.ON_STOP)stop()}
        life.addObserver(observer)
        onDispose {life.removeObserver(observer);stop()}
    }
    val pack=packs.firstOrNull {it.id==packId}
    var manifest by remember(packId,pack?.revision){mutableStateOf<VoicePackManifest?>(null)}
    var reading by remember(packId,pack?.revision){mutableStateOf(packId!=null)}
    LaunchedEffect(packId,pack?.revision) {
        val id=packId ?: return@LaunchedEffect
        try {manifest=store.installedManifest(id)} catch(e:CancellationException){throw e}
        catch(_:Exception){feedback="无法读取语音包，请从文件重新导入。"}
        finally {reading=false}
    }
    val selectedVoice=catalog.selected(voicePreferences(p))
    val sources=remember(packId,manifest,reading,loading,catalog,selectedVoice) {
        spokenExamples.associateWith {ex ->
            val local=manifest
            val lang=local?.locale?.let {Locale.forLanguageTag(it).language}
            val translated=lang!=null && lang in catalog.localLanguages && VoicePackComposer.systemText(ex.text,local.locale)!=null
            val systemReady=translated || if(ex.navigation) "zh" in catalog.localLanguages else selectedVoice!=null
            when {
                ex.needsSystem -> when {
                    loading -> SampleSource.LOADING
                    systemReady -> SampleSource.SYSTEM
                    reading -> SampleSource.LOADING
                    local!=null && VoicePackComposer.namedTurnWithoutRoad(ex.text)?.let {VoicePackComposer.plan(it,local)} != null ->
                        SampleSource.DIRECTION_ONLY
                    else -> SampleSource.NO_SYSTEM
                }
                reading -> SampleSource.LOADING
                packId!=null && local==null -> SampleSource.UNREADABLE
                local!=null && VoicePackComposer.plan(ex.text,local)!=null -> SampleSource.PACK
                loading -> SampleSource.LOADING
                packId!=null -> if(systemReady) SampleSource.FALLBACK else SampleSource.ABSENT
                !systemReady -> SampleSource.NO_SYSTEM
                !ex.navigation && selectedVoice?.networkRequired==true -> SampleSource.NETWORK
                else -> SampleSource.SYSTEM
            }
        }
    }
    val groups=remember {listOf("全部")+spokenExamples.map {it.group}.distinct()}
    LaunchedEffect(group) {
        val index=groups.indexOf(group)
        if(index>=0 && categories.layoutInfo.visibleItemsInfo.none {it.index==index}) categories.scrollToItem(index)
    }
    val ready=sources.values.none {it==SampleSource.LOADING}
    val covered=sources.values.count {it==SampleSource.PACK}
    val playable=sources.values.count {it.enabled}
    val recordable = spokenExamples.count { !it.needsSystem }
    val missing = sources.count { (ex, source) -> ex.needsRecording(source) }
    val filterGaps=manifest!=null && gapsOnly
    val filtered=spokenExamples.filter { (group=="全部" || group==it.group) &&
        (!filterGaps || it.needsRecording(sources[it])) }
    fun audition(ex:SpokenExample) {
        val cancel=active==ex
        stop()
        if(cancel)return
        val request=token
        active=ex;feedbackFor=ex
        voice.auditionFeature(packId,ex.text,ex.navigation,{if(token==request)feedback=it}) {state ->
            if(token==request && state!=VoicePlayback.Preparing && state!=VoicePlayback.Speaking) active=null
        }
    }
    val activity=checkNotNull(LocalActivity.current)
    ActivityFullscreenLayer(activity,onDismiss=close,screenName="voice_examples",immersive=false) {
        Column(Modifier.fillMaxSize().background(rc.bg).safeDrawingPadding()) {
            SettingsFrame("播报清单",close,action={
                if(manifest!=null) FilterChip(selected=gapsOnly,onClick={stop();gapsOnly=!gapsOnly},
                    label={Text("待补录 · $missing")})
            }) {
                key(group,gapsOnly,packId) { SettingsFilteredList(contentPadding=PaddingValues(bottom=16.dp),filters={
                    Box(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=8.dp)) {
                        val canSwitch=packs.isNotEmpty() || packId!=null
                        Row(Modifier.fillMaxWidth().then(if(canSwitch)Modifier.clickable(role=Role.Button,
                            onClickLabel="切换试听声音"){stop();menu=true} else Modifier).heightIn(min=52.dp),
                            verticalAlignment=Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Label(if(packId==selected.second.takeIf { selected.first=="pack" }) "试听 · 当前骑行声音" else "临时试听 · 仅本页生效")
                                Text(pack?.name ?: if(packId==null) "系统声音" else "语音包",color=rc.ink,fontSize=17.sp,
                                    fontWeight=FontWeight.SemiBold,maxLines=1,overflow=TextOverflow.Ellipsis)
                            }
                            if(canSwitch) RoadSymbol(RoadIcon.ChevronDown,rc.green)
                        }
                        DropdownMenu(menu,{menu=false}) {
                            (listOf(null to "系统声音")+packs.map {it.id to it.name}).forEach { (id,name)->
                                DropdownMenuItem(text={Text(name)},trailingIcon={
                                    if(id==packId) RoadSymbol(RoadIcon.Check,rc.green,Modifier.size(18.dp))
                                },onClick={stop();packId=id;gapsOnly=false;menu=false})
                            }
                        }
                    }
                    val coverage=when {
                        reading || (packId==null && !ready) -> "正在检查声音…"
                        packId==null && playable==0 -> "尚无可用的中文声线"
                        packId==null -> "系统可播 $playable / ${spokenExamples.size} 项"
                        manifest==null -> "无法读取语音包"
                        else -> "语音包固定提示 $covered / $recordable 项"
                    }
                    val localChinese="zh" in catalog.localLanguages
                    Row(Modifier.fillMaxWidth().padding(start=16.dp,end=12.dp),verticalAlignment=Alignment.CenterVertically) {
                        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)) {
                            Text(coverage,color=rc.ink,fontSize=13.sp)
                            Text(when {
                                loading -> "正在检测系统语音…"
                                packId==null && playable==0 -> "请在系统设置中添加中文语音，或导入语音包"
                                localChinese -> "路名和地标由系统中文声线朗读"
                                sources.containsValue(SampleSource.DIRECTION_ONLY) -> "语音包可播方向，朗读地名需本机中文声线"
                                else -> "朗读地名需要本机中文声线"
                            },color=rc.muted,fontSize=13.sp)
                        }
                        if(!loading && (!localChinese || sources.containsValue(SampleSource.NO_SYSTEM)))
                            TextButton(onClick={stop();feedback=systemSettings().orEmpty()}) {Text("系统语音设置")}
                    }
                    if(feedback.isNotBlank() && feedbackFor==null) Box(Modifier.padding(horizontal=16.dp)) {
                        VoiceFeedback(feedback)
                    }
                    LazyRow(Modifier.fillMaxWidth(),state=categories,contentPadding=PaddingValues(horizontal=16.dp),
                        horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        items(groups,key={it}) {name ->
                            FilterChip(selected=group==name,onClick={stop();group=name},label={Text(name)})
                        }
                    }
                }) {
                        if(filtered.isEmpty()) item {
                            Column(Modifier.fillMaxWidth().padding(16.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                                Label(if (ready) "此分类没有待补录的示例。" else "正在读取声音…")
                                TextButton(onClick={stop();group="全部";gapsOnly=false}) {Text("清除筛选")}
                            }
                        }
                        filtered.map {it.group}.distinct().forEach {g ->
                            item(key="header-$g") {
                                val detail=when(g) {
                                    "路书导航" -> if(navigationEnabled) "跟随路书时播报" else "导航播报已关闭"
                                    "个人赛段" -> if(p.getBoolean("segmentVoiceEnabled",true)) "自动匹配时播报" else "赛段语音已关闭"
                                    "里程播报" -> if(readVoiceDistanceMeters(p)>0) voiceDistanceLabel(readVoiceDistanceMeters(p))+"播报一次" else "里程播报已关闭"
                                    "踏频提醒" -> if(p.getBoolean("cadenceAlertEnabled",false)) "超出目标区间时播报" else "踏频提醒已关闭"
                                    "设备电量" -> if(p.getInt("peripheralBatteryLimit",20)>0) "电量降至 ${p.getInt("peripheralBatteryLimit",20)}% 时提醒" else "低电量提醒已关闭"
                                    "骑行状态" -> if(p.getBoolean(RideVoiceEvent.Start.setting,true)) "开始、暂停、继续、结束和计圈时播报" else "骑行状态播报已关闭"
                                    "设备断开" -> if(p.getBoolean(RideVoiceEvent.PowerDisconnected.setting,true)) "骑行中已连接的设备意外断开时播报" else "设备断开播报已关闭"
                                    else -> ""
                                }
                                Column(Modifier.padding(start=16.dp,end=16.dp,top=12.dp,bottom=7.dp)){Section(g);Label(detail)}
                            }
                            items(filtered.filter {it.group==g},key={it.title}) {ex ->
                                val source=sources.getValue(ex)
                                val playing=active==ex
                                Surface(modifier=Modifier.padding(horizontal=16.dp),shape=RoadShape.small,color=rc.surface) {
                                    Row(Modifier.fillMaxWidth().clickable(enabled=source.enabled || playing,role=Role.Button,
                                        onClickLabel=if(playing)"停止试听" else "试听${ex.title}"){audition(ex)}
                                        .padding(horizontal=12.dp,vertical=10.dp),verticalAlignment=Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text(ex.title,color=rc.ink,fontSize=16.sp,fontWeight=FontWeight.Medium)
                                            Text(ex.text,color=rc.muted,fontSize=13.sp)
                                            if(ex.milestoneOption!=null && !p.getBoolean(ex.milestoneOption,false)) Label("未加入里程播报")
                                        }
                                        Text(if(playing)"停止" else source.label,color=if(source.enabled)rc.green else rc.muted,fontSize=12.sp)
                                        Spacer(Modifier.width(6.dp))
                                        if(source.enabled || playing)RoadSymbol(if(playing) RoadIcon.Stop else RoadIcon.Play,rc.green,Modifier.size(17.dp))
                                    }
                                }
                                if(feedbackFor==ex && feedback.isNotBlank()) Box(Modifier.padding(horizontal=16.dp)){VoiceFeedback(feedback)}
                            }
                        }
                    }}
            }
        }
    }
}
