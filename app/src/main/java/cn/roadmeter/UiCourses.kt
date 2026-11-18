package cn.roadmeter

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import kotlin.math.roundToInt

internal fun courseDistanceLabel(meters:Double):String =
    if(meters<1000) "${meters.roundToInt().coerceAtLeast(0)} m" else decimal(meters/1000,1)+" km"

internal fun courseStatusText(progress:CourseProgress) = when(progress.state) {
    CourseState.WAITING -> "等待可靠定位"
    CourseState.OFF_ROUTE -> "已偏离路书"
    CourseState.ARRIVED -> "已到达终点"
    CourseState.ON_ROUTE -> progress.nextCueName?.let {name->
        progress.nextCueM?.let { courseDistanceLabel(it)+" 后 · "+name }
    } ?: "沿路书骑行"
}

private fun courseFileName(context:Context,uri:Uri):String = runCatching {
    context.contentResolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use {
        if(it.moveToFirst())it.getString(0)?.substringBeforeLast('.') else null
    }
}.getOrNull() ?: "导入的路书"

internal fun readCourseFile(context: Context, uri: Uri): BikeCourse =
    checkNotNull(context.contentResolver.openInputStream(uri)) { "无法打开文件" }
        .use { CourseGpx.read(it, courseFileName(context, uri)) }

@Composable internal fun rememberCourseExporter(make:suspend ()->BikeCourse): (String)->Unit {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    val currentMaker by rememberUpdatedState(make)
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/gpx+xml")) { uri->
        if(uri!=null)scope.launch {
            val text=try {
                withContext(Dispatchers.IO) {
                    val course=currentMaker()
                    checkNotNull(context.contentResolver.openOutputStream(uri,"wt")) { "这个位置不能写入" }.use {CourseGpx.write(course,it)}
                }
                "GPX 路书已保存"
            } catch(cancel:CancellationException) {throw cancel}
              catch(_:Exception) {"未能导出路书，请检查保存位置和可用空间。"}
            Toast.makeText(context,text,Toast.LENGTH_LONG).show()
        }
    }
    return {name-> picker.launch(name.replace(Regex("[^\\p{L}\\p{N} _.-]"),"_").trim().take(72).ifBlank {"骑行路书"}+".gpx") }
}

internal fun amapCyclingIntent(point:RoutePoint,label:String):Intent {
    val uri=Uri.Builder().scheme("amapuri").authority("route").path("/plan/")
        .appendQueryParameter("sourceApplication","踏风").appendQueryParameter("dlat",point.lat.toString())
        .appendQueryParameter("dlon",point.gpsLongitude().toString()).appendQueryParameter("dname",label)
        .appendQueryParameter("dev","1").appendQueryParameter("t","3").build()
    return Intent(Intent.ACTION_VIEW,uri).setPackage("com.autonavi.minimap")
}

@Composable internal fun CoursesScreen(guidance:RideCourse,riding:Boolean,onBack:()->Unit) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    val library=guidance.library
    val selected by guidance.selected.collectAsState()
    val progress by guidance.progress.collectAsState()
    val spoken by guidance.spoken.collectAsState()
    val voiceStatus by guidance.voiceStatus.collectAsState()
    var detailId by rememberSaveable {mutableStateOf(if(riding)guidance.selected.value?.entry?.id else null)}
    var entries by remember {mutableStateOf<List<CourseEntry>?>(null)}
    var details by remember {mutableStateOf<BikeCourse?>(null)}
    var revision by remember {mutableIntStateOf(0)}
    var status by remember {mutableStateOf<String?>(null)}
    var working by remember {mutableStateOf(false)}
    var confirmRemove by remember {mutableStateOf(false)}
    val entry=entries?.firstOrNull {it.id==detailId}
    val selectedHere=detailId!=null && selected?.entry?.id==detailId
    LaunchedEffect(revision) {
        try { entries=withContext(Dispatchers.IO) {library.list()} }
        catch(_:java.io.IOException){status="读取路书失败，请重新进入。"}
    }
    LaunchedEffect(detailId) {
        details=null
        val id=detailId ?: return@LaunchedEffect
        details=try {withContext(Dispatchers.IO) {library.load(id)}} catch(_:java.io.IOException){null}
        if(details==null) {status="找不到这份路书，请重新导入。";detailId=null}
    }
    val import=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {uri->
        if(uri!=null && !working)scope.launch {
            working=true;status=null
            try {
                val saved=withContext(Dispatchers.IO) {
                    library.save(readCourseFile(context, uri))
                }
                revision++;detailId=saved.id
            } catch(cancel:CancellationException){throw cancel}
              catch(e:Exception){status=e.message?.takeIf {it.any {c->c.code in 0x4e00..0x9fff}} ?: "无法读取这个文件，请选择 GPX 路书。"}
            finally {working=false}
        }
    }
    val export=rememberCourseExporter {checkNotNull(detailId?.let(library::load))}
    val back:()->Unit={if(detailId!=null) {detailId=null;details=null;status=null} else onBack()}
    BackHandler(onBack=back)
    Column(Modifier.fillMaxSize()) {
        SettingsHeader(if(detailId==null)"我的路书" else entry?.name ?: "路书预览",back)
        if(detailId==null) {
            LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                item {Button(onClick={import.launch(arrayOf("*/*"))},enabled=!working,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp),
                    shape=RoadShape.control) {Text(if(working)"正在导入…" else "导入 GPX 路书")}}
                status?.let {item {Label(it,color=rc.warning)}}
                if(entries==null)item {Label("正在读取路书…")}
                if(entries?.isEmpty()==true)item {Panel {Section("把想骑的路线带上车");Label("选择 GPX 文件，或把骑行历史里的轨迹存为路书。")}}
                items(entries.orEmpty(),key={it.id}) {row->
                    Surface(shape=RoadShape.card,color=rc.surface) {
                        SettingLink(row.name,courseDistanceLabel(row.distanceM)+(if(selected?.entry?.id==row.id)" · 已选用" else ""),
                            {status=null;details=null;detailId=row.id},RoadIcon.Route)
                    }
                }
            }
        } else {
            val course=details
            val row=entry
            if(course==null || row==null) {Box(Modifier.padding(18.dp)){Label("正在读取路线…")};return@Column}
            val short=androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp<480
            LazyColumn(Modifier.weight(1f).fillMaxWidth(),contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                item {
                    Surface(shape=RoadShape.card,color=rc.surface) {
                        Column {
                            MapSurface("full",course.segments,Modifier.fillMaxWidth().height(if(short)132.dp else 230.dp))
                            Row(Modifier.fillMaxWidth().padding(14.dp),verticalAlignment=Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(courseDistanceLabel(row.distanceM),fontSize=22.sp,color=rc.ink,fontWeight=FontWeight.Bold)
                                    Label(if(selectedHere && riding)courseStatusText(progress) else if(course.cues.isEmpty())"沿线引导" else "${course.cues.size} 个路书提示")
                                }
                                CourseFileMenu(row.name, export) { course }
                            }
                        }
                    }
                }
                item {Panel {
                    Toggle("导航播报","临近转弯、偏航和到达时提醒",spoken,guidance::setSpoken)
                    if(spoken && voiceStatus.isNotBlank())Label(voiceStatus)
                    val start=course.segments.first().first()
                    val end=course.segments.last().last()
                    val rejoin=progress.rejoinPoint.takeIf { riding && selectedHere && progress.state==CourseState.OFF_ROUTE }
                    val dest=rejoin ?: if(riding)end else start
                    val label=if(rejoin!=null)"回路线" else if(riding)"到终点" else "到起点"
                    if(remember(context){amapCyclingIntent(start,"起点").resolveActivity(context.packageManager)!=null}) {
                        HorizontalDivider(color=rc.line)
                        SettingLink("用高德规划"+label,if(riding)"返回踏风后继续路书播报" else "打开高德地图的骑行路线",{try {
                            context.startActivity(amapCyclingIntent(dest,if(rejoin!=null)"路书接回点" else if(riding)"路书终点" else "路书起点"))
                            guidance.externalGuidance=riding
                        }
                            catch(_:ActivityNotFoundException){status="高德地图暂时无法打开。"}},RoadIcon.Location)
                    }
                }}
                item {Panel {
                    if(selectedHere) {
                        TextButton(onClick={guidance.clear();onBack()}) {Text(if(riding)"结束路书导航" else "本次自由骑行")}
                    } else TextButton(onClick={confirmRemove=true}) {Text("移除路书",color=rc.muted)}
                }}
                status?.let {item {Label(it,color=rc.warning)}}
            }
            Surface(color=rc.surface) {
                Button(onClick={
                    if(selectedHere)onBack() else scope.launch {
                        working=true
                        try {guidance.select(row,course);onBack()}
                        catch(cancel:CancellationException){throw cancel}
                        catch(_:Exception){status="暂时无法开始这份路书，请重新导入。"}
                        finally {working=false}
                    }
                },enabled=!working,modifier=Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=6.dp).heightIn(min=48.dp),shape=RoadShape.control) {
                    Text(when {
                        working -> "正在准备路线…"
                        selectedHere && riding -> "返回骑行"
                        selectedHere -> "完成"
                        riding -> "按此路书导航"
                        else -> "选为本次路书"
                    })
                }
            }
        }
    }
    if(confirmRemove && entry!=null)AlertDialog(onDismissRequest={confirmRemove=false},title={Text("移除这份路书？")},
        text={Text(entry.name)},confirmButton={TextButton(onClick={
            confirmRemove=false
            scope.launch {
                if(withContext(Dispatchers.IO) {library.remove(entry.id)}) {detailId=null;details=null;revision++}
                else status="移除失败，请重试。"
            }
        }){Text("移除")}},dismissButton={TextButton(onClick={confirmRemove=false}){Text("保留")}})
}

@Composable internal fun CourseBanner(guidance:RideCourse,rideState:String,locked:Boolean,onMap:Boolean,open:()->Unit) {
    val active by guidance.selected.collectAsState()
    if(active==null)return
    val progress by guidance.progress.collectAsState()
    val text=if(rideState=="recording")courseStatusText(progress) else "导航已暂停"
    val color=if(rideState=="recording" && progress.state==CourseState.OFF_ROUTE)rc.warning else rc.green
    val icon=when {
        rideState!="recording" -> RoadIcon.Pause
        progress.state==CourseState.ARRIVED -> RoadIcon.Flag
        progress.state!=CourseState.ON_ROUTE -> RoadIcon.Location
        progress.nextCueName in listOf("路线向左弯","左转","向左转") -> RoadIcon.TurnLeft
        progress.nextCueName in listOf("路线向右弯","右转","向右转") -> RoadIcon.TurnRight
        else -> RoadIcon.Route
    }
    Surface(shape=RoadShape.control,color=color.copy(alpha=.09f)) {
        Row(Modifier.fillMaxWidth().clickable(enabled=!locked,role=Role.Button,onClickLabel=if(onMap)"打开路书导航" else "查看骑行地图",onClick=open)
            .heightIn(min=48.dp).padding(horizontal=12.dp,vertical=5.dp),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            RoadSymbol(icon,color,Modifier.size(24.dp))
            Text(text,Modifier.weight(1f),fontSize=15.sp,fontWeight=FontWeight.SemiBold,color=rc.ink,maxLines=2,
                overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            if(rideState=="recording" && progress.state==CourseState.ON_ROUTE) progress.remainingM?.let {Label("剩 "+courseDistanceLabel(it))}
            if(!locked)RoadSymbol(RoadIcon.ChevronRight,rc.muted,Modifier.size(16.dp))
        }
    }
}
