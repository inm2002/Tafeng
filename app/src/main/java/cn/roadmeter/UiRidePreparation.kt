package cn.roadmeter

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/** Keep the recording mode and action together even when the device list scrolls. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun RidePreparationSheet(engine:Engine,live:Live,revision:Int,
    onStart:()->Unit,onRetrySensors:()->Unit,onPermission:()->Unit,onLocationSettings:()->Unit,
    onDevices:()->Unit,onBack:()->Unit,canRecord:Boolean,onCourses:()->Unit,onGnss:()->Unit) {
    val gps=remember(live,revision) {engine.gnssDetail()}
    val powerName=engine.ble.powerName
    val heartName=engine.ble.hrName
    val retrySensors=onRetrySensors.takeIf { engine.ble.hasReconnectableDevice }
    val readiness=rideReadiness(gps,powerName!=null,heartName!=null,live.power,live.hr)
    val active by engine.course.selected.collectAsState()
    val manager=engine.course.segments
    val targetId by manager.selectedChallenge.collectAsState()
    val prompts=LocalContext.current.getSharedPreferences("localPrompts",Context.MODE_PRIVATE)
    var askedLocation by rememberSaveable { mutableStateOf(prompts.getBoolean("askedRideLocation",false)) }
    val requestLocation:()->Unit = {
        askedLocation=true
        prompts.edit().putBoolean("askedRideLocation",true).apply()
        onPermission()
    }
    val start=rideStart(canRecord,gps.access,readiness,active!=null,targetId!=null,firstLocationRequest=!askedLocation)
    val primary=when(start.action) {
        StartAction.PERMISSION -> requestLocation
        StartAction.LOCATION_SETTINGS -> onLocationSettings
        StartAction.DEVICES -> onDevices
        StartAction.RECORD -> onStart
    }
    val prefs=LocalContext.current.getSharedPreferences("settings",Context.MODE_PRIVATE)
    val scroll=rememberScrollState()
    val failure=engine.preparationError
    val startHint = failure ?: start.hint
    ModalBottomSheet(onDismissRequest=onBack,sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true),
        sheetMaxWidth=680.dp,containerColor=rc.bg,contentColor=rc.ink,
        shape=RoundedCornerShape(topStart=24.dp,topEnd=24.dp),
        dragHandle={BottomSheetDefaults.DragHandle(Modifier.padding(top=2.dp),color=rc.line)}) {
        Column(Modifier.fillMaxWidth().padding(horizontal=20.dp)) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Text("准备出发",Modifier.weight(1f).semantics { heading() },fontSize=22.sp,
                    fontWeight=FontWeight.Bold,color=rc.ink)
                IconButton(onClick=onBack) {
                    RoadSymbol(RoadIcon.Close,rc.muted,Modifier.size(21.dp),"关闭准备面板")
                }
            }
            Column(Modifier.weight(1f,fill=false).verticalScroll(scroll)) {
                PreparationCourse(active,manager,targetId,gps,onCourses,engine.course::clear)
                HorizontalDivider(Modifier.padding(start=38.dp),color=rc.line)
                PreparationLocation(gps,readiness.gpsReady,requestLocation,onLocationSettings,onGnss)
                HorizontalDivider(Modifier.padding(start=38.dp),color=rc.line)
                PreparationSensors(engine,live,prefs,powerName,heartName,readiness,onDevices,retrySensors)
            }
            if(startHint!=null) {
                Text(startHint,Modifier.fillMaxWidth().padding(top=8.dp)
                    .semantics { liveRegion=LiveRegionMode.Polite },textAlign=TextAlign.Center,
                    color=if(failure!=null)rc.warning else rc.muted,fontSize=13.sp,lineHeight=19.sp)
            }
            // A press on a permission prompt must never carry over to a newly enabled start button.
            key(start.action,start.label) {
                Button(onClick=primary,shape=RoadShape.control,
                    colors=ButtonDefaults.buttonColors(containerColor=fieldOrange,contentColor=onFieldOrange),
                    contentPadding=PaddingValues(horizontal=10.dp,vertical=10.dp),
                    modifier=Modifier.fillMaxWidth().padding(top=14.dp,bottom=16.dp).heightIn(min=54.dp)) {
                    RoadSymbol(when(start.action){
                        StartAction.RECORD->RoadIcon.Play
                        StartAction.DEVICES->RoadIcon.Bluetooth
                        else->RoadIcon.Location
                    },onFieldOrange,Modifier.size(19.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(start.label,fontSize=17.sp,fontWeight=FontWeight.Bold)
                }
            }
        }
    }
}

/** Keep short status values aligned, and let instructions wrap below their heading. */
@Composable private fun PreparationRow(icon:RoadIcon,title:String,detail:String,open:()->Unit,
    label:String=title,warning:Boolean=false,stackDetail:Boolean=false) {
    val tone=if(warning)rc.warning else rc.green
    BoxWithConstraints(Modifier.fillMaxWidth().clip(RoadShape.control)
        .clickable(role=Role.Button,onClickLabel=label,onClick=open)) {
        val stack=stackDetail || maxWidth.value/LocalDensity.current.fontScale<310f
        Row(Modifier.fillMaxWidth().heightIn(min=62.dp).padding(vertical=10.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            Box(Modifier.width(28.dp),contentAlignment=Alignment.Center) {
                RoadSymbol(icon,tone,Modifier.size(22.dp))
            }
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                Text(title,color=if(warning)tone else rc.ink,fontSize=16.sp,fontWeight=FontWeight.SemiBold)
                if(stack)Text(detail,color=rc.muted,fontSize=13.sp,lineHeight=19.sp)
            }
            if(!stack)Text(detail,color=rc.muted,fontSize=14.sp)
            RoadSymbol(RoadIcon.ChevronRight,rc.muted,Modifier.size(18.dp))
        }
    }
}

@Composable private fun PreparationCourse(course:ChosenCourse?,manager:RideSegments,targetId:String?,gps:GnssDetail,
    choose:()->Unit,clear:()->Unit) {
    val target by key(targetId) {
        produceState<CourseEntry?>(null) {
            val id=targetId ?: return@produceState
            value=withContext(Dispatchers.IO) {
                try {manager.library.get(id)} catch(_:IOException){null}
            }
            if(value==null && manager.pendingChallenge==id)manager.pendingChallenge=null
        }
    }
    Column {
        if(course==null) {
            PreparationRow(RoadIcon.Route,if(targetId==null)"自由骑行" else "赛段训练",
                if(targetId==null)"选择路书或赛段" else "更换赛段或选路书",choose,"选择路书或赛段")
        } else {
            val paths by key(course) {
                produceState<List<List<RoutePoint>>>(emptyList()) {
                    value=withContext(Dispatchers.Default) {courseStampGeometry(course.course.segments)}
                }
            }
            val start=course.course.segments.first().first()
            val showNavigation=(courseStartDistance(gps,start) ?: 0.0)>=200
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Row(Modifier.weight(1f).clickable(role=Role.Button,onClickLabel="更换路书",onClick=choose)
                    .heightIn(min=74.dp).padding(vertical=10.dp),
                    horizontalArrangement=Arrangement.spacedBy(10.dp),verticalAlignment=Alignment.CenterVertically) {
                    RouteStamp(paths,RoadIcon.Route,Modifier.size(46.dp))
                    Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                        Text(course.entry.name,color=rc.ink,fontSize=16.sp,fontWeight=FontWeight.SemiBold,
                            maxLines=2,overflow=TextOverflow.Ellipsis)
                        val distance=courseDistanceLabel(course.entry.distanceM)
                        val hint=courseStartHint(gps,start)
                        if(hint==null || showNavigation)Label("$distance · 更换路书")
                        else BoxWithConstraints {
                            val separator=if(maxWidth.value/LocalDensity.current.fontScale<195f)"\n" else " · "
                            Label(distance+separator+hint)
                        }
                    }
                    RoadSymbol(RoadIcon.ChevronRight,rc.muted,Modifier.size(18.dp))
                }
                IconButton(onClick=clear) {RoadSymbol(RoadIcon.Close,rc.muted,Modifier.size(20.dp),"取消路书")}
            }
            if(showNavigation) CourseNavigationLink(course.course,false,null,startDistance=courseStartHint(gps,start)) {}
            key(course) { RidePreparationRoads(course.course,course.entry.id) }
        }
        target?.let { segment ->
            HorizontalDivider(Modifier.padding(start=38.dp),color=rc.line)
            Row(Modifier.fillMaxWidth().padding(vertical=8.dp),
                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                Box(Modifier.width(28.dp),contentAlignment=Alignment.Center) {RoadSymbol(RoadIcon.Flag,rc.green)}
                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                    Text(segment.name,color=rc.ink,fontSize=16.sp,fontWeight=FontWeight.SemiBold,
                        maxLines=2,overflow=TextOverflow.Ellipsis)
                    Label("目标赛段 · 完成后单独统计赛前热身")
                }
                IconButton(onClick={manager.pendingChallenge=null}) {RoadSymbol(RoadIcon.Close,rc.muted,Modifier.size(20.dp),"取消目标赛段")}
            }
        }
    }
}

@Composable internal fun PreparationStartLink(distance:String,app:CyclingApp,open:()->Unit) {
    Row(Modifier.fillMaxWidth().clip(RoadShape.control)
        .clickable(role=Role.Button,onClickLabel="导航到起点",onClick=open)
        .heightIn(min=48.dp).padding(horizontal=6.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        RoadSymbol(RoadIcon.Location,rc.green,Modifier.size(19.dp))
        Text(distance,Modifier.weight(1f),color=rc.muted,fontSize=14.sp)
        Text(if(app==CyclingApp.Native)"高德去起点" else "高德网页版去起点",
            color=rc.green,fontSize=14.sp,fontWeight=FontWeight.SemiBold)
        RoadSymbol(RoadIcon.ChevronRight,rc.green,Modifier.size(17.dp))
    }
}

@Composable private fun PreparationLocation(gps:GnssDetail,ready:Boolean,onPermission:()->Unit,
    onLocationSettings:()->Unit,onGnss:()->Unit) {
    val open=when(gps.access) {
        GpsAccess.NO_PERMISSION->onPermission
        GpsAccess.DISABLED->onLocationSettings
        else->onGnss
    }
    val action=when(gps.access) {
        GpsAccess.NO_PERMISSION->"允许精确位置"
        GpsAccess.DISABLED->"打开定位设置"
        else->"查看卫星详情"
    }
    val accuracy=gnssAccuracyMeters(gps.fix?.accuracy.takeIf { gps.freshFix })
    val detail=when {
        ready->accuracy?.let {"精度约 ±$it m"} ?: "可记录路线"
        gps.access==GpsAccess.NO_PERMISSION->"用于记录路线和速度"
        gps.access==GpsAccess.DISABLED->"打开定位设置"
        gps.access==GpsAccess.NO_PROVIDER->"可使用蓝牙传感器记录功率或心率"
        gps.access==GpsAccess.UNAVAILABLE->"检查手机定位服务，或稍后重试"
        gps.freshFix && gps.fix?.mock==true->"请等待真实的卫星定位信号"
        accuracy!=null->"当前精度约 ±$accuracy m，建议在开阔处稍等"
        else->"在开阔处稍等，首次定位可能较慢"
    }
    key(gps.access) {
        PreparationRow(RoadIcon.Location,preparationGpsTitle(gps,ready),detail,open,action,
            warning=!ready,stackDetail=!ready)
    }
}

@Composable private fun PreparationSensors(engine:Engine,live:Live,prefs:SharedPreferences,
    powerName:String?,heartName:String?,readiness:RideReadiness,onDevices:()->Unit,onRetrySensors:(()->Unit)?) {
    if(powerName==null && heartName==null) {
        if (rememberSensorSupport()) {
            PreparationRow(RoadIcon.Bluetooth,"添加骑行设备","功率计、心率带选配",onDevices)
        } else {
            PreparationRow(RoadIcon.Bluetooth,"骑行设备","不支持蓝牙传感器",onDevices,"查看设备支持情况")
        }
        return
    }
    val threshold=prefs.getInt("peripheralBatteryLimit",20)
    Column(Modifier.padding(vertical=6.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Text("骑行设备",Modifier.weight(1f),fontSize=17.sp,fontWeight=FontWeight.SemiBold,color=rc.ink)
            TextButton(onClick=onDevices,modifier=Modifier.heightIn(min=48.dp)) {Text("管理设备")}
        }
        if(powerName!=null) {
            PreparationSensor("功率计",RoadIcon.Power,powerName,engine.ble.powerStatus,live.power?.let {"$it W"},
                engine.ble.batteryPercent("power"),threshold)
            var ftpPrompt by remember {mutableStateOf(prefs.getInt("ftp",0)<=0 && !prefs.getBoolean("ftpPromptDismissed",false))}
            var editFtp by rememberSaveable {mutableStateOf(false)}
            if(editFtp) FtpEditor(prefs) {editFtp=false;ftpPrompt=prefs.getInt("ftp",0)<=0}
            if(ftpPrompt) {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    TextButton(onClick={editFtp=true},modifier=Modifier.weight(1f).heightIn(min=48.dp)) {
                        Text("设置 FTP，查看功率分区")
                    }
                    TextButton(onClick={
                        prefs.edit().putBoolean("ftpPromptDismissed",true).apply();ftpPrompt=false
                    },modifier=Modifier.heightIn(min=48.dp)) {Text("跳过")}
                }
            }
        }
        if(heartName!=null) {
            if(powerName!=null)HorizontalDivider(color=rc.line)
            PreparationSensor("心率",RoadIcon.Heart,heartName,engine.ble.hrStatus,live.hr?.takeIf {it>0}?.let {"$it bpm"},
                engine.ble.batteryPercent("hr"),threshold)
        }
        if(readiness.pendingSensors) {
            if(readiness.powerReady==false) Label("转动曲柄唤醒功率计。")
            if(readiness.heartReady==false) Label("戴好心率带或臂带。使用手表时，请开启蓝牙心率广播。")
        }
        if(onRetrySensors!=null) {
            OutlinedButton(onClick=onRetrySensors,shape=RoadShape.control,modifier=Modifier.fillMaxWidth().heightIn(min=48.dp)) {
                Text("重试设备连接")
            }
        }
    }
}

@Composable private fun PreparationSensor(title:String,icon:RoadIcon,name:String,status:String,value:String?,
    battery:Int?,threshold:Int) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stacked=maxWidth.value/LocalDensity.current.fontScale<255f
        val reading:@Composable ()->Unit={
            if(value!=null)Text(value,color=rc.ink,fontSize=20.sp,fontWeight=FontWeight.SemiBold)
        }
        val charge:@Composable ()->Unit={
            if(battery!=null) {
                val low=threshold>0 && battery<=threshold
                Text(if(low)"电量低 · $battery%" else "电量 $battery%",
                    fontSize=13.sp,lineHeight=19.sp,color=if(low)rc.warning else rc.muted)
            }
        }
        Row(Modifier.fillMaxWidth().heightIn(min=48.dp),
            horizontalArrangement=Arrangement.spacedBy(10.dp),verticalAlignment=Alignment.CenterVertically) {
            Box(Modifier.width(28.dp),contentAlignment=Alignment.Center) {
                RoadSymbol(icon,if(value!=null)sensorAccent(icon) else rc.muted,Modifier.size(21.dp))
            }
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Text(title,Modifier.weight(1f),color=rc.ink,fontSize=15.sp,fontWeight=FontWeight.SemiBold)
                    if(!stacked)reading()
                }
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    Text(name,Modifier.weight(1f),color=rc.muted,fontSize=13.sp,lineHeight=19.sp,
                        maxLines=if(stacked)2 else 1,overflow=TextOverflow.Ellipsis)
                    if(!stacked)charge()
                }
                if(stacked) {reading();charge()}
                if(value==null)Label(status.substringBefore(" · 点按重试"),color=rc.muted)
            }
        }
    }
}
