package cn.roadmeter

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** All actions are scrollable, including the start button on short or large-text displays. */
@Composable internal fun RidePreparationScreen(engine:Engine,live:Live,revision:Int,
    onStart:()->Unit,onRetrySensors:()->Unit,onPermission:()->Unit,onLocationSettings:()->Unit,
    onDevices:()->Unit,onBack:()->Unit,canRecord:Boolean,onCourses:(()->Unit)?=null) {
    BackHandler(onBack=onBack)
    val gps=remember(live,revision) {engine.gnssDetail()}
    val powerName=engine.ble.powerName
    val heartName=engine.ble.hrName
    val readiness=rideReadiness(gps,powerName!=null,heartName!=null,live.power,live.hr)
    val prefs=LocalContext.current.getSharedPreferences("settings",android.content.Context.MODE_PRIVATE)
    var ftpPrompt by remember { mutableStateOf(prefs.getInt("ftp",0)<=0 && !prefs.getBoolean("ftpPromptDismissed",false)) }
    var editFtp by rememberSaveable { mutableStateOf(false) }
    if(editFtp) FtpEditor(prefs) { editFtp=false;ftpPrompt=prefs.getInt("ftp",0)<=0 }
    Column(Modifier.fillMaxSize()) {
        SettingsHeader("准备出发",onBack)
        LazyColumn(Modifier.fillMaxWidth().weight(1f),contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        if(onCourses!=null)item("course") {
            val active by engine.course.selected.collectAsState()
            val manager=engine.course.segments
            val targetId by manager.selectedChallenge.collectAsState()
            val target by produceState<CourseEntry?>(null,targetId) {
                value=null
                val id=targetId ?: return@produceState
                value=withContext(Dispatchers.IO){ manager.library.list().firstOrNull {it.id==id} }
                if(value==null && manager.pendingChallenge==id)manager.pendingChallenge=null
            }
            Surface(shape=RoadShape.card,color=rc.surface) {
                Column {
                    val course = active
                    if (course == null) {
                        SettingLink("路线库", "自由骑行 · 选择路书或赛段", onCourses, RoadIcon.Route)
                    } else Row(Modifier.fillMaxWidth().padding(end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) {
                            SettingLink(course.entry.name, "已选路书 · 点此更换", onCourses, RoadIcon.Route)
                        }
                        OutlinedButton(onClick = engine.course::clear, shape = RoadShape.control,
                            contentPadding = PaddingValues(horizontal = 12.dp), modifier = Modifier.heightIn(min = 48.dp)) {
                            Text("取消路书")
                        }
                    }
                    target?.let { segment ->
                        HorizontalDivider(Modifier.padding(horizontal=16.dp),color=rc.line)
                        Row(Modifier.fillMaxWidth().padding(start=16.dp,end=6.dp,top=8.dp,bottom=8.dp),
                            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                            Box(Modifier.size(40.dp),contentAlignment=Alignment.Center) {RoadSymbol(RoadIcon.Flag,rc.green)}
                            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                                Text(segment.name,color=rc.ink,fontSize=16.sp,fontWeight=FontWeight.SemiBold)
                                Label("目标赛段 · 完成后单独统计赛前热身")
                            }
                            IconButton(onClick={manager.pendingChallenge=null}) {RoadSymbol(RoadIcon.Close,rc.muted,Modifier.size(20.dp),"取消目标赛段")}
                        }
                    }
                }
            }
        }
        item("gps") {
            Panel {
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.size(40.dp).clip(RoadShape.control).background(rc.green.copy(alpha=.09f)),contentAlignment=Alignment.Center) {
                        RoadSymbol(RoadIcon.Location,if(readiness.gpsReady)rc.green else rc.muted)
                    }
                    Text(preparationGpsTitle(gps,readiness.gpsReady),color=rc.ink,fontSize=17.sp,fontWeight=FontWeight.SemiBold)
                }
                val accuracy=gps.fix?.accuracy?.takeIf {gps.freshFix && it.isFinite() && it>0f}
                Text(when {
                    readiness.gpsReady->accuracy?.let {"精度约 ±${it.roundToInt().coerceAtLeast(1)} m · 可以记录路线"} ?: "可以记录路线与速度"
                    gps.access==GpsAccess.NO_PERMISSION->"允许精确位置后，可记录路线、速度和距离。"
                    gps.access==GpsAccess.DISABLED->"打开手机定位，在室外无遮挡处等待接收。"
                    gps.access==GpsAccess.NO_PROVIDER->"可以使用已连接的传感器记录功率与心率。"
                    gps.access==GpsAccess.UNAVAILABLE->"请检查手机定位服务，或稍后重试。"
                    gps.fix?.mock==true->"模拟位置不作为真实定位就绪的依据。"
                    accuracy!=null->"当前精度约 ±${accuracy.roundToInt()} m；建议在室外开阔处稍等。"
                    else->"在室外开阔处稍等，首次定位可能需要一些时间。"
                },color=rc.muted,fontSize=13.sp,lineHeight=20.sp)
                when {
                    gps.access==GpsAccess.NO_PERMISSION && canRecord->TextButton(onClick=onPermission,modifier=Modifier.heightIn(min=48.dp)) {Text("允许精确位置")}
                    gps.access==GpsAccess.DISABLED->TextButton(onClick=onLocationSettings,modifier=Modifier.heightIn(min=48.dp)) {Text("打开定位设置")}
                    else->Unit
                }
            }
        }
        item("sensors") {
            Panel {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Text("骑行设备",Modifier.weight(1f),fontSize=17.sp,fontWeight=FontWeight.SemiBold,color=rc.ink)
                    TextButton(onClick=onDevices,modifier=Modifier.heightIn(min=48.dp)) {Text("管理")}
                }
                PreparationSensor("功率计",powerName,engine.ble.powerStatus,live.power?.let {"$it W"},readiness.powerReady,
                    engine.ble.batteryPercent("power"), prefs.getInt("peripheralBatteryLimit",20))
                if(powerName!=null && ftpPrompt) {
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                        TextButton(onClick={editFtp=true},modifier=Modifier.weight(1f).heightIn(min=48.dp)) {
                            Text("设置 FTP，查看功率分区")
                        }
                        TextButton(onClick={
                            prefs.edit().putBoolean("ftpPromptDismissed",true).apply();ftpPrompt=false
                        },modifier=Modifier.heightIn(min=48.dp)) {Text("跳过")}
                    }
                }
                HorizontalDivider(color=rc.line)
                PreparationSensor("心率",heartName,engine.ble.hrStatus,live.hr?.takeIf {it>0}?.let {"$it bpm"},readiness.heartReady,
                    engine.ble.batteryPercent("hr"), prefs.getInt("peripheralBatteryLimit",20))
                if(readiness.pendingSensors) {
                    if (readiness.powerReady == false) {
                        Text("转动曲柄唤醒功率计。",fontSize=12.sp,lineHeight=19.sp,color=rc.muted)
                    }
                    if (readiness.heartReady == false) {
                        Text("戴好心率带或臂带。使用手表时，请开启蓝牙心率广播。",fontSize=12.sp,lineHeight=19.sp,color=rc.muted)
                    }
                    OutlinedButton(onClick=onRetrySensors,shape=RoadShape.control,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)) {Text("重试设备连接")}
                } else if(powerName==null && heartName==null) {
                    Text("传感器为选配，也可以只用手机记录骑行。",fontSize=12.sp,lineHeight=19.sp,color=rc.muted)
                }
            }
        }
        item("startHint") {
            engine.preparationError?.let {Text(it,color=rc.warning,fontSize=13.sp,lineHeight=20.sp)}
            val hint=when {
                !canRecord -> "户外记录需要精确位置权限。也可以在设备管理中连接传感器。"
                !readiness.gpsReady -> "可以先开始计时。定位成功后开始记录路线。"
                readiness.pendingSensors -> "现在可以出发，传感器连接后会开始记录对应数据。"
                else -> null
            }
            if(hint!=null)Text(hint,color=rc.muted,fontSize=13.sp,lineHeight=20.sp)
        }
        }
        HorizontalDivider(color=rc.line)
        Button(onClick=if(canRecord)onStart else onPermission,shape=RoadShape.control,
            colors=ButtonDefaults.buttonColors(containerColor=fieldOrange,contentColor=onFieldOrange),
            modifier=Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=8.dp).heightIn(min=48.dp)) {
            Text(preparationStartLabel(canRecord,readiness),fontSize=17.sp,fontWeight=FontWeight.SemiBold)
        }
    }
}

@Composable private fun PreparationSensor(title:String,name:String?,status:String,value:String?,ready:Boolean?, battery:Int?, threshold:Int) {
    Row(Modifier.fillMaxWidth().padding(vertical=4.dp),horizontalArrangement=Arrangement.spacedBy(12.dp),verticalAlignment=Alignment.CenterVertically) {
        RoadSymbol(if(title=="功率计")RoadIcon.Power else RoadIcon.Heart,if(ready==true)rc.green else rc.muted,Modifier.size(22.dp))
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)) {
            Text(title,color=rc.ink,fontSize=15.sp,fontWeight=FontWeight.SemiBold)
            Text(name ?: "未添加 · 可选",color=rc.muted,fontSize=12.sp,lineHeight=18.sp)
            if(name!=null)Text(if(ready==true)"正在接收" else status,color=rc.muted,fontSize=12.sp,lineHeight=18.sp)
            if (battery != null) {
                val low = threshold > 0 && battery <= threshold
                Label(if (low) "电量低 · $battery%" else "电量 $battery%", color=if (low) rc.warning else rc.muted)
            }
        }
        if(value!=null)Text(value,color=rc.ink,fontSize=20.sp,fontWeight=FontWeight.SemiBold)
    }
}
