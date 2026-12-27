package cn.roadmeter

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal fun scoreTime(ms:Long)=clockText(scoreSeconds(ms))

internal data class CourseScoreHistory(val rows:List<CoursePass>?,val error:Boolean,val retry:()->Unit)

@Composable internal fun rememberCourseHistory(store:Store,entry:CourseEntry?,course:BikeCourse?,
    active:Boolean,segment:Boolean,revision:Long):CourseScoreHistory {
    var attempt by remember { mutableIntStateOf(0) }
    var error by remember(entry,course,attempt,active) { mutableStateOf(false) }
    val rows by produceState<List<CoursePass>?>(null,entry,course,active,if(segment) revision else 0L,attempt) {
        value=null
        if(!active || entry==null)return@produceState
        error=false
        try {
            value=withContext(Dispatchers.IO) {
                if(segment) store.coursePasses(entry)
                else course?.let { store.routePasses(entry,it) { ensureActive() } }
            }
        } catch(_:android.database.SQLException) {error=true}
    }
    return CourseScoreHistory(rows,error) {attempt++}
}

/** All direct links use the same standings as the preview, without creating a map. */
@Composable internal fun CourseScorePage(entry: CourseEntry, segment: Boolean, back: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val engine = Engine.get(context)
    val revision by engine.course.segments.resultsRevision.collectAsState()
    val list = rememberLazyListState()
    var selected by rememberSaveable(entry.id, segment) { mutableStateOf<LongArray?>(null) }
    val closePass = { selected = null }
    BackHandler { if (selected != null) closePass() else back() }

    var reload by remember { mutableIntStateOf(0) }
    var failed by remember(entry.id, reload) { mutableStateOf(false) }
    val route = if (segment) null else key(entry.id, reload) {
        produceState<BikeCourse?>(null) {
            value = try {
                withContext(Dispatchers.IO) { engine.course.library.loadForNavigation(context, entry.id) }
            } catch (_: java.io.IOException) { null }
              catch (_: SecurityException) { null }
            failed = value == null
        }.value
    }
    val supported = segment || remember(route) { route?.supportsScores() == true }
    val history = rememberCourseHistory(engine.store, entry, route, supported, segment, revision)
    val pass = selected?.let { key ->
        history.rows?.firstOrNull { it.ride == key[0] && it.result.start == key[1] }
    }
    if (pass != null) {
        CoursePassReport(engine.store, pass, closePass, route = !segment)
        return
    }
    SettingsFrame(entry.name, if (selected == null) back else closePass) {
        when {
            failed -> TextButton(onClick = { reload++ }) { Text("路书读取失败，重试") }
            !supported && route != null -> Page { Label("对比成绩需要至少 60 米的连续路线。") }
            history.rows == null && !history.error -> Page { Label(if (segment) "正在读取成绩…" else "正在核对历史轨迹…") }
            selected != null && !history.error -> Page { Label("找不到这一趟记录。") }
            else -> LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                courseScores(engine.store, history.rows, history.error, history.retry, segment) {
                    selected = longArrayOf(it.ride, it.result.start)
                }
            }
        }
    }
}

internal fun LazyListScope.courseScores(store: Store, scores: List<CoursePass>?, error: Boolean,
    retry: () -> Unit, segment: Boolean, open: (CoursePass) -> Unit) {
    val standings = scores?.let(::CourseStandings)
    if (standings?.best != null) item { CourseScoreSummary(standings,store) }
    item { Section("历次成绩") }
    when {
        error -> item { TextButton(onClick = retry) {Text("成绩读取失败，重试")} }
        scores == null -> item { Label(if(segment) "正在读取成绩…" else "正在核对历史轨迹…") }
        scores.isEmpty() -> item {
            Label(if(segment) "还没有这段路的骑行成绩。顺向通过起点和终点后自动计时。"
                else "还没有完整骑过这条路线的记录。顺向骑完后，成绩会显示在这里。")
        }
        else -> items(scores, key = { "pass/${it.ride}/${it.result.start}" }) { pass ->
            CourseScoreRow(pass,standings?.best?.durationMs) { open(pass) }
        }
    }
}

/** Only the record header carries the gold mark. History rows stay compact. */
@Composable private fun ScoreHeading(title:String, record:Boolean) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val badge = record && maxWidth.value >= 128 * LocalDensity.current.fontScale
        Row(Modifier.heightIn(min=26.dp),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            if(record) {
                Row(Modifier.background(rc.awardBackground,RoundedCornerShape(7.dp))
                    .padding(horizontal=if(badge)6.dp else 4.dp,vertical=4.dp),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                    RoadSymbol(RoadIcon.Trophy,rc.award,Modifier.size(18.dp))
                    if(badge) Text("BEST",Modifier.clearAndSetSemantics {},color=rc.award,
                        fontWeight=FontWeight.ExtraBold,fontStyle=FontStyle.Italic,fontSize=11.sp,
                        lineHeight=13.sp,letterSpacing=.4.sp,maxLines=1)
                }
            } else RoadSymbol(RoadIcon.Stopwatch,rc.muted,Modifier.size(18.dp))
            Text(title,color=if(record)rc.ink else rc.muted,fontSize=13.sp,fontWeight=FontWeight.SemiBold)
        }
    }
}

@Composable private fun CourseScoreSummary(standings: CourseStandings, store: Store) {
    val best=standings.best ?: return
    val latest=standings.latest ?: return
    var comparing by rememberSaveable {mutableStateOf(false)}
    Surface(color=rc.hero,shape=RoadShape.card){
        Column {
            Row(Modifier.fillMaxWidth().padding(16.dp),horizontalArrangement=Arrangement.spacedBy(10.dp)){
                val other=if(best!=latest) "最近成绩" to latest else standings.reference?.let { "此前最佳" to it }
                listOfNotNull("个人最佳" to best,other).forEach { (title,row)->
                    Column(Modifier.weight(1f)){
                        ScoreHeading(title,row==best)
                        Spacer(Modifier.height(5.dp))
                        ReportNumber(scoreTime(row.durationMs),if(row.durationMs>=3599500)23 else 28)
                        Caption(dateText(row.result.start,"M月d日 HH:mm"),12,rc.muted)
                    }
                }
            }
            if(standings.reference!=null) {
                HorizontalDivider(Modifier.padding(horizontal=16.dp),color=rc.line)
                TextButton(onClick={comparing=true},modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)){
                    RoadSymbol(RoadIcon.History,rc.green,Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("对比成绩")
                }
            }
        }
    }
    if(comparing && standings.reference!=null) ComparePasses(store, standings) { comparing=false }
}

@Composable internal fun CourseScoreRow(row:CoursePass,best:Long?,action:String="查看当趟数据",open:()->Unit){
    val result=row.result
    Row(Modifier.fillMaxWidth().clickable(role=Role.Button,onClickLabel=action,onClick=open)
        .heightIn(min=58.dp).padding(horizontal=12.dp,vertical=7.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
        Column(Modifier.weight(1f)){
            Text(row.title(row.activity),color=rc.ink,fontWeight=FontWeight.Medium)
            Label(dateText(result.start,"yyyy/MM/dd HH:mm:ss"))
        }
        Column(horizontalAlignment=Alignment.End){
            Text(clockText(row.displaySeconds),color=rc.ink,fontWeight=FontWeight.SemiBold,fontSize=16.sp)
            when { !result.eligible->Caption("未完成",11,rc.warning)
                row.simulated->Caption("模拟骑行",11,rc.muted)
                best==result.end-result.start->Caption("个人最佳",11,rc.green,bold=true) }
        }
        RoadSymbol(RoadIcon.ChevronRight,rc.muted,Modifier.size(15.dp))
    }
    HorizontalDivider(color=rc.line)
}

private data class CoursePassReview(
    val activity:TrainingReview, val pass:TrainingReview, val distanceKm:Double?,
    val batterySamples:List<BatterySample>
)

@Composable internal fun CoursePassReport(store:Store,row:CoursePass,back:()->Unit,route:Boolean=false){
    val context=LocalContext.current.applicationContext
    var entire by rememberSaveable(row.ride,row.result.start){mutableStateOf(false)}
    val goBack:()->Unit={if(entire)entire=false else back()}
    BackHandler(onBack=goBack)
    val title=if(entire) row.activity else row.title(row.result.name)
    var error by remember(row){mutableStateOf(false)}
    val review by produceState<CoursePassReview?>(null,row){
        try {
            value=withContext(Dispatchers.IO) {
                val ride=store.ride(row.ride) ?: return@withContext null
                if(row.originMs!=null && row.originMs!=ride.startMs)return@withContext null
                val samples=store.samples(ride.id)
                val ftp=ride.ftpAtStart ?: context.getSharedPreferences("settings",android.content.Context.MODE_PRIVATE).getInt("ftp",0)
                val parent=trainingReview(ride,samples,store.laps(ride.id),ftp,store.physicsProfile(ride.id))
                    .copy(pauses=replayPauses(ride,store.events(ride.id)))
                val distances=HistoryDistanceTrace(parent.samples,parent.pauses)
                CoursePassReview(parent,segmentReview(parent,row.result,distances),
                    distances.between(row.result.start,row.result.end)?.div(1000.0),store.batterySamples(ride.id))
            }
            if(value==null)error=true
        } catch(_:android.database.SQLException){error=true}
    }
    val loaded=review
    val header:@Composable ()->Unit={
        Row(Modifier.fillMaxWidth().heightIn(min=56.dp).padding(end=12.dp),verticalAlignment=Alignment.CenterVertically){
            IconButton(onClick=goBack){RoadSymbol(RoadIcon.ChevronLeft,contentDescription="返回")}
            Column(Modifier.weight(1f)){Text(title,color=rc.ink,fontWeight=FontWeight.SemiBold)
                val start=if(entire) loaded?.activity?.ride?.startMs ?: row.result.start else row.result.start
                Label(dateText(start,"M月d日 HH:mm")+if(entire)"" else " · "+row.activity)}
            if(!entire && loaded!=null)TextButton(onClick={entire=true}){Text("所属骑行")}
        }
    }
    if(loaded==null)Column {header();Page{Label(if(error)"无法读取所属骑行。" else "正在读取当趟数据…")}}
    else key(entire,row.ride,row.result.start){
        if(entire){
            var edits by remember {mutableIntStateOf(0)}
            val segments=rememberHistorySegments(loaded.activity,edits)
            HistoryReport(loaded.activity,header,onScores=rememberMatchedRideComparison(store, loaded.activity),
                phases=segments?.phases.orEmpty(),
                batterySamples=loaded.batterySamples,onWarmupChanged={edits++})
        } else {
            val attempt=HistoryAttempt(row.result,row.number,loaded.distanceKm,route)
            HistoryReport(loaded.pass,header,HistoryAttemptSelection(listOf(attempt),attempt))
        }
    }
}
