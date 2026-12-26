package cn.roadmeter

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun PlaceRow(place:OfflinePlace, inventory:TerrainInventory?, open:()->Unit) {
    val available=remember(place,inventory) { inventory?.let { place.coverageTiles(it).size } }
    val partial=inventory!=null && place.areas.any { it.tiles.any { tile->tile !in inventory.usable } }
    val terrain=when {
        available==null -> "读取中"
        partial -> "待补齐"
        available>0 -> "局部可用"
        else -> "未下载"
    }
    val road=when {
        place.packs.isEmpty() -> "未下载"
        place.packs.size==1 -> "已保存"
        else -> "已保存 ${place.packs.size} 份"
    }
    Row(Modifier.fillMaxWidth().clickable(onClickLabel="管理${place.title}离线地图",onClick=open)
        .heightIn(min=72.dp).padding(vertical=8.dp), verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(5.dp)) {
            Text(place.title,color=rc.ink,fontWeight=FontWeight.SemiBold,fontSize=17.sp)
            FlowRow(horizontalArrangement=Arrangement.spacedBy(14.dp)) {
                Label("道路 · $road")
                Label("高程 · $terrain")
            }
        }
        RoadSymbol(RoadIcon.ChevronRight,rc.muted,Modifier.size(17.dp))
    }
}

@Composable internal fun OfflinePlacePicker(query:String, change:(String)->Unit, index:OfflinePlaceIndex?,
    places:List<OfflinePlace>, busy:Boolean, importMap:()->Unit, select:(MapRegion,OfflineCity?)->Unit,
    back:()->Unit, state:LazyListState) {
    val focus=LocalFocusManager.current
    val scope=rememberCoroutineScope()
    val (matches,regions)=remember(query,index) {
        searchOfflinePlaces(query,index ?: OfflinePlaceIndex(emptyList()))
    }
    fun update(text:String) {
        change(text)
        if(state.firstVisibleItemIndex!=0 || state.firstVisibleItemScrollOffset!=0)scope.launch { state.scrollToItem(0) }
    }
    BackHandler(onBack=back)
    SettingsFrame("添加离线地图",back,action={
        TextButton(enabled=!busy,onClick={focus.clearFocus();importMap()}) { Text("从文件导入") }
    }) {
        SettingsFilteredList(Modifier.padding(horizontal=18.dp),PaddingValues(bottom=20.dp),state,filters={
            OutlinedTextField(query,::update,placeholder={Text("搜索省份、城市或区县",maxLines=1)},
                singleLine=true,modifier=Modifier.fillMaxWidth().padding(vertical=10.dp),shape=RoadShape.control,
                leadingIcon={RoadSymbol(RoadIcon.Search,rc.muted,Modifier.size(19.dp))},
                trailingIcon=if(query.isEmpty())null else ({IconButton(onClick={update("")}) {
                    RoadSymbol(RoadIcon.Close,rc.muted,Modifier.size(18.dp),"清除搜索")
                }}),
                keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),
                keyboardActions=KeyboardActions(onSearch={focus.clearFocus()}))
            if(busy)Label("地图任务完成后可导入文件",Modifier.padding(bottom=8.dp))
        }) {
            if(index==null && query.isNotBlank()) item {LinearProgressIndicator(Modifier.fillMaxWidth())}
            else if(regions.isEmpty() && matches.isEmpty()) item {
                Column(Modifier.fillMaxWidth().padding(vertical=20.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                    Label("未找到该地点，试试所在省份")
                    TextButton(onClick={focus.clearFocus();update("")}) { Text("查看全部地区") }
                }
            }
            items(matches,key={it.key}) { area ->
                val saved=places.any {it.region==area.region && it.packs.isNotEmpty()}
                val size=if(saved)"有本地地图" else "约 ${mapSize(area.region.bundleBytes)}"
                val title=if(area.parent.isBlank())area.fullName else "${area.fullName} · ${area.parent}"
                val elevation=if(area.city==null)"" else " · 可选周边高程"
                SettingLink(title,"${area.region.name}地图 · $size$elevation",{
                    focus.clearFocus();select(area.region,area.city)
                },compact=true)
                HorizontalDivider(color=rc.line)
            }
            items(regions,key={it.slug}) { region ->
                val saved=places.any {it.region==region && it.packs.isNotEmpty()}
                val detail=if(saved)"有本地地图 · 查看与补充" else "道路与地名约 ${mapSize(region.bundleBytes)} · 可选高程"
                SettingLink(region.name,detail,{
                    focus.clearFocus();select(region,index?.centers?.firstOrNull { it.name==region.name && it.region==region })
                },compact=true)
                HorizontalDivider(color=rc.line)
            }
        }
    }
}

@Composable internal fun RoadTransferStatus(state:MapImportState, maps:OfflineMaps,
    changeSource:(MapRegion,Boolean)->Unit, busy:()->Unit) {
    if(!state.running && state.result.isBlank() && state.retryRegion==null) return
    Panel {
        if(state.running) {
            Section(state.phase)
            val size=state.total
            if(size!=null && size>0) {
                LinearProgressIndicator(progress={(state.read.toFloat()/size).coerceIn(0f,1f)},modifier=Modifier.fillMaxWidth())
                Label(mapSize(state.read)+" / "+mapSize(size))
            } else LinearProgressIndicator(modifier=Modifier.fillMaxWidth())
            TextButton(onClick=maps::cancelImport){Text("取消")}
        } else {
            if(state.result.isNotBlank()) Label(state.result)
            state.retryRegion?.let { failed ->
                if(state.readyId!=null) {
                    TextButton(onClick={if(!maps.retryLandmarks(failed,state.readyId)) busy()}) {
                        Text("重试 · 约 ${mapSize(failed.poiBytes)}")
                    }
                    return@let
                }
                if(state.retryInstall && failed.poiBytes>0) Label("地名还需下载约 ${mapSize(failed.poiBytes)}。")
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick={if(!maps.beginDownload(failed,state.usedMirror)) busy()}) {
                        Text(if(state.retryInstall)"继续安装" else "重试下载${failed.name}")
                    }
                    if(state.retryInstall)TextButton(onClick=maps::discardSavedDownload){Text("移除下载文件")}
                    else TextButton(onClick={changeSource(failed,!state.usedMirror)}){Text("更换下载源")}
                }
            }
        }
    }
}
