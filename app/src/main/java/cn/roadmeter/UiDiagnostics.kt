package cn.roadmeter

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.IntRect
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable internal fun DiagnosticsScreen(e:Engine,live:Live,exportBusy:Boolean,exportStatus:String,
    debugEnabled:Boolean,onDebugMode:(Boolean)->Unit,onExport:(DiagnosticExportOptions)->Unit,onDemo:()->Unit,close:()->Unit) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var info by remember { mutableStateOf(e.diagnostics.info()) }
    var includeLocation by rememberSaveable { mutableStateOf(false) }
    var previousSessions by rememberSaveable {mutableStateOf(false)}
    var note by rememberSaveable { mutableStateOf("") }
    var feedback by remember { mutableStateOf("") }
    var rides by remember { mutableStateOf(emptyList<Ride>()) }
    var ridesLoaded by remember { mutableStateOf(false) }
    var loadFailed by remember { mutableStateOf(false) }
    var loadRequest by remember { mutableIntStateOf(0) }
    var selected by rememberSaveable { mutableStateOf(live.rideId?.let {longArrayOf(it)} ?: longArrayOf()) }
    var pending by rememberSaveable { mutableStateOf(longArrayOf()) }
    var choosing by rememberSaveable { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    var clearStatus by remember {mutableStateOf("")}
    var confirmClear by remember { mutableStateOf(false) }
    var viewport by remember {mutableStateOf<IntRect?>(null)}
    val fontScale=LocalDensity.current.fontScale
    LaunchedEffect(viewport,fontScale,debugEnabled) {
        if(debugEnabled)viewport?.let {e.diagnostics.event("ui","diagnostics_viewport",mapOf("x" to it.left,"y" to it.top,
            "width" to it.width,"height" to it.height,"fontScale" to fontScale))}
    }
    LaunchedEffect(debugEnabled) {
        info=e.diagnostics.info()
        while(debugEnabled) { delay(5000);info=e.diagnostics.info() }
    }
    LaunchedEffect(live.rideId,loadRequest) {
        ridesLoaded=false
        try {
            rides=withContext(Dispatchers.IO) {
                (listOfNotNull(live.rideId?.let(e.store::ride))+e.store.history()).distinctBy { it.id }
            }
            val ids=rides.mapTo(mutableSetOf()) { it.id }
            selected=selected.filter { it in ids }.toLongArray()
            pending=pending.filter { it in ids }.toLongArray()
            loadFailed=false
        } catch(cancel:CancellationException) {
            throw cancel
        } catch(_:android.database.sqlite.SQLiteException) {
            rides=emptyList()
            loadFailed=true
            choosing=false
        }
        ridesLoaded=true
    }
    val exportRides=if(loadFailed)longArrayOf() else selected
    fun rideName(ride:Ride)= (if(ride.isSimulated) "示例 · " else "")+dateText(ride.startMs,"M月d日 HH:mm")+
        " · "+decimal(ride.distanceM/1000)+" km"+(if(ride.id==live.rideId) " · 进行中" else "")
    SettingsFrame("问题与反馈",close) {
    LazyColumn(Modifier.fillMaxSize().imePadding().onGloballyPositioned {
        val bounds=it.boundsInWindow()
        viewport=IntRect(bounds.left.roundToInt(),bounds.top.roundToInt(),bounds.right.roundToInt(),bounds.bottom.roundToInt())
    }.semantics {contentDescription="诊断与导出内容"},
        contentPadding=PaddingValues(start=18.dp,top=18.dp,end=18.dp,bottom=32.dp),
        verticalArrangement=Arrangement.spacedBy(16.dp)) {

      item("export") {
        Panel {
            Section("导出诊断包")
            val noRides=ridesLoaded && !loadFailed && rides.isEmpty()
            if(noRides) Label("还没有骑行记录，可以直接导出使用日志。")
            else TextButton(onClick={if(loadFailed)loadRequest++ else {pending=selected.copyOf();choosing=true}},
                modifier=Modifier.fillMaxWidth().heightIn(min=52.dp),contentPadding=PaddingValues(0.dp),
                enabled=ridesLoaded && !exportBusy) {
                Column(Modifier.weight(1f)) {
                    Text(if(loadFailed) "重新读取骑行记录" else "选择骑行记录",color=rc.ink,fontWeight=FontWeight.SemiBold,fontSize=16.sp)
                    Label(if(!ridesLoaded) "正在读取…" else if(loadFailed) "读取失败，仍可以导出使用日志" else when (selected.size) {
                        0 -> "未选择 · 仅导出使用日志"
                        1 -> rides.firstOrNull { it.id == selected[0] }?.let(::rideName) ?: "已选 1 条"
                        else -> "已选 ${selected.size} 条"
                    })
                }
                RoadSymbol(if(loadFailed)RoadIcon.Refresh else RoadIcon.ChevronRight,rc.muted,Modifier.size(20.dp))
            }
            HorizontalDivider(color=rc.line)
            if(exportRides.isEmpty()) {
                DiagnosticCheck("包含之前的使用记录","默认只导出本次打开 App 后的日志。",previousSessions,!exportBusy) { previousSessions=it }
            } else Label("将附上所选活动的骑行数据，以及本机仍保留的对应时段日志。")
            DiagnosticCheck("包含坐标与所用路线",if(noRides || loadFailed) "导出使用日志中记录的位置坐标。"
                else if(exportRides.isEmpty()) "导出位置日志。选择活动后，可一并附上所用路线。"
                else "附上位置日志、所选活动的轨迹和仍可用的路书、赛段坐标。",includeLocation,!exportBusy) { includeLocation=it }
            Button(onClick={onExport(debugExportOptions(exportRides,includeLocation,note,previousSessions))},
                enabled=!exportBusy && !clearing && ridesLoaded,shape=RoadShape.control,modifier=Modifier.fillMaxWidth().heightIn(min=52.dp)) {
                if(exportBusy) { CircularProgressIndicator(Modifier.size(18.dp),strokeWidth=2.dp);Spacer(Modifier.width(10.dp)) }
                Text(if(exportBusy) "正在导出…" else "导出诊断包 ZIP")
            }
            if(exportStatus.isNotBlank()) Label(exportStatus)
            Label(if(note.isBlank()) "诊断包仅保存到你选择的位置。" else "将一并导出下方的问题备注。")
        }
      }
      item("marker") {
        Panel {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Text("标记问题",Modifier.weight(1f),color=rc.ink,fontSize=17.sp,fontWeight=FontWeight.SemiBold)
                TextButton(onClick={
                    markRideIssue(e,live,note)
                    feedback="已记录问题时间 "+dateText(System.currentTimeMillis(),"HH:mm:ss")
                },enabled=!clearing) { Text("标记问题") }
            }
            OutlinedTextField(note,{note=it.take(2000)},Modifier.fillMaxWidth(),label={Text("问题备注（可选）")},
                placeholder={Text("例如，重新踩踏后功率仍为空")},shape=RoadShape.control,minLines=1,maxLines=4)
            Label(feedback.ifBlank {"标记会记录当前时间。备注会随诊断包导出。"},color=if(feedback.isBlank())rc.muted else rc.green)
        }
      }
      item("mode") {
        Panel {
            SettingLink("反馈问题","在 GitHub 查看或提交问题",{
                try {
                    context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                        android.net.Uri.parse(ProjectUpdates.repository+"/issues")))
                } catch (_:android.content.ActivityNotFoundException) {
                    android.widget.Toast.makeText(context,"此设备没有可打开链接的浏览器",android.widget.Toast.LENGTH_SHORT).show()
                }
            },RoadIcon.Info,compact=true)
            HorizontalDivider(color=rc.line)
            Toggle("调试模式",if(debugEnabled) "正在记录传感器、定位、导航和界面性能。测试结束后可关闭。"
                else "日常仅保留基础日志。复现问题前开启详细记录，会增加耗电。",debugEnabled,onDebugMode)
        }
      }
      item("tools") {
        Panel {
            if(live.state=="idle") {
                SettingLink("示例活动","查看模拟骑行的轨迹与分析",onDemo,RoadIcon.History,compact=true)
                HorizontalDivider(color=rc.line)
            }
            ValueRow("诊断日志","${decimal(info.bytes/1048576.0)} MB")
            if(info.dropped>0 || info.writeErrors>0) Label("排队丢弃 ${info.dropped} 条 · 写入异常 ${info.writeErrors} 次",color=rc.warning)
            TextButton(onClick={confirmClear=true},enabled=live.state=="idle" && !exportBusy && !clearing,
                colors=ButtonDefaults.textButtonColors(contentColor=rc.warning),
                modifier=Modifier.heightIn(min=48.dp)) { Text(if(clearing) "正在清理…" else "清空本机诊断日志") }
            if(clearStatus.isNotBlank())Label(clearStatus)
            Label("日志自动滚动保存，遇到问题后请尽快导出。",Modifier.semantics {contentDescription="诊断页底部说明"})
        }
      }
    }
    }
    if(choosing) AlertDialog(onDismissRequest={choosing=false},title={
        Row(verticalAlignment=Alignment.CenterVertically) {
            Text("选择骑行记录",Modifier.weight(1f))
            if(rides.isNotEmpty()) TextButton(enabled=pending.isNotEmpty(),onClick={pending=longArrayOf()}) {Text("清空选择")}
        }
    },text={
        LazyColumn(Modifier.heightIn(max=420.dp)) {
            if (!ridesLoaded || rides.isEmpty()) item { Label(if(ridesLoaded) "还没有可附带的骑行记录" else "正在读取…") }
            items(rides.size, key={ rides[it].id }) { index ->
                val ride = rides[index]
                val checked = ride.id in pending
                Row(Modifier.fillMaxWidth().heightIn(min=48.dp)
                    .toggleable(checked, role=Role.Checkbox) { on ->
                        pending = if (on) pending + ride.id else pending.filter { it != ride.id }.toLongArray()
                    }, verticalAlignment=Alignment.CenterVertically) {
                    Checkbox(checked, onCheckedChange=null)
                    Spacer(Modifier.width(12.dp))
                    Column {
                        ride.title?.takeIf(String::isNotBlank)?.let { Text(it,color=rc.ink,fontWeight=FontWeight.Medium) }
                        Text(rideName(ride),color=rc.ink)
                    }
                }
            }
        }
    }, confirmButton={TextButton(enabled=ridesLoaded,onClick={selected=pending.copyOf();choosing=false}) { Text("完成（${pending.size}）") }},
        dismissButton={TextButton(onClick={choosing=false}) { Text("取消") }})
    if(confirmClear) AlertDialog(onDismissRequest={confirmClear=false},title={Text("清空诊断日志？")},
        text={Text("将清空本机诊断日志、问题标记和用于诊断的路线副本。")},
        confirmButton={TextButton(onClick={
            confirmClear=false;clearing=true
            scope.launch {
                try { e.diagnostics.clear();clearStatus="诊断日志已清空" }
                catch(cancel:CancellationException) {throw cancel}
                catch(error:Exception) {clearStatus="清理失败："+error.localizedMessage}
                finally {clearing=false;info=e.diagnostics.info()}
            }
        }) {Text("清空")} },dismissButton={TextButton(onClick={confirmClear=false}) {Text("取消")} })
}

@Composable private fun DiagnosticCheck(title:String,detail:String,checked:Boolean,enabled:Boolean,set:(Boolean)->Unit) {
    Row(Modifier.fillMaxWidth().toggleable(value=checked,enabled=enabled,role=Role.Checkbox,onValueChange=set)
        .heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically) {
        Checkbox(checked=checked,onCheckedChange=null,enabled=enabled)
        Column(Modifier.weight(1f).padding(start=12.dp)) {
            Text(title,color=rc.ink,fontWeight=FontWeight.SemiBold)
            Label(detail)
        }
    }
}

internal fun debugExportOptions(selected:LongArray,coordinates:Boolean,note:String,previousSessions:Boolean)=
    DiagnosticExportOptions(selected.distinct(),coordinates,note,previousSessions && selected.isEmpty())

internal fun markRideIssue(e:Engine,live:Live,note:String="") {
    e.diagnostics.event("user","issue_marker",mapOf("rideId" to live.rideId,"note" to note,"state" to live.state,
                    "powerStatus" to e.ble.powerStatus,"hrStatus" to e.ble.hrStatus,"gpsStatus" to live.gpsStatus))
}
