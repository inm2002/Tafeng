package cn.roadmeter

import kotlin.math.abs

internal enum class WeatherKind(val title:String) { CLEAR("晴"),CLOUD("多云 / 阴"),FOG("雾"),RAIN("雨"),SNOW("雪"),STORM("雷雨"),OTHER("其他天况") }
internal fun weatherKind(code:Int?,weatherText:String?=null):WeatherKind?=when(code) {
    0,1 -> WeatherKind.CLEAR
    2,3 -> WeatherKind.CLOUD
    45,48 -> WeatherKind.FOG
    51,53,55,56,57,61,63,65,66,67,80,81,82 -> WeatherKind.RAIN
    71,73,75,77,85,86 -> WeatherKind.SNOW
    95,96,99 -> WeatherKind.STORM
    else -> if(!weatherText.isNullOrBlank() && weatherText!="未知" && !weatherText.equals("unknown",ignoreCase=true))
        WeatherKind.OTHER else null
}
internal data class WeatherDirectionPoint(val sec:Long,val fromDegrees:Double,val calm:Boolean)
/** One representative state per horizontal bin. A band never spans a recording break. */
internal data class WeatherBand(val start:Long,val end:Long,val kind:WeatherKind,val run:Int)
internal data class WeatherTimeline(val wind:TrainingTrace,val directions:List<WeatherDirectionPoint>,
                                    val bands:List<WeatherBand>,val recordedSlots:Int,val coveredSlots:Int,
                                    val start:Long,val end:Long,val sources:Set<String>)

/** Overview geometry is bounded by display resolution; the cursor always queries the original samples.
 * Directions are actual observations, never arithmetic averages around north.
 * If a bin contains several state runs, show only its final run, never join across the omitted break. */
internal fun weatherTimeline(samples:List<Sample>,start:Long,end:Long,bins:Int=320,directionSlots:Int=8):WeatherTimeline {
    require(bins in 1..1280 && directionSlots in 1..16 && end>=start)
    val span=(end-start).coerceAtLeast(1)
    val points=ArrayList<TracePoint>(bins*4)
    val arrows=arrayOfNulls<WeatherDirectionPoint>(directionSlots)
    val arrowDistance=DoubleArray(directionSlots){Double.POSITIVE_INFINITY}
    val bands=arrayOfNulls<WeatherBand>(bins)
    val sources=linkedSetOf<String>()
    var recorded=0;var covered=0;var count=0;var sum=0.0
    var rangeLow=Double.POSITIVE_INFINITY;var rangeHigh=Double.NEGATIVE_INFINITY
    var run=0;var weatherRun=0;var previousWind:Sample?=null;var previousWeather:Sample?=null
    var bin=-1;var first:TracePoint?=null;var low:TracePoint?=null;var high:TracePoint?=null;var last:TracePoint?=null
    fun flush() {points.addAll(listOfNotNull(first,low,high,last).distinct().sortedBy {it.sec})}
    for((index,s) in samples.withIndex()) {
        if(s.elapsedSec<start)continue
        if(s.elapsedSec>end)break
        if(index<samples.lastIndex && samples[index+1].elapsedSec==s.elapsedSec)continue
        recorded++
        val wind=s.windSpeedMps?.takeIf {it.isFinite() && it>=0}
        val direction=s.windFromDegrees?.takeIf {it.isFinite() && it in 0.0..360.0}
        val kind=weatherKind(s.weatherCode,s.weatherText)
        if(wind!=null || direction!=null || kind!=null) {
            covered++
            s.weatherSource?.let(sources::add)
        }
        val bucket=(((s.elapsedSec-start).toDouble()/span)*bins).toInt().coerceIn(0,bins-1)
        if(wind!=null) {
            val prior=previousWind
            if(prior==null || prior.segment!=s.segment || s.elapsedSec!=prior.elapsedSec+1)run++
            previousWind=s
            val p=TracePoint(s.elapsedSec,wind,run)
            if(bin!=bucket) {flush();first=p;low=p;high=p;bin=bucket}
            if(wind<checkNotNull(low).value)low=p
            if(wind>checkNotNull(high).value)high=p
            last=p;count++;sum+=wind;rangeLow=minOf(rangeLow,wind);rangeHigh=maxOf(rangeHigh,wind)
        } else previousWind=null
        if(direction!=null || wind==0.0) {
            val slot=(((s.elapsedSec-start).toDouble()/span)*directionSlots).toInt().coerceIn(0,directionSlots-1)
            val target=start+(slot+.5)*span/directionSlots
            val distance=abs(s.elapsedSec-target)
            if(distance<arrowDistance[slot]) {
                arrowDistance[slot]=distance
                arrows[slot]=WeatherDirectionPoint(s.elapsedSec,direction ?: 0.0,wind==0.0)
            }
        }
        if(kind!=null) {
            val prior=previousWeather
            if(prior==null || prior.segment!=s.segment || s.elapsedSec!=prior.elapsedSec+1 ||
                weatherKind(prior.weatherCode,prior.weatherText)!=kind) weatherRun++
            previousWeather=s
            val old=bands[bucket]
            bands[bucket]=if(old!=null && old.run==weatherRun && old.end+1==s.elapsedSec) old.copy(end=s.elapsedSec)
                else WeatherBand(s.elapsedSec,s.elapsedSec,kind,weatherRun)
        } else previousWeather=null
    }
    flush()
    return WeatherTimeline(TrainingTrace(points,rangeLow,rangeHigh,if(count==0)0.0 else sum/count,count),
        arrows.filterNotNull(),bands.filterNotNull(),recorded,covered,start,end,sources)
}
