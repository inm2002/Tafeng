package cn.roadmeter

import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

internal enum class BaseMapStyle(val key:String, val title:String, val detail:String, val icon:RoadIcon) {
    Standard("vector","标准地图","道路与中文地名",RoadIcon.Layers),
    Cycling("cycle","骑行地图","骑行路线与地形",RoadIcon.Route),
    Street("street","基础地图","街道与建筑",RoadIcon.Location);

    companion object {
        fun from(key:String)=entries.firstOrNull {it.key==key} ?: Standard
    }
}

internal const val terrainShadePreference="mapTerrainShade"

@Composable internal fun rememberTerrainShading(prefs:SharedPreferences):Boolean {
    var enabled by remember(prefs) { mutableStateOf(prefs.getBoolean(terrainShadePreference,false)) }
    DisposableEffect(prefs) {
        val listener=SharedPreferences.OnSharedPreferenceChangeListener { _,key ->
            if(key==null || key==terrainShadePreference) enabled=prefs.getBoolean(terrainShadePreference,false)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return enabled
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun MapLayerPicker(prefs:SharedPreferences, dismiss:()->Unit, terrainPreview:Boolean=false,
                                       currentOfflinePackId:String?=null, mapCenterKnown:Boolean=false,
                                       activeMapSource:String?=null, mixedMapSources:Boolean=false) {
    val app=LocalContext.current.applicationContext
    val sources=rememberMapSources(prefs)
    // The WebView reports actual tile sources once, when opening the sheet.
    val openedWith=remember(prefs) { sources }
    val covered=currentOfflinePackId!=null || activeMapSource?.startsWith("pack-")==true
    val shade=rememberTerrainShading(prefs)
    val revision by TerrainElevationStore.revision.collectAsState()
    val terrain=remember(app) { TerrainElevationStore(app) }
    val maps=remember(app) { OfflineMaps.get(app) }
    val installed by produceState<List<OfflineMapPack>?>(null, maps,currentOfflinePackId,activeMapSource) {
        value=null
        if(covered)
            value=withContext(Dispatchers.IO) { maps.packs() }
    }
    val available by produceState<Boolean?>(null,terrain,revision) {
        value=withContext(Dispatchers.IO) { try { terrain.hasCachedTiles() } catch (_:IOException) { false } }
    }
    val canChangeShade=available==true && !terrainPreview
    ModalBottomSheet(onDismissRequest=dismiss,sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true),
        containerColor=rc.bg,shape=RoadShape.sheet,dragHandle=null) {
        Column(Modifier.fillMaxWidth().heightIn(max=LocalConfiguration.current.screenHeightDp.dp * .83f)) {
            Row(Modifier.fillMaxWidth().padding(start=20.dp,end=8.dp).heightIn(min=54.dp),verticalAlignment=Alignment.CenterVertically) {
                Text("地图图层",Modifier.weight(1f),fontSize=18.sp,color=rc.ink,fontWeight=FontWeight.SemiBold)
                TextButton(onClick=dismiss) { Text("完成") }
            }
            HorizontalDivider(color=rc.line)
            Column(Modifier.weight(1f,fill=false).verticalScroll(rememberScrollState()).padding(start=16.dp,end=16.dp,bottom=16.dp)) {
                val status=when {
                    sources==openedWith -> mapLayerStatus(activeMapSource,currentOfflinePackId,mapCenterKnown,installed.orEmpty(),mixedMapSources)
                    sources.preferOffline!=openedWith.preferOffline -> if (sources.preferOffline) "已设为离线优先" else "已设为在线优先"
                    else -> "已选在线样式 · "+BaseMapStyle.from(sources.online).title
                }
                if(status!=null) Label(status,Modifier.padding(horizontal=4.dp,vertical=10.dp))
                if(covered) {
                    Toggle("优先使用离线地图",if(sources.preferOffline)
                        "全局设置 · 超出已下载范围时使用在线地图。"
                    else "全局设置 · 在线优先，网络不佳时使用离线地图。",
                        sources.preferOffline,maps::setPreferOffline)
                }
                Caption("在线地图样式",13,rc.muted,Modifier.padding(top=12.dp,bottom=6.dp))
                Column(Modifier.fillMaxWidth().selectableGroup().clip(RoadShape.inset).background(rc.surface)) {
                    BaseMapStyle.entries.forEachIndexed { index,style ->
                        val selected=sources.online==style.key
                        if(index>0) HorizontalDivider(Modifier.padding(horizontal=12.dp),color=rc.line)
                        Row(Modifier.fillMaxWidth().background(if(selected) rc.tint else rc.surface)
                            .selectable(selected,role=Role.RadioButton,onClick={maps.selectSource(style.key)})
                            .heightIn(min=54.dp).padding(horizontal=12.dp,vertical=8.dp),
                            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                            RoadSymbol(style.icon,rc.green,Modifier.size(22.dp))
                            Column(Modifier.weight(1f)) {
                                Text(style.title,fontSize=16.sp,color=rc.ink,fontWeight=FontWeight.Medium)
                                Caption(style.detail,12,rc.muted)
                            }
                            if(selected) RoadSymbol(RoadIcon.Check,rc.green,Modifier.size(18.dp))
                        }
                    }
                }
                Caption("叠加图层",13,rc.muted,Modifier.padding(top=14.dp,bottom=6.dp))
                val shown=terrainPreview || (available==true && shade)
                Row(Modifier.fillMaxWidth().clip(RoadShape.inset).background(rc.surface)
                    .toggleable(shown,enabled=canChangeShade,role=Role.Switch,onValueChange={prefs.edit().putBoolean(terrainShadePreference,it).apply()})
                    .heightIn(min=54.dp).padding(horizontal=12.dp,vertical=8.dp),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                    RoadSymbol(RoadIcon.Mountain,rc.green,Modifier.size(22.dp))
                    Column(Modifier.weight(1f)) {
                        Text("地形阴影",fontSize=16.sp,color=rc.ink,fontWeight=FontWeight.Medium)
                        Caption(when {
                            terrainPreview -> "沿线地形预览中始终显示"
                            available==false -> "下载沿线高程后可用"
                            else -> "显示已下载区域的地形起伏"
                        },12,rc.muted)
                    }
                    RoadSwitch(shown,null,enabled=canChangeShade)
                }
            }
        }
    }
}

internal fun mapLayerStatus(active:String?,covered:String?,centerKnown:Boolean,packs:List<OfflineMapPack>,mixed:Boolean=false):String? {
    val packId=active?.takeIf {it.startsWith("pack-")}?.removePrefix("pack-")
    val online=BaseMapStyle.entries.firstOrNull {it.key==active}
    val name=if(packId!=null) packs.firstOrNull {it.id==packId}?.name ?: "本机地区地图" else online?.title
    if(mixed) return if(name==null) "当前视野使用多份底图" else "地图中心 · $name（视野内使用多份底图）"
    if(name!=null) return "当前底图 · "+name+if(online!=null && covered!=null)"（本机有覆盖）" else ""
    if(!centerKnown)return null
    return if(covered==null) "地图中心暂无本机地区覆盖" else "地图中心有本机地区覆盖"
}
