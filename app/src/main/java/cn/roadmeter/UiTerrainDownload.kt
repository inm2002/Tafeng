package cn.roadmeter

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

private const val terrainSavedMessage="沿线高程已保存。"

internal data class TerrainTransfer(val course: BikeCourse? = null, val running: Boolean = false,
    val done: Int = 0, val total: Int = 0, val message: String = "", val routeId:String?=null, val areaId:String?=null) {
    fun belongsTo(route:BikeCourse,id:String?)=if(id!=null) id==routeId else routeId==null && course==route
    val progressLabel get() = if(total>0)"正在下载 ${done.coerceIn(0,total)*100L/total}%" else "正在保存已有高程"
}

/** One explicit transfer can be followed from either the editor or the offline map screen. */
internal class TerrainTransfers(private val scope: CoroutineScope) {
    private val mutable = MutableStateFlow(TerrainTransfer())
    val state = mutable.asStateFlow()
    private var job: Job? = null

    fun start(course: BikeCourse, total: Int, routeId:String?=null, transfer: suspend ((Int,Int)->Unit) -> Unit) =
        start(TerrainTransfer(course, true, total=total, routeId=routeId), transfer)

    fun startArea(id: String, total: Int, transfer: suspend ((Int,Int)->Unit) -> Unit) =
        start(TerrainTransfer(running=true, total=total, areaId=id), transfer)

    @Synchronized private fun start(task: TerrainTransfer, transfer: suspend ((Int,Int)->Unit) -> Unit):Deferred<Unit>? {
        if (job?.isCompleted == false) return null
        mutable.value = task
        val work = scope.async(start=CoroutineStart.LAZY) {
            val report: (Int,Int) -> Unit = { loaded,count ->
                mutable.value = task.copy(done=loaded,total=count)
            }
            transfer(report)
        }
        job = work
        work.invokeOnCompletion { cause ->
            val message = when (cause) {
                null -> if(task.areaId==null)terrainSavedMessage else "范围高程已保存。"
                is CancellationException -> "已取消，已下载的区域仍可使用。"
                else -> cause.message?.takeIf { text -> text.any { it.code in 0x4e00..0x9fff } } ?: "高程下载未完成，可重新下载缺失的区域。"
            }
            synchronized(this) { if(job===work) mutable.value = task.copy(running=false,message=message) }
        }
        work.start()
        return work
    }
    @Synchronized fun cancel() { job?.cancel() }
}

internal val terrainTransfers = TerrainTransfers(CoroutineScope(SupervisorJob() + Dispatchers.IO))

@Composable internal fun TerrainRemoveAction(store: TerrainElevationStore, library: CourseLibrary, item: TerrainRemoval) {
    val scope = rememberCoroutineScope()
    var confirm by remember(item) { mutableStateOf(false) }
    var error by remember(item) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    if(!item.canRemove)return
    val isCourse=item.routeId!=null
    val action=if(isCourse) "移除保存" else "清理未关联缓存"
    TextButton(onClick={confirm=true},enabled=!busy) {Text(action)}
    if (error.isNotEmpty()) Label(error,color=rc.warning)
    if (confirm) AlertDialog(onDismissRequest={confirm=false}, title={Text(if(isCourse)"移除这条路书保存的高程？" else "清理未关联缓存？")},
        text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text(if(item.estimatedBytes>0) "可释放 ${mapSize(item.estimatedBytes)}。"
                else "仅解除这条路书的保存，释放空间为 0 KB。")
            if(item.shared>0) {
                val names=item.usedBy.take(2).joinToString("、") { "「$it」" }
                Label(if(names.isEmpty()) "其他路书使用的高程会继续保留。"
                    else "${names}${if(item.usedBy.size>2)"等路书" else ""}仍在使用的高程会保留。")
            }
            if(isCourse) Label("之后可在本页重新保存。")
            else Label("清理后，相应区域的离线地形阴影也会移除。")
        }}, dismissButton={TextButton(onClick={confirm=false}){Text("取消")}},
        confirmButton={TextButton(onClick={
            confirm=false; busy=true
            scope.launch {
                try { store.remove(library,item); error="" }
                catch(e:CancellationException){throw e}
                catch(e:Exception){error=e.message?.takeIf { it.any { c-> c.code in 0x4e00..0x9fff } } ?: "移除未完成，请重试。"}
                finally {busy=false}
            }
        }) {Text(if(isCourse)"移除" else "清理")}})
}

internal fun terrainCoverageLabel(total:Int,missing:Int,downloadBytes:Long) = when {
    total<=0 -> "暂无可下载区域"
    missing<=0 -> "已就绪"
    missing>=total -> "未下载 · 约 ${mapSize(downloadBytes)}"
    else -> "部分可用 · 待补约 ${mapSize(downloadBytes)}"
}

internal data class TerrainInspection(val plan: TerrainPlan? = null, val error: String? = null) {
    val label get() = when {
        plan == null -> error ?: "正在检查"
        plan.issue != null || plan.totalTiles == 0 -> "暂无可下载区域"
        else -> terrainCoverageLabel(plan.totalTiles,plan.missingTiles,plan.estimatedDownloadBytes)
    }
}

@Composable internal fun rememberTerrainInspection(course: BikeCourse?,courseId:String?=null): TerrainInspection {
    val app=LocalContext.current.applicationContext
    val store=remember(app) { TerrainElevationStore(app) }
    val revision by TerrainElevationStore.revision.collectAsState()
    return key(course?.profileKey,courseId) {
        val result by produceState(TerrainInspection(),revision) {
            value=TerrainInspection()
            if(course!=null) {
                value=try { TerrainInspection(store.inspect(course,courseId)) }
                      catch(e:CancellationException){throw e}
                      catch(_:Exception){TerrainInspection(error="暂时无法读取本机高程")}
            }
        }
        result
    }
}

internal data class TerrainLibraryRoute(val files:TerrainRouteFiles,val missing:Int?)

internal class TerrainLibraryGroups(inventory:TerrainInventory) {
    private val rows=inventory.routes.map { route ->
        val missing=if(route.tiles.size in 1..terrainTileLimit) route.tiles.count {it !in inventory.usable} else null
        TerrainLibraryRoute(route,missing)
    }
    val saved=rows.filter {it.files.managed}
    val others=rows.filterNot {it.files.managed}
    val otherSummary:String
        get() {
            val incomplete=others.count {(it.missing ?: 0)>0}
            val unknown=others.count {it.missing==null}
            return buildList {
                add("${others.size} 条")
                if(incomplete>0)add("${incomplete} 条待补")
                if(unknown>0)add("${unknown} 条待核实")
                if(others.isNotEmpty() && incomplete==0 && unknown==0)add("高程已就绪")
            }.joinToString(" · ")
        }
}

@Composable private fun TerrainLibraryRows(rows:List<TerrainLibraryRoute>,inventory:TerrainInventory,onCourse:(CourseEntry)->Unit) {
    for(row in rows) {
        val route=row.files
        val status=remember(inventory,row) {
            row.missing?.let {terrainCoverageLabel(route.tiles.size,it,inventory.estimatedMissingBytes(route))}
                ?: "暂时无法核实覆盖"
        }
        HorizontalDivider(color=rc.line)
        Row(Modifier.fillMaxWidth().clickable {onCourse(route.entry)}.heightIn(min=52.dp).padding(vertical=6.dp),
            verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)) {
                Text(route.entry.name,color=rc.ink)
                Label(status)
            }
            RoadSymbol(RoadIcon.ChevronRight,rc.muted,Modifier.padding(start=6.dp).size(14.dp))
        }
    }
}

@Composable internal fun TerrainLibraryPanel(expanded:Boolean,toggleExpanded:()->Unit,otherExpanded:Boolean,toggleOther:()->Unit,
    onPreview: () -> Unit, onCourse: (CourseEntry) -> Unit) {
    val context = LocalContext.current.applicationContext
    val store = remember(context) { TerrainElevationStore(context) }
    val library = remember(context) { CourseLibrary(context) }
    val revision by TerrainElevationStore.revision.collectAsState()
    val catalogRevision by OfflineMaps.get(context).catalogRevision.collectAsState()
    val transfers by terrainTransfers.state.collectAsState()
    var attempt by rememberSaveable { mutableIntStateOf(0) }
    var inventory by remember { mutableStateOf<TerrainInventory?>(null) }
    var error by remember { mutableStateOf(false) }
    LaunchedEffect(revision,catalogRevision,attempt) {
        try { inventory=store.inventory(library); error=false }
        catch(e:CancellationException){throw e}
        catch(_:Exception){inventory=null; error=true}
    }
    Panel {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Text("路书离线数据",Modifier.weight(1f),color=rc.ink,style=MaterialTheme.typography.titleMedium)
            if(inventory?.usable?.isNotEmpty()==true) TextButton(onClick=onPreview){Text("查看覆盖")}
        }
        if(transfers.running) {
            val name=transfers.course?.name.orEmpty()
            Label("「$name」 · ${transfers.progressLabel}")
            if(transfers.total>0) TextButton(onClick=terrainTransfers::cancel){Text("取消下载")}
        }
        val current=inventory
        if(error){Label("暂时无法读取高程。");TextButton(onClick={attempt++}){Text("重试")}}
        else if(current==null) Label("正在检查本机高程…")
        else {
            val groups=remember(current) {TerrainLibraryGroups(current)}
            val routes=groups.saved
            ValueRow("高程实际占用",mapSize(current.totalBytes))
            val assigned="${routes.size} 条 · ${mapSize(current.totalBytes-current.unassignedBytes)}"
            if(routes.isEmpty()) {
                ValueRow("已保存的路书",assigned)
                Label(if(current.usable.isNotEmpty()) "已有高程仍可使用，打开路书即可查看覆盖并为本条路书保留。"
                      else "在路书的「沿途离线地图」中可保存沿线高程。")
            }
            else {
                Row(Modifier.fillMaxWidth().clickable(onClick=toggleExpanded).heightIn(min=48.dp),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    Text("已保存的路书",Modifier.weight(1f),color=rc.ink)
                    Label(assigned)
                    RoadChevron(rc.muted,up=expanded)
                }
                Label("相同位置的高程只占一份空间。")
            }
            if(expanded) TerrainLibraryRows(routes,current,onCourse)
            if(current.unassignedBytes>0L){
                val other=current.removal(null)
                HorizontalDivider(color=rc.line)
                ValueRow("未关联缓存",mapSize(current.unassignedBytes))
                Label(if(other.canRemove) "可清理 ${mapSize(other.estimatedBytes)}，路书仍在使用的高程会保留。"
                    else "已有路书正在使用这些高程，将继续保留。")
                if(!transfers.running && other.canRemove) TerrainRemoveAction(store,library,other)
            }
            if(groups.others.isNotEmpty()) {
                HorizontalDivider(color=rc.line)
                Row(Modifier.fillMaxWidth().clickable(onClick=toggleOther).heightIn(min=52.dp).padding(vertical=6.dp),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)){
                        Text("其他路书",color=rc.ink)
                        Label(groups.otherSummary)
                    }
                    RoadChevron(rc.muted,up=otherExpanded)
                }
                if(otherExpanded) {
                    Label("这些路书尚未单独保存高程，可使用本机已有的覆盖。")
                    TerrainLibraryRows(groups.others,current,onCourse)
                }
            }
        }
    }
}

internal fun terrainSaveAction(plan:TerrainPlan):String? = when {
    !plan.canDownload -> null
    plan.missingTiles==0 -> null
    plan.managed -> "补齐缺失高程"
    plan.routeId!=null -> "保存沿线高程"
    else -> "下载沿线高程"
}

@Composable internal fun TerrainDownloadPanel(course: BikeCourse, courseId:String?=null,
    inspection:TerrainInspection=rememberTerrainInspection(course,courseId), onPreview: (() -> Unit)? = null) {
    val context=LocalContext.current.applicationContext
    val store=remember(context) { TerrainElevationStore(context) }
    val revision by TerrainElevationStore.revision.collectAsState()
    val catalogRevision by OfflineMaps.get(context).catalogRevision.collectAsState()
    val plan=inspection.plan
    val transfer by terrainTransfers.state.collectAsState()
    val library=remember(context){CourseLibrary(context)}
    var removal by remember(courseId){mutableStateOf<TerrainRemoval?>(null)}
    var confirmRefresh by remember(courseId,course) {mutableStateOf(false)}
    LaunchedEffect(courseId,revision,catalogRevision,plan?.managed) {
        if(courseId!=null && plan?.managed==true) try { removal=store.inventory(library).removal(courseId) }
        catch(e:CancellationException){throw e}
        catch(_:Exception){removal=null}
        else removal=null
    }
    val links=LocalUriHandler.current
    Panel {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Text("沿线高程",Modifier.weight(1f),color=rc.ink,style=MaterialTheme.typography.titleMedium)
            if(onPreview!=null && (plan?.cachedBytes ?: 0L)>0L) TextButton(onClick=onPreview){Text("查看地形")}
        }
        val info=plan
        if(info == null) Label(inspection.error ?: "正在检查沿线覆盖…")
        else {
            val cached=info.totalTiles-info.missingTiles
            val complete=info.canDownload && info.missingTiles==0
            if(info.canDownload) {
                Label(when {
                    complete && info.managed -> "已为本条路书保存 · 高程已就绪"
                    complete -> "沿线已有可用高程。"
                    cached>0 -> "部分路段的高程已可用。"
                    else -> "尚未下载，可用于查看沿线海拔、坡段和地形阴影。"
                })
            }
            val ours=transfer.belongsTo(course,courseId)
            if(transfer.running && ours) {
                if(transfer.total>0) LinearProgressIndicator(progress={ (transfer.done.toFloat()/transfer.total).coerceIn(0f,1f) },modifier=Modifier.fillMaxWidth())
                Label(transfer.progressLabel)
                if(transfer.total>0) TextButton(onClick=terrainTransfers::cancel) { Text("取消下载") }
            } else {
                if(info.canDownload && !complete) Label("新增下载预计 ${mapSize(info.estimatedDownloadBytes)}，最多 ${mapSize(info.maxDownloadBytes)}。")
                if(info.issue!=null) Label(info.issue.orEmpty(),color=rc.warning)
                if(transfer.running) Label("其他高程下载正在进行。")
                else if(ours && transfer.message.isNotBlank() && transfer.message!=terrainSavedMessage) Label(transfer.message)
                if(!transfer.running) {
                    terrainSaveAction(info)?.let {label->
                        Action(label,{terrainTransfers.start(course,info.missingTiles,courseId) { store.download(info,it) }},
                            Modifier.fillMaxWidth(),primary=true)
                    }
                    if(complete && info.managed) TextButton(onClick={confirmRefresh=true}) {Text("更新高程")}
                    removal?.let { TerrainRemoveAction(store,library,it) }
                }
            }
        }
        TextButton(onClick={
            try { links.openUri(terrainSourceAttributionUrl) }
            catch (_: IllegalArgumentException) { android.widget.Toast.makeText(context,"未找到可打开网页的应用。",android.widget.Toast.LENGTH_SHORT).show() }
        }) { Text("高程来源 · Mapzen / AWS") }
    }
    if(confirmRefresh && plan!=null && plan.managed && plan.canDownload)
        AlertDialog(onDismissRequest={confirmRefresh=false},title={Text("更新沿线高程？")},
            text={Text("将更新全线高程，预计下载 ${mapSize(plan.estimatedRefreshBytes)}，最多 ${mapSize(plan.maxRefreshBytes)}。")},
            confirmButton={TextButton(onClick={
                confirmRefresh=false
                terrainTransfers.start(course,plan.totalTiles,courseId) { store.refresh(plan,it) }
            }){Text("更新")}},dismissButton={TextButton(onClick={confirmRefresh=false}){Text("取消")}})
}
