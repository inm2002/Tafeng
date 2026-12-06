package cn.roadmeter

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.math.*

internal class TerrainSelectionController {
    var read: (((TerrainBounds?) -> Unit) -> Unit)? = null
}

private fun normalizedLon(lon: Double) = ((lon + 540.0) % 360.0) - 180.0

internal fun cityTerrainBounds(center: RoutePoint): TerrainBounds {
    val dy = Math.toDegrees(12_000.0 / 6_371_000.0)
    val dx = dy / cos(Math.toRadians(center.lat)).coerceAtLeast(.01)
    return TerrainBounds(normalizedLon(center.lon-dx), (center.lat-dy).coerceAtLeast(-85.05112878),
        normalizedLon(center.lon+dx), (center.lat+dy).coerceAtMost(85.05112878))
}

private fun TerrainBounds.midpoint() = RoutePoint((south+north)/2,
    normalizedLon(west + ((east-west+360)%360)/2))

private fun TerrainTile.centerPoint() = RoutePoint(
    Math.toDegrees(atan(sinh(Math.PI * (1.0 - 2.0 * (y + .5) / 4096)))),
    (x + .5) * 360.0 / 4096 - 180)

private fun Throwable.areaError(fallback: String): String =
    message?.takeIf { it.any { c -> c.code in 0x4e00..0x9fff } } ?: fallback

@Composable internal fun RegionTerrainPanel(region:MapRegion?, title:String, center:RoutePoint?,
    tiles:Set<TerrainTile>, inventory:TerrainInventory, library:CourseLibrary,
    areaRegionId:String?=region?.slug, centerLabel:String?=null, visibleAreas:List<TerrainArea>?=null) {
    val ctx = LocalContext.current.applicationContext
    val store = remember(ctx) { TerrainElevationStore(ctx) }
    val scope = rememberCoroutineScope()
    val transfer by terrainTransfers.state.collectAsState()
    val areas = visibleAreas ?: remember(inventory,areaRegionId) { inventory.areas.filter { it.regionId==areaRegionId } }
    val usable = remember(inventory,tiles) { tiles.intersect(inventory.usable) }
    var picking by remember(areaRegionId,title) { mutableStateOf(false) }
    var draft by remember(areaRegionId,title) { mutableStateOf<TerrainArea?>(null) }
    var refreshRequested by remember { mutableStateOf(false) }
    var remove by remember(areaRegionId,title) { mutableStateOf<TerrainArea?>(null) }
    var preview by remember(areaRegionId,title) { mutableStateOf<Set<TerrainTile>?>(null) }
    var error by remember(areaRegionId,title) { mutableStateOf("") }
    var lastRequest by remember(areaRegionId,title) { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf(false) }
    val mapCenter=center ?: areas.firstOrNull()?.bounds?.midpoint() ?: usable.firstOrNull()?.centerPoint()

    fun select(bounds:TerrainBounds,name:String) {
        val new=TerrainArea(UUID.randomUUID().toString(),name,bounds,areaRegionId)
        refreshRequested=false
        draft=areas.firstOrNull { it.tiles.isNotEmpty() && it.tiles==new.tiles } ?: new
        error=""
    }
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            Section("地形高程")
            Spacer(Modifier.weight(1f))
            if(usable.isNotEmpty())TextButton(onClick={preview=usable}) { Text("查看覆盖") }
        }
        Label(if(usable.isEmpty()) "未下载" else "已有部分覆盖 · ${mapSize(usable.sumOf { inventory.sizes[it] ?: 0L })}")
        Label("可在地图上选择常骑范围，用于查看地形和预计爬升。")
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick={picking=true},enabled=!removing && !transfer.running) { Text("地图框选") }
            if(center!=null && !centerLabel.isNullOrBlank()) TextButton(onClick={
                select(cityTerrainBounds(center),"${centerLabel}周边")
            },enabled=!removing && !transfer.running){ Text("${centerLabel}周边") }
        }
        for(area in areas) key(area.id) {
            val missing=area.tiles.count { it !in inventory.usable }
            val ours=transfer.areaId==area.id
            HorizontalDivider(color=rc.line)
            Row(verticalAlignment=Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(area.name,color=rc.ink,style=MaterialTheme.typography.titleSmall)
                    Label(when {
                        ours && transfer.running -> transfer.progressLabel
                        missing==area.tiles.size -> "未下载"
                        missing==0 -> "已保存"
                        else -> "已下载 ${(area.tiles.size-missing)*100/area.tiles.size}% · 待补齐"
                    })
                }
                TextButton(onClick={preview=area.tiles}) { Text("查看范围") }
            }
            Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                if(ours && transfer.running)TextButton(onClick=terrainTransfers::cancel) {Text("取消下载")}
                else {
                    TextButton(onClick={refreshRequested=missing==0;draft=area},enabled=!transfer.running && !removing) {
                        Text(when(missing){0->"更新";area.tiles.size->"下载";else->"补齐下载"})
                    }
                    TextButton(onClick={remove=area},enabled=!transfer.running && !removing){Text("移除")}
                }
            }
        }
        if(transfer.running && areas.none { it.id==transfer.areaId }) Label(
            if(transfer.areaId!=null)"正在保存高程范围…" else "正在下载路书高程。")
        if(!transfer.running && transfer.areaId!=null && (areas.any { it.id==transfer.areaId } || transfer.areaId==lastRequest) &&
            transfer.message.isNotEmpty() && transfer.message!="范围高程已保存。") Label(transfer.message)
        if(error.isNotEmpty())Label(error,color=rc.warning)
    }
    if(picking) TerrainAreaMap("地图框选",mapCenter,usable,true,{picking=false}) { bounds ->
        val prefix=centerLabel ?: title
        val name=generateSequence(1) { it+1 }.map { "${prefix}范围 $it" }.first { suggestion->areas.none { it.name==suggestion } }
        select(bounds,name)
    }
    preview?.let { selected -> TerrainAreaMap("高程覆盖",null,selected,false,{preview=null}){} }
    draft?.let { area ->
        val saved=areas.any { it.id==area.id }
        AreaDownloadConfirmation(area,region,center?.takeUnless { centerLabel.isNullOrBlank() },saved,refreshRequested,store,{draft=null}) { chosen,plan,refresh ->
            if(saved && plan.missingTiles==0 && !refresh) {
                draft=null;picking=false
                return@AreaDownloadConfirmation
            }
            val job=terrainTransfers.startArea(chosen.id,if(refresh)plan.totalTiles else plan.missingTiles) { progress ->
                val checked=if(chosen==area)plan else store.inspect(chosen)
                if(refresh)store.refresh(checked,progress) else store.download(checked,progress)
            }
            if(job!=null) {lastRequest=chosen.id;draft=null;picking=false;error=""}
            else {draft=null;error="已有高程下载正在进行。"}
        }
    }
    remove?.let { target ->
        val item=remember(target,inventory) { inventory.removalForArea(target.id) }
        AlertDialog(onDismissRequest={remove=null},title={Text("移除「${target.name}」？")},
            text={Text(buildString {
                append("将释放 ${mapSize(item.estimatedBytes)}。")
                if(item.shared>0)append("与其他路书或地区共用的 ${item.shared} 个图块会保留。")
            })},dismissButton={TextButton(onClick={remove=null}){Text("取消")}},
            confirmButton={TextButton(onClick={
                remove=null;removing=true
                scope.launch {
                    try { store.remove(library,item);error="" }
                    catch(e:CancellationException){throw e}
                    catch(e:Exception){error=e.areaError("移除未完成，请重试。")}
                    finally {removing=false}
                }
            }){Text("移除")}})
    }
}

@Composable private fun AreaDownloadConfirmation(area:TerrainArea,region:MapRegion?,cityCenter:RoutePoint?,saved:Boolean,refreshRequested:Boolean,store:TerrainElevationStore,
    close:()->Unit,submit:(TerrainArea,TerrainPlan,Boolean)->Unit) {
    val ctx=LocalContext.current.applicationContext
    var name by remember(area) {mutableStateOf(area.name)}
    var plan by remember(area) {mutableStateOf<TerrainPlan?>(null)}
    var error by remember(area) {mutableStateOf<String?>(null)}
    LaunchedEffect(area,region,saved) {
        try {
            if(!saved && region!=null && area.manifest.issue==null) {
                val center=area.bounds.midpoint()
                // Catalog coastlines are generalized. Honour the verified city centre near the initial camera.
                val byCity=cityCenter!=null && weatherDistanceKm(center.lat,center.lon,cityCenter.lat,cityCenter.lon)<2
                if(!byCity) {
                    val possible=withContext(Dispatchers.IO) { recommendedRegions(ctx,BikeCourse("",listOf(listOf(center,center)))) }
                    if(region !in possible) {error="框选中心不在${region.name}，请移动地图重新选择。";return@LaunchedEffect}
                }
            }
            plan=store.inspect(area)
        } catch(e:CancellationException){throw e}
        catch(e:Exception){error=e.areaError("无法检查所选范围，请重试。")}
    }
    val estimate=plan
    val refresh=saved && refreshRequested && estimate?.missingTiles==0
    val alreadySaved=saved && !refresh && estimate?.missingTiles==0
    val issue=error ?: estimate?.issue
    AlertDialog(onDismissRequest=close,title={Text(when {refresh->"更新范围高程";alreadySaved->"范围已保存";else->"保存范围高程"})},
        text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            if(saved)Text(area.name) else OutlinedTextField(name,{name=it.take(60)},label={Text("范围名称")},singleLine=true)
            if(issue!=null)Label(issue,color=rc.warning) else if(estimate==null)Label("正在检查本地覆盖…")
            else {
                Label("范围内共 ${estimate.totalTiles} 个图块，已有 ${estimate.totalTiles-estimate.missingTiles} 个。")
                Label(when {
                    refresh -> "重新下载预计使用 ${mapSize(estimate.estimatedRefreshBytes)}。"
                    alreadySaved -> "该范围的高程已可离线使用。"
                    estimate.missingTiles==0 -> "此范围已有完整高程，保存无需下载。"
                    else -> "需下载 ${estimate.missingTiles} 个图块，预计 ${mapSize(estimate.estimatedDownloadBytes)}。"
                })
            }
        }},dismissButton={TextButton(onClick=close){Text("取消")}},
        confirmButton={TextButton(enabled=name.isNotBlank() && issue==null && estimate?.canDownload==true,
            onClick={estimate?.let{submit(area.copy(name=name.trim()),it,refresh)}}){
            Text(when {refresh->"更新";alreadySaved->"完成";estimate?.missingTiles==0->"保存范围";else->"下载高程"})}})
}

@Composable private fun TerrainAreaMap(title:String,center:RoutePoint?,coverage:Set<TerrainTile>,selecting:Boolean,
    close:()->Unit,onPick:(TerrainBounds)->Unit) {
    val controller=remember {TerrainSelectionController()}
    var waiting by remember {mutableStateOf(false)}
    Dialog(onDismissRequest=close,properties=DialogProperties(usePlatformDefaultWidth=false,decorFitsSystemWindows=false)) {
        Column(Modifier.fillMaxSize().background(rc.bg).safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().heightIn(min=52.dp),verticalAlignment=Alignment.CenterVertically) {
                IconButton(onClick=close){RoadSymbol(RoadIcon.ChevronLeft,contentDescription="返回地区详情")}
                Section(title)
            }
            MapSurface(if(selecting)"terrain-select" else "terrain-library",emptyList(),
                Modifier.fillMaxWidth().weight(1f),focus=center,terrainSelection=if(selecting)controller else null,
                terrainCoverage=coverage)
            Column(Modifier.fillMaxWidth().padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                if(selecting) {
                    Label(if(waiting)"地图正在加载，请稍后再试。" else "拖动或缩放地图，让方框覆盖要保存的范围。")
                    Action("使用此范围",{
                        val read=controller.read
                        if(read==null)waiting=true else read { bounds ->
                            waiting=bounds==null
                            if(bounds!=null)onPick(bounds)
                        }
                    },Modifier.fillMaxWidth(),true)
                } else Label("实线为已有高程，虚线为待下载范围。")
            }
        }
    }
}
