package cn.roadmeter

import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Paint
import android.location.GnssStatus
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private val usedColor=Color(0xFF83E9C2)
private val skyGrid=Color(0xFF536663)
private val skyLabel=Color(0xFFC6D4D0)

@Composable
internal fun GnssScreen(engine: Engine, revision: Int, requestPrecision: () -> Unit, onBack: () -> Unit) {
    val lifecycle=LocalView.current.findViewTreeLifecycleOwner()?.lifecycle
    DisposableEffect(lifecycle,engine) {
        val observer=LifecycleEventObserver { _, event ->
            when(event) {
                Lifecycle.Event.ON_START -> engine.showSatelliteDetail(true)
                Lifecycle.Event.ON_STOP -> engine.showSatelliteDetail(false)
                else -> Unit
            }
        }
        lifecycle?.addObserver(observer)
        onDispose {
            lifecycle?.removeObserver(observer)
            engine.showSatelliteDetail(false)
        }
    }
    BackHandler(onBack=onBack)
    val data=remember(engine,revision) { engine.gnssDetail() }
    GnssContent(data,requestPrecision,onBack)
}

private fun stateLabel(data: GnssDetail): String = when(data.access) {
    GpsAccess.NO_PROVIDER -> "无卫星定位接收器"
    GpsAccess.NO_PERMISSION -> "需要精确位置权限"
    GpsAccess.DISABLED -> "手机定位已关闭"
    GpsAccess.UNAVAILABLE -> "接收器未就绪"
    GpsAccess.READY -> when {
        data.fix == null -> "正在寻星"
        !data.freshFix -> "定位信号中断"
        data.fix.rejection != null -> data.fix.rejection
        data.fix.mock -> "收到模拟定位"
        else -> "已获得定位"
    }
}

private fun meters(value: Float?) = when {
    value==null -> "—"
    value in 0f..<1f -> "<1 m"
    else -> "${value.roundToInt()} m"
}

@Composable
internal fun GnssContent(data: GnssDetail, requestPrecision: () -> Unit, onBack: () -> Unit) {
    val context=LocalContext.current
    fun settings(action: String, appPage: Boolean=false) {
        val intent=Intent(action)
        if(appPage) intent.data=Uri.fromParts("package",context.packageName,null)
        try { context.startActivity(intent) }
        catch(_: ActivityNotFoundException) { Toast.makeText(context,"请从手机设置打开定位或应用权限。",Toast.LENGTH_SHORT).show() }
    }
    val current=data.satellites.takeIf { data.freshSky }
    val ready=data.access==GpsAccess.READY
    val fix=data.fix.takeIf { ready }
    val state=stateLabel(data)
    SettingsFrame("卫星定位",onBack) { Page {
        Column(Modifier.fillMaxWidth().clip(round).background(Color(0xFF172723)).padding(18.dp),
            verticalArrangement=Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                val statusColor=if(data.freshFix && fix?.rejection==null && ready) usedColor else Color(0xFFFFAC75)
                Box(Modifier.size(9.dp).clip(CircleShape).background(statusColor))
                Text(state,color=Color.White,fontSize=20.sp,fontWeight=FontWeight.Bold)
            }
            if(ready) {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(14.dp)) {
                    SkyPlot(current.orEmpty(),Modifier.weight(1.15f).heightIn(max=210.dp).aspectRatio(1f))
                    Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(7.dp)) {
                        SkyNumber("参与定位 / 已报告", current?.let { "${it.count { s->s.used }} / ${it.size}" } ?: "— / —")
                        SkyNumber("水平精度",meters(fix?.accuracy.takeIf { data.freshFix }))
                    }
                }
                val hint=when {
                    !data.statusSupported -> "此设备未提供卫星明细。"
                    data.skyAtMs!=null && !data.freshSky -> "卫星明细更新中断，等待下一次报告。"
                    current==null && fix!=null -> "已收到位置，等待接收器报告卫星明细。"
                    current==null -> "等待接收器报告卫星，建议在室外开阔处寻星。"
                    current.isEmpty() -> "当前未观测到卫星，请远离遮挡后再观察。"
                    current.none { it.used || it.cn0>0 } -> "接收器已报告卫星，正在等待可测信号。可将手机移至室外开阔处。"
                    else -> "实心点参与定位，空心点为其余报告。圆心为天顶，外圈为地平线。"
                }
                Text(hint,color=skyLabel,fontSize=13.sp)
            } else {
                val hint=when(data.access) {
                    GpsAccess.NO_PERMISSION -> "允许使用精确位置后，才能记录路线并读取卫星信号。"
                    GpsAccess.DISABLED -> "开启手机定位后，将在这里显示寻星进度。"
                    GpsAccess.NO_PROVIDER -> "此设备没有向 Android 提供 GPS 定位服务。"
                    else -> "检查系统定位是否开启，再回到此页。"
                }
                Text(hint,color=skyLabel,fontSize=14.sp)
            }
        }
        if(data.access==GpsAccess.NO_PERMISSION) {
            Action("允许精确位置",requestPrecision,Modifier.fillMaxWidth(),true)
            Action("应用权限设置",{ settings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,true) },Modifier.fillMaxWidth())
        }
        if(ready) {
            if(!current.isNullOrEmpty()) SignalPanel(current)
            Panel {
                Section("最近定位")
                ValueRow("位置更新时间",data.fixAgeSeconds?.let { if(it==0L) "刚刚" else "${it} 秒前" } ?: "等待定位")
                ValueRow("首次定位用时",data.firstFixMs?.let { decimal(it/1000.0)+" s" } ?: "未报告")
                if(fix!=null) {
                    ValueRow("纬度",decimal(fix.lat,6)+"°")
                    ValueRow("经度",decimal(fix.lon,6)+"°")
                    ValueRow("垂直精度",meters(fix.verticalAccuracy))
                    if(fix.rejection!=null) Label("这次位置已被骑行记录过滤 · "+fix.rejection)
                }
            }
        }
        Action("系统定位设置",{ settings(Settings.ACTION_LOCATION_SOURCE_SETTINGS) },Modifier.fillMaxWidth())
    } }
}

@Composable private fun SkyNumber(label: String, value: String) {
    Column {
        Text(label,color=skyLabel,fontSize=12.sp)
        Digits(value,23,Color.White)
    }
}

@Composable private fun SkyPlot(satellites: List<SatelliteReading>, modifier: Modifier) {
    val letterPaint=remember { Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color=skyLabel.toArgb(); textAlign=Paint.Align.CENTER; isFakeBoldText=true
    } }
    Canvas(modifier.semantics { contentDescription="卫星方位图，北向上" }) {
        val radius=(size.minDimension/2-16.dp.toPx()).coerceAtLeast(1f)
        val c=center
        for(i in 1..3) drawCircle(skyGrid,radius*i/3,c,style=Stroke(1.dp.toPx()))
        drawLine(skyGrid,Offset(c.x-radius,c.y),Offset(c.x+radius,c.y))
        drawLine(skyGrid,Offset(c.x,c.y-radius),Offset(c.x,c.y+radius))
        letterPaint.textSize=10.sp.toPx()
        val step=radius+8.dp.toPx()
        val labelY=c.y-(letterPaint.ascent()+letterPaint.descent())/2
        val canvas=drawContext.canvas.nativeCanvas
        canvas.drawText("N",c.x,labelY-step,letterPaint)
        canvas.drawText("S",c.x,labelY+step,letterPaint)
        canvas.drawText("W",c.x-step,labelY,letterPaint)
        canvas.drawText("E",c.x+step,labelY,letterPaint)
        satellites.asReversed().forEach { sat ->
            if(sat.azimuth !in 0f..360f || sat.elevation !in 0f..90f) return@forEach
            val radial=radius*(1-sat.elevation/90f)
            val az=Math.toRadians(sat.azimuth.toDouble())
            val point=Offset(c.x+radial*sin(az).toFloat(),c.y-radial*cos(az).toFloat())
            if(sat.used) drawCircle(usedColor,4.dp.toPx(),point)
            else drawCircle(skyLabel,3.dp.toPx(),point,style=Stroke(1.4.dp.toPx()))
        }
    }
}

private fun constellation(system: Int) = when(system) {
    GnssStatus.CONSTELLATION_GPS -> "GPS"
    GnssStatus.CONSTELLATION_BEIDOU -> "北斗"
    GnssStatus.CONSTELLATION_GALILEO -> "Galileo"
    GnssStatus.CONSTELLATION_GLONASS -> "GLONASS"
    GnssStatus.CONSTELLATION_QZSS -> "QZSS"
    GnssStatus.CONSTELLATION_SBAS -> "SBAS"
    GnssStatus.CONSTELLATION_IRNSS -> "NavIC"
    else -> "其他"
}

@Composable private fun SignalPanel(satellites: List<SatelliteReading>) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Panel {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Section("卫星信号")
            Spacer(Modifier.weight(1f))
            Label("C/N₀ · dB-Hz")
        }
        Label(satellites.groupingBy { constellation(it.system) }.eachCount().entries
            .sortedByDescending { it.value }.joinToString("   ") { "${it.key} ${it.value}" })
        val shown=if(expanded) satellites else satellites.take(6)
        for(sat in shown) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(9.dp)) {
                Text(constellation(sat.system)+" "+sat.svid,Modifier.width(92.dp),color=rc.ink,
                    fontSize=13.sp,fontWeight=FontWeight.SemiBold)
                val signal=sat.cn0.takeIf { it.isFinite() && it>=0 }
                Box(Modifier.weight(1f).height(7.dp).clip(CircleShape).background(rc.line)) {
                    if(signal!=null) Box(Modifier.fillMaxWidth((signal/55).coerceIn(0f,1f)).fillMaxHeight()
                        .clip(CircleShape).background(if(sat.used) rc.green else rc.muted))
                }
                Text(signal?.roundToInt()?.toString() ?: "—",color=rc.ink,fontFamily=FontFamily.Monospace,fontSize=14.sp)
                Label(when { sat.used -> "参与"; signal!=null && signal>0 -> "跟踪"; else -> "待捕获" })
            }
        }
        if(satellites.size>6) Action(if(expanded) "收起列表" else "查看全部 ${satellites.size} 颗",
            { expanded=!expanded },Modifier.fillMaxWidth())
    }
}
