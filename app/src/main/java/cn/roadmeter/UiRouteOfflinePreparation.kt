package cn.roadmeter

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class RouteOfflineOptions(val regions:List<MapRegion>,val elevation:TerrainPlan?) {
    val isEmpty get()=regions.isEmpty() && elevation==null
}

internal fun routeOfflineOptions(roads:RouteRoadInspection?,plan:TerrainPlan?,installed:Set<MapRegion>):RouteOfflineOptions =
    RouteOfflineOptions(if(roads==null || roads.complete || roads.error!=null) emptyList()
        else roads.missingRegions.distinctBy {it.slug}.filterNot {it in installed},
        plan?.takeIf {it.canDownload && it.missingTiles>0})

internal fun remainingRoadNotice(roads:RouteRoadInspection,installed:Set<MapRegion>):String? {
    if(roads.complete)return null
    roads.error?.let {return it}
    val gaps=roads.missingRegions.distinctBy {it.slug}.filter {it in installed}
    return when {
        gaps.isNotEmpty()->gaps.joinToString("、"){it.name}+"底图已安装，仍有路段未确认覆盖。可导入补充底图。"
        roads.catalogUnavailable->"暂时无法确定沿途地区，可重新检查或导入底图。"
        roads.outsideCatalog->"部分路段位于可下载地区之外，可导入当地底图。"
        else->null
    }
}

private data class PreparationState(val course:BikeCourse?=null,val id:String?=null,val running:Boolean=false,
    val stage:String="",val result:String="") {
    fun belongsTo(route:BikeCourse,routeId:String?)=course!=null &&
        if(routeId!=null)id==routeId else id==null && course==route
}

/** The page may leave composition while DownloadManager installs the first of several provinces. */
private object RoutePreparations {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val current=MutableStateFlow(PreparationState())
    val state=current.asStateFlow()
    private var job:Job?=null

    @Synchronized fun start(course:BikeCourse,id:String?,work:suspend ((String)->Unit)->String) {
        if(job?.isCompleted==false)return
        val request=PreparationState(course,id,running=true)
        current.value=request
        var result=""
        val next=scope.async(start=CoroutineStart.LAZY) {
            result=work { stage->current.value=request.copy(stage=stage) }
        }
        job=next
        next.invokeOnCompletion { cause-> synchronized(this) {
            if(job===next)current.value=request.copy(running=false,result=when(cause) {
                is CancellationException->"已取消。已安装的资料可继续使用。"
                null->result
                else->"准备未完成，请重试。"
            })
        } }
        next.start()
    }
    @Synchronized fun cancel(course:BikeCourse,id:String?){if(current.value.belongsTo(course,id))job?.cancel()}
}

private suspend fun <T> awaitTransfer(transfer:Deferred<T>):T = try {
    transfer.await()
} finally {
    if(!currentCoroutineContext().isActive)withContext(NonCancellable){transfer.cancelAndJoin()}
}

internal suspend fun prepareRouteParts(regions:List<MapRegion>,height:Boolean,
    install:suspend (MapRegion)->Unit,downloadHeight:suspend ()->Unit):String {
    val errors=mutableListOf<String>()
    fun failure(part:String,error:Exception) {
        if(error is CancellationException)throw error
        val message=error.localizedMessage?.takeIf { s-> s.any {it.code in 0x4e00..0x9fff} }
        errors+=part+"："+(message ?: "未完成，请重试。")
    }
    for(region in regions) {
        currentCoroutineContext().ensureActive()
        try {install(region)} catch(e:Exception) {
            failure(region.name,e)
            // Preserve a retained province download before trying another province.
            break
        }
    }
    if(height) {
        currentCoroutineContext().ensureActive()
        try {downloadHeight()} catch(e:Exception) {failure("沿线高程",e)}
    }
    return errors.joinToString("\n")
}

@Composable internal fun RouteOfflinePreparation(course:BikeCourse,courseId:String?,roads:RouteRoadInspection?,
    terrain:TerrainInspection,maps:OfflineMaps,packs:List<OfflineMapPack>,showRoad:(OfflineMapPack)->Unit,
    showTerrain:()->Unit,importRoads:()->Unit,retry:()->Unit) {
    val app=LocalContext.current.applicationContext
    val store=remember(app){TerrainElevationStore(app)}
    val library=remember(app){CourseLibrary(app)}
    val revision by TerrainElevationStore.revision.collectAsState()
    val roadState by maps.importState.collectAsState()
    val heightState by terrainTransfers.state.collectAsState()
    val transfer by RoutePreparations.state.collectAsState()
    val ours=transfer.belongsTo(course,courseId)
    val plan=terrain.plan
    val known=roads?.installedRegions.orEmpty()
    val roadNotice=roads?.let {remainingRoadNotice(it,known)}
    val options=routeOfflineOptions(roads,plan,known)
    val inspected=roads!=null && (plan!=null || terrain.error!=null)
    val previews=packs.filter { pack->roads?.coverage?.get(pack.id) in
        setOf(RouteTileCoverage.COMPLETE,RouteTileCoverage.PARTIAL,RouteTileCoverage.OVERVIEW) }
    var previewChoices by rememberSaveable {mutableStateOf(false)}
    var confirm by rememberSaveable(courseId,course.name){mutableStateOf(false)}
    val removal by produceState<TerrainRemoval?>(null,courseId,plan?.managed,revision) {
        value=if(courseId!=null && plan?.managed==true) try {store.inventory(library).removal(courseId)}
            catch(e:CancellationException){throw e} catch(_:Exception){null} else null
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Panel {
            Section(course.name)
            HorizontalDivider(color=rc.line)
            PreparationRow(RoadIcon.Route,"道路底图",roads?.label ?: "正在检查沿线覆盖…",
                if(previews.isEmpty())null else ({
                    if(previews.size==1)showRoad(previews.first()) else previewChoices=true
                }))
            HorizontalDivider(color=rc.line)
            PreparationRow(RoadIcon.Mountain,"沿线高程",plan?.issue ?: terrain.label,
                if((plan?.cachedBytes ?: 0L)>0L)showTerrain else null)
        }
        if(roadNotice!=null && roadNotice!=roads.error)Label(roadNotice)
        when {
            transfer.running && ours->{
                Label(transfer.stage.ifBlank {"正在准备…"})
                when {
                    roadState.running-> {
                        val total=roadState.total ?: 0
                        if(total>0) LinearProgressIndicator(progress={(roadState.read.toFloat()/total).coerceIn(0f,1f)},modifier=Modifier.fillMaxWidth())
                        Label(if(total>0)roadState.phase+" · "+mapSize(roadState.read)+" / "+mapSize(total) else roadState.phase)
                    }
                    heightState.running && heightState.belongsTo(course,courseId)->Label(heightState.progressLabel)
                }
                TextButton(onClick={RoutePreparations.cancel(course,courseId)}){Text("取消准备")}
            }
            transfer.running || heightState.running -> Label("其他离线任务正在进行。")
            roadState.running->{
                Label(roadState.phase)
                val total=roadState.total
                if(total!=null && total>0) LinearProgressIndicator(progress={(roadState.read.toFloat()/total).coerceIn(0f,1f)},modifier=Modifier.fillMaxWidth())
            }
            else->{
                val ready=roads?.complete==true && plan?.canDownload==true && plan.missingTiles==0
                if(!ready && ours && transfer.result.isNotBlank() && transfer.result!=roadNotice)Label(transfer.result)
                if(inspected && !options.isEmpty)Action("准备离线资料",{confirm=true},Modifier.fillMaxWidth(),primary=true)
                if(roads?.error!=null || terrain.error!=null || roads?.catalogUnavailable==true)
                    TextButton(onClick=retry){Text("重新检查")}
                if(roads!=null && !roads.complete)TextButton(onClick=importRoads){
                    Text(if(roads.missingRegions.any {it in known})"导入补充底图" else "从手机导入底图")
                }
                removal?.takeIf {it.routeId==courseId}?.let {TerrainRemoveAction(store,library,it)}
            }
        }
    }
    if(previewChoices)AlertDialog(onDismissRequest={previewChoices=false},title={Text("预览沿途底图")},
        text={Column(Modifier.verticalScroll(rememberScrollState())){previews.forEach {pack->
            TextButton(onClick={previewChoices=false;showRoad(pack)}) {Text(pack.name)}
        }}},confirmButton={TextButton(onClick={previewChoices=false}){Text("关闭")}})
    if(confirm && inspected && !options.isEmpty)
        RouteDownloadConfirmation(course,courseId,options,roadState){confirm=false}
}

internal fun departureRoads(roads:RouteRoadInspection?):RouteOfflineOptions? {
    if(roads==null || roads.catalogUnavailable || RouteTileCoverage.UNVERIFIED in roads.coverage.values)return null
    return routeOfflineOptions(roads,null,roads.installedRegions).takeUnless {it.isEmpty}
}

/** The start action stays independent of both inspection and download. */
@Composable internal fun RidePreparationRoads(course:BikeCourse,courseId:String) {
    val roads=rememberRouteRoadInspection(course)
    val options=remember(roads){departureRoads(roads)} ?: return
    val app=LocalContext.current.applicationContext
    val maps=remember(app){OfflineMaps.get(app)}
    val roadState by maps.importState.collectAsState()
    val transfer by RoutePreparations.state.collectAsState()
    val heightState by terrainTransfers.state.collectAsState()
    val ours=transfer.belongsTo(course,courseId)
    val preparing=transfer.running && ours
    val busy=transfer.running || roadState.running || heightState.running
    var confirm by rememberSaveable {mutableStateOf(false)}
    val missing=options.regions.singleOrNull()?.let {"沿途缺少${it.name}地图"}
        ?: "沿途缺少 ${options.regions.size} 个地区的地图"
    Row(Modifier.fillMaxWidth().padding(start=56.dp),verticalAlignment=Alignment.CenterVertically) {
        val total=roadState.total ?: 0L
        val progress=if(roadState.running && total>0)" · ${(100L*roadState.read/total).coerceIn(0,100)}%" else ""
        Label(when {
            preparing -> transfer.stage.ifBlank {"正在准备地图"}+progress
            ours && transfer.result.isNotBlank() -> transfer.result
            else -> missing
        },Modifier.weight(1f))
        if(preparing)TextButton(onClick={RoutePreparations.cancel(course,courseId)}){Text("取消准备")}
        else TextButton(enabled=!busy,onClick={confirm=true}){
            RoadSymbol(RoadIcon.Download,LocalContentColor.current,Modifier.size(17.dp))
            Spacer(Modifier.width(4.dp))
            Text("补齐地图")
        }
    }
    if(confirm && !busy)RouteDownloadConfirmation(course,courseId,options,roadState){confirm=false}
}

@Composable private fun RouteDownloadConfirmation(course:BikeCourse,courseId:String?,
    options:RouteOfflineOptions,roadState:MapImportState,close:()->Unit) {
    val app=LocalContext.current.applicationContext
    val maps=remember(app){OfflineMaps.get(app)}
    val store=remember(app){TerrainElevationStore(app)}
    RoutePreparationDialog(options,roadState,close) { regions,withHeight,mirror ->
        close()
        RoutePreparations.start(course,courseId) { stage->
            val errors=prepareRouteParts(regions,withHeight,{region->
                stage("检查${region.name}底图")
                val latest=maps.packs()
                if(maps.downloadedRegion(region,latest)==null) {
                    val inspection=maps.inspectRoads(app,course,latest)
                    if(!inspection.complete && (region in inspection.missingRegions || inspection.catalogUnavailable)) {
                        stage("准备${region.name}底图")
                        val result=awaitTransfer(maps.startRouteDownload(region,mirror))
                        if(result.readyId==null)throw IOException(result.result)
                    } else if(inspection.error!=null)throw IOException(inspection.error)
                }
            },{
                stage("准备沿线高程")
                val refreshed=store.inspect(course,courseId)
                if(!refreshed.canDownload)throw IOException(refreshed.issue ?: "无法获取沿线高程。")
                if(refreshed.missingTiles>0) {
                    val request=terrainTransfers.start(course,refreshed.missingTiles,courseId) {progress->store.download(refreshed,progress)}
                        ?: throw IOException("另一项高程任务正在进行。")
                    awaitTransfer(request)
                }
            })
            if(errors.isNotBlank() || regions.isEmpty())errors else {
                stage("核对沿线覆盖")
                val installed=maps.packs()
                val final=maps.inspectRoads(app,course,installed)
                remainingRoadNotice(final,final.installedRegions)
                    ?: if(final.complete)"" else "所选地区已处理，沿线还有未覆盖路段。"
            }
        }
    }
}

@Composable private fun PreparationRow(icon:RoadIcon,title:String,status:String,preview:(()->Unit)?) {
    Row(Modifier.fillMaxWidth().heightIn(min=56.dp),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        RoadSymbol(icon,rc.green,Modifier.size(22.dp))
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)) {
            Text(title,color=rc.ink,style=MaterialTheme.typography.titleSmall)
            Label(status)
        }
        if(preview!=null)TextButton(onClick=preview){Text("预览")}
    }
}

@Composable private fun RoutePreparationDialog(options:RouteOfflineOptions,transfer:MapImportState,
    close:()->Unit,start:(List<MapRegion>,Boolean,Boolean)->Unit) {
    val regions=options.regions
    var chosen by rememberSaveable(regions){mutableStateOf<List<String>>(regions.map {it.slug})}
    var height by rememberSaveable(options.elevation!=null){mutableStateOf(options.elevation!=null)}
    var mirror by rememberSaveable {mutableStateOf(transfer.usedMirror && transfer.retryRegion in regions)}
    // A failed installation can retain a complete file. Resume it before opening another province.
    val selected=regions.filter {it.slug in chosen}.sortedByDescending {it==transfer.retryRegion}
    val bytes=selected.sumOf {it.downloadBytes(transfer.retryInstall && transfer.retryRegion==it)}+
        (options.elevation?.estimatedDownloadBytes?.takeIf {height} ?: 0L)
    AlertDialog(onDismissRequest=close,title={Text("准备离线资料")},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(4.dp)) {
            regions.forEach { region->
                val retained=transfer.retryInstall && transfer.retryRegion==region
                val detail=when {
                    !retained -> "道路与地名 · 约 "+mapSize(region.bundleBytes)
                    region.poiBytes>0 -> "道路已下载，地名约 "+mapSize(region.poiBytes)
                    else -> "已下载，待安装"
                }
                PreparationChoice(region.name+"地图",detail,
                    region.slug in chosen) {checked->
                    chosen=if(checked)chosen+region.slug else chosen-region.slug
                }
            }
            options.elevation?.let {info->PreparationChoice("沿线高程","约 "+mapSize(info.estimatedDownloadBytes),height){height=it}}
            HorizontalDivider(color=rc.line)
            if(!transfer.retryInstall && transfer.retryRegion in selected)
                PreparationChoice("使用备用下载源","地区地图",mirror){mirror=it}
            Label("预计下载 "+mapSize(bytes))
        }
    },confirmButton={TextButton(enabled=selected.isNotEmpty() || height,onClick={start(selected,height,mirror)}){Text("开始准备")}},
        dismissButton={TextButton(onClick=close){Text("取消")}})
}

@Composable private fun PreparationChoice(title:String,detail:String,selected:Boolean,select:(Boolean)->Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min=52.dp).toggleable(value=selected,role=Role.Checkbox,onValueChange=select),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        Checkbox(checked=selected,onCheckedChange=null)
        Column(Modifier.weight(1f)){Text(title,color=rc.ink);Label(detail)}
    }
}
