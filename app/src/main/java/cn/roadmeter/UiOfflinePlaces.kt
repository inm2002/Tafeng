package cn.roadmeter

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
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
            Row(horizontalArrangement=Arrangement.spacedBy(14.dp)) {
                Label("道路 · $road")
                Label("高程 · $terrain")
            }
        }
        RoadSymbol(RoadIcon.ChevronRight,rc.muted,Modifier.size(17.dp))
    }
}

@Composable internal fun OfflinePlacePicker(query:String, change:(String)->Unit, cities:List<OfflineCity>,
    places:List<OfflinePlace>, importMap:()->Unit, select:(MapRegion,OfflineCity?)->Unit, back:()->Unit) {
    val focus=LocalFocusManager.current
    val term=query.trim().removeSuffix("市").removeSuffix("省")
    val matches=remember(term,cities) {
        if(term.isEmpty()) emptyList() else cities.filter { it.name.contains(term,true) && it.name!=it.region.name }
            .sortedWith(compareByDescending<OfflineCity> { it.name==term }.thenBy { it.name })
    }
    val regions=remember(term,matches) {
        mapRegions.filter { region -> region.matchesPlace(term) && matches.none { it.region==region } }
    }
    BackHandler(onBack=back)
    SettingsFrame("添加离线地图",back) {
        Column(Modifier.fillMaxSize().padding(horizontal=18.dp)) {
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(query, change, label={Text("搜索省份或城市")},
                singleLine=true,modifier=Modifier.fillMaxWidth(),keyboardOptions=KeyboardOptions(imeAction=ImeAction.Done),
                keyboardActions=KeyboardActions(onDone={focus.clearFocus()}))
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Label("例如：浙江或杭州",Modifier.weight(1f))
                TextButton(onClick=importMap){Text("从文件导入")}
            }
            HorizontalDivider(color=rc.line)
            LazyColumn(Modifier.fillMaxWidth().weight(1f),contentPadding=PaddingValues(bottom=20.dp)) {
                if(regions.isEmpty() && matches.isEmpty()) item {
                    Label("没有找到这个地点，可试试所在省份。",Modifier.padding(vertical=16.dp))
                }
                items(matches,key={"city-${it.region.slug}-${it.name}"}) { city ->
                    SettingLink(city.name,"道路取自${city.region.name}地区包 · 可选城市周边高程",{
                        focus.clearFocus();select(city.region,city)
                    },compact=true)
                    HorizontalDivider(color=rc.line)
                }
                items(regions,key={it.slug}) { region ->
                    val local=places.firstOrNull { it.region==region }
                    SettingLink(region.name,if(local==null) "地区道路地图 · 可选高程范围" else "已有本地数据 · 查看与补充",{
                        focus.clearFocus();select(region,cities.firstOrNull { it.name==region.name && it.region==region })
                    },compact=true)
                    HorizontalDivider(color=rc.line)
                }
            }
        }
    }
}

@Composable internal fun RoadTransferStatus(state:MapImportState, maps:OfflineMaps, changeSource:(MapRegion,Boolean)->Unit) {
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
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick={maps.beginDownload(failed,state.usedMirror)}) {
                        Text(if(state.retryInstall)"继续安装" else "重试下载${failed.name}")
                    }
                    if(state.retryInstall)TextButton(onClick=maps::discardSavedDownload){Text("移除下载文件")}
                    else TextButton(onClick={changeSource(failed,!state.usedMirror)}){Text("更换下载源")}
                }
            }
        }
    }
}
