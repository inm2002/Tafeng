package cn.roadmeter

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.ceil
import kotlin.math.roundToInt

internal fun navigationApproachMeters(live:Live)=maxOf(100.0,advanceCueMeters(live.recordedSpeedKmh))

internal data class RideDestination(val remainingM:Double, val etaMinutes:Int?) {
    val distanceLabel get()=navigationDistance(remainingM)
    val timeLabel get()=etaMinutes?.let {
        when {
            it<60 -> "$it 分钟"
            it%60==0 -> "${it/60} 小时"
            else -> "${it/60} 小时 ${it%60} 分"
        }
    }
}

/** The navigator may retain its last match while off route. Never quote it as a distance to ride. */
internal fun rideDestination(live:Live, progress:CourseProgress?):RideDestination? {
    if(progress?.state!=CourseState.ON_ROUTE || progress.matchPending || !live.navigationFixReady) return null
    val distance=progress.remainingM?.takeIf { it.isFinite() && it>=0 } ?: return null
    val speed=live.rideAvgSpeedKmh?.takeIf { it.isFinite() && it>0 }
    val minutes=if(distance>50 && speed!=null && live.movingSec>=30 && live.distanceM>=50)
        ceil(distance*0.06/speed).takeIf { it in 1.0..Int.MAX_VALUE.toDouble() }?.toInt() else null
    return RideDestination(distance,minutes)
}

private fun navigationDistance(meters:Double):String = when {
    meters>=995 -> decimal(meters/1000.0,1)+" 公里"
    meters>30 -> "${(meters/10).roundToInt()*10} 米"
    else -> "${meters.roundToInt()} 米"
}

internal data class RideDirection(
    val icon:RoadIcon, val action:String, val detail:String?=null,
    val distance:String?=null, val warning:Boolean=false,
    val gps:Boolean=false, val dismissible:Boolean=false, val linked:Boolean=false
)

private fun gpsDirection(signal:GpsSignal):RideDirection? {
    val (title,hint)=when(signal) {
        GpsSignal.PermissionRequired, GpsSignal.PermissionRevoked -> "需要位置权限" to "请允许精确位置"
        GpsSignal.Disabled -> "手机定位已关闭" to "请打开定位服务"
        GpsSignal.Unsupported -> "无法卫星定位" to "这台设备不支持卫星定位"
        GpsSignal.Unavailable -> "卫星定位不可用" to "请检查手机定位服务"
        GpsSignal.Interrupted -> "定位信号中断" to "请移至室外开阔处"
        GpsSignal.Inaccurate, GpsSignal.Outlier -> "定位信号弱" to "请移至室外开阔处"
        GpsSignal.Waiting, GpsSignal.Searching -> "正在寻找卫星" to "请在室外开阔处稍等"
        is GpsSignal.Fix -> return null
    }
    return RideDirection(RoadIcon.Location,title,hint,warning=true,gps=true)
}

private fun segmentDirection(notice:SegmentNotice):RideDirection {
    val count=notice.members.size
    val label=if(count>1) "$count 个赛段" else "赛段"
    val (icon,text)=when(notice.event) {
        SegmentEvent.START -> RoadIcon.Flag to (label+"开始计时")
        SegmentEvent.FINISH -> RoadIcon.Check to (label+"完成")
        SegmentEvent.INTERRUPTED -> RoadIcon.Stop to (label+"计时中断")
    }
    val detail=if(count==1 && notice.event==SegmentEvent.FINISH)
        clockText(notice.timeSec)+" · "+notice.name else notice.name
    return RideDirection(icon,text,detail,warning=notice.event==SegmentEvent.INTERRUPTED,dismissible=true)
}

/** Prefer the next confirmed maneuver to a transient message. GPX landmarks remain landmarks. */
internal fun rideDirection(live:Live, progress:CourseProgress?, turn:TurnHint?=null, segment:SegmentNotice?=null,
                           deviation:DeviationPhase?=null):RideDirection {
    if(live.state!="recording") {
        live.autoPauseHint?.let {
            return RideDirection(RoadIcon.Pause,"自动暂停",it,warning=live.gps.needsAttention,gps=!live.navigationFixReady)
        }
        if(live.state=="paused" && live.pausedMotion)
            return pauseMotionNotice.direction
        return RideDirection(RoadIcon.Pause,"骑行已暂停",if(live.state=="recovery")"请先恢复骑行" else null)
    }
    if(progress?.state==CourseState.ARRIVED)return RideDirection(RoadIcon.Flag,"已到达终点","骑行仍在记录")
    gpsDirection(live.gps)?.let { return it }
    if(progress==null) {
        if(segment!=null)return segmentDirection(segment)
        return RideDirection(RoadIcon.Route,"自由骑行","选择路书")
    }
    if(progress.matchPending)return RideDirection(RoadIcon.Route,"正在确认路线","请留意实际道路",warning=true)
    val gap=progress.offRouteM?.takeIf { it.isFinite() && it>=0 }
    val offset=gap?.let(::navigationDistance)
    val meters=progress.nextCueM?.takeIf { it.isFinite() && it>=0 }
    val maneuver=progress.maneuver
    when(progress.state) {
        CourseState.WAITING -> return RideDirection(RoadIcon.Route,"正在匹配路线")
        CourseState.JOINING -> return RideDirection(RoadIcon.Route,"等待接入路书",
            if(gap!=null && gap>20)"距路线约 $offset" else "沿路书方向骑行")
        CourseState.OFF_ROUTE -> {
            // A side-street turn can be known while the outgoing edge is still unconfirmed.
            if(!progress.rejoinApproach && (progress.confirmingRejoin || deviation==DeviationPhase.CONFIRMING))
                return RideDirection(RoadIcon.Route,"正在确认路线","已接近路书，请沿线骑行")
            if(!progress.rejoinApproach && needsDirectionCheck(gap))
                return RideDirection(RoadIcon.Route,"请核对方向","已接近原路线",warning=true)
            if(!progress.rejoinApproach || maneuver==null || meters==null)
                return RideDirection(RoadIcon.OffRoute,"已偏离路线",offset?.let {"距路线约 $it"} ?: "请查看路书位置",warning=true)
        }
        else -> Unit
    }
    val prompt=turn?.prompt?.takeIf { it.cueId==progress.nextCueId && it.turn==maneuver?.turn }
    if(maneuver!=null && meters!=null) {
        val now=meters<1 || (!progress.rejoinApproach && TurnStage.at(meters,live.recordedSpeedKmh)==TurnStage.IMMINENT) ||
            (progress.rejoinApproach && prompt?.stage==TurnStage.IMMINENT)
        val urgent=now || progress.rejoinApproach || meters<=navigationApproachMeters(live)
        if(!urgent && deviation==DeviationPhase.REJOINED)
            return RideDirection(RoadIcon.Check,"已回到路线","继续沿路书骑行")
        if(!urgent && segment!=null)return segmentDirection(segment)
        if(!urgent) {
            val cue=navigationDistance(meters)+"后"+maneuver.label
            return RideDirection(RoadIcon.Straight,"沿路线前行",
                maneuver.detail?.let { "$cue · $it" } ?: cue)
        }
        val following=progress.upcomingTurn(live.recordedSpeedKmh)
        val detail=when {
            progress.rejoinApproach -> "接回原路线"
            following!=null -> following.hint
            maneuver.detail!=null && maneuver.turn!=CourseTurn.ROUNDABOUT -> "进入"+maneuver.detail
            else -> maneuver.detail ?: progress.landmark
        }
        return RideDirection(maneuver.turn.icon,maneuver.label,detail,
            distance=if(now)"现在" else navigationDistance(meters)+"后",linked=following!=null)
    }
    if(deviation==DeviationPhase.REJOINED)return RideDirection(RoadIcon.Check,"已回到路线","继续沿路书骑行")
    if(segment!=null)return segmentDirection(segment)
    val waypoint=progress.nextCueName?.trim()?.takeIf { it.isNotEmpty() }
    if(waypoint!=null && maneuver==null && meters!=null)
        return RideDirection(RoadIcon.Flag,waypoint,distance=navigationDistance(meters)+"后")
    val nearEnd=progress.remainingM?.let { it in 0.0..100.0 }==true
    return if(nearEnd) RideDirection(RoadIcon.Flag,"即将到达终点","继续沿路书骑行")
    else RideDirection(RoadIcon.Route,"沿路线前行")
}

/** A thicker stroke and open arrowhead are legible against the road at handlebar distance. */
@Composable private fun DirectionGlyph(icon:RoadIcon,tint:Color,modifier:Modifier) {
    val left=icon==RoadIcon.TurnLeft || icon==RoadIcon.BendLeft || icon==RoadIcon.ForkLeft || icon==RoadIcon.SharpLeft
    val shape=when(icon) {
        RoadIcon.TurnLeft -> RoadIcon.TurnRight
        RoadIcon.BendLeft -> RoadIcon.BendRight
        RoadIcon.ForkLeft -> RoadIcon.ForkRight
        RoadIcon.SharpLeft -> RoadIcon.SharpRight
        RoadIcon.TurnRight,RoadIcon.BendRight,RoadIcon.ForkRight,RoadIcon.SharpRight,RoadIcon.Straight -> icon
        else -> { RoadSymbol(icon,tint,modifier);return }
    }
    Canvas(modifier) {
        val k=size.minDimension/24f
        scale(if(left)-k else k,k,androidx.compose.ui.geometry.Offset.Zero) {
            if(left)drawContext.transform.translate(-24f,0f)
            val path=Path()
            val stroke=Stroke(3.25f,cap=StrokeCap.Round,join=StrokeJoin.Round)
            when(shape) {
                RoadIcon.TurnRight -> {
                    path.moveTo(5f,21f);path.lineTo(5f,13f);path.quadraticTo(5f,8f,10f,8f);path.lineTo(21f,8f)
                    path.moveTo(15.5f,2.5f);path.lineTo(21f,8f);path.lineTo(15.5f,13.5f)
                }
                RoadIcon.SharpRight -> {
                    path.moveTo(5f,21f);path.lineTo(5f,6f);path.quadraticTo(5f,1f,9f,5f);path.lineTo(20f,16f)
                    path.moveTo(20f,8f);path.lineTo(20f,16f);path.lineTo(12f,16f)
                }
                RoadIcon.BendRight -> {
                    path.moveTo(5f,21f);path.quadraticTo(5f,14f,11f,9f);path.lineTo(19f,3f)
                    path.moveTo(11f,3f);path.lineTo(19f,3f);path.lineTo(19f,11f)
                }
                RoadIcon.ForkRight -> {
                    drawPath(Path().apply { moveTo(11f,14f);lineTo(3f,6f) },tint.copy(alpha=.5f),style=stroke)
                    path.moveTo(11f,21f);path.lineTo(11f,14f);path.lineTo(21f,4f)
                    path.moveTo(13f,4f);path.lineTo(21f,4f);path.lineTo(21f,12f)
                }
                else -> {
                    path.moveTo(12f,21f);path.lineTo(12f,3f)
                    path.moveTo(5f,10f);path.lineTo(12f,3f);path.lineTo(19f,10f)
                }
            }
            drawPath(path,tint,style=stroke)
        }
    }
}

/** Break at the road name, never between the last two characters of a short street. */
internal fun fitManeuverPreview(detail:String,compact:Boolean,fits:(String)->Boolean):String {
    if(" · " !in detail || fits(detail))return detail
    val action=detail.substringBefore(" · ")
    val road=detail.substringAfter(" · ")
    val concise=action.replace(" 米","米").replace(" 公里","公里")+"·"+road
    if(fits(concise))return concise
    return if(compact)action else action+"\n"+road
}

@Composable private fun ManeuverPreview(detail:String,compact:Boolean,short:Boolean) {
    val measurer=rememberTextMeasurer()
    val style=TextStyle(fontWeight=FontWeight.SemiBold,fontSize=if(short || detail.length>13)15.sp else 17.sp,
        lineHeight=if(short)20.sp else 23.sp)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val display=fitManeuverPreview(detail,compact) {
            measurer.measure(it,style,softWrap=false,maxLines=1).size.width<=constraints.maxWidth
        }
        Text(display,style=style,color=rc.muted,maxLines=if(compact)1 else 2,overflow=TextOverflow.Ellipsis)
    }
}

/** Only the verb supplied by rideDirection is optional. Never trim a GPX name or an exit instruction. */
internal fun fitTurnRoad(detail:String,maneuver:CourseManeuver?,compact:Boolean,fits:(String)->Boolean):String {
    val street=maneuver?.detail ?: return detail
    if(!compact || maneuver.turn==CourseTurn.ROUNDABOUT || detail!="进入$street" || fits(detail))return detail
    return street
}

/** Reserve the full action and unit before enlarging the number. A long cue moves as a whole. */
@Composable private fun ApproachText(direction:RideDirection,distance:String,maneuver:CourseManeuver?,
                                    short:Boolean,compact:Boolean) {
    val number=distance.substringBefore(' ')
    val unit=distance.substringAfter(' ',"")
    val unitSize=if(short)15 else 18
    val actionSize=if(short)20 else 24
    val baseSize=if(short)32 else 42
    val density=LocalDensity.current
    val measurer=rememberTextMeasurer()
    val style=LocalTextStyle.current
    val caption=style.copy(fontWeight=FontWeight.Bold)
    fun width(value:String,style:TextStyle)=measurer.measure(value,style,softWrap=false,maxLines=1).size.width
    val gap=5.dp
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val detail=direction.detail
        val available=constraints.maxWidth
        val inline=detail!=null && (direction.action.length<=3 || direction.linked) && with(density) {
            val prefix=if(unit.isEmpty()) width(distance,caption.copy(fontSize=actionSize.sp))
            else width(number,TextStyle(fontFamily=RaceFont,fontSize=baseSize.sp,fontFeatureSettings="tnum"))+
                gap.roundToPx()+width(unit,caption.copy(fontSize=unitSize.sp))
            prefix+gap.roundToPx()+width(direction.action,caption.copy(fontSize=actionSize.sp))<=available
        }
        Column {
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(gap)) {
                if(unit.isEmpty()) Caption(distance,actionSize,rc.accent,bold=true)
                else {
                    // Barlow has 1.2 em of line height. Use its spare leading, keeping the card and road name stable.
                    val lineHeight=with(density) { (baseSize*1.2f).sp.toDp() }
                    val preferredSize=when { compact -> 40f; short -> 46f; else -> 50f }
                    FittedRideNumeral(number,preferredSize,rc.ink,
                        Modifier.weight(1f,fill=false).height(lineHeight).wrapContentHeight(unbounded=true))
                    Caption(unit,unitSize,rc.ink,bold=true)
                }
                if(inline) Caption(direction.action,actionSize,rc.ink,bold=true)
            }
            if(inline && detail!=null) {
                val roadStyle=style.copy(fontSize=if(short)15.sp else 17.sp,lineHeight=if(short)20.sp else 23.sp,
                    fontWeight=FontWeight.SemiBold)
                val road=if(direction.linked && width(detail,roadStyle)>available) detail.replace(" ","")
                    else fitTurnRoad(detail,maneuver,compact) { width(it,roadStyle)<=available }
                Text(road,color=rc.ink,style=roadStyle,maxLines=if(compact)1 else 2,overflow=TextOverflow.Ellipsis)
            } else {
                // On a narrow display give the entire second line to the immediate action.
                val title=if(detail!=null && !direction.linked)direction.action+" · "+detail else direction.action
                Text(title,color=rc.ink,fontSize=actionSize.sp,
                    fontWeight=FontWeight.Bold,lineHeight=if(short)26.sp else 31.sp,
                    maxLines=1,overflow=TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable internal fun RideDirectionsCard(
    live:Live, progress:CourseProgress?, locked:Boolean, onCourses:(()->Unit)?, modifier:Modifier=Modifier,
    turn:TurnHint?=null, segment:SegmentNotice?=null, deviation:DeviationPhase?=null,
    compact:Boolean=false, dismiss:()->Unit={}, onGnss:(()->Unit)?=null, riderNotice:RiderNotice?=null
) {
    val direction=riderNotice?.direction ?: rideDirection(live,progress,turn,segment,deviation)
    val open=if(direction.gps) onGnss ?: onCourses else onCourses
    val label=if(direction.gps && onGnss!=null)"查看卫星定位" else "打开路书导航"
    val turnColor=rc.accent
    val accent=if(direction.warning || direction.distance!=null)turnColor else rc.green
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val short=compact || maxWidth.value/LocalDensity.current.fontScale<255
        Row(Modifier.fillMaxWidth().heightIn(min=if(compact)68.dp else 88.dp)
            .then(if(open!=null && !locked)Modifier.clickable(role=Role.Button,onClickLabel=label,onClick=open) else Modifier)
            .padding(start=if(short)10.dp else 14.dp,end=6.dp,top=6.dp,bottom=6.dp),
            verticalAlignment=Alignment.CenterVertically) {
            DirectionGlyph(direction.icon,accent,Modifier.size(if(short)42.dp else 51.dp))
            Spacer(Modifier.width(if(short)9.dp else 13.dp))
            Column(Modifier.weight(1f)) {
                val distance=direction.distance
                val detail=direction.detail
                if(distance!=null) {
                    ApproachText(direction,distance,progress?.maneuver,short,compact)
                } else {
                    Text(direction.action,color=rc.ink,fontSize=if(short)20.sp else 24.sp,
                        fontWeight=FontWeight.Bold,lineHeight=if(short)26.sp else 31.sp,
                        maxLines=1,overflow=TextOverflow.Ellipsis)
                    if(detail!=null && direction.icon==RoadIcon.Straight) {
                        ManeuverPreview(detail,compact,short)
                    } else if(detail!=null) {
                        Text(detail,color=if(direction.warning)rc.warning else rc.muted,
                            fontSize=if(short)15.sp else 17.sp,lineHeight=if(short)20.sp else 23.sp,
                            fontWeight=FontWeight.SemiBold,maxLines=if(compact)1 else 2,overflow=TextOverflow.Ellipsis)
                    }
                }
            }
            if(!locked && direction.dismissible)IconButton(onClick=dismiss) {
                RoadSymbol(RoadIcon.Close,rc.muted,Modifier.size(20.dp),"收起提示")
            } else if(!locked && open!=null && !short) {
                RoadSymbol(RoadIcon.ChevronRight,rc.muted,Modifier.size(16.dp))
            }
        }
    }
}
