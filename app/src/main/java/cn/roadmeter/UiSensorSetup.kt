package cn.roadmeter

import android.Manifest.permission
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner

private data class SensorReading(
    val address: String?, val name: String?, val status: String, val value: Int?, val receivedAt: Long?, val battery: String
)

private fun Ble.reading(role: String): SensorReading =
    if (role == "power") SensorReading(selectedAddress(role), powerName, powerStatus, power, powerAtMs, batteryLabel(role))
    else SensorReading(selectedAddress(role), hrName, hrStatus, hr, hrAtMs, batteryLabel(role))

private fun roleTitle(role: String) = if (role == "power") "功率计" else "心率设备"
private fun unitFor(role: String) = if (role == "power") "W" else "bpm"

internal fun connectionTestTitle(valid:Boolean,status:String):String = when {
    valid -> "连接成功"
    status=="接收中" || status=="已连接，等待数据" -> "等待读数"
    status=="数据中断" -> "实时信号已中断"
    else -> status
}

internal fun PairAction.executeOn(ble: Ble, role: String) {
    when (this) {
        PairAction.Scan -> if (!ble.scanning) {
            ble.prepare()
            ble.scan()
        }
        is PairAction.Test -> if (reconnect) ble.select(role, address) else ble.prepareSensor(role)
    }
}

private data class PhoneCheck(val hardware: Boolean, val granted: Boolean, val bluetooth: Boolean?, val oldLocation: Boolean?) {
    val ready get() = hardware && granted && bluetooth == true && oldLocation != false
}

@SuppressLint("MissingPermission")
private fun checkPhone(context: Context): PhoneCheck {
    val modern = Build.VERSION.SDK_INT >= 31
    fun granted(name: String) = context.checkSelfPermission(name) == PackageManager.PERMISSION_GRANTED
    val permissionOk = if (modern) granted(permission.BLUETOOTH_SCAN) && granted(permission.BLUETOOTH_CONNECT)
        else granted(permission.ACCESS_FINE_LOCATION)
    val hardware = context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)
    val bluetooth = if (!hardware || modern && !permissionOk) null else try {
        context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true
    } catch (_: SecurityException) { null }
    val location = if (modern) null else {
        val manager = context.getSystemService(LocationManager::class.java)
        if (Build.VERSION.SDK_INT >= 28) manager?.isLocationEnabled == true
        else Settings.Secure.getInt(context.contentResolver, Settings.Secure.LOCATION_MODE, 0) != Settings.Secure.LOCATION_MODE_OFF
    }
    return PhoneCheck(hardware, permissionOk, bluetooth, location)
}

private fun openPhoneSetting(context: Context, action: String) {
    try {
        context.startActivity(Intent(action))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, "请从手机系统设置中打开。", Toast.LENGTH_SHORT).show()
    }
}

@Composable internal fun rememberSensorSupport(): Boolean {
    val context = LocalContext.current
    return remember(context) { context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE) }
}

@Composable
internal fun DeviceScreen(ble: Ble, revision: Int, requestAccess: () -> Unit, backToRide: () -> Unit, connectSaved:()->Unit={ble.prepare()},
    onFinishPreparation:(()->Unit)?=null,
    navigation:PairNavigation=rememberSaveable(saver=PairNavigation.Saver){PairNavigation()}) {
    val context = LocalContext.current
    val lifecycle = LocalView.current.findViewTreeLifecycleOwner()?.lifecycle
    var resumeCount by remember { mutableIntStateOf(0) }
    DisposableEffect(ble, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) resumeCount++
        }
        lifecycle?.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer); ble.cancelScan() }
    }
    val phone = remember(SystemClock.elapsedRealtime() / 1000, resumeCount, navigation.pending) { checkPhone(context) }
    val power = remember(revision) { ble.reading("power") }
    val heart = remember(revision) { ble.reading("hr") }
    val meterDetails = ble.meterDetails
    val fouriiii = ble.fouriiiiMeter
    val canZero = ble.canStartZero
    val inRide = ble.inRide
    val found = remember(revision) { ble.devices.toList() }
    val step=navigation.current
    val role=navigation.role
    var since by rememberSaveable { mutableLongStateOf(0L) }
    var priorPacket by rememberSaveable { mutableLongStateOf(-1L) }
    var remove by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmDisconnect by rememberSaveable { mutableStateOf(false) }
    val prefs = remember(context) { context.getSharedPreferences("settings", Context.MODE_PRIVATE) }
    var batteryLimit by remember(prefs) { mutableIntStateOf(prefs.getInt("peripheralBatteryLimit",20)) }
    var replacingAddress by rememberSaveable { mutableStateOf<String?>(null) }
    var replacementRole by rememberSaveable { mutableStateOf("power") }
    var showHelp by rememberSaveable { mutableStateOf(false) }
    var backwards by remember { mutableStateOf(false) }
    val sensor = if (role == "power") power else heart
    val valid = sensor.value != null && sensor.receivedAt?.let { it >= since && it > priorPacket } == true

    fun search() {
        backwards=false
        showHelp = false
        navigation.request(PairAction.Scan, showPhone = !phone.ready)
    }
    fun test(targetRole: String, address: String, reconnect: Boolean) {
        backwards=false
        ble.cancelScan()
        navigation.role = targetRole
        showHelp = false
        navigation.request(PairAction.Test(address, reconnect), showPhone = !phone.ready)
    }
    fun choose(device: BleDevice) {
        val old = ble.selectedAddress(device.role)

        if (old != null && old != device.address) {
            replacementRole = device.role
            replacingAddress = device.address
        } else test(device.role, device.address, old != device.address)
    }
    fun back() {
        backwards=true
        if(ble.scanning)ble.cancelScan()
        showHelp = false
        if (!navigation.back() && navigation.fromHome) backToRide()
    }
    fun finish(returnToPreparation: Boolean = false) {
        showHelp = false
        backwards = true
        when {
            returnToPreparation && onFinishPreparation != null -> onFinishPreparation()
            navigation.fromHome -> backToRide()
            else -> navigation.reset()
        }
    }
    BackHandler(step != PairStep.Devices && replacingAddress == null) { back() }
    LaunchedEffect(navigation, navigation.pending, phone.ready) {
        val request = navigation.takeIfReady(phone.ready) ?: return@LaunchedEffect
        backwards = false
        showHelp = false
        if (request is PairAction.Test) {
            since = SystemClock.elapsedRealtime()
            priorPacket = (if (role == "power") ble.powerAtMs else ble.hrAtMs) ?: -1L
        }
        request.executeOn(ble, role)
    }
    @Composable fun Conditions(action: PairAction = PairAction.Scan) {
        PhoneConditions(phone, backToRide, checking = action is PairAction.Test) {
            navigation.request(action)
            if (!phone.granted) requestAccess()
        }
    }

    @Composable fun ConnectionResult() {
        val working = valid
        Section(sensor.name ?: roleTitle(role))
        Panel {
            Section(connectionTestTitle(working,sensor.status))
            Digits(if (valid) sensor.value.toString() + " " + unitFor(role) else "— " + unitFor(role), 31,
                if (working) rc.green else rc.ink)
            if (role == "power" && valid && ble.cadence != null) ValueRow("踏频", ble.cadence.toString() + " rpm")
            if (!working) Label(if (role == "power") "转动曲柄唤醒功率计" else "检查心率设备是否贴合皮肤")
        }
        if (working) {
            Action(if(onFinishPreparation==null) "完成" else "完成并返回准备出发", { finish(returnToPreparation = true) }, Modifier.fillMaxWidth(), true)
            val other = if (role == "power") "hr" else "power"
            if (ble.selectedAddress(other) == null) Action("配对" + roleTitle(other), {
                showHelp = false
                backwards = false
                if (navigation.fromHome) navigation.openFromHome(other, saved = false)
                else {
                    navigation.reset()
                    navigation.role = other
                    navigation.open(PairStep.Prepare)
                }
            }, Modifier.fillMaxWidth())
        } else {
            if (!phone.ready) Conditions(sensor.address?.let { PairAction.Test(it, false) } ?: PairAction.Scan)
            else {
                if (sensor.address != null) Action("重新连接此设备", { test(role, sensor.address, true) }, Modifier.fillMaxWidth(), true)
                Action("重新选择设备", { search() }, Modifier.fillMaxWidth())
            }
        }
    }
    AnimatedContent(targetState=step,transitionSpec={hierarchyMotion(!backwards)},label="配对步骤") { visibleStep ->
        Column(Modifier.fillMaxSize()) {
            if (visibleStep != PairStep.Devices || onFinishPreparation != null) {
                val title = when (visibleStep) {
                    PairStep.Devices -> "骑行设备"
                    PairStep.Detail -> roleTitle(role) + "详情"
                    PairStep.Type -> "添加设备"
                    PairStep.Prepare -> "配对" + roleTitle(role)
                    PairStep.Phone -> "连接条件"
                    PairStep.Search -> if (navigation.searchAllRoles) "附近的传感器" else "搜索" + roleTitle(role)
                    PairStep.Test -> "连接检测"
                }
                SettingsHeader(title) {
                    if(visibleStep==PairStep.Devices)onFinishPreparation?.invoke() else back()
                }
            }
            Page {
                when (visibleStep) {
                    PairStep.Devices -> {
                        val saved = listOf("power" to power, "hr" to heart).filter { it.second.address!=null }
                        val canAdd = saved.isNotEmpty() && phone.hardware && !inRide
                        if(onFinishPreparation==null || canAdd)Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                            if(onFinishPreparation == null) {
                                Text("设备",Modifier.weight(1f),color=rc.ink,fontSize=29.sp,fontWeight=FontWeight.Bold)
                            } else if(canAdd) {
                                Text("已添加",Modifier.weight(1f),color=rc.ink,fontSize=17.sp,fontWeight=FontWeight.SemiBold)
                            }
                            if(canAdd) TextButton(onClick=::search) {
                                RoadSymbol(RoadIcon.Plus,rc.green,Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(if(saved.size==2) "搜索设备" else "添加设备")
                            }
                        }
                        if(!phone.hardware) {
                            HardwareUnavailable(if(onFinishPreparation==null) backToRide else null)
                        } else if(saved.isEmpty()) {
                            Column {
                                DeviceGuide("power", "转动曲柄唤醒功率计，可记录功率和设备提供的踏频。")
                                DeviceGuide("hr", "戴好心率带或臂带，使用手表时请打开心率广播。")
                            }
                            if(phone.ready) Action("搜索附近设备", ::search, Modifier.fillMaxWidth(), true)
                            else Conditions()
                        }
                        if(saved.isNotEmpty()) {
                            Column {
                                saved.forEach { (kind,reading) ->
                                    SavedSensorRow(kind,reading,ble.batteryPercent(kind),batteryLimit) {
                                        backwards=false;showHelp=false;navigation.openDevice(kind)
                                    }
                                }
                            }
                            if(phone.hardware && ble.hasReconnectableDevice) {
                                Action("一键连接",connectSaved,Modifier.fillMaxWidth(),true)
                            }
                        }
                        if(phone.hardware) {
                            Column {
                                PeripheralBatterySettings(batteryLimit) { value ->
                                    batteryLimit=value
                                    prefs.edit().putInt("peripheralBatteryLimit",value).apply()
                                }
                                Trouble(null,showHelp,{showHelp=!showHelp})
                            }
                            if(saved.isNotEmpty() && ble.isActive && !inRide) {
                                TextButton(onClick={confirmDisconnect=true}) {
                                    Text(if(saved.size>1)"断开全部设备" else "断开设备",color=rc.muted)
                                }
                            }
                        }
                    }
                    PairStep.Detail -> {
                        val reading=if(role=="power")power else heart
                        Panel {
                            Section(reading.name ?: roleTitle(role))
                            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                                val icon=sensorIcon(role)
                                RoadSymbol(icon, sensorAccent(icon))
                                Text(reading.status.substringBefore(" · ").ifBlank {"等待连接"},color=rc.ink,fontSize=15.sp)
                            }
                            Digits(reading.value?.let {"$it ${unitFor(role)}"} ?: "— ${unitFor(role)}",32,rc.ink)
                            ValueRow("设备电量", reading.battery)
                            if(role=="power" && reading.value!=null && ble.cadence!=null)ValueRow("踏频","${ble.cadence} rpm")
                            if(reading.value==null)Label(if(role=="power")"转动曲柄唤醒功率计。" else "戴好心率带或臂带。使用手表时，请开启蓝牙心率广播。")
                            if(phone.hardware) reading.address?.let {address->
                                Action(if(reading.value==null)"连接设备" else "检查实时读数",{
                                    test(role,address,reading.value==null)
                                },Modifier.fillMaxWidth(),reading.value==null)
                            }
                        }
                        if (role == "power" && reading.address != null) {
                            MeterManagementPanel(ble, reading.address, meterDetails, fouriiii,
                                canZero, inRide)
                        }
                        if(phone.hardware) {
                            Column {
                                if(!inRide) DeviceOption(RoadIcon.Refresh,"更换"+roleTitle(role),onClick=::search)
                                Trouble(role,showHelp,{showHelp=!showHelp})
                                if(showHelp) reading.address?.let { Label("设备地址  $it") }
                            }
                        }
                        if(!inRide) TextButton(onClick={remove=role}) {Text("移除设备",color=rc.warning)}
                    }
                    PairStep.Type -> Column {
                        DeviceChoice("搜索功率计", "转动曲柄唤醒功率计", "power") {
                            navigation.role = "power"
                            search()
                        }
                        DeviceChoice("搜索心率设备", "戴好心率带或臂带，或开启手表心率广播", "hr") {
                            navigation.role = "hr"
                            search()
                        }
                        Trouble(null,showHelp,{showHelp=!showHelp})
                    }
                    PairStep.Prepare -> {
                        val meter = role == "power"
                        if (phone.hardware) Panel {
                            RoadSymbol(sensorIcon(role), sensorAccent(sensorIcon(role)), Modifier.size(24.dp))
                            Section(if (meter) "唤醒功率计" else "准备心率设备")
                            Label(if (meter) "转动几圈曲柄，将手机靠近功率计。双边功率计请先按厂商说明完成左右配对。"
                                else "戴好心率带或臂带，让传感器贴合皮肤。使用手表时，请开启蓝牙心率广播。")
                        }
                        if (phone.ready) Action("搜索" + roleTitle(role), { search() }, Modifier.fillMaxWidth(), true)
                        else Conditions()
                    }
                    PairStep.Phone -> {
                        Conditions(navigation.pending ?: PairAction.Scan)
                    }
                    PairStep.Search -> {
                        val allRoles=navigation.searchAllRoles
                        if (!phone.ready) {
                            Conditions()
                        } else {
                            val candidates = found.filter { allRoles || it.role == role }
                            Label(scanSummary(ble.scanning, ble.scanError, candidates.size,
                                if(allRoles) null else role))
                            if (!ble.scanning) Action("重新扫描", ::search, Modifier.fillMaxWidth())
                            if(candidates.isNotEmpty())Column {
                                for (device in candidates.sortedBy { it.role }) {
                                    DeviceChoice(device.name, roleTitle(device.role) + "  ·  " + device.address.takeLast(5),
                                        device.role) { choose(device) }
                                }
                            }
                            if (!allRoles && sensor.address != null && candidates.none { it.address == sensor.address }) {
                                Action("检测已保存的设备", { test(role, sensor.address, false) }, Modifier.fillMaxWidth())
                            }
                            Trouble(if (allRoles) null else role, showHelp, { showHelp = !showHelp })
                        }
                    }
                    PairStep.Test -> {
                        ConnectionResult()
                        if(!valid) Trouble(role, showHelp, { showHelp = !showHelp })
                    }
                }
            }
        }
    }
    if (confirmDisconnect && ble.hasSavedDevices && ble.isActive && !inRide) {
        AlertDialog(onDismissRequest={confirmDisconnect=false},title={Text("暂时断开设备？")},
            text={Text("配对记录会保留。点「一键连接」可以恢复，准备出发时也会自动连接。")},
            confirmButton={TextButton(onClick={
                confirmDisconnect=false
                if(!ble.inRide)ble.stop()
            }) { Text("断开") }},
            dismissButton={TextButton(onClick={confirmDisconnect=false}) { Text("取消") }})
    }
    remove?.let { kind ->
        AlertDialog(onDismissRequest = { remove = null }, title = { Text("移除设备？") },
            text = { Text("之后可以重新扫描并连接这台" + roleTitle(kind) + "。") },
            confirmButton = { TextButton(onClick = { ble.forget(kind); remove = null;finish() }) { Text("移除") } },
            dismissButton = { TextButton(onClick = { remove = null }) { Text("取消") } })
    }
    replacingAddress?.let { address ->
        AlertDialog(onDismissRequest = { replacingAddress = null }, title = { Text("更换" + roleTitle(replacementRole) + "？") },
            text = { Text("以后将优先连接所选设备（" + address + "）。") },
            confirmButton = { TextButton(onClick = { replacingAddress = null; test(replacementRole, address, true) }) { Text("更换并连接") } },
            dismissButton = { TextButton(onClick = { replacingAddress = null }) { Text("保留当前设备") } })
    }
}

private fun sensorIcon(role:String) = if(role=="power") RoadIcon.Power else RoadIcon.Heart

@Composable private fun SavedSensorRow(kind:String, reading:SensorReading, charge:Int?, limit:Int, open:()->Unit) {
    val low=limit>0 && charge!=null && charge<=limit
    val title=roleTitle(kind)
    val icon=sensorIcon(kind)
    BoxWithConstraints(Modifier.fillMaxWidth().clip(RoadShape.control)
        .clickable(role=Role.Button,onClickLabel="查看${title}详情",onClick=open)) {
        val stacked=maxWidth.value/LocalDensity.current.fontScale < 252f
        val metrics:@Composable ()->Unit={
            reading.value?.let { Digits("$it ${unitFor(kind)}",20,rc.ink) }
            if(charge!=null) Label(if(low)"电量低 · $charge%" else "电量 $charge%",color=if(low)rc.warning else rc.muted)
        }
        Row(Modifier.fillMaxWidth().heightIn(min=76.dp).padding(vertical=12.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            RoadSymbol(icon,sensorAccent(icon),Modifier.size(20.dp))
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                Text(reading.name ?: title,color=rc.ink,fontSize=16.sp,fontWeight=FontWeight.SemiBold,
                    maxLines=2,overflow=TextOverflow.Ellipsis)
                val status=reading.status.substringBefore(" · ").ifBlank {"待连接"}
                Label(if(reading.value==null)"$title · $status" else title)
                if(stacked)metrics()
            }
            if(!stacked)Column(horizontalAlignment=Alignment.End,verticalArrangement=Arrangement.spacedBy(3.dp)) {
                metrics()
            }
            RoadSymbol(RoadIcon.ChevronRight,rc.muted,Modifier.size(16.dp))
        }
    }
    HorizontalDivider(Modifier.padding(start=32.dp),color=rc.line)
}

@Composable private fun DeviceGuide(role:String,detail:String) {
    Row(Modifier.fillMaxWidth().padding(vertical=12.dp),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        val icon=sensorIcon(role)
        RoadSymbol(icon,sensorAccent(icon),Modifier.size(20.dp))
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)) {
            Text(roleTitle(role),color=rc.ink,fontSize=16.sp,fontWeight=FontWeight.SemiBold)
            Label(detail)
        }
    }
}

@Composable private fun DeviceChoice(title:String, detail:String, role:String, choose:()->Unit) {
    val icon=sensorIcon(role)
    Row(Modifier.fillMaxWidth().clip(RoadShape.control).clickable(role=Role.Button,onClick=choose)
        .heightIn(min=72.dp).padding(vertical=12.dp),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        RoadSymbol(icon,sensorAccent(icon),Modifier.size(20.dp))
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)) {
            Text(title,color=rc.ink,fontSize=16.sp,fontWeight=FontWeight.SemiBold,maxLines=2,overflow=TextOverflow.Ellipsis)
            Label(detail)
        }
        RoadSymbol(RoadIcon.ChevronRight,rc.muted,Modifier.size(16.dp))
    }
    HorizontalDivider(Modifier.padding(start=32.dp),color=rc.line)
}

@Composable private fun DeviceOption(icon:RoadIcon,title:String,summary:String?=null,expanded:Boolean?=null,onClick:()->Unit) {
    Row(Modifier.fillMaxWidth().clip(RoadShape.control).clickable(role=Role.Button,onClick=onClick)
        .semantics { if(expanded!=null)stateDescription=if(expanded)"已展开" else "已收起" }
        .heightIn(min=56.dp).padding(vertical=6.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        RoadSymbol(icon,rc.green,Modifier.size(20.dp))
        Text(title,Modifier.weight(1f),fontSize=16.sp,color=rc.ink,fontWeight=FontWeight.Medium)
        if(summary!=null)Label(summary)
        RoadSymbol(when(expanded) {
            true->RoadIcon.ChevronUp
            false->RoadIcon.ChevronDown
            null->RoadIcon.ChevronRight
        },rc.muted,Modifier.size(16.dp))
    }
    HorizontalDivider(Modifier.padding(start=32.dp),color=rc.line)
}

internal fun parseSensorBatteryLimit(input:String):Int? {
    if(input.length !in 1..3 || !input.all {it in '0'..'9'})return null
    return input.toIntOrNull()?.takeIf {it in 0..99}
}

@Composable private fun PeripheralBatterySettings(limit:Int, save:(Int)->Unit) {
    var editing by rememberSaveable { mutableStateOf(false) }
    DeviceOption(RoadIcon.Battery,"低电量提醒",if(limit==0)"已关闭" else "$limit%") {editing=true}
    if(!editing)return
    var input by rememberSaveable { mutableStateOf(limit.toString()) }
    val value=parseSensorBatteryLimit(input)
    AlertDialog(onDismissRequest={editing=false},shape=RoadShape.sheet,title={Text("设备低电量提醒")},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            Label("骑行中，功率计或心率设备达到设定电量时播报一次。")
            OutlinedTextField(input, { if(it.length<=3 && it.all {c->c in '0'..'9'})input=it },
                modifier=Modifier.fillMaxWidth(),label={Text("电量阈值（%）")},singleLine=true,
                shape=RoadShape.control,isError=input.isNotEmpty() && value==null,
                keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number))
            Label("输入 1–99，或输入 0 关闭提醒。")
        }
    },confirmButton={TextButton(enabled=value!=null,onClick={
        if(value!=null){save(value);editing=false}
    }) {Text("保存")}},dismissButton={TextButton(onClick={editing=false}) {Text("取消")}})
}

internal fun scanSummary(scanning:Boolean, error:String?, count:Int, role:String?):String {
    if(scanning) return if(count==0)"正在搜索，请让手机靠近传感器。" else "已发现 $count 台，仍在搜索。"
    if(error != null)
        return if(count>0) "$error。下方为上次扫描结果。" else error
    if(count>0)return "找到 $count 台。名称相同时可按蓝牙地址尾号区分。"
    val tip=when(role) {
        "power" -> "请转动曲柄后再试。"
        "hr" -> "请检查佩戴位置和心率广播。"
        else -> "请唤醒设备后再试。"
    }
    return "未找到匹配设备，$tip"
}

@Composable private fun HardwareUnavailable(returnHome:(()->Unit)?) {
    Panel {
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            RoadSymbol(RoadIcon.Bluetooth,rc.muted,Modifier.size(22.dp))
            Text("当前设备不支持蓝牙传感器",fontSize=17.sp,fontWeight=FontWeight.SemiBold,color=rc.ink)
        }
        Label("未检测到低功耗蓝牙。仍可使用手机定位记录路线、速度和距离。")
    }
    if(returnHome!=null)TextButton(onClick=returnHome) {
        Text("返回骑行")
        Spacer(Modifier.width(6.dp))
        RoadSymbol(RoadIcon.ArrowRight,rc.green,Modifier.size(16.dp))
    }
}

@Composable
private fun PhoneConditions(phone: PhoneCheck, backToRide: () -> Unit, checking: Boolean, onContinue: () -> Unit) {
    val context = LocalContext.current
    val modern = Build.VERSION.SDK_INT >= 31
    if (!phone.hardware) {
        HardwareUnavailable(backToRide)
        return
    }
    Panel {
        ValueRow(if (modern) "附近设备权限" else "精确位置权限", if (phone.granted) "已允许" else "待允许")
        ValueRow("手机蓝牙", when (phone.bluetooth) { true -> "已打开"; false -> "已关闭"; null -> "待检查" })
        phone.oldLocation?.let { ValueRow("系统定位", if (it) "已打开" else "已关闭") }
    }
    when {
        !phone.granted -> {
            Label(if (modern) "允许附近设备后，码表可以搜索并连接传感器。" else "此 Android 版本需要精确位置权限并打开系统定位，才能扫描 BLE。")
            val access = if (modern) "允许附近设备" else "允许精确位置"
            Action(access + if (checking) "并连接" else "并搜索", onContinue, Modifier.fillMaxWidth(), true)
        }
        phone.bluetooth != true -> Action("打开蓝牙设置", {
            onContinue()
            openPhoneSetting(context, Settings.ACTION_BLUETOOTH_SETTINGS)
        }, Modifier.fillMaxWidth(), true)
        phone.oldLocation == false -> Action("打开系统定位设置", {
            onContinue()
            openPhoneSetting(context, Settings.ACTION_LOCATION_SOURCE_SETTINGS)
        }, Modifier.fillMaxWidth(), true)
        else -> Action(if (checking) "继续连接" else "开始扫描", onContinue, Modifier.fillMaxWidth(), true)
    }
}

@Composable
private fun Trouble(role: String?, expanded: Boolean, toggle: () -> Unit) {
    DeviceOption(RoadIcon.Info,"连接帮助",expanded=expanded,onClick=toggle)
    if (!expanded) return
    Panel {
        if (role != "hr") Label("功率计请检查电量，再转动几圈曲柄。双边型号请按厂商说明检查左右配对状态。")
        if (role != "power") Label("心率带或臂带请检查电量和佩戴位置。手表请确认已开启蓝牙心率广播。")
        Label("确认手机蓝牙已开启。如果传感器已连接其他手机或码表，可先在那台设备上断开，再靠近传感器重新扫描。")
    }
}

