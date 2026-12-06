package cn.roadmeter

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToLong
import kotlin.math.sin

@Composable internal fun EnvironmentScreen(
    live: Live, profile: RiderPhysicsProfile?, refresh: () -> Unit,
    editProfile: () -> Unit, close: () -> Unit
) {
    var settings by rememberSaveable { mutableStateOf(false) }
    var sourceInfo by rememberSaveable { mutableStateOf(false) }
    if(settings) {
        WeatherSettingsScreen(onBack={settings=false})
        return
    }
    BackHandler(onBack=close)
    val now=System.currentTimeMillis()
    val snapshot=live.weather
    // Use absolute timestamps so DST and a cached forecast cannot shift its time axis.
    val hours=remember(snapshot,live.weatherApplicable,now/3_600_000L) {
        snapshot?.takeIf {live.weatherApplicable}?.hourly.orEmpty().filter { it.timeMs>=now-now%3_600_000L && it.timeMs<=now+12*3_600_000L }
            .distinctBy { it.timeMs }.sortedBy { it.timeMs }.take(13)
    }
    SettingsFrame("骑行环境",close,action={
        IconButton(onClick={settings=true}) { RoadSymbol(RoadIcon.Settings,contentDescription="天气来源与额度") }
        TextButton(onClick=refresh,enabled=!live.weatherRefreshing) {
            Text(if(live.weatherRefreshing) "更新中" else "刷新")
        }
    }) {
        LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(18.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
        item(key="current") { EnvironmentCurrent(live) }
        item(key="source") {
            Column(Modifier.padding(horizontal=2.dp)) {
                Text(live.weatherStatus,fontSize=13.sp,color=rc.muted)
                if(snapshot!=null) {
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                        WeatherProviderCredit(snapshot.source)
                        Spacer(Modifier.weight(1f))
                        Text(dateText(snapshot.current.timeMs,"M月d日 HH:mm"),fontSize=12.sp,color=rc.muted)
                        IconButton(onClick={sourceInfo=true}) { RoadSymbol(RoadIcon.Info,contentDescription="天气数据说明") }
                    }
                    snapshot.attributionSources.distinct().filterNot {it==snapshot.source}.forEach {entry ->
                        val uri=remember(entry) {android.net.Uri.parse(entry)}
                        if(uri.scheme=="https" && !uri.host.isNullOrBlank() && uri.userInfo==null) {
                            WeatherExternalLink("数据归属声明 · ${uri.host}",entry)
                        } else Label(entry)
                    }
                }
            }
        }
        live.weatherQuotaNotice?.let { notice -> item(key="quota") {
            Panel { SettingLink("天气请求额度",notice,{settings=true},RoadIcon.Info) }
        } }
        item(key="sensors") { EnvironmentSensors(live) }
        item(key="power") { EnvironmentPower(live,profile,editProfile) }
        item(key="forecast-heading") { Section("未来 12 小时") }
        if(hours.isEmpty()) item(key="forecast-empty") {
            Panel {
                Text("暂时没有可用的逐小时预报",color=rc.ink,fontSize=15.sp,fontWeight=FontWeight.Medium)
            }
        } else {
            item(key="temperature") { EnvironmentChart("气温","°C",hours,trainingChartColor(TrainingMetric.TEMPERATURE,rc.dark)) { it.temperatureC } }
            item(key="wind") { EnvironmentChart("风速","m/s",hours,trainingChartColor(TrainingMetric.WIND,rc.dark),minimumZero=true) { it.windSpeedMps } }
            if(hours.any {it.pressureHpa!=null})
                item(key="pressure") { EnvironmentChart("地面气压","hPa",hours,trainingChartColor(TrainingMetric.WEATHER_PRESSURE,rc.dark)) { it.pressureHpa } }
            else if(hours.any {it.precipitationProbability!=null})
                item(key="rain") { EnvironmentChart("降水概率","%",hours,trainingChartColor(TrainingMetric.WIND,rc.dark),minimumZero=true) { it.precipitationProbability } }
            item(key="hourly") { EnvironmentHours(hours) }
        }
        }
    }
    if(sourceInfo && snapshot!=null) WeatherSourceDialog(snapshot) { sourceInfo=false }
}

@Composable private fun WeatherExternalLink(label:String,url:String) {
    val handler=LocalUriHandler.current
    val context=LocalContext.current
    TextButton(onClick={
        try { handler.openUri(url) }
        catch(_:IllegalArgumentException) { android.widget.Toast.makeText(context,"暂时无法打开链接",android.widget.Toast.LENGTH_SHORT).show() }
    },contentPadding=PaddingValues(horizontal=4.dp)) { Text(label,fontSize=13.sp,color=rc.green) }
}

@Composable internal fun WeatherProviderCredit(source:String) {
    when(source) {
        "和风天气" -> WeatherExternalLink("和风天气","https://www.qweather.com")
        "Open-Meteo" -> WeatherExternalLink("Open-Meteo · CC BY 4.0","https://open-meteo.com/en/terms")
        else -> Label(source)
    }
}

@Composable private fun WeatherSourceDialog(snapshot:WeatherSnapshot,close:()->Unit) {
    AlertDialog(onDismissRequest=close,title={Text("天气数据说明")},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(7.dp)) {
            WeatherProviderCredit(snapshot.source)
            Label("数据时刻  "+dateText(snapshot.current.timeMs,"M月d日 HH:mm"))
            Label("获取时间  "+dateText(snapshot.fetchedAtMs,"M月d日 HH:mm"))
            Label("天气位置  "+weatherPlaceCoordinates(snapshot.lat,snapshot.lon))
            if(snapshot.source=="Open-Meteo") Label("气温为 2 米高度的模型值，风为 10 米高度的模型值。")
            else if(snapshot.source=="和风天气") {
                Label("气温和风来自附近天气实况。过去 1 小时降水量以毫米计，逐小时降水概率以百分比计。")
                snapshot.attributionUrl?.let { url ->
                    val address=android.net.Uri.parse(url)
                    val host=address.host?.lowercase()
                    if(address.scheme=="https" && !address.path.isNullOrBlank() && address.path!="/" &&
                        address.userInfo==null && (host=="qweather.com" || host?.endsWith(".qweather.com")==true))
                        WeatherExternalLink("查看当地天气",url)
                }
            }
            snapshot.placeSource?.let { source ->
                if(source.contains("OpenStreetMap")) WeatherExternalLink("地名 © OpenStreetMap contributors · ODbL","https://www.openstreetmap.org/copyright")
                else Label("地名  $source")
            }
        }
    },confirmButton={TextButton(onClick=close){Text("完成")}})
}

@Composable private fun EnvironmentCurrent(live: Live) {
    val current=live.weather?.current
    val light=instrumentMuted
    Column(Modifier.fillMaxWidth().clip(RoadShape.card).background(rc.hero).padding(20.dp),
        verticalArrangement=Arrangement.spacedBy(17.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            if(current?.weatherCode!=null) EnvironmentWeatherMark(current.weatherCode,ice,Modifier.size(34.dp))
            else RoadSymbol(RoadIcon.Temperature,ice,Modifier.size(34.dp))
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                Text(when { current==null -> "等待天气数据"
                    !live.weatherApplicable -> "上次天气 · "+dateText(current.timeMs,"M月d日 HH:mm")
                    else -> current.weatherText ?: weatherDescription(current.weatherCode) },color=Color.White,fontSize=20.sp,
                    fontWeight=FontWeight.SemiBold)
                Text(live.weather?.let { weatherPlaceTitle(it) } ?: "定位后查看附近天气",fontSize=13.sp,color=light,
                    maxLines=2,overflow=TextOverflow.Ellipsis,lineHeight=19.sp)
            }
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(18.dp)) {
            EnvironmentMetric("气温",decimal(current?.temperatureC,1),"°C",Modifier.weight(1f),Color.White,light,34)
            EnvironmentMetric(windDirectionText(current?.windFromDegrees).takeUnless { it=="—" } ?: "风速",
                decimal(current?.windSpeedMps,1),"m/s",Modifier.weight(1f),Color.White,light,34)
        }
        if(current!=null) EnvironmentCurrentDetails(current,light)
    }
}

private data class WeatherReading(val label:String,val value:String,val unit:String)

@Composable private fun EnvironmentCurrentDetails(hour:WeatherHour,muted:Color) {
    val readings=remember(hour) {
        listOfNotNull(
            hour.apparentTemperatureC?.let { WeatherReading("体感",decimal(it,0),"°C") },
            hour.precipitationMm?.let { WeatherReading("近 1 小时降水",decimal(it,1),"mm") },
            hour.visibilityKm?.let { WeatherReading("能见度",decimal(it,1),"km") },
            hour.precipitationProbability?.let { WeatherReading("降水概率",decimal(it,0),"%") },
            hour.gustMps?.let { WeatherReading("阵风",decimal(it,1),"m/s") },
            hour.relativeHumidityPercent?.let { WeatherReading("相对湿度",decimal(it,0),"%") },
            hour.dewPointC?.let { WeatherReading("露点",decimal(it,0),"°C") },
            hour.pressureHpa?.let { WeatherReading("地面气压",decimal(it,0),"hPa") },
            hour.seaLevelPressureHpa?.let { WeatherReading("海平面气压",decimal(it,0),"hPa") }
        )
    }
    if(readings.isEmpty()) return
    var expanded by rememberSaveable {mutableStateOf(false)}
    HorizontalDivider(color=Color.White.copy(alpha=.13f))
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns=if(maxWidth/LocalDensity.current.fontScale<300.dp) 2 else 3
        Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {
            val visible=if(expanded) readings else readings.take(columns)
            visible.chunked(columns).forEach {row ->
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    row.forEach { EnvironmentMetric(it.label,it.value,it.unit,Modifier.weight(1f),Color.White,muted,19) }
                    repeat(columns-row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            if(readings.size>columns) TextButton(onClick={expanded=!expanded},contentPadding=PaddingValues(horizontal=4.dp)) {
                Text(if(expanded) "收起详情" else "更多天气",color=muted,fontSize=13.sp)
                RoadSymbol(if(expanded) RoadIcon.ChevronUp else RoadIcon.ChevronDown,muted,Modifier.size(16.dp))
            }
        }
    }
}

@Composable private fun EnvironmentSensors(live: Live) {
    val altitudeLabel=if(live.altitudeSource.endsWith("相对高度")) "相对高度" else "当前海拔"
    Panel {
        Section("手机实测")
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(18.dp)) {
            EnvironmentMetric(altitudeLabel,decimal(live.altitudeM,0),"m",Modifier.weight(1f))
            EnvironmentMetric("实测气压",decimal(live.pressureHpa,1),"hPa",Modifier.weight(1f))
        }
        Text("高度来源：${live.altitudeSource}。"+(if(live.hasBarometer) "气压来自手机气压计。" else "这台手机没有可用的气压计。"),
            color=rc.muted,fontSize=12.sp,lineHeight=19.sp)
        if(live.altitudeM==null) Text(live.gpsStatus,color=rc.muted,fontSize=12.sp)
    }
}

@Composable private fun EnvironmentPower(live: Live, profile: RiderPhysicsProfile?, editProfile: () -> Unit) {
    val headwind=live.headwindMps?.takeIf { it.isFinite() }
    val riding=live.state!="idle"
    Panel {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Text("功率与风",Modifier.weight(1f),fontSize=17.sp,fontWeight=FontWeight.SemiBold,color=rc.ink)
            TextButton(onClick=editProfile,contentPadding=PaddingValues(horizontal=8.dp)) {
                Text(if(riding) "下次骑行参数" else if(profile==null) "填写体重" else "骑行参数",fontSize=12.sp,color=rc.green)
            }
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(18.dp)) {
            EnvironmentMetric(TrainingMetric.POWER.label,live.power?.toString() ?: "—","W",Modifier.weight(1f))
            EnvironmentMetric(TrainingMetric.RESISTANCE_POWER.label,decimal(live.estimatedPowerW,0),"W",Modifier.weight(1f),ink=rc.green)
        }
        if(riding) {
            Row(horizontalArrangement=Arrangement.spacedBy(18.dp)) {
                EnvironmentMetric(threeSecondPowerEstimateLabel,decimal(live.estimate3,0),"W",Modifier.weight(1f))
                EnvironmentMetric(thirtySecondPowerEstimateLabel,decimal(live.estimate30,0),"W",Modifier.weight(1f))
            }
            Label(if(live.estimate3==null)live.estimateNote(3)
                else if(live.personalFactor)"已采用本机实骑校准参数" else "使用通用骑行模型")
        }
        HorizontalDivider(color=rc.line)
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            EnvironmentWindArrow(live.weather?.takeIf {live.weatherApplicable}?.current?.windFromDegrees,rc.green,Modifier.size(34.dp))
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                Text(if(headwind==null) TrainingMetric.HEADWIND.label else if(abs(headwind)<.05) "沿骑行方向的风速接近零" else if(headwind>0) "当前迎风" else "当前顺风",
                    color=rc.ink,fontSize=14.sp,fontWeight=FontWeight.Medium)
                Text(if(headwind==null) "需要有效速度、行进方向与天气" else "根据附近风况和骑行方向估算",color=rc.muted,fontSize=11.sp)
            }
            Text(if(headwind==null) "—" else "${decimal(abs(headwind))} m/s",color=rc.ink,fontSize=16.sp,
                fontWeight=FontWeight.SemiBold,style=TextStyle(fontFeatureSettings="tnum"))
        }
        if(profile==null) Text(if(riding) "本次未设置重量，填写后将用于下一次骑行。" else "填写骑手与车辆重量后，可查看阻力功率估算。",
            color=rc.muted,fontSize=12.sp,lineHeight=19.sp)
        else if(live.estimatedPowerW==null) Text("阻力功率估算 · "+live.resistanceNote,
            color=rc.muted,fontSize=12.sp,lineHeight=19.sp)
        if(profile!=null) Text("已用参数：骑手 ${decimal(profile.riderMassKg)} kg · 车辆 ${decimal(profile.bikeMassKg)} kg · CdA ${decimal(profile.cdaM2,2)} m²",
            color=rc.muted,fontSize=11.sp,lineHeight=18.sp)
        if(riding) Text("修改后的参数从下次骑行起生效。",color=rc.muted,fontSize=11.sp,lineHeight=18.sp)
        if(live.estimatedPowerW!=null && live.estimatedWithStandardDensity)
            Text("温压数据不足，空气密度按标准值 1.225 kg/m³ 估算。",color=rc.muted,fontSize=11.sp,lineHeight=18.sp)
        Text("阻力功率结合附近风况估算。骑行功率估算还考虑加减速，缺少可用风况时按静风计算。",
            color=rc.muted,fontSize=12.sp,lineHeight=19.sp)
    }
}

@Composable private fun EnvironmentChart(
    title: String, unit: String, hours: List<WeatherHour>, color: Color,
    minimumZero: Boolean=false, value: (WeatherHour) -> Double?
) {
    val values=hours.map { value(it)?.takeIf(Double::isFinite) }
    val valid=values.filterNotNull()
    val axisWidth=((if(unit=="hPa") 42 else 33)*LocalDensity.current.fontScale).dp
    Panel {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Text(title,Modifier.weight(1f),color=rc.ink,fontSize=16.sp,fontWeight=FontWeight.SemiBold)
            Text("预报 · $unit",fontSize=11.sp,color=rc.muted)
        }
        if(valid.isEmpty()) Text("暂无该项预报",color=rc.muted,fontSize=13.sp)
        else {
            val minimum=valid.min();val maximum=valid.max()
            val padding=((maximum-minimum)*.16).coerceAtLeast(if(unit=="hPa") .5 else .3)
            val low=when {unit=="%" -> 0.0; minimumZero -> (minimum-padding).coerceAtLeast(0.0); else -> minimum-padding}
            val high=if(unit=="%") 100.0 else maximum+padding
            Text("${decimal(minimum,1)} – ${decimal(maximum,1)} $unit",color=rc.ink,fontSize=20.sp,
                fontWeight=FontWeight.SemiBold,style=TextStyle(fontFeatureSettings="tnum"))
            val lineColor=rc.line
            val firstTime=hours.first().timeMs
            val span=(hours.last().timeMs-firstTime).coerceAtLeast(1)
            var fraction by remember(hours,title) {mutableStateOf<Float?>(null)}
            val time=fraction?.let {firstTime+(span*it.toDouble()).roundToLong()}
            val selected=time?.let { target ->
                hours.indices.minByOrNull {abs(hours[it].timeMs-target)}
                    ?.takeIf {abs(hours[it].timeMs-target)<=30*60_000L}
            }
            val cursor=selected?.let {(hours[it].timeMs-firstTime).toFloat()/span} ?: fraction
            Row(Modifier.fillMaxWidth().height(132.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                Column(Modifier.width(axisWidth).fillMaxHeight(),verticalArrangement=Arrangement.SpaceBetween) {
                    Text(decimal(high,1),fontSize=10.sp,color=rc.muted,maxLines=1)
                    Text(decimal((high+low)/2,1),fontSize=10.sp,color=rc.muted,maxLines=1)
                    Text(decimal(low,1),fontSize=10.sp,color=rc.muted,maxLines=1)
                }
                Box(Modifier.weight(1f).fillMaxHeight().padding(vertical=7.dp).chartInspection(hours) {fraction=it}.semantics {
                    contentDescription="$title，最低${decimal(minimum,1)}$unit，最高${decimal(maximum,1)}$unit，按住查看"
                }) {
                    Canvas(Modifier.matchParentSize()) {
                        for(i in 0..2) drawLine(lineColor,Offset(0f,size.height*i/2),Offset(size.width,size.height*i/2),1.dp.toPx())
                        fun point(index: Int, v: Double)=Offset((hours[index].timeMs-firstTime).toFloat()/span*size.width,
                            ((high-v)/(high-low)*size.height).toFloat())
                        var run=mutableListOf<Offset>()
                        fun drawRun() {
                            if(run.isEmpty()) return
                            val path=Path().apply {moveTo(run.first().x,run.first().y);run.drop(1).forEach {lineTo(it.x,it.y)}}
                            if(run.size>1) {
                                val area=Path().apply {addPath(path);lineTo(run.last().x,size.height);lineTo(run.first().x,size.height);close()}
                                drawPath(area,Brush.verticalGradient(listOf(color.copy(alpha=TrainingFillAlpha),color.copy(alpha=0f))))
                                drawPath(path,color,style=Stroke(TrainingLineWidth.dp.toPx(),cap=StrokeCap.Round))
                            }
                            run.forEach {drawCircle(color,2.5.dp.toPx(),it)}
                            run=mutableListOf()
                        }
                        values.forEachIndexed { index,v ->
                            // Preserve absent hours rather than drawing through missing observations.
                            if(index>0 && hours[index].timeMs-hours[index-1].timeMs>90*60_000L) drawRun()
                            if(v==null) drawRun() else run.add(point(index,v))
                        }
                        drawRun()
                        if (cursor != null) {
                            val x=size.width*cursor
                            drawLine(color.copy(alpha=.65f),Offset(x,0f),Offset(x,size.height),1.dp.toPx())
                            selected?.let { index -> values[index]?.let { drawCircle(color,4.dp.toPx(),point(index,it)) } }
                        }
                    }
                    if(cursor!=null && time!=null) {
                        val stamp=selected?.let {hours[it].timeMs} ?: time
                        val reading=selected?.let {values[it]}
                        ChartReadout(cursor,dateText(stamp,"M/d HH:mm"),
                            listOf(reading?.let {"$title ${decimal(it,1)} $unit"} ?: "暂无该项预报"),Modifier.matchParentSize())
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(start=axisWidth+8.dp),horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                val positions=listOf(0,hours.lastIndex/2,hours.lastIndex).distinct()
                val day=Instant.ofEpochMilli(hours.first().timeMs).atZone(ZoneId.systemDefault()).toLocalDate()
                positions.forEachIndexed { captionIndex,index ->
                    val otherDay=Instant.ofEpochMilli(hours[index].timeMs).atZone(ZoneId.systemDefault()).toLocalDate()!=day
                    Text(dateText(hours[index].timeMs,if(otherDay) "M/d HH:mm" else "HH:mm"),Modifier.weight(1f),
                        fontSize=10.sp,color=rc.muted,maxLines=2,
                        textAlign=when(captionIndex) {0 -> TextAlign.Start; positions.lastIndex -> TextAlign.End; else -> TextAlign.Center})
                }
            }
        }
    }
}

@Composable private fun EnvironmentHours(hours: List<WeatherHour>) {
    Panel {
        Section("逐小时天气")
        Text("箭头指向风的来向 · 北在上方",color=rc.muted,fontSize=11.sp)
        hours.forEachIndexed { index,hour ->
            if(index>0) HorizontalDivider(color=rc.line)
            Row(Modifier.fillMaxWidth().heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                Column(Modifier.width(45.dp),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                    Text(dateText(hour.timeMs,"HH:mm"),fontSize=13.sp,color=rc.ink,fontWeight=FontWeight.Medium)
                    if(index==0 || dateText(hour.timeMs,"d")!=dateText(hours[index-1].timeMs,"d"))
                        Text(dateText(hour.timeMs,"M/d"),fontSize=10.sp,color=rc.muted)
                }
                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                    Text(hour.weatherText ?: weatherDescription(hour.weatherCode),fontSize=12.sp,color=rc.ink)
                    val temperature=hour.temperatureC?.let {"${decimal(it,0)} °C"}
                    val rain=hour.precipitationProbability?.let {"降水概率 ${decimal(it,0)}%"}
                    val detail=listOfNotNull(temperature,rain).joinToString(" · ")
                    if(detail.isNotEmpty()) Text(detail,fontSize=11.sp,color=rc.muted)
                }
                EnvironmentWindArrow(hour.windFromDegrees,rc.green,Modifier.size(26.dp))
                Column(Modifier.widthIn(min=62.dp),verticalArrangement=Arrangement.spacedBy(3.dp),horizontalAlignment=Alignment.End) {
                    Text(windDirectionText(hour.windFromDegrees),fontSize=11.sp,color=rc.ink)
                    Text("${decimal(hour.windSpeedMps,1)} m/s",fontSize=11.sp,color=rc.muted)
                }
            }
        }
    }
}

@Composable private fun EnvironmentMetric(
    label: String, value: String, unit: String, modifier: Modifier,
    ink: Color=rc.ink, muted: Color=rc.muted, size: Int=27
) {
    Column(modifier,verticalArrangement=Arrangement.spacedBy(5.dp)) {
        Text(label,fontSize=11.sp,color=muted,maxLines=2)
        Row(verticalAlignment=Alignment.Bottom,horizontalArrangement=Arrangement.spacedBy(4.dp)) {
            Text(value,Modifier.weight(1f,fill=false),fontSize=size.sp,fontWeight=FontWeight.SemiBold,color=ink,
                style=TextStyle(fontFeatureSettings="tnum"),maxLines=1,softWrap=false,overflow=TextOverflow.Ellipsis)
            Text(unit,fontSize=10.sp,color=muted,modifier=Modifier.padding(bottom=3.dp))
        }
    }
}

/** Compass pointer denotes the meteorological FROM bearing; never joins bearings on a line chart. */
@Composable private fun EnvironmentWindArrow(from: Double?, color: Color, modifier: Modifier) {
    val degrees=from?.takeIf { it.isFinite() && it in 0.0..360.0 }
    val line=rc.line
    Canvas(modifier.semantics { contentDescription=if(degrees==null) "风向未知" else "风的来向：${windDirectionText(degrees)}" }) {
        val center=Offset(size.width/2,size.height/2)
        val radius=size.minDimension*.43f
        drawCircle(line,radius,center,style=Stroke(1.dp.toPx()))
        if(degrees==null) drawCircle(line,2.dp.toPx(),center)
        else {
            val radians=Math.toRadians(degrees)
            val direction=Offset(sin(radians).toFloat(),-cos(radians).toFloat())
            val side=Offset(-direction.y,direction.x)
            val tip=center+direction*(radius*.74f)
            val tail=center-direction*(radius*.55f)
            drawLine(color,tail,tip,1.7.dp.toPx(),StrokeCap.Round)
            val root=tip-direction*(radius*.55f)
            drawLine(color,root+side*(radius*.34f),tip,1.7.dp.toPx(),StrokeCap.Round)
            drawLine(color,root-side*(radius*.34f),tip,1.7.dp.toPx(),StrokeCap.Round)
        }
    }
}

@Composable private fun EnvironmentWeatherMark(code: Int?, color: Color, modifier: Modifier) {
    Canvas(modifier) {
        val w=size.width;val h=size.height;val stroke=1.7.dp.toPx()
        if(code==0 || code==1) {
            val center=Offset(w*.5f,h*.5f)
            drawCircle(color,w*.2f,center,style=Stroke(stroke))
            repeat(8) { i ->
                val angle=i*Math.PI/4
                val ray=Offset(cos(angle).toFloat(),sin(angle).toFloat())
                drawLine(color,center+ray*(w*.33f),center+ray*(w*.42f),stroke,StrokeCap.Round)
            }
        } else {
            val path=Path().apply {moveTo(w*.24f,h*.69f);cubicTo(w*.02f,h*.7f,w*.05f,h*.38f,w*.27f,h*.42f)
                cubicTo(w*.31f,h*.12f,w*.7f,h*.15f,w*.73f,h*.42f);cubicTo(w*.98f,h*.4f,w*1.01f,h*.72f,w*.76f,h*.69f);close()}
            drawPath(path,color,style=Stroke(stroke,cap=StrokeCap.Round))
            if(code in listOf(71,73,75,77,85,86)) repeat(3) {i ->
                drawCircle(color,1.4.dp.toPx(),Offset(w*(.3f+i*.2f),h*.86f))
            } else if(code!=null && code>=51) repeat(3) {i ->
                drawLine(color,Offset(w*(.3f+i*.2f),h*.8f),Offset(w*(.26f+i*.2f),h*.9f),stroke,StrokeCap.Round)
            }
        }
    }
}
