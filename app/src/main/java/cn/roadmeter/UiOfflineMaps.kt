package cn.roadmeter

import android.content.Context
import android.content.SharedPreferences
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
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
            Label("缩放级别 ${pack.minZoom}–${pack.maxZoom} · "+mapSize(pack.bytes))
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
    val scope = rememberCoroutineScope()
    LaunchedEffect(state.revision, revision) { list = withContext(Dispatchers.IO) { maps.packs() } }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) maps.beginImport(uri)
    }
    BackHandler(onBack = onBack)
    SettingsFrame("离线地图",onBack) { Page {
        Label(list?.let { "已安装 ${it.size} 个区域  ·  占用 " + mapSize(it.sumOf(OfflineMapPack::bytes)) } ?: "正在读取本机地图…")
        list.orEmpty().forEach { pack ->
            Panel {
                Text(pack.name + if (pack.id == OfflineMaps.bundledId) "　·　内置" else "",
                    color = rc.ink, fontWeight = FontWeight.Bold, fontSize = 20.sp)
                Label(listOfNotNull(if(selected=="pack-${pack.id}")"骑行地图使用中" else null,
                    if(pack.id==OfflineMaps.bundledId)"苏堤、白堤与西湖周边" else null,mapSize(pack.bytes)).joinToString(" · "))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (onPreview != null) Action("预览地图", { onPreview(pack) }, Modifier.weight(1f), primary = true)
                    if (pack.id != OfflineMaps.bundledId) Action("移除地图包", { remove = pack }, Modifier.weight(1f))
                }
            }
        }
        Panel {
            Section("导入地图包")
            Label("选择手机里的 .mbtiles 地图文件，下载的区域可在断网时查看。")
            if (state.running) {
                val total = state.total
                if (total != null && total > 0 && state.read < total) {
                    LinearProgressIndicator(progress = { (state.read.toFloat() / total).coerceIn(0f,1f) }, modifier = Modifier.fillMaxWidth())
                } else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Label(if (state.read > 0 && total == state.read) "正在准备地图…" else "已读取 " + mapSize(state.read))
                TextButton(onClick = maps::cancelImport) { Text("取消导入") }
            } else {
                Action("选择 MBTiles 文件", { picker.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth())
                if (state.result.isNotEmpty()) Label(state.result)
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
