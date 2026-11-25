package cn.roadmeter

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.*

private data class Readout(val name:String,val value:String,val unit:String,val icon:String,val note:String="")
private fun withValue(label:String, value:Number?, unit:String="", digits:Int=0):String =
    value?.let { label+" "+decimal(it.toDouble(),digits)+unit } ?: ""

internal fun rideReadoutRowHeight(fontScale:Float)=(25f+60f*fontScale).dp
internal fun rideReadoutColumns(fieldCount:Int,wide:Boolean,width:Dp,fontScale:Float)=
    if(fieldCount<=4 || wide || width.value/fontScale<350f) 2 else 3

internal fun rideReadoutColumns(fieldCount:Int,wide:Boolean,width:Dp,height:Dp,fontScale:Float):Int {
    val columns=rideReadoutColumns(fieldCount,wide,width,fontScale)
    if(columns!=3)return columns
    // In a tall portrait grid, compare the width available for a distance (88.88) with
    // the height left for digits on three rows. Keep the arrangement stable as readings change.
    // Four tabular figures and the decimal point in Barlow Condensed occupy 2.049 em.
    val threeAcrossSize=(width.value/3f-12f)/2.049f
    val threeDownRow=(height.value-2f)/3f
    val threeDownSize=(threeDownRow-10f-42f*fontScale)/1.2f
    return if(threeDownRow>=rideReadoutRowHeight(fontScale).value && threeDownSize>threeAcrossSize*1.1f) 2 else 3
}

@Composable internal fun RideReadouts(l:Live,page:Int,modifier:Modifier,wide:Boolean,overview:List<String>,
    onReadoutClick:((Int)->Unit)?=null,selectedReadout:Int?=null) {
    val heart=Readout("心率",l.hr?.toString() ?: "—","bpm","heart",withValue("平均",l.rideAvgHr))
    val cadence=Readout("踏频",l.cadence?.toString() ?: "—","rpm","crank")
    val grade=Readout("坡度",gradeText(l.grade),"%","grade")
    val distance=Readout("骑行距离",decimal(l.distanceM/1000,2),"km","distance", "本圈 "+decimal(l.lapDistanceM/1000,2))
    val speed=Readout("速度",decimal(l.speedKmh),"km/h","speed",withValue("均速",l.rideAvgSpeedKmh,digits=1))
    val heightLabel=if(l.altitudeSource.endsWith("相对高度")) "相对高度" else "海拔"
    val altitude=Readout(heightLabel,decimal(l.altitudeM,0),"m","mountain")
    val ascent=Readout("累计爬升",decimal(l.ascentM,0),"m","ascent")
    val power=Readout("3 秒功率",l.power3s?.toString() ?: "—","W","bolt",withValue("平均",l.rideAvgPower))
    val fields=when(page) {
        1->listOf(heart,cadence,speed,Readout("本圈距离",decimal(l.lapDistanceM/1000,2),"km","distance"),
            Readout("本圈均心率",decimal(l.lapAvgHr,0),"bpm","heart"),
            Readout("峰值功率",l.powerMax?.toString() ?: "—","W","bolt"))
        2->listOf(power,heart,cadence,speed,distance,altitude)
        else->overview.map { key ->
            when(key) {
                "hr"->heart
                "cadence"->cadence
                "grade"->grade
                "distance"->distance
                "ascent"->ascent
                "speedAvg"->Readout("平均速度",decimal(l.rideAvgSpeedKmh),"km/h","speed")
                "speedMax"->Readout("最高速度",decimal(l.speedMax),"km/h","speed")
                "power"->Readout("瞬时功率",l.power?.toString() ?: "—","W","bolt")
                "powerAvg"->Readout("平均功率",decimal(l.rideAvgPower,0),"W","bolt")
                "powerMax"->Readout("峰值功率",l.powerMax?.toString() ?: "—","W","bolt")
                "lapTime"->Readout("本圈计时",clockText(l.lapMovingSec),"","flag")
                "lapDistance"->Readout("本圈距离",decimal(l.lapDistanceM/1000,2),"km","distance")
                "pressure"->Readout("手机气压",decimal(l.pressureHpa),"hPa","pressure",if(l.hasBarometer) "传感器实测" else "手机无气压计")
                "temperature"->Readout("当地气温",decimal(l.weather?.current?.temperatureC.takeIf { l.weatherApplicable }),"°C","temperature",
                    l.weather?.source?.takeIf {l.weatherApplicable} ?: "等待附近天气")
                "wind"->Readout("当地风速",decimal(l.weather?.current?.windSpeedMps.takeIf { l.weatherApplicable }),"m/s","wind",
                    if(l.weatherApplicable) windDirectionText(l.weather?.current?.windFromDegrees) else "等待附近天气")
                "headwind"->Readout("迎风分量",decimal(l.headwindMps),"m/s","wind","负值为顺风")
                "resistance"->Readout("阻力功率估算",decimal(l.estimatedPowerW,0),"W","bolt","非功率计实测")
                else->altitude
            }
        }
    }
    BoxWithConstraints(modifier.clip(RoadShape.control).background(rc.surface).border(1.dp,rc.line,RoadShape.control)) {
        val density=LocalDensity.current
        val scale=density.fontScale
        val count=rideReadoutColumns(fields.size,wide,maxWidth,maxHeight,scale)
        val rows=fields.chunked(count)
        val dividerPx=with(density){1.dp.roundToPx()}
        val cellWidth=(constraints.maxWidth-(count-1)*dividerPx)/count
        val cellHeight=(constraints.maxHeight-(rows.size-1)*dividerPx)/rows.size
        val cellWidthDp=with(density){cellWidth.toDp()}
        val cellHeightDp=with(density){cellHeight.toDp()}
        val side=if(cellWidthDp<140.dp) 6.dp else 8.dp
        val compact=cellHeightDp<(94f*scale).dp
        val vertical=if(compact) 2.dp else 5.dp
        val iconSize=if(compact) 17.dp else 19.dp
        val headerStyle=LocalTextStyle.current.copy(fontSize=if(compact)16.sp else 17.sp,
            lineHeight=if(compact)20.sp else 21.sp,fontWeight=FontWeight.SemiBold)
        val unitStyle=LocalTextStyle.current.copy(fontSize=15.sp,lineHeight=18.sp,fontWeight=FontWeight.SemiBold)
        val measurer=rememberTextMeasurer()
        val names=fields.map {it.name}
        val innerWidth=cellWidth-2*with(density){side.roundToPx()}
        val labelWidth=(innerWidth-with(density){iconSize.roundToPx()+4.dp.roundToPx()}).coerceAtLeast(1)
        val headerPx=remember(names,labelWidth,measurer,headerStyle) {
            names.maxOf {measurer.measure(it,headerStyle,maxLines=2,constraints=Constraints(maxWidth=labelWidth)).size.height}
        }
        val footerPx=remember(measurer,unitStyle) {measurer.measure("km",unitStyle,maxLines=1).size.height}
        val bodyHeight=cellHeight-2*with(density){vertical.roundToPx()}-headerPx-footerPx
        val numeralSize=rememberGridNumeralSize(fields.map {it.value},innerWidth-with(density){2.dp.roundToPx()},bodyHeight-2)
        val headerHeight=with(density){headerPx.toDp()}
        val footerHeight=with(density){footerPx.toDp()}
        Column(Modifier.fillMaxSize()) {
            rows.forEachIndexed {r,group->
                if(r>0)Spacer(Modifier.fillMaxWidth().height(1.dp).background(rc.line))
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    group.forEachIndexed {c,metric->
                        if(c>0)Spacer(Modifier.fillMaxHeight().width(1.dp).background(rc.line))
                        val index=r*count+c
                        val editable=onReadoutClick!=null
                        val picked=editable && selectedReadout==index
                        ReadoutCell(metric,numeralSize,headerStyle,unitStyle,iconSize,headerHeight,footerHeight,
                            showNote=cellHeightDp>(100f*scale).dp,modifier=Modifier.weight(1f).fillMaxHeight()
                            .then(when(metric.name) {
                                "踏频"->Modifier.readingDrawTrace(l,"cadence",l.cadencePacketMs.takeIf {l.cadence!=null})
                                "坡度"->Modifier.readingDrawTrace(l,"grade",l.fixReceivedMs.takeIf {l.grade!=null},l.fixMeasurementMs)
                                "瞬时功率"->Modifier.readingDrawTrace(l,"power",l.powerPacketMs.takeIf {l.power!=null})
                                else->Modifier
                            })
                            .then(if(editable)Modifier.clickable(role=Role.Button) {onReadoutClick?.invoke(index)} else Modifier)
                            .then(if(picked)Modifier.background(rc.green.copy(alpha=.08f)).border(2.dp,rc.green,RoadShape.small) else Modifier)
                            .semantics(mergeDescendants=true) {if(editable)selected=picked}
                            .padding(horizontal=side,vertical=vertical))
                    }
                    repeat(count-group.size) {Spacer(Modifier.weight(1f))}
                }
            }
        }
    }
}

/** Time of the first Compose draw of this observation. Panel scanout and sensor-side delays are separate. */
@Composable internal fun Modifier.readingDrawTrace(live:Live,metric:String,received:Long?,measured:Long?=received):Modifier {
    if(live.rideId==null || received==null || received<=0)return this
    val context=LocalContext.current
    val log=remember(context){Diagnostics.get(context)}
    val seen=remember(live.rideId,metric){LongArray(2)}
    return drawWithContent {
        drawContent()
        if(received!=seen[0]) {
            seen[0]=received
            val now=android.os.SystemClock.elapsedRealtime()
            if(log.enabled || now-seen[1]>=10_000) {
                seen[1]=now
                log.event("ui","readout_draw",mapOf("metric" to metric,"measuredMs" to measured,
                    "receivedMs" to received,"publishedMs" to live.publishedMs,"drawMs" to now,
                    "receiveToDrawMs" to now-received))
            }
        }
    }
}

@Composable private fun ReadoutCell(metric:Readout,numeralSize:Float,headerStyle:TextStyle,unitStyle:TextStyle,
    iconSize:Dp,headerHeight:Dp,footerHeight:Dp,showNote:Boolean,modifier:Modifier) {
    val color=when(metric.icon) {
        "heart"->trainingChartColor(TrainingMetric.HEART,rc.dark)
        "ascent","grade","mountain"->if(rc.dark)ice else Color(0xFF196858)
        else->rc.muted
    }
    Column(modifier) {
        Row(Modifier.fillMaxWidth().height(headerHeight),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(4.dp)) {
            RideIcon(metric.icon,color,Modifier.size(iconSize))
            Text(metric.name,Modifier.weight(1f),color=rc.ink,style=headerStyle,maxLines=2,overflow=TextOverflow.Ellipsis)
        }
        Box(Modifier.fillMaxWidth().weight(1f),contentAlignment=Alignment.Center) {
            Numeral(metric.value,numeralSize,rc.ink)
        }
        Row(Modifier.fillMaxWidth().height(footerHeight),verticalAlignment=Alignment.Bottom) {
            if(showNote && metric.note.isNotEmpty()) Caption(metric.note,13,rc.muted,Modifier.weight(1f).padding(end=3.dp))
            else Spacer(Modifier.weight(1f))
            if(metric.unit.isNotEmpty()) Text(metric.unit,color=rc.muted,style=unitStyle,maxLines=1,softWrap=false)
        }
    }
}

@Composable internal fun RideIcon(key:String,color:Color,modifier:Modifier) {
    RoadSymbol(when(key) {
        "heart" -> RoadIcon.Heart
        "bolt" -> RoadIcon.Power
        "gps" -> RoadIcon.Location
        "flag" -> RoadIcon.Flag
        "pause" -> RoadIcon.Pause
        "play" -> RoadIcon.Play
        "save" -> RoadIcon.Check
        "crank" -> RoadIcon.Cadence
        "distance" -> RoadIcon.Route
        "grade" -> RoadIcon.Grade
        "ascent" -> RoadIcon.Ascent
        "mountain" -> RoadIcon.Mountain
        "pressure" -> RoadIcon.Pressure
        "temperature" -> RoadIcon.Temperature
        "wind" -> RoadIcon.Wind
        else -> RoadIcon.Speed
    },color,modifier)
}
