package cn.roadmeter

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

@Composable internal fun HistoryScreen(rides:List<Ride>,open:(Long)->Unit,onDemo:(()->Unit)?=null,loaded:Boolean=true,store:Store?=null) {
    val zone=ZoneId.systemDefault()
    val days=remember(rides,zone){homeDays(rides,zone).toSortedMap(reverseOrder())}
    val months=remember(days){days.values.groupBy {YearMonth.from(it.date)}}
    var selected by rememberSaveable {mutableStateOf<String?>(null)}
    val all=selected=="all"
    val month=months.keys.firstOrNull {it.toString()==selected} ?: months.keys.firstOrNull() ?: YearMonth.now(zone)
    val visible=remember(all,month,months){if(all) months.values.flatten() else months[month].orEmpty()}
    val config=LocalConfiguration.current
    val wide=config.screenWidthDp / LocalDensity.current.fontScale>=650 && config.screenWidthDp>config.screenHeightDp
    var menu by remember {mutableStateOf(false)}
    val header:@Composable ()->Unit = {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Text("骑行日志",Modifier.weight(1f),color=rc.ink,fontSize=29.sp,fontWeight=FontWeight.Bold)
            if(months.isNotEmpty()) Box {
                Row(Modifier.clip(RoundedCornerShape(16.dp)).clickable(role=Role.Button,onClickLabel="选择月份"){menu=true}
                    .heightIn(min=48.dp).padding(horizontal=4.dp),verticalAlignment=Alignment.CenterVertically) {
                    Text(if(all)"全部" else "${month.year}.${month.monthValue.toString().padStart(2,'0')}",color=rc.ink,fontSize=14.sp)
                    RoadSymbol(RoadIcon.ChevronDown,rc.muted,Modifier.size(17.dp))
                }
                DropdownMenu(menu,{menu=false}) {
                    DropdownMenuItem(text={Text("全部记录")},onClick={selected="all";menu=false})
                    months.keys.forEach {m->DropdownMenuItem(text={Text("${m.year} 年 ${m.monthValue} 月")},onClick={selected=m.toString();menu=false})}
                }
            }
        }
    }
    val summary:@Composable ()->Unit = {
        if(visible.isNotEmpty()) MonthStrip(visible,if(all)null else month)
    }
    Row(Modifier.fillMaxSize().background(rc.bg)) {
        if(wide) Column(Modifier.fillMaxHeight().fillMaxWidth(.38f).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement=Arrangement.spacedBy(12.dp)){header();summary()}
        key(all,month) {
            LazyColumn(state=rememberLazyListState(),modifier=Modifier.weight(1f),contentPadding=PaddingValues(horizontal=18.dp,vertical=14.dp)) {
                if(!wide) {
                    item("title"){header()}
                    item("summary"){Box(Modifier.padding(top=8.dp,bottom=14.dp)){summary()}}
                }
                if(!loaded)item {Label("正在读取骑行记录…")}
                else if(days.isEmpty()) item {
                    Column(Modifier.padding(vertical=24.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                        RoadSymbol(RoadIcon.Route,rc.muted)
                        Text("还没有骑行记录",fontSize=20.sp,color=rc.ink)
                        if(onDemo!=null)TextButton(onClick=onDemo){Text("查看示例活动")}
                    }
                } else {
                    val groups=visible.groupBy {YearMonth.from(it.date)}
                    groups.forEach { (m,entries)->
                        item("entries-$m") {
                            Text(if(all)"${m.year} 年 ${m.monthValue} 月" else "活动记录",color=rc.ink,
                                modifier=Modifier.padding(top=4.dp,bottom=3.dp),fontSize=18.sp,fontWeight=FontWeight.Bold)
                        }
                        entries.forEach { day->
                            items(day.rides,key={it.id}){ ride->FieldRideRow(ride,store,open);HorizontalDivider(color=rc.line)}
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun MonthStrip(days:List<HomeDay>,month:YearMonth?) {
    val distance=days.sumOf {it.distanceM}
    val count=days.sumOf {it.rides.size}
    val seconds=days.sumOf {it.activeMs}/1000
    val bars=remember(days,month) {
        if(month==null) emptyList() else {
            val distances=days.associate {it.date.dayOfMonth to it.distanceM}
            (1..month.lengthOfMonth()).map {distances[it]?:0.0}
        }
    }
    val paper=rc.tint
    val ink=if(rc.dark)Color(0xFFEAF1DF) else Color(0xFF26382E)
    val green=if(rc.dark)Color(0xFFA7C29B) else Color(0xFF577557)
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(paper).padding(horizontal=16.dp,vertical=12.dp)) {
        Text(if(month==null)"累计里程" else "${month.monthValue} 月里程",color=ink,fontSize=13.sp,fontWeight=FontWeight.Medium)
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            Row(Modifier.weight(1f),verticalAlignment=Alignment.Bottom,horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                Text(decimal(distance/1000),color=ink,fontFamily=RaceFont,fontSize=45.sp,lineHeight=49.sp)
                Text("km",Modifier.padding(bottom=5.dp),color=ink,fontSize=13.sp)
            }
            Column(horizontalAlignment=Alignment.End) {
                Text("$count 次骑行",color=ink,fontSize=13.sp,fontWeight=FontWeight.Medium)
                Text(clockText(seconds),color=ink,fontSize=13.sp)
            }
        }
        if(month!=null && bars.isNotEmpty()) {
            val peak=bars.max().coerceAtLeast(1.0)
            val description=remember(bars){bars.mapIndexedNotNull {i,d->if(d>0)"${i+1}日 ${decimal(d/1000)} 公里" else null}.joinToString("、")}
            var day by remember(month){mutableStateOf<Int?>(null)}
            Box(Modifier.fillMaxWidth().padding(top=5.dp).height(30.dp).semantics{contentDescription=description}
                .chartInspection(month){at->day=at?.let{(it*bars.size).toInt().coerceIn(bars.indices)}}) {
                Canvas(Modifier.matchParentSize()) {
                    val step=size.width/bars.size
                    bars.forEachIndexed {i,v->
                        val height=(size.height*v/peak).toFloat().coerceAtLeast(2.dp.toPx())
                        drawRect(if(v==0.0)green.copy(alpha=.28f) else green,Offset(i*step,size.height-height),Size(step*.64f,height))
                    }
                    day?.let {
                        val x=(it+.32f)*step
                        drawLine(ink,Offset(x,0f),Offset(x,size.height),1.dp.toPx())
                    }
                }
                day?.let {
                    ChartReadout((it+.32f)/bars.size,"${month.monthValue} 月 ${it+1} 日",listOf(decimal(bars[it]/1000)+" km"))
                }
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                Text("1 日",color=ink,fontSize=10.sp);Text("${bars.size} 日",color=ink,fontSize=10.sp)
            }
        }
    }
}
