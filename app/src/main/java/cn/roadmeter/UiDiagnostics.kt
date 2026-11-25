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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.IntRect
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable internal fun DiagnosticsScreen(e:Engine,live:Live,exportBusy:Boolean,exportStatus:String,
    onExport:(DiagnosticExportOptions)->Unit,close:()->Unit) {
    val scope=rememberCoroutineScope()
    var info by remember { mutableStateOf(e.diagnostics.info()) }
    var showLogs by rememberSaveable {mutableStateOf(false)}
    var detailed by remember { mutableStateOf(e.diagnostics.enabled) }
    var includeLocation by rememberSaveable { mutableStateOf(false) }
    var previousSessions by rememberSaveable {mutableStateOf(false)}
    var note by rememberSaveable { mutableStateOf("") }
    var feedback by remember { mutableStateOf("") }
    var rides by remember { mutableStateOf(emptyList<Ride>()) }
    var selected by rememberSaveable { mutableStateOf(longArrayOf()) }
    var choosing by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var viewport by remember {mutableStateOf<IntRect?>(null)}
    val fontScale=LocalDensity.current.fontScale
    LaunchedEffect(viewport,fontScale) {
        viewport?.let {e.diagnostics.event("ui","diagnostics_viewport",mapOf("x" to it.left,"y" to it.top,
            "width" to it.width,"height" to it.height,"fontScale" to fontScale))}
    }
    LaunchedEffect(showLogs) {
        while(showLogs) { info=e.diagnostics.info();delay(2000) }
    }
    LaunchedEffect(live.rideId) {
        rides=withContext(Dispatchers.IO) {
            (listOfNotNull(live.rideId?.let(e.store::ride))+e.store.history()).distinctBy { it.id }
        }

    }
    fun rideName(ride:Ride)= (if(ride.isSimulated) "模拟 · " else "")+dateText(ride.startMs,"M月d日 HH:mm")+
        " · "+decimal(ride.distanceM/1000)+" km"+(if(ride.id==live.rideId) " · 进行中" else "")
    Column(Modifier.fillMaxSize()) {
    SettingsHeader("问题反馈",close)
    LazyColumn(Modifier.fillMaxWidth().weight(1f).onGloballyPositioned {
        val bounds=it.boundsInWindow()
        viewport=IntRect(bounds.left.roundToInt(),bounds.top.roundToInt(),bounds.right.roundToInt(),bounds.bottom.roundToInt())
    }.semantics {contentDescription="诊断与导出内容"},
        contentPadding=PaddingValues(start=18.dp,top=18.dp,end=18.dp,bottom=32.dp),
        verticalArrangement=Arrangement.spacedBy(16.dp)) {

      item("marker") {
        Panel {
            Section("标记问题")
            Label("连接中断或读数异常时，点一下记下发生时间，方便稍后排查。")
            OutlinedTextField(note,{note=it.take(2000)},Modifier.fillMaxWidth(),label={Text("问题备注（可选）")},
                placeholder={Text("例如，重新踩踏后功率读数一直为空")},minLines=2,maxLines=5)
            OutlinedButton(onClick={
                e.diagnostics.event("user","issue_marker",mapOf("note" to note,"state" to live.state,
                    "powerStatus" to e.ble.powerStatus,"hrStatus" to e.ble.hrStatus,"gpsStatus" to live.gpsStatus))
                feedback="已标记 "+dateText(System.currentTimeMillis(),"HH:mm:ss")+"，稍后导出会包含此标记"
            },modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)) { Text("标记此刻的问题") }
            if(feedback.isNotBlank()) Label(feedback,color=rc.green)
        }
      }
      item("export") {
        Panel {
            Section("导出诊断包")
            Label("默认只导出这次打开踏风后的使用记录。如果问题发生在上次使用时，可以附带之前的记录。")
            Toggle("包含之前的使用记录","用于排查之前的闪退、连接或播报问题。",previousSessions) { previousSessions=it }

            TextButton(onClick={choosing=true},modifier=Modifier.fillMaxWidth().heightIn(min=52.dp),enabled=!exportBusy) {
                Column(Modifier.weight(1f)) {
                    Label("附带的骑行记录")
                    Text(when (selected.size) {
                        0 -> "不附带骑行记录"
                        1 -> rides.firstOrNull { it.id == selected[0] }?.let(::rideName) ?: "已选 1 条"
                        else -> "已选 ${selected.size} 条骑行记录"
                    }, color=rc.ink)
                }
                Text("更改 ›")
            }
            HorizontalDivider(color=rc.line)
            Row(verticalAlignment=Alignment.CenterVertically) {
                Checkbox(includeLocation,{includeLocation=it},enabled=!exportBusy)
                Column(Modifier.weight(1f)) {
                    Text("包含轨迹坐标",color=rc.ink,fontWeight=FontWeight.SemiBold)
                    Label("排查路线和定位问题需要坐标；关闭后移除自动采集的坐标与地名。")
                }
            }
            Button(onClick={onExport(DiagnosticExportOptions(selected.toList(),includeLocation,note,previousSessions))},
                enabled=!exportBusy && !clearing,modifier=Modifier.fillMaxWidth().heightIn(min=52.dp)) {
                if(exportBusy) { CircularProgressIndicator(Modifier.size(18.dp),strokeWidth=2.dp);Spacer(Modifier.width(10.dp)) }
                Text(if(exportBusy) "正在导出…" else "导出诊断包 ZIP")
            }
            if(exportStatus.isNotBlank()) Label(exportStatus)
            Label("文件保存在你选择的位置。分享前请留意，其中含有骑行读数、所选位置信息和你填写的备注。设备地址已匿名。")
        }
      }
      item("help") {
        Panel {
            TextButton(onClick={showLogs=!showLogs},modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)) {
                Text("日志管理",Modifier.weight(1f),color=rc.ink,fontWeight=FontWeight.SemiBold)
                RoadChevron(rc.muted,up=showLogs)
            }
            if(showLogs) {
                ValueRow("本机日志","${decimal(info.bytes/1048576.0)} MB")
                ValueRow("本次运行","${info.written} 条记录")
                if(info.dropped>0 || info.writeErrors>0) Label("排队丢弃 ${info.dropped} 条 · 写入异常 ${info.writeErrors} 次",color=rc.warning)
                HorizontalDivider(color=rc.line)
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end=12.dp)) {
                        Text("详细传感器记录",color=rc.ink,fontWeight=FontWeight.SemiBold)
                        Label("排查读数问题时开启，逐条记录蓝牙、定位和气压。平时仅保留摘要和异常。")
                    }
                    RoadSwitch(detailed,{detailed=it;e.diagnostics.enabled=it})
                }
                TextButton(onClick={confirmClear=true},enabled=live.state=="idle" && !exportBusy && !clearing,
                    modifier=Modifier.heightIn(min=48.dp)) { Text(if(clearing) "正在清理…" else "清空本机诊断日志") }
            }
            Label("日志自动滚动保存，遇到问题后请尽快导出。",Modifier.semantics {contentDescription="诊断页底部说明"})
        }
      }
    }
    }
    if(choosing) AlertDialog(onDismissRequest={choosing=false},title={Text("选择骑行记录")},text={
        androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max=420.dp)) {
            if (rides.isEmpty()) item { Label("还没有可附带的骑行记录") }
            items(rides.size, key={ rides[it].id }) { index ->
                val ride = rides[index]
                val checked = ride.id in selected
                Row(Modifier.fillMaxWidth().heightIn(min=48.dp)
                    .toggleable(checked, role=Role.Checkbox) { on ->
                        selected = if (on) selected + ride.id else selected.filter { it != ride.id }.toLongArray()
                    }, verticalAlignment=Alignment.CenterVertically) {
                    Checkbox(checked, onCheckedChange=null)
                    Spacer(Modifier.width(12.dp))
                    Text(rideName(ride))
                }
            }
        }
    }, confirmButton={TextButton(onClick={choosing=false}) { Text("完成（${selected.size}）") }},
        dismissButton={TextButton(enabled=selected.isNotEmpty(),onClick={selected=longArrayOf()}) { Text("清空选择") }})
    if(confirmClear) AlertDialog(onDismissRequest={confirmClear=false},title={Text("清空诊断日志？")},
        text={Text("尚未导出的连接和操作日志会被移除，历史骑行不受影响。")},
        confirmButton={TextButton(onClick={
            confirmClear=false;clearing=true
            scope.launch {
                try { e.diagnostics.clear();feedback="诊断日志已清空" }
                catch(error:Exception) {feedback="清理失败："+error.localizedMessage}
                finally {clearing=false;info=e.diagnostics.info()}
            }
        }) {Text("清空")} },dismissButton={TextButton(onClick={confirmClear=false}) {Text("取消")} })
}
