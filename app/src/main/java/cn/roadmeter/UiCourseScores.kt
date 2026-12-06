package cn.roadmeter

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class CoursePass(val ride:Long,val activity:String,val result:SegmentResult,val number:Int?=null) {
    fun title(name:String)=number?.let {"$name · 第 $it 趟"} ?: name
}

internal fun Store.coursePasses(entry:CourseEntry):List<CoursePass> {
    val query="""SELECT s.ride,r.title,r.isSimulated,r.start,s.start,s.end,s.ridingMs,s.interruption
        FROM segment_results s JOIN rides r ON r.id=s.ride WHERE s.course=? AND r.state='saved'
        ORDER BY s.start DESC,s.ride DESC"""
    val rows=readableDatabase.rawQuery(query,arrayOf(entry.id)).use { cursor ->
        buildList {
            while(cursor.moveToNext()){
                val start=cursor.getLong(4);val end=cursor.getLong(5)
                add(CoursePass(cursor.getLong(0),rideDisplayTitle(cursor.getString(1),cursor.getInt(2)!=0,cursor.getLong(3)),
                    SegmentResult(entry.id,entry.name,start,end,if(cursor.isNull(6))end-start else cursor.getLong(6),cursor.getString(7))))
            }
        }
    }
    return numberCoursePasses(rows)
}

internal fun numberCoursePasses(rows:List<CoursePass>):List<CoursePass> {
    val numbers=rows.groupBy { it.ride }.mapValues { (_,ride) -> completedPassNumbers(ride.map {it.result}) }
    return rows.map { row -> row.copy(number=numbers.getValue(row.ride)[row.result]) }
}

@Composable internal fun CourseScoreSummary(rows:List<CoursePass>){
    val complete=remember(rows){rows.filter {it.result.eligible}}
    val best=complete.minByOrNull {it.result.end-it.result.start} ?: return
    val latest=complete.first()
    Surface(color=rc.hero,shape=RoadShape.card){
        Row(Modifier.fillMaxWidth().padding(16.dp),horizontalArrangement=Arrangement.spacedBy(10.dp)){
            listOf("个人最佳" to best,"最近成绩" to latest).forEach { (title,row)->
                Column(Modifier.weight(1f)){
                    Caption(title,13,androidx.compose.ui.graphics.Color(0xFFCDDAC9))
                    ReportNumber(clockText((row.result.end-row.result.start)/1000),28,androidx.compose.ui.graphics.Color.White)
                    Caption(dateText(row.result.start,"M月d日 HH:mm"),12,androidx.compose.ui.graphics.Color(0xFFCDDAC9))
                }
            }
        }
    }
}

@Composable internal fun CourseScoreRow(row:CoursePass,best:Long?,open:()->Unit){
    val result=row.result
    Row(Modifier.fillMaxWidth().clickable(role=Role.Button,onClickLabel="查看当趟数据",onClick=open)
        .heightIn(min=58.dp).padding(horizontal=12.dp,vertical=7.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
        Column(Modifier.weight(1f)){
            Text(row.title(row.activity),color=rc.ink,fontWeight=FontWeight.Medium)
            Label(dateText(result.start,"yyyy/MM/dd HH:mm:ss"))
        }
        Column(horizontalAlignment=Alignment.End){
            Text(clockText((result.end-result.start)/1000),color=rc.ink,fontWeight=FontWeight.SemiBold,fontSize=16.sp)
            when { !result.eligible->Caption("未完成",11,rc.warning)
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

@Composable internal fun CoursePassReport(store:Store,row:CoursePass,back:()->Unit){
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
            HistoryReport(loaded.activity,header,phases=segments?.phases.orEmpty(),
                batterySamples=loaded.batterySamples,onWarmupChanged={edits++})
        } else {
            val attempt=HistoryAttempt(row.result,row.number,loaded.distanceKm)
            HistoryReport(loaded.pass,header,HistoryAttemptSelection(listOf(attempt),attempt))
        }
    }
}
