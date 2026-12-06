package cn.roadmeter

import android.content.Context
import android.content.SharedPreferences
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

private fun coord(value: Double, positive: String, negative: String) =
    String.format(Locale.US, "%.2f°%s", kotlin.math.abs(value), if (value >= 0) positive else negative)

@Composable internal fun rememberMapSources(p:SharedPreferences):MapSources {
    var choice by remember(p) {mutableStateOf(mapSources(p))}
    DisposableEffect(p) {
        val listener=SharedPreferences.OnSharedPreferenceChangeListener {_,key->
            if(key==null || key=="mapSource" || key==PREFER_OFFLINE_MAP || key=="lastOfflineMap" || key=="lastOnlineMap") choice=mapSources(p)
        }
        p.registerOnSharedPreferenceChangeListener(listener)
        choice=mapSources(p)
        onDispose {p.unregisterOnSharedPreferenceChangeListener(listener)}
    }
    return choice
}

@Composable internal fun rememberMapClarity(p:SharedPreferences):MapClarity {
    fun read()=MapClarity.from(p.getString(MapClarity.preference,null))
    var choice by remember(p){mutableStateOf(read())}
    DisposableEffect(p) {
        val listener=SharedPreferences.OnSharedPreferenceChangeListener {_,key->if(key==null || key==MapClarity.preference)choice=read()}
        p.registerOnSharedPreferenceChangeListener(listener)
        choice=read()
        onDispose {p.unregisterOnSharedPreferenceChangeListener(listener)}
    }
    return choice
}

@Composable private fun ClarityOptions(p:SharedPreferences) {
    ClarityOptions(rememberMapClarity(p)) { p.edit().putString(MapClarity.preference,it.name).apply() }
}

@Composable private fun ClarityOptions(choice: MapClarity, change: (MapClarity) -> Unit) {
    Section("矢量底图清晰度")
    Choices(MapClarity.entries.map { it.label }, choice.ordinal, { change(MapClarity.entries[it]) })
    Label(when(choice) {
        MapClarity.AUTO -> "按屏幕密度绘制。"
        MapClarity.STANDARD -> "优先保持拖动流畅，适合较慢的手机。"
        MapClarity.HIGH -> "提高路名和线条的绘制分辨率。"
    }+" 栅格地图使用原图分辨率。")
}

@Composable internal fun OfflineMapPreview(pack:OfflineMapPack,course:BikeCourse?=null,back:()->Unit) {
    var details by rememberSaveable(pack.id) {mutableStateOf(false)}
    SettingsFrame(pack.name,back,action={
        IconButton(onClick={details=true}) {RoadSymbol(RoadIcon.Info,contentDescription="地图详情")}
    }) {
        Column(Modifier.fillMaxSize()) {
            MapSurface("area",emptyList(),Modifier.weight(1f).fillMaxWidth(),pack=pack.id,plannedCourse=course)
            Surface(color=rc.surface) {
                Row(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    Text("已下载 · "+mapSize(pack.bytes),
                        Modifier.weight(1f),color=rc.muted,fontSize=13.sp)
                }
            }
        }
    }
    if(details) AlertDialog(onDismissRequest={details=false},title={Text("地图详情")},text={
        Column(Modifier.heightIn(max=420.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Text(pack.name)
            Label((if (pack.mapsforge) "Mapsforge 矢量地图" else "MBTiles 栅格地图") +
                " · 缩放 ${pack.minZoom}–${pack.maxZoom} · "+mapSize(pack.bytes))
            Label(if (pack.mapsforge) "地图样式：踏风标准，随应用切换日夜" else "地图样式：地图包原图")
            Label("覆盖范围 "+coord(pack.west,"E","W")+" – "+coord(pack.east,"E","W")+"，"+
                coord(pack.south,"N","S")+" – "+coord(pack.north,"N","S"))
            if(pack.attribution.isNotBlank())Label(pack.attribution)
        }
    },confirmButton={TextButton(onClick={details=false}) {Text("完成")}})
}

@Composable private fun RegionPriority(packs: List<OfflineMapPack>, selected: String?, choose: (String?) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val preferred = packs.firstOrNull { it.id == selected }
    Row(Modifier.fillMaxWidth().clickable(onClickLabel="选择重叠区域使用的底图") { expanded = true }
        .heightIn(min=50.dp), verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        Text("重叠区域用哪张地图", Modifier.weight(1f), color=rc.ink, fontWeight=FontWeight.SemiBold)
        Box(Modifier.widthIn(max = 200.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically, horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                Text(preferred?.name ?: "按位置自动", Modifier.weight(1f, fill=false), color=rc.green,
                    fontSize=14.sp, maxLines=2, overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                RoadChevron(rc.green, up=expanded)
            }
            DropdownMenu(expanded, onDismissRequest={ expanded=false }, modifier=Modifier.heightIn(max=320.dp)) {
                DropdownMenuItem(text={Text("按位置自动")}, trailingIcon={
                    if(preferred==null) RoadSymbol(RoadIcon.Check,rc.green,Modifier.size(18.dp))
                }, onClick={ expanded=false; choose(null) })
                packs.forEach { pack ->
                    DropdownMenuItem(text={Text(pack.name)}, trailingIcon={
                        if(pack.id==selected) RoadSymbol(RoadIcon.Check,rc.green,Modifier.size(18.dp))
                    }, onClick={ expanded=false; choose(pack.id) })
                }
            }
        }
    }
    Label("同一位置有多份地图时优先使用所选地区。超出范围后自动选择当地地图。")
}

@Composable internal fun rememberRouteRoadInspection(course:BikeCourse?,refresh:Int=0):RouteRoadInspection? {
    val app=LocalContext.current.applicationContext
    val maps=remember(app){OfflineMaps.get(app)}
    val revision by maps.catalogRevision.collectAsState()
    val state=remember(course,revision,refresh){mutableStateOf<RouteRoadInspection?>(null)}
    LaunchedEffect(course,revision,refresh) {
        if(course!=null)state.value=try {withContext(Dispatchers.IO){maps.inspectRoads(app,course,maps.packs())}}
            catch(e:CancellationException){throw e}
            catch(_:Exception){RouteRoadInspection(emptyMap(),false,error="暂时无法检查底图")}
    }
    return state.value
}

@Composable private fun InstalledMapRow(pack:OfflineMapPack,title:String,caption:String,preview:()->Unit,
    busy:Boolean,update:(()->Unit)?=null,remove:(()->Unit)?=null,updateLabel:String="更新地区地图") {
    var options by remember(pack.id) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        Row(Modifier.weight(1f).clickable(onClickLabel="预览$title",onClick=preview).heightIn(min=56.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            RoadSymbol(RoadIcon.Layers,rc.green,Modifier.size(20.dp))
            Column(Modifier.weight(1f)) {
                Text(title,color=rc.ink,fontWeight=FontWeight.SemiBold)
                Label(caption)
            }
            if(remove==null)RoadSymbol(RoadIcon.ChevronRight,rc.muted,Modifier.size(14.dp))
        }
        if(remove!=null)Box {
            IconButton(enabled=!busy,onClick={options=true}){RoadSymbol(RoadIcon.More,contentDescription="${title}地图操作")}
            DropdownMenu(options,{options=false}){
                if(update!=null)DropdownMenuItem(text={Text(updateLabel)},onClick={options=false;update()})
                DropdownMenuItem(text={Text("移除地图包")},onClick={options=false;remove()})
            }
        }
    }
}

@Composable internal fun OfflineMapsScreen(onBack: () -> Unit, course:BikeCourse?=null, courseId:String?=null) {
    val context=LocalContext.current.applicationContext
    val maps=remember(context){OfflineMaps.get(context)}
    val prefs=remember(context){context.getSharedPreferences("settings",Context.MODE_PRIVATE)}
    val sources=rememberMapSources(prefs)
    val preferredRegion=sources.preferredRegionId
    val catalogRevision by maps.catalogRevision.collectAsState()
    val terrainRevision by TerrainElevationStore.revision.collectAsState()
    val state by maps.importState.collectAsState()
    val store=remember(context){TerrainElevationStore(context)}
    val library=remember(context){CourseLibrary(context)}
    val scope=rememberCoroutineScope()
    var revision by remember { mutableIntStateOf(0) }
    var placesOpen by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var selectedKey by rememberSaveable { mutableStateOf<String?>(null) }
    var cityName by rememberSaveable { mutableStateOf<String?>(null) }
    var usage by rememberSaveable { mutableStateOf(false) }
    var openedRoute by rememberSaveable { mutableStateOf<String?>(null) }
    var regionSlug by rememberSaveable { mutableStateOf<String?>(null) }
    var mirror by rememberSaveable { mutableStateOf(false) }
    var preview by rememberSaveable { mutableStateOf<OfflineMapPack?>(null) }
    var terrainPreview by rememberSaveable { mutableStateOf(false) }
    var remove by remember { mutableStateOf<OfflineMapPack?>(null) }
    var deleteError by remember { mutableStateOf(false) }
    var missingRegion by remember { mutableStateOf(false) }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri!=null) { placesOpen=false;maps.beginImport(uri) }
    }
    val importMap={picker.launch(arrayOf("*/*"))}
    val roadData by produceState<Result<List<OfflineMapPack>>?>(null,catalogRevision,revision) {
        value=withContext(Dispatchers.IO) { try { Result.success(maps.packs()) }
            catch(e:CancellationException){throw e} catch(e:Exception){Result.failure(e)} }
    }
    val packs=roadData?.getOrNull().orEmpty()
    val roads=rememberRouteRoadInspection(course,revision)
    val terrain=key(revision){rememberTerrainInspection(course,courseId)}
    if(terrainPreview && course!=null) {
        val back={terrainPreview=false}
        BackHandler(onBack=back)
        SettingsFrame("沿线高程",back) {
            Column(Modifier.fillMaxSize()) {
                MapSurface("terrain",course.segments,Modifier.weight(1f).fillMaxWidth())
                Label("实线为已下载，虚线为待下载。",Modifier.padding(horizontal=16.dp,vertical=10.dp))
            }
        }
        return
    }
    preview?.let { pack ->
        val back={preview=null}
        BackHandler(onBack=back)
        OfflineMapPreview(pack,course,back)
        return
    }
    if(course!=null) {
        BackHandler(onBack=onBack)
        SettingsFrame("沿途离线地图",onBack) {
            RouteOfflinePreparation(course,courseId,roads,terrain,maps,packs,{preview=it},{terrainPreview=true},importMap,{revision++})
        }
        return
    }
    val geo by produceState<Result<MapRegionIndex>?>(null,revision) {
        value=withContext(Dispatchers.IO) {runCatching { MapRegionIndex.load(context) }}
    }
    val cities by produceState<List<OfflineCity>>(emptyList(),revision) {
        value=withContext(Dispatchers.IO){readOfflineCities(context)}
    }
    val elevation by produceState<Result<TerrainInventory>?>(null,terrainRevision,revision) {
        value=try { Result.success(store.inventory(library)) }
            catch(e:CancellationException){throw e} catch(e:Exception){Result.failure(e)}
    }
    val inventory=elevation?.getOrNull()
    val index=geo?.getOrNull()
    val places by produceState<List<OfflinePlace>?>(null,packs,inventory,index) {
        if(index!=null) value=withContext(Dispatchers.Default) {
            offlinePlaces(packs,inventory ?: TerrainInventory(emptyMap(),emptySet(),emptyList()),maps::downloadOrigin,index)
        }
    }
    val overlap by produceState<List<OfflineMapPack>>(emptyList(),packs,usage) {
        value=if(usage && packs.size>1)try {maps.overlapping(packs)}
            catch(e:CancellationException){throw e} catch(_:Exception){emptyList()} else emptyList()
    }
    openedRoute?.let { id ->
        val detail by produceState<Result<BikeCourse?>?>(null,id,revision) {
            value=withContext(Dispatchers.IO) {runCatching {library.loadForNavigation(context,id)}}
        }
        val route=detail?.getOrNull()
        val back={openedRoute=null}
        if(route!=null) OfflineMapsScreen(back,course=route,courseId=id)
        else {
            BackHandler(onBack=back)
            SettingsFrame("沿途离线地图",back) {Page {
                Label(if(detail==null)"正在读取路书…" else "暂时无法读取这条路书。")
                if(detail!=null)TextButton(onClick={revision++}){Text("重新读取")}
            }}
        }
        return
    }
    val catalogRegion=mapRegions.firstOrNull { it.slug==selectedKey }
    val place=places?.firstOrNull { it.key==selectedKey } ?: catalogRegion?.let {
        OfflinePlace(it.slug,it.name,it,center=index?.center(it))
    }
    val downloadSource:(MapRegion,Boolean)->Unit={region,useMirror->mirror=useMirror;regionSlug=region.slug}
    when {
        selectedKey!=null -> {
            val back={selectedKey=null;cityName=null;deleteError=false}
            BackHandler(onBack=back)
            val city=cities.firstOrNull { it.name==cityName && it.region==place?.region }
            SettingsFrame(city?.let { "${it.region.name} · ${it.name}" } ?: place?.title ?: "地区地图",back) {
                Page {
                    if(place!=null) {
                        Panel {
                            Section("道路地图")
                            if(roadData?.isFailure==true) {
                                Label("暂时无法读取道路地图。")
                                TextButton(onClick={revision++}){Text("重新读取")}
                            } else if(roadData==null) Label("正在读取道路地图…")
                            else {
                                if(place.packs.isEmpty()) Label(if(place.region==null)"可以从手机导入地图文件。"
                                    else "下载${place.region.name}地区包后，可离线查看道路和地名。")
                                place.packs.forEachIndexed { i,pack ->
                                    if(i>0)HorizontalDivider(color=rc.line)
                                    val origin=maps.downloadOrigin(pack)
                                    val namedImport=place.region?.takeIf { origin==null && pack.mapsforge && pack.namesRegion(it) }
                                    val edition=origin ?: namedImport
                                    InstalledMapRow(pack,origin?.let {it.name+"地区包"} ?: pack.name,
                                        (if(origin!=null)"地区下载" else "本地文件")+" · "+mapSize(pack.bytes),{preview=pack},state.running,
                                        update=edition?.let { {regionSlug=it.slug} },remove={remove=pack},
                                        updateLabel=if(origin==null)"下载地区版道路地图" else "更新地区地图")
                                }
                                place.region?.takeIf {region->place.packs.none { maps.downloadOrigin(it)==region || it.mapsforge && it.namesRegion(region) }}?.let { region ->
                                    OutlinedButton(enabled=!state.running,onClick={regionSlug=region.slug}) {
                                        Text("下载${region.name}道路地图 · 约 ${region.approximateMb} MB")
                                    }
                                }
                                if(place.region==null && place.packs.isEmpty())TextButton(onClick=importMap){Text("从文件导入道路地图")}
                            }
                            if(deleteError)Label("未能移除此地图包，请重试。",color=rc.warning)
                        }
                        RoadTransferStatus(state,maps,downloadSource)
                        Panel {
                            if(inventory==null) {
                                Section("地形高程")
                                Label(if(elevation?.isFailure==true)"暂时无法读取高程。" else "正在检查高程…")
                                if(elevation?.isFailure==true)TextButton(onClick={revision++}){Text("重新读取")}
                            } else {
                                val coverageTiles=remember(place,inventory){place.coverageTiles(inventory)}
                                RegionTerrainPanel(place.region,place.title,city?.center ?: place.center ?: place.region?.let { index?.center(it) },
                                    coverageTiles,inventory,library,place.key,city?.name,visibleAreas=place.areas)
                                val cleanup=remember(inventory,place.tiles){inventory.removalForTiles(place.tiles)}
                                if(cleanup.canRemove)TerrainRemoveAction(store,library,cleanup)
                            }
                        }
                        val associated=remember(inventory,place.tiles) {
                            inventory?.routes.orEmpty().filter { route -> route.tiles.any(place.tiles::contains) || route.savedTiles.orEmpty().any(place.tiles::contains) }
                        }
                        if(associated.isNotEmpty())Panel {
                            var expanded by rememberSaveable(place.key){mutableStateOf(false)}
                            TextButton(onClick={expanded=!expanded}){Text(if(expanded)"收起关联路书" else "查看关联路书（${associated.size}）")}
                            if(expanded)associated.forEach { route ->
                                SettingLink(route.entry.name,if(route.managed)"已为路书保存高程" else "使用此地已有高程",
                                    {openedRoute=route.entry.id},compact=true)
                            }
                        }
                    } else {
                        Label(if(places==null)"正在读取地区…" else "这里的离线数据已移除。")
                    }
                }
            }
        }
        usage -> {
            val back={usage=false}
            BackHandler(onBack=back)
            SettingsFrame("地图使用方式",back) {Page {
                Panel {
                    Toggle("优先使用离线地图",if(sources.preferOffline)
                        "优先使用本机道路地图，超出覆盖范围时使用在线地图。"
                    else "优先使用在线地图，网络不佳时使用本机道路地图。",
                        sources.preferOffline,maps::setPreferOffline)
                    if(overlap.isNotEmpty()) {
                        HorizontalDivider(color=rc.line)
                        RegionPriority(overlap,preferredRegion) { id ->
                            missingRegion=!maps.preferRegion(id)
                            if(missingRegion)revision++
                        }
                        if(missingRegion)Label("所选地图已移除，请重新选择。",color=rc.warning)
                    }
                }
                Panel {ClarityOptions(prefs)}
            }}
        }
        placesOpen -> OfflinePlacePicker(query,{query=it},cities,places.orEmpty(),importMap,{region,city->
            selectedKey=region.slug;cityName=city?.name
        },{placesOpen=false})
        else -> {
            BackHandler(onBack=onBack)
            SettingsFrame("离线地图",onBack) {
                Page {
                    Action("添加离线地图",{query="";placesOpen=true},Modifier.fillMaxWidth(),primary=true)
                    RoadTransferStatus(state,maps,downloadSource)
                    Panel {
                        Section("我的地区")
                        if(listOf(roadData?.isFailure,elevation?.isFailure,geo?.isFailure).any { it==true }) {
                            Label("部分离线数据暂时无法读取。",color=rc.warning)
                            TextButton(onClick={revision++}){Text("重新检查")}
                        }
                        val local=places.orEmpty()
                        if(local.isEmpty()) {
                            if(roadData==null || elevation==null || places==null)Label("正在读取本机地图…")
                            else if(roadData?.isSuccess==true && elevation?.isSuccess==true && geo?.isSuccess==true)
                                Label("尚未保存地区。添加常骑的地方后，这里会显示道路地图和高程的下载情况。")
                        } else local.forEachIndexed { i,item ->
                            if(i>0)HorizontalDivider(color=rc.line)
                            PlaceRow(item,inventory){selectedKey=item.key;cityName=null}
                        }
                    }
                    Panel {SettingLink("地图使用方式",if(sources.preferOffline)"离线优先" else "在线优先 · 弱网使用离线地图",
                        {usage=true},RoadIcon.Settings,compact=true)}
                }
            }
        }
    }
    val region=mapRegions.firstOrNull {it.slug==regionSlug}
    if(region!=null) RegionDownloadDialog(region,mirror,maps,maps.downloadedRegion(region,packs)!=null,
        state.retryRegion.takeIf {state.retryInstall},state.usedMirror,{regionSlug=null}) {useMirror ->
        mirror=useMirror;regionSlug=null;maps.beginDownload(region,useMirror)
    }
    remove?.let { pack ->
        val impacts by key(pack.id,catalogRevision,revision){
            produceState<Result<List<Pair<String,RoadRemoval>>>?>(null) {
                value=try {Result.success(withContext(Dispatchers.IO){
                    val local=maps.packs()
                    library.list().mapNotNull {entry->
                        val result=try {
                            library.loadForNavigation(context,entry.id)?.let {
                                maps.inspectRoads(context,it,local,pack.id).removal
                            }
                        } catch(e:CancellationException){throw e} catch(_:Exception){null}
                        val impact=result ?: RoadRemoval(false,false,true,"覆盖待核实",emptyList())
                        if(impact.used || impact.uncertain)entry.name to impact else null
                    }
                })} catch(e:CancellationException){throw e} catch(e:Exception){Result.failure(e)}
            }
        }
        AlertDialog(onDismissRequest = { remove = null }, title = { Text("移除「${maps.downloadOrigin(pack)?.name ?: pack.name}」？") },
            text = {Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text("将释放 "+mapSize(pack.bytes)+"。路书轨迹和沿线高程会保留。")
                val rows=impacts?.getOrNull()
                when {
                    impacts?.isFailure==true -> {
                        Label("暂时无法核对路书。使用这份地图的路段可能需要重新下载底图。")
                        TextButton(onClick={revision++}) {Text("重新检查")}
                    }
                    rows==null -> Label("正在核对已保存路书的离线底图…")
                    rows.isEmpty()->Label("已保存的路书均未使用此地图包。")
                    else -> {
                        val affected=rows.filter {it.second.lost || it.second.uncertain}.sortedByDescending {it.second.lost}
                        for((name,impact) in affected) {
                            HorizontalDivider(color=rc.line)
                            Text(name,color=rc.ink,fontWeight=FontWeight.SemiBold)
                            Label(if(impact.lost) "移除后 · "+impact.remaining else "部分路段覆盖待核实")
                            if(impact.alternatives.isNotEmpty())Label("保留的沿途底图 · "+impact.alternatives.joinToString("、"))
                        }
                        val retained=rows.filterNot {it.second.lost || it.second.uncertain}
                        if(retained.isNotEmpty()){
                            HorizontalDivider(color=rc.line)
                            Label("${retained.size} 条路书可用其他地图覆盖原有路段。")
                            val alternatives=retained.flatMap {it.second.alternatives}.distinct()
                            if(alternatives.isNotEmpty())Label("保留的底图 · "+alternatives.joinToString("、"))
                        }
                    }
                }
                if(preferredRegion==pack.id)Label("重叠区域将按位置自动选择地图。")
            }},
            confirmButton = { TextButton(enabled=impacts!=null,onClick = {
                remove = null
                scope.launch {
                    deleteError = try {!withContext(Dispatchers.IO) { maps.remove(pack.id) }}
                        catch(e:CancellationException){throw e} catch(_:Exception){true}
                    revision++
                }
            }) { Text("移除") } },
            dismissButton = { TextButton(onClick = { remove = null }) { Text("取消") } })
    }
}

internal fun routeMapCoverageLabel(values:Collection<RouteTileCoverage>?,complete:Boolean):String=when {
    values==null -> "正在检查"
    complete || RouteTileCoverage.COMPLETE in values -> "全线可用"
    RouteTileCoverage.PARTIAL in values && RouteTileCoverage.UNVERIFIED in values -> "部分可用，其余待核实"
    RouteTileCoverage.UNVERIFIED in values -> "覆盖待核实"
    RouteTileCoverage.PARTIAL in values -> "部分路段可用"
    RouteTileCoverage.OVERVIEW in values -> "仅区域概览"
    else -> "未覆盖"
}

@Composable private fun RegionDownloadDialog(region: MapRegion, mirror: Boolean, maps: OfflineMaps, updating:Boolean,
    retained:MapRegion?, retainedMirror:Boolean,
    dismiss: () -> Unit, download: (Boolean) -> Unit) {
    var pendingMirror by rememberSaveable(region.slug) { mutableStateOf(mirror) }
    val disk by produceState<MapDiskSpace?>(null,maps,region.slug) {
        value=withContext(Dispatchers.IO) {
            try { maps.downloadSpace() } catch (_:java.io.IOException) { null } catch (_:RuntimeException) { null }
        }
    }
    val reuse=region==retained && pendingMirror==retainedMirror
    val verb=when { reuse -> "安装"; updating -> "更新"; else -> "下载" }
    AlertDialog(onDismissRequest=dismiss, title={ Text("${verb}${region.name}地图") }, text={
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement=Arrangement.spacedBy(10.dp)) {
            if(reuse) Text("将使用已下载的地图文件继续安装。")
            else {
                Text("下载约 ${region.approximateMb} MB")
                Label(if(disk?.shared==false)
                    "下载位置和应用存储各需预留约 ${mapSize(neededMapSpace(region.estimatedBytes,false))}。"
                    else "下载和安装预计需预留 ${mapSize(neededMapSpace(region.estimatedBytes,true))}。" +
                        (disk?.let { "本机可用 ${mapSize(minOf(it.downloadFree,it.installFree))}。" } ?: ""))
                if(retained!=null) Label("开始后将移除尚未安装的${retained.name}下载文件。")
            }
            if(updating) Label("下载并验证完成后替换当前版本，期间仍可使用现有地图。")
            HorizontalDivider(color=rc.line)
            Row(Modifier.fillMaxWidth().clickable { pendingMirror = !pendingMirror }.heightIn(min=48.dp),
                verticalAlignment=Alignment.CenterVertically) {
                Text("使用备用镜像", Modifier.weight(1f))
                RoadSwitch(pendingMirror, onCheckedChange=null)
            }
            Label(if (pendingMirror) "埃斯林根应用技术大学镜像" else "Mapsforge 地图下载站")
        }
    }, confirmButton={ TextButton(onClick={ download(pendingMirror) }) { Text("开始$verb") } },
        dismissButton={ TextButton(onClick=dismiss) { Text("取消") } })
}
