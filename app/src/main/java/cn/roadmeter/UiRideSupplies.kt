package cn.roadmeter

import androidx.compose.foundation.clickable
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable internal fun RouteTools(scores:Boolean, history:()->Unit, supplies:()->Unit) {
    HorizontalDivider(Modifier.padding(horizontal=14.dp),color=rc.line)
    Row(Modifier.fillMaxWidth().padding(horizontal=6.dp),verticalAlignment=Alignment.CenterVertically) {
        @Composable fun RowScope.Action(label:String, icon:RoadIcon, click:()->Unit) {
            TextButton(onClick=click,modifier=Modifier.weight(1f).heightIn(min=48.dp)) {
                RoadSymbol(icon,rc.green,Modifier.size(19.dp))
                Spacer(Modifier.width(7.dp))
                Text(label,color=rc.green,fontWeight=FontWeight.SemiBold)
            }
        }
        Action("沿途补给",RoadIcon.Water,supplies)
        if(scores) {
            VerticalDivider(Modifier.height(20.dp),color=rc.line)
            Action("历次成绩",RoadIcon.History,history)
        }
    }
}

private fun stopDistance(m:Double) = if(m<995) "${m.roundToInt()} 米" else decimal(m/1000,1)+" 公里"

internal data class SupplyPosition(val meters: Double, val stale: Boolean)

internal fun supplyPosition(distanceM: Double, progress: CourseProgress?, fixReady: Boolean,
                            lastM: () -> Double?): SupplyPosition? {
    if (progress?.state == CourseState.ARRIVED) return SupplyPosition(distanceM, false)
    // The navigator retains its last accepted match while confirming a fix or rejoining.
    // After a longer signal loss it clears progress, so keep the last match for this ride only.
    val remaining = progress?.remainingM?.takeIf { it.isFinite() }
    if (progress != null && remaining != null && (progress.state == CourseState.ON_ROUTE || progress.state == CourseState.OFF_ROUTE)) {
        val stale = progress.state != CourseState.ON_ROUTE || progress.matchPending || !fixReady
        return SupplyPosition((distanceM - remaining).coerceIn(0.0, distanceM), stale)
    }
    return lastM()?.let { SupplyPosition(it, true) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun SupplySheet(course:BikeCourse, fromM:Double, position:SupplyPosition?=null,
                                    onMaps:(()->Unit)?=null, close:()->Unit) {
    val context=LocalContext.current.applicationContext
    var page by rememberSaveable(course,fromM){ mutableIntStateOf(0) }
    val start=fromM + page * SUPPLY_WINDOW_M
    val end=minOf(start+SUPPLY_WINDOW_M,course.distanceM)
    // Keep the query anchored while moving. Refresh distances, not the database, on each fix.
    val origin=if(position!=null) "前方" else "距起点"
    val offset=position?.meters ?: 0.0
    ModalBottomSheet(onDismissRequest=close,containerColor=rc.bg,shape=RoadShape.sheet,
        sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)) {
        Row(Modifier.fillMaxWidth().padding(start=18.dp,end=8.dp),verticalAlignment=Alignment.CenterVertically) {
            Text("沿途补给",Modifier.weight(1f),color=rc.ink,fontSize=20.sp,fontWeight=FontWeight.Bold)
            IconButton(onClick=close){RoadSymbol(RoadIcon.Close,contentDescription="关闭")}
        }
        if(position?.stale==true) Label("按上次在路线上的位置显示",Modifier.padding(horizontal=18.dp),color=rc.warning)
        if(page>0 || end<course.distanceM) {
            Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.SpaceBetween) {
                IconButton(onClick={page--},enabled=page>0){RoadSymbol(RoadIcon.ChevronLeft,contentDescription="上一段")}
                Text("$origin ${decimal((start-offset).coerceAtLeast(0.0)/1000,1)} – ${decimal((end-offset).coerceAtLeast(0.0)/1000,1)} 公里",color=rc.ink)
                IconButton(onClick={page++},enabled=end<course.distanceM){RoadSymbol(RoadIcon.ChevronRight,contentDescription="下一段")}
            }
        }
        key(page) {
            val results by produceState<SupplySearch?>(null,course,start) {
                value=withContext(Dispatchers.IO) { findRideSupplies(context,course,start){ensureActive()} }
            }
            val data=results
            var selected by remember { mutableStateOf<SupplyStop?>(null) }
            LazyColumn(contentPadding=PaddingValues(start=16.dp,end=16.dp,top=8.dp,bottom=24.dp),
                verticalArrangement=Arrangement.spacedBy(10.dp)) {
                when {
                    data==null -> item { Label("正在查找沿途补给…") }
                    data.failed && data.stops.isEmpty() -> item { Label("暂时无法读取这段路线的补给信息。") }
                    !data.hasData -> item {
                        Column {
                            Label("这段路线暂无离线地名数据，请下载或更新沿途地图。")
                            if(onMaps!=null) TextButton(onClick=onMaps) { Text("查看沿途离线地图") }
                        }
                    }
                    else -> {
                        item {
                            val date=data.dateMs?.let { " · "+dateText(it,"yyyy年M月") }.orEmpty()
                            Label("离线地图$date　营业与供水情况请以现场为准")
                        }
                        if(data.failed)item { Label("部分地图读取失败，结果可能不完整。") }
                        val stops=data.stops.filter {it.aheadM+start>=offset}
                        if(stops.isEmpty())item { Label("地图中未找到距这段路线 250 米内的补给点。") }
                        items(stops,key={"${it.point}:${it.kind}"}) { stop ->
                            SupplyRow(stop,course,origin,stop.aheadM+start-offset,selected==stop) {
                                selected=if(selected==stop)null else stop
                            }
                        }
                    }
                }
            }
        }
    }
}

private val SupplyKind.icon get()=when(this) {
    SupplyKind.SHOP -> RoadIcon.Shop
    SupplyKind.SUPERMARKET -> RoadIcon.Basket
    SupplyKind.BICYCLE -> RoadIcon.Bicycle
    SupplyKind.WATER -> RoadIcon.Water
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable private fun SupplyRow(stop:SupplyStop,course:BikeCourse,origin:String,distance:Double,open:Boolean,toggle:()->Unit) {
    val reveal=remember { BringIntoViewRequester() }
    LaunchedEffect(open) {
        if(open) {
            withFrameNanos { }
            reveal.bringIntoView()
        }
    }
    Surface(Modifier.bringIntoViewRequester(reveal),shape=RoadShape.card,color=rc.surface) {
        Column {
            Row(Modifier.fillMaxWidth().clickable(role=Role.Button,onClick=toggle).padding(14.dp),
                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                RoadSymbol(stop.category.icon,if(open)rc.accent else rc.green,Modifier.size(23.dp))
                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                    Text(stop.name,color=rc.ink,fontSize=16.sp,fontWeight=FontWeight.SemiBold,
                        maxLines=2,overflow=TextOverflow.Ellipsis)
                    val kind=if(stop.kind==stop.name) "" else stop.kind+" · "
                    Caption(kind+if(stop.offsetM<10) "路线旁" else "距路线约 ${stop.offsetM.roundToInt()} 米",13,rc.muted)
                }
                Column(horizontalAlignment=Alignment.End) {
                    Caption(origin,12,rc.muted)
                    Caption(stopDistance(distance),16,rc.green,bold=true)
                }
                RoadSymbol(if(open)RoadIcon.ChevronUp else RoadIcon.ChevronDown,rc.muted,Modifier.size(16.dp))
            }
            if(open) MapSurface("full",course.segments,Modifier.fillMaxWidth().height(232.dp),focus=stop.point,supplyPin=true)
        }
    }
}
