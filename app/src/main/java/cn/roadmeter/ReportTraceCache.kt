package cn.roadmeter

internal data class ReportMetricTrace(val trace:TrainingTrace,val recordedSlots:Int)
internal data class ReportTotals(val work:RecordedWork?,val energy:EnergyEstimate?,val heartBands:List<HeartBand>)
internal data class ReportWeatherPeriods(val periods:List<WeatherPeriod>,val recordedSlots:Int) {
    val coveredSlots=periods.sumOf { it.count }
}
internal data class ReportPage(val index:Int,val totalPages:Int,val fromIndex:Int,val untilIndex:Int)

/** Page bounds only; never collapse distinct recorded weather values to make the UI cheaper. */
internal fun reportPage(totalItems:Int,requestedPage:Int,itemsPerPage:Int=6):ReportPage {
    require(totalItems>=0 && itemsPerPage>0)
    val pages=if(totalItems==0) 1 else (totalItems-1)/itemsPerPage+1
    val index=requestedPage.coerceIn(0,pages-1)
    val from=index*itemsPerPage
    return ReportPage(index,pages,from,minOf(totalItems.toLong(),from.toLong()+itemsPerPage).toInt())
}

/** Per-report cache for one immutable sample list and its contiguous lap slices.
 * Bounded so scrolling through many focused periods cannot retain every chart indefinitely. */
internal class ReportTraceCache(private val fullSamples:List<Sample>, private val capacity:Int=48) {
    init { require(capacity>0) }
    private data class Key(val metric:TrainingMetric,val start:Long,val end:Long,
                           val firstTime:Long?,val lastTime:Long?,val size:Int)
    private val traces=object:LinkedHashMap<Key,ReportMetricTrace>(capacity,.75f,true) {
        override fun removeEldestEntry(eldest:MutableMap.MutableEntry<Key,ReportMetricTrace>?):Boolean=size>capacity
    }
    private data class RangeKey(val start:Long,val end:Long,val firstTime:Long?,val lastTime:Long?,val size:Int)
    private val weather=object:LinkedHashMap<RangeKey,ReportWeatherPeriods>(8,.75f,true) {
        override fun removeEldestEntry(eldest:MutableMap.MutableEntry<RangeKey,ReportWeatherPeriods>?):Boolean=size>minOf(capacity,8)
    }
    private val weatherCharts=object:LinkedHashMap<RangeKey,WeatherTimeline>(8,.75f,true) {
        override fun removeEldestEntry(eldest:MutableMap.MutableEntry<RangeKey,WeatherTimeline>?):Boolean=size>minOf(capacity,8)
    }
    @Volatile private var preparedTotals:ReportTotals?=null
    private val totalsOnce by lazy {
        val power=measuredPowerIntegral(fullSamples)
        ReportTotals(power?.recordedWork(),power?.energyEstimate(),heartDistribution(fullSamples))
            .also { preparedTotals=it }
    }
    private val curve by lazy {
        bestPowerEfforts(fullSamples,listOf(5,10,15,30,60,120,180,300,600,900,1200,1800,3600))
    }
    fun powerCurve():List<PowerEffort> = curve
    fun cachedTotals():ReportTotals?=preparedTotals
    /** Called by the background producer; UI reads cachedTotals without waiting for the lazy lock. */
    fun totals():ReportTotals=totalsOnce
    private fun key(samples:List<Sample>,metric:TrainingMetric,start:Long,end:Long)=
        Key(metric,start,end,samples.firstOrNull()?.timeMs,samples.lastOrNull()?.timeMs,samples.size)

    @Synchronized fun cachedMetric(samples:List<Sample>,metric:TrainingMetric,start:Long,end:Long):ReportMetricTrace? =
        traces[key(samples,metric,start,end)]

    /** Scalar keys avoid hashing thousands of Sample objects on each Compose recomposition. */
    fun metric(samples:List<Sample>,metric:TrainingMetric,start:Long,end:Long):ReportMetricTrace {
        val key=key(samples,metric,start,end)
        synchronized(this) { traces[key]?.let { return it } }
        // Never hold the lock during analysis: the UI thread only reads cached results.
        val computed=ReportMetricTrace(trainingTrace(samples,metric,start,end),recordedSecondCount(samples,start,end))
        return synchronized(this) { traces[key] ?: computed.also { traces[key]=it } }
    }

    private fun rangeKey(samples:List<Sample>,start:Long,end:Long)=
        RangeKey(start,end,samples.firstOrNull()?.timeMs,samples.lastOrNull()?.timeMs,samples.size)

    @Synchronized fun cachedWeather(samples:List<Sample>,start:Long,end:Long):ReportWeatherPeriods?=
        weather[rangeKey(samples,start,end)]

    fun weather(samples:List<Sample>,start:Long,end:Long):ReportWeatherPeriods {
        val key=rangeKey(samples,start,end)
        synchronized(this) { weather[key]?.let { return it } }
        val computed=ReportWeatherPeriods(weatherPeriods(samples,start,end),recordedSecondCount(samples,start,end))
        return synchronized(this) { weather[key] ?: computed.also { weather[key]=it } }
    }

    @Synchronized fun cachedWeatherTimeline(samples:List<Sample>,start:Long,end:Long):WeatherTimeline?=
        weatherCharts[rangeKey(samples,start,end)]

    fun weatherTimeline(samples:List<Sample>,start:Long,end:Long):WeatherTimeline {
        val key=rangeKey(samples,start,end)
        synchronized(this) {weatherCharts[key]?.let {return it}}
        val computed=cn.roadmeter.weatherTimeline(samples,start,end)
        return synchronized(this) {weatherCharts[key] ?: computed.also {weatherCharts[key]=it}}
    }
}
