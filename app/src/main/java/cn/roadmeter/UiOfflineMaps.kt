package cn.roadmeter

import android.content.Context
import android.content.SharedPreferences
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

private fun mapSize(bytes: Long): String = when {
    bytes < 1024L * 1024 -> "${(bytes + 1023) / 1024} KB"
    bytes < 1024L * 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / 1048576.0)
    else -> String.format(Locale.US, "%.2f GB", bytes / 1073741824.0)
}

private fun coord(value: Double, positive: String, negative: String) =
    String.format(Locale.US, "%.2f°%s", kotlin.math.abs(value), if (value >= 0) positive else negative)

@Composable internal fun rememberMapSources(p:SharedPreferences):MapSources {
    var choice by remember(p) {mutableStateOf(mapSources(p))}
    DisposableEffect(p) {
        val listener=SharedPreferences.OnSharedPreferenceChangeListener {_,key->
            if(key==null || key=="mapSource" || key=="offlineOnly") choice=mapSources(p)
        }
        p.registerOnSharedPreferenceChangeListener(listener)
        choice=mapSources(p)
        onDispose {p.unregisterOnSharedPreferenceChangeListener(listener)}
    }
    return choice
}

@Composable internal fun OfflineMapPreview(pack:OfflineMapPack,back:()->Unit) {
    val context=LocalContext.current
    val maps=remember(context) {OfflineMaps.get(context)}
    val prefs=remember(context) {context.getSharedPreferences("settings",Context.MODE_PRIVATE)}
    val current=rememberMapSources(prefs).current=="pack-${pack.id}"
    var details by rememberSaveable(pack.id) {mutableStateOf(false)}
    var unavailable by remember(pack.id) {mutableStateOf(false)}
    SettingsFrame(pack.name,back,action={
        IconButton(onClick={details=true}) {RoadSymbol(RoadIcon.Info,contentDescription="地图详情")}
    }) {
        Column(Modifier.fillMaxSize()) {
            MapSurface("area",emptyList(),Modifier.weight(1f).fillMaxWidth(),pack=pack.id)
            Surface(color=rc.surface) {
                Row(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    Text(if(unavailable)"地图已移除" else "已下载 · "+mapSize(pack.bytes),
                        Modifier.weight(1f),color=rc.muted,fontSize=13.sp)
                    if(current) {
                        RoadSymbol(RoadIcon.Check,rc.green,Modifier.size(18.dp))
                        Text("骑行地图使用中",color=rc.green,fontSize=14.sp)
                    } else Button(onClick={unavailable=!maps.selectSource("pack-${pack.id}")},enabled=!unavailable,
                        modifier=Modifier.heightIn(min=48.dp),shape=RoadShape.control) {Text("使用此地图")}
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

@Composable internal fun OfflineMapsScreen(onBack: () -> Unit, onPreview: ((OfflineMapPack) -> Unit)? = null) {
    val context = LocalContext.current
    val maps = remember(context) { OfflineMaps.get(context) }
    val prefs=remember(context) {context.getSharedPreferences("settings",Context.MODE_PRIVATE)}
    val selected=rememberMapSources(prefs).current
    val state by maps.importState.collectAsState()
    var list by remember { mutableStateOf<List<OfflineMapPack>?>(null) }
    var remove by remember { mutableStateOf<OfflineMapPack?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var deleteError by remember { mutableStateOf(false) }
    var regionsOpen by rememberSaveable { mutableStateOf(false) }
    var mirror by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(state.revision, revision) { list = withContext(Dispatchers.IO) { maps.packs() } }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) maps.beginImport(uri)
    }
    if (regionsOpen && !state.running) {
        RegionPicker(list.orEmpty(), mirror, { mirror = it }, { regionsOpen = false }) {
            regionsOpen = false
            maps.beginDownload(it, mirror)
        }
        return
    }
    BackHandler(onBack = onBack)
    SettingsFrame("离线地图",onBack) { Page {
        Panel {
            Section("获取离线地图")
            if (state.running) {
                Text(state.phase, color = rc.ink)
                val total = state.total
                if (total != null && total > 0) {
                    LinearProgressIndicator(progress = { (state.read.toFloat() / total).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth())
                    Label(mapSize(state.read) + " / " + mapSize(total))
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    if (state.read > 0) Label(mapSize(state.read))
                }
                TextButton(onClick = maps::cancelImport) { Text("取消") }
            } else {
                Label("出发前存好沿途地区，断网时也能看道路和地名。")
                Action("按地区下载", { regionsOpen = true }, Modifier.fillMaxWidth(), primary = true)
                Action("从手机导入", { picker.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth())
                val ready = list?.find { it.id == state.readyId }
                if (state.result.isNotEmpty() && (state.readyId == null || ready != null)) Label(state.result)
                if (ready != null && onPreview != null) {
                    TextButton(onClick = { onPreview(ready) }) { Text("查看「${ready.name}」") }
                }
            }
        }
        Label(list?.let { "已安装 ${it.size} 个区域  ·  占用 " + mapSize(it.sumOf(OfflineMapPack::bytes)) } ?: "正在读取本机地图…")
        list.orEmpty().forEach { pack ->
            Panel {
                Text(pack.name + if (pack.id == OfflineMaps.bundledId) "　·　内置" else "",
                    color = rc.ink, fontWeight = FontWeight.Bold, fontSize = 20.sp)
                Label(listOfNotNull(if(selected=="pack-${pack.id}")"骑行地图使用中" else null,
                    if(pack.id==OfflineMaps.bundledId)"苏堤、白堤与西湖周边"
                    else if (pack.mapsforge) "矢量地图" else "栅格地图",mapSize(pack.bytes)).joinToString(" · "))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (onPreview != null) Action("预览地图", { onPreview(pack) }, Modifier.weight(1f), primary = true)
                    if (pack.id != OfflineMaps.bundledId) Action("移除地图包", { remove = pack }, Modifier.weight(1f))
                }
            }
        }
        if (deleteError) Label("未能移除此地图包，请重试。", color = rc.warning)
        if (list?.none { it.id == OfflineMaps.bundledId } == true) {
            Label("西湖内置地图未就绪，请检查手机可用空间。", color = rc.warning)
            Action("重试安装内置地图", { revision++ })
        }
    } }
    remove?.let { pack ->
        AlertDialog(onDismissRequest = { remove = null }, title = { Text("移除地图包？") },
            text = { Text("将释放「${pack.name}」占用的 " + mapSize(pack.bytes) + "。" +
                if(selected=="pack-${pack.id}") "下次骑行会按位置选择已下载的地图。" else "") },
            confirmButton = { TextButton(onClick = {
                remove = null
                scope.launch {
                    deleteError = !withContext(Dispatchers.IO) { maps.remove(pack.id) }
                    revision++
                }
            }) { Text("移除") } },
            dismissButton = { TextButton(onClick = { remove = null }) { Text("取消") } })
    }
}

@Composable private fun RegionPicker(installed: List<OfflineMapPack>, mirror: Boolean, setMirror: (Boolean) -> Unit,
    onDismiss: () -> Unit, onDownload: (MapRegion) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    val regions = remember(query) {
        val term = query.trim()
        mapRegions.filter { it.name.contains(term) || it.slug.contains(term, ignoreCase = true) }
    }
    BackHandler(onBack = onDismiss)
    SettingsFrame("下载地区地图", onDismiss) {
        Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
            OutlinedTextField(query, { query = it }, label = { Text("搜索地区") },
                placeholder = { Text("例如：浙江") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Done),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { focus.clearFocus() }))
            Spacer(Modifier.height(8.dp))
            if (regions.isEmpty()) Label("没有找到该地区。已有地图文件可以返回后从手机导入。")
            LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                items(regions, key = { it.slug }) { item ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable {
                        focus.clearFocus()
                        selected = item.slug
                    }, verticalAlignment = Alignment.CenterVertically) {
                        Text(item.name, Modifier.weight(1f), color = rc.ink)
                        if (installed.any { it.mapsforge && it.name == item.name }) Label("已安装 · ")
                        Label("约 ${item.approximateMb} MB")
                        RoadSymbol(RoadIcon.ChevronRight, rc.muted, Modifier.padding(start = 6.dp).size(16.dp))
                    }
                    HorizontalDivider(color = rc.line)
                }
            }
        }
    }
    mapRegions.find { it.slug == selected }?.let { region ->
        AlertDialog(onDismissRequest = { selected = null }, title = { Text("下载${region.name}地图？") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("约 ${region.approximateMb} MB。可在后台下载，完成后会自动安装。")
                Row(Modifier.fillMaxWidth().clickable { setMirror(!mirror) }, verticalAlignment = Alignment.CenterVertically) {
                    Text("使用备用镜像", Modifier.weight(1f))
                    Switch(checked = mirror, onCheckedChange = setMirror)
                }
                Label(if (mirror) "来源：埃斯林根应用技术大学镜像" else "来源：Mapsforge 地图下载站")
            }
        }, confirmButton = {
            TextButton(onClick = { onDownload(region) }) { Text("开始下载") }
        }, dismissButton = { TextButton(onClick = { selected = null }) { Text("取消") } })
    }
}
