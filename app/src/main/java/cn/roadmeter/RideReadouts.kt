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

/** Match Ride.recordedDistanceKm. A measured standstill counts, a timer alone does not. */
internal val Live.recordedDistanceKm:Double?
    get()=(distanceM/1000.0).takeIf { distanceM>0.0 || speedMax!=null }

internal data class Readout(
    val name:String,val value:String,val unit:String,val icon:String,
    // Null means the cell never needs a note. Empty keeps the slot while waiting for a reading.
    val note:String?=null,
    // Measure the longest name available to this device so a sensor handoff cannot shift other cells.
    val headerSample:String=name
)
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

internal fun rideReadoutFields(l:Live,page:Int,overview:List<String>,equipment:DashboardEquipment):List<Readout> {
    val heart=Readout("心率",l.hr?.toString() ?: "—","bpm","heart",withValue("平均",l.rideAvgHr))
    val cadence=Readout("踏频",l.cadence?.toString() ?: "—","rpm","crank")
    val grade=Readout("坡度",gradeText(l.grade),"%","grade")
    val km=l.recordedDistanceKm
    val lapKm=km?.let { l.lapDistanceM/1000.0 }
    val lapDistance=Readout("本圈距离",decimal(lapKm,2),"km","distance")
    val distance=Readout("骑行距离",decimal(km,2),"km","distance")
    val speed=Readout("速度",decimal(l.speedKmh),"km/h","speed")
    val heightLabel=if(l.altitudeSource.endsWith("相对高度")) "相对高度" else "海拔"
    val altitude=Readout(heightLabel,decimal(l.altitudeM,0),"m","mountain",
        headerSample=if(l.hasBarometer)"相对高度" else heightLabel)
    val ascent=Readout("累计爬升",decimal(l.ascentM.takeIf { l.hasClimbData },0),"m","ascent",
        l.ascentNote)
    val power=Readout(l.power3sLabel,l.displayPower3s?.toString() ?: "—","W","bolt",
        if(l.displayPower3s==null) l.powerNote else if(l.usingEstimatedPower) "" else withValue("平均",l.rideAvgPower),
        headerSample=if(equipment.canEstimate)threeSecondPowerEstimateLabel else l.power3sLabel)
    val peak=if(l.powerMax==null && (l.ridePeakEstimate!=null || l.usingEstimatedPower))
        Readout("最高估算功率",decimal(l.ridePeakEstimate,0),"W","bolt")
        else Readout("最高实测功率",l.powerMax?.toString() ?: "—","W","bolt")
    val lapTime=Readout("本圈计时",clockText(l.lapMovingSec),"","flag")
    val lapHeart=Readout("本圈平均心率",decimal(l.lapAvgHr,0),"bpm","heart")
    val avgSpeed=Readout("平均速度",decimal(l.rideAvgSpeedKmh),"km/h","speed")
    val maxSpeed=Readout("最高速度",decimal(l.speedMax),"km/h","speed")
    val fields=when(page) {
        1->if(equipment.lapTraining) listOf(lapTime,lapDistance,
            if(equipment.heartRate)heart else grade,if(equipment.heartRate)lapHeart else maxSpeed,
            avgSpeed,distance)
        else listOf(if(equipment.heartRate)heart else grade,if(equipment.powerMeter)cadence else lapTime,
            speed,lapDistance,if(equipment.heartRate)lapHeart else avgSpeed,peak)
        2->listOf(if(equipment.lapTraining)lapTime else power,if(equipment.heartRate)heart else lapDistance,
            if(equipment.powerMeter)cadence else avgSpeed,speed,distance,altitude)
        else->overview.map { key ->
            when(key) {
                "hr"->heart
                "cadence"->cadence
                "grade"->grade
                "distance"->distance
                "ascent"->ascent
                "speedAvg"->avgSpeed
                "speedMax"->maxSpeed
                "power"->Readout("瞬时功率",l.power?.toString() ?: "—","W","bolt",if(l.power==null)"等待功率计" else "")
                "powerAvg"->if(l.rideAvgPower==null && (l.rideAvgEstimate!=null || l.usingEstimatedPower))
                    Readout("平均估算功率",decimal(l.rideAvgEstimate,0),"W","bolt")
                    else Readout("平均实测功率",decimal(l.rideAvgPower,0),"W","bolt")
                "powerMax"->peak
                "lapTime"->lapTime
                "lapDistance"->lapDistance
                "pressure"->Readout("手机气压",decimal(l.pressureHpa),"hPa","pressure",if(l.hasBarometer) "" else "手机无气压计")
                "temperature"->Readout("当地气温",decimal(l.weather?.current?.temperatureC.takeIf { l.weatherApplicable }),"°C","temperature",
                    if(l.weatherApplicable) "" else "等待附近天气")
                "wind"->Readout("当地风速",decimal(l.weather?.current?.windSpeedMps.takeIf { l.weatherApplicable }),"m/s","wind",
                    if(l.weatherApplicable) windDirectionText(l.weather?.current?.windFromDegrees) else "等待附近天气")
                "headwind"->Readout(if((l.headwindMps ?: 0.0)<0) "顺风分量估算" else TrainingMetric.HEADWIND.label,
                    decimal(l.headwindMps?.let { kotlin.math.abs(it) }),"m/s","wind")
                "estimate3"->Readout(threeSecondPowerEstimateLabel,decimal(l.estimate3,0),"W","bolt",if(l.estimate3==null)l.estimateNote(3) else "")
                "estimate30"->Readout(thirtySecondPowerEstimateLabel,decimal(l.estimate30,0),"W","bolt",if(l.estimate30==null)l.estimateNote(30) else "")
                "resistance"->Readout(TrainingMetric.RESISTANCE_POWER.label,decimal(l.estimatedPowerW,0),"W","bolt",if(l.estimatedPowerW==null)l.resistanceNote else "")
                else->altitude
            }
        }
    }
    // A first lap is the entire ride. Subsequent laps and averages need a note only without a dedicated cell.
    return fields.map { field ->
        when {
            field===distance && lapDistance !in fields -> field.copy(note=if(l.lapNumber>1)withValue("本圈",lapKm,digits=2) else "")
            field===speed && avgSpeed !in fields -> field.copy(note=withValue("均速",l.rideAvgSpeedKmh,digits=1))
            else -> field
        }
    }
}

private data class GridHeader(val heightPx:Int,val inlineUnits:Boolean,val showIcon:List<Boolean>)

@Composable internal fun RideReadouts(l:Live,page:Int,modifier:Modifier,wide:Boolean,overview:List<String>,
    equipment:DashboardEquipment,onReadoutClick:((Int)->Unit)?=null,selectedReadout:Int?=null) {
    val fields=rideReadoutFields(l,page,overview,equipment)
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
        val labels=fields.map {it.headerSample to it.unit}
        val innerWidth=cellWidth-2*with(density){side.roundToPx()}
        val header=remember(labels,innerWidth,iconSize,measurer,headerStyle,unitStyle,density) {
            val gap=with(density){4.dp.roundToPx()}
            val iconWidth=with(density){iconSize.roundToPx()}+gap
            val names=labels.map { (name,_) ->
                measurer.measure(name,headerStyle,maxLines=2,constraints=Constraints(maxWidth=innerWidth.coerceAtLeast(1)))
            }
            val widths=labels.mapIndexed { i,(_,unit) ->
                names[i].size.width + if(unit.isEmpty()) 0 else gap + measurer.measure(unit,unitStyle,maxLines=1).size.width
            }
            // Omit a decorative icon before wrapping a long title. Keep the unit in the same place in all cells.
            val inline=names.all { it.lineCount==1 } && widths.all { it<=innerWidth }
            val icons=names.mapIndexed { i,name -> name.lineCount==1 && (if(inline) widths[i] else name.size.width)+iconWidth<=innerWidth }
            GridHeader(names.maxOf { it.size.height },inline,icons)
        }
        val showNote=cellHeightDp>(100f*scale).dp
        val reserveFooter=!header.inlineUnits || (showNote && fields.any { it.note!=null })
        val footerPx=if(reserveFooter)remember(measurer,unitStyle) {measurer.measure("km",unitStyle,maxLines=1).size.height} else 0
        val bodyHeight=cellHeight-2*with(density){vertical.roundToPx()}-header.heightPx-footerPx
        val numeralSizes=rememberGridNumeralSizes(fields.map {it.value},innerWidth-with(density){2.dp.roundToPx()},bodyHeight-2)
        val headerHeight=with(density){header.heightPx.toDp()}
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
                        ReadoutCell(metric,numeralSizes[index].toFloat(),headerStyle,unitStyle,
                            if(header.showIcon[index])iconSize else 0.dp,headerHeight,footerHeight,header.inlineUnits,
                            showNote=showNote,modifier=Modifier.weight(1f).fillMaxHeight()
                            .then(when(metric.name) {
                                "速度"->Modifier.readingDrawTrace(l,"speed",l.speedReceivedMs.takeIf {l.speedKmh!=null},l.speedObservedMs)
                                "踏频"->Modifier.readingDrawTrace(l,"cadence",l.cadencePacketMs.takeIf {l.cadence!=null})
                                "坡度"->Modifier.readingDrawTrace(l,"grade",l.fixReceivedMs.takeIf {l.grade!=null},l.fixMeasurementMs)
                                "瞬时功率"->Modifier.readingDrawTrace(l,"power",l.powerPacketMs.takeIf {l.power!=null})
                                "3 秒功率"->Modifier.readingDrawTrace(l,"power3s",l.powerPacketMs.takeIf {l.power3s!=null})
                                threeSecondPowerEstimateLabel->Modifier.readingDrawTrace(l,"estimate3s",l.estimateGeneratedMs.takeIf {l.estimate3!=null})
                                thirtySecondPowerEstimateLabel->Modifier.readingDrawTrace(l,"estimate30s",l.estimateGeneratedMs.takeIf {l.estimate30!=null})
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
@Composable internal fun Modifier.readingDrawTrace(live:Live,metric:String,received:Long?,measured:Long?=null):Modifier {
    if(live.rideId==null || received==null || received<=0)return this
    val context=LocalContext.current
    val log=remember(context){Diagnostics.get(context)}
    if(!log.detailedMode)return this
    val seen=remember(live.rideId,metric){longArrayOf(0L)}
    return drawWithContent {
        drawContent()
        if(received!=seen[0]) {
            seen[0]=received
            val now=android.os.SystemClock.elapsedRealtime()
            val model=metric=="estimate3s" || metric=="estimate30s"
            val published=when(metric) {
                "estimate3s","estimate30s"->live.estimatePublishedMs
                "speed"->live.speedPublishedMs
                "grade"->live.fixPublishedMs
                "cadence"->live.cadencePublishedMs
                else->live.powerPublishedMs
            }
            log.event("ui","readout_draw",mapOf("metric" to metric,"measuredMs" to measured,
                (if(model)"generatedMs" else "receivedMs") to received,"publishedMs" to published,"drawMs" to now,
                "measureToReceiveMs" to measured?.let {received-it},
                (if(model)"generateToPublishMs" else "receiveToPublishMs") to published-received,
                "publishToDrawMs" to now-published,(if(model)"generateToDrawMs" else "receiveToDrawMs") to now-received))
        }
    }
}

@Composable private fun ReadoutCell(metric:Readout,numeralSize:Float,headerStyle:TextStyle,unitStyle:TextStyle,
    iconSize:Dp,headerHeight:Dp,footerHeight:Dp,inlineUnits:Boolean,showNote:Boolean,modifier:Modifier) {
    val secondary=if(rc.dark)instrumentMuted else Color(0xFF424D45)
    val color=when(metric.icon) {
        "heart"->trainingChartColor(TrainingMetric.HEART,rc.dark)
        "ascent","grade","mountain"->if(rc.dark)ice else Color(0xFF196858)
        else->secondary
    }
    val note=metric.note.orEmpty()
    val missing=metric.value=="—" && note.isNotEmpty()
    val compactMissing=missing && footerHeight==0.dp
    Column(modifier) {
        Row(Modifier.fillMaxWidth().height(headerHeight),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(4.dp)) {
            if(iconSize>0.dp)RideIcon(metric.icon,color,Modifier.size(iconSize))
            Text(metric.name,Modifier.weight(1f),color=rc.ink,style=headerStyle,maxLines=2,overflow=TextOverflow.Ellipsis)
            if(inlineUnits && metric.unit.isNotEmpty())Text(metric.unit,color=secondary,style=unitStyle,maxLines=1,softWrap=false)
        }
        Box(Modifier.fillMaxWidth().weight(1f),contentAlignment=Alignment.Center) {
            Numeral(metric.value,if(compactMissing)numeralSize*.5f else numeralSize,rc.ink)
        }
        if(inlineUnits) {
            if(footerHeight>0.dp || compactMissing) Box(Modifier.fillMaxWidth().then(if(compactMissing)Modifier else Modifier.height(footerHeight)),contentAlignment=Alignment.Center) {
                if((showNote || missing) && note.isNotEmpty())Caption(note,14,secondary)
            }
        } else Row(Modifier.fillMaxWidth().height(footerHeight),verticalAlignment=Alignment.Bottom) {
            if(missing)Text(note,color=secondary,style=unitStyle,maxLines=1,overflow=TextOverflow.Ellipsis)
            else {
                if(showNote && note.isNotEmpty())Caption(note,13,secondary,Modifier.weight(1f).padding(end=3.dp))
                else Spacer(Modifier.weight(1f))
                if(metric.unit.isNotEmpty())Text(metric.unit,color=secondary,style=unitStyle,maxLines=1,softWrap=false)
            }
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
