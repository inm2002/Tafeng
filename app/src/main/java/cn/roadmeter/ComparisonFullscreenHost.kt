package cn.roadmeter

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Only immutable record coordinates cross the lazy-item boundary; never an Activity or a View. */
internal data class ComparisonFullscreenRequest(
    val start:Long,val end:Long,val firstSample:Int,val afterSample:Int,
    val cursor:Long?,val highlighted:String,val sameUnits:Boolean
)

internal val LocalComparisonFullscreenOpen=staticCompositionLocalOf<((ComparisonFullscreenRequest)->Unit)?> {null}
internal val LocalComparisonFullscreenVisible=staticCompositionLocalOf {false}

/** Lives above the history sheet and its lazy items so font/rotation changes cannot dismiss a chart. */
@Composable internal fun ComparisonFullscreenHost(data:TrainingReview,cache:ReportTraceCache,
    selectedNames:List<String>,selectMetrics:(List<String>)->Unit,content:@Composable ()->Unit) {
    var opened by rememberSaveable(data.ride.id) {mutableStateOf(false)}
    var start by rememberSaveable(data.ride.id) {mutableLongStateOf(0)}
    var end by rememberSaveable(data.ride.id) {mutableLongStateOf(data.endSec)}
    var first by rememberSaveable(data.ride.id) {mutableIntStateOf(0)}
    var after by rememberSaveable(data.ride.id) {mutableIntStateOf(data.samples.size)}
    var cursor by rememberSaveable(data.ride.id) {mutableStateOf<Long?>(null)}
    var highlighted by rememberSaveable(data.ride.id) {mutableStateOf("")}
    var sameUnits by rememberSaveable(data.ride.id) {mutableStateOf(true)}
    val open:(ComparisonFullscreenRequest)->Unit=remember(data.ride.id) {{request->
        start=request.start;end=request.end;first=request.firstSample;after=request.afterSample
        cursor=request.cursor;highlighted=request.highlighted;sameUnits=request.sameUnits;opened=true
    }}
    CompositionLocalProvider(LocalComparisonFullscreenOpen provides open,
        LocalComparisonFullscreenVisible provides opened) {content()}
    if(opened) key(data.ride.id,start,end,first,after) {
        val samples=remember(data.samples,first,after) {
            val from=first.coerceIn(0,data.samples.size)
            data.samples.subList(from,after.coerceIn(from,data.samples.size))
        }
        val selected=remember(selectedNames,data.metrics) {
            selectedNames.distinct().mapNotNull {name->data.metrics.find {it.name==name}}.take(4)
        }
        val prepared by produceState<Map<TrainingMetric,TrainingTrace>?>(null,cache,selectedNames,start to end,first to after) {
            value=withContext(Dispatchers.Default) {selected.associateWith {cache.metric(samples,it,start,end).trace}}
        }
        val traces=prepared.orEmpty().filterKeys {it in selected}
        val shared=sameUnits && selected.size>1 && selected.map {it.unit}.distinct().size==1
        val bounds=remember(traces,shared) {
            val own=traces.filterValues {it.count>0}.mapValues {(metric,trace)->chartBounds(metric,trace.low,trace.high)}
            if(shared && own.isNotEmpty()) {
                val common=ChartBounds(own.values.minOf {it.floor},own.values.maxOf {it.ceiling})
                own.mapValues {common}
            } else own
        }
        ComparisonExpanded(data,samples,start,end,cache,selected,selectedNames,selectMetrics,
            traces,bounds,shared,cursor,{cursor=it},selected.find {it.name==highlighted} ?: selected.firstOrNull(),
            {highlighted=it.name},{opened=false})
    }
}
