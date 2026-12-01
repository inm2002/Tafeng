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
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private enum class PairStep { Devices, Detail, Type, Prepare, Phone, Search, Test }

private data class SensorReading(
    val address: String?, val name: String?, val status: String, val value: Int?, val receivedAt: Long?, val battery: String
)

private fun Ble.reading(role: String): SensorReading =
    if (role == "power") SensorReading(selectedAddress(role), powerName, powerStatus, power, powerAtMs, batteryLabel(role))
    else SensorReading(selectedAddress(role), hrName, hrStatus, hr, hrAtMs, batteryLabel(role))

private fun roleTitle(role: String) = if (role == "power") "功率计" else "心率设备"
private fun unitFor(role: String) = if (role == "power") "W" else "bpm"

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

@Composable
internal fun DeviceScreen(ble: Ble, revision: Int, scan: () -> Unit, backToRide: () -> Unit, connectSaved:()->Unit={ble.prepare()},
    onFinishPreparation:(()->Unit)?=null) {
    val context = LocalContext.current
    // BLE notifications may arrive several times per second. Read system services at most once per second.
    val phone = remember(SystemClock.elapsedRealtime() / 1000) { checkPhone(context) }
    val power = remember(revision) { ble.reading("power") }
    val heart = remember(revision) { ble.reading("hr") }
    val meterDetails = ble.meterDetails
    val fouriiii = ble.fouriiiiMeter
    val canZero = ble.canStartZero
    val inRide = ble.inRide
    val found = remember(revision) { ble.devices.toList() }
    var step by rememberSaveable { mutableStateOf(PairStep.Devices) }
    var role by rememberSaveable { mutableStateOf("power") }
    var manual by rememberSaveable { mutableStateOf(false) }
    var since by rememberSaveable { mutableLongStateOf(0L) }
    var priorPacket by rememberSaveable { mutableLongStateOf(-1L) }
    var received by rememberSaveable { mutableStateOf(false) }
    var fromSaved by rememberSaveable { mutableStateOf(false) }
    var remove by rememberSaveable { mutableStateOf<String?>(null) }
    var replacingAddress by rememberSaveable { mutableStateOf<String?>(null) }
    var replacementRole by rememberSaveable { mutableStateOf("power") }
    var showHelp by rememberSaveable { mutableStateOf(false) }
    var awaitingPermissionScan by rememberSaveable { mutableStateOf(false) }
    var backwards by remember { mutableStateOf(false) }
    val sensor = if (role == "power") power else heart
    val valid = sensor.value != null && sensor.receivedAt?.let { it >= since && it > priorPacket } == true

    fun search() {
        backwards=false
        awaitingPermissionScan=false
        showHelp = false
        if (phone.ready) {
            step = PairStep.Search
            scan()
        } else step = PairStep.Phone
    }
    fun test(targetRole: String, address: String, reconnect: Boolean) {
        backwards=false
        awaitingPermissionScan=false
        ble.cancelScan()
        role = targetRole
        since = SystemClock.elapsedRealtime()
        priorPacket = (if (targetRole == "power") ble.powerAtMs else ble.hrAtMs) ?: -1L
        received = false
        showHelp = false
        step = PairStep.Test
        if (reconnect) ble.select(targetRole, address) else ble.prepare()
    }
    fun choose(device: BleDevice) {
        val old = ble.selectedAddress(device.role)
        fromSaved = false
        if (old != null && old != device.address) {
            replacementRole = device.role
            replacingAddress = device.address
        } else test(device.role, device.address, old != device.address)
    }
    fun back() {
        backwards=true
        awaitingPermissionScan=false
        if(step==PairStep.Search || step==PairStep.Phone)ble.cancelScan()
        showHelp = false
        step = when (step) {
            PairStep.Devices, PairStep.Detail, PairStep.Type -> PairStep.Devices
            PairStep.Prepare -> PairStep.Type
            PairStep.Phone -> if (manual) PairStep.Devices else PairStep.Prepare
            PairStep.Search -> if (manual) PairStep.Devices else PairStep.Phone
            PairStep.Test -> if (fromSaved) PairStep.Detail else PairStep.Search
        }
    }
    BackHandler(step != PairStep.Devices && replacingAddress == null) { back() }
    LaunchedEffect(step, phone.ready, ble.scanning) {
        // Granting Nearby Devices may already have started a scan in MainActivity.
        if (step == PairStep.Phone && awaitingPermissionScan && phone.ready && ble.scanning) {
            awaitingPermissionScan=false;backwards=false;step=PairStep.Search
        }
    }
    LaunchedEffect(step, valid) {
        if (step == PairStep.Test && valid) received = true
    }

    DisposableEffect(ble) { onDispose { ble.cancelScan() } }
    AnimatedContent(targetState=step,transitionSpec={hierarchyMotion(!backwards)},label="配对步骤") { visibleStep ->
        Page {
            if (visibleStep != PairStep.Devices) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
                TextButton(onClick = { back() }) {
                    RoadSymbol(RoadIcon.ChevronLeft,rc.green,Modifier.size(20.dp));Text("返回")
                }
                Label(when(visibleStep) { PairStep.Detail->"设备详情";PairStep.Type->"选择设备";PairStep.Prepare->"设备准备";PairStep.Phone->"手机设置";PairStep.Search->"搜索设备";else->"连接检测" })
            }
            when (visibleStep) {
                PairStep.Devices -> {
                    if(onFinishPreparation!=null) TextButton(onClick=onFinishPreparation) {
                        RoadSymbol(RoadIcon.ChevronLeft,rc.green,Modifier.size(20.dp));Text("返回准备出发")
                    }
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                        Text("设备",Modifier.weight(1f),color=rc.ink,fontSize=29.sp,fontWeight=FontWeight.Bold)
                        if(ble.hasSavedDevices)TextButton(onClick={backwards=false;manual=false;fromSaved=false;showHelp=false;step=PairStep.Type}) {
                            RoadSymbol(RoadIcon.Plus,rc.green,Modifier.size(18.dp));Spacer(Modifier.width(4.dp));Text("添加设备")
                        }
                    }
                    if(!ble.hasSavedDevices)Panel {
                        RoadSymbol(RoadIcon.Bluetooth,rc.green,Modifier.size(32.dp))
                        Section("尚未添加设备")
                        Label("连接蓝牙功率计或心率设备，骑行时可记录它们的读数。")
                        Action("添加设备",{backwards=false;manual=false;fromSaved=false;showHelp=false;step=PairStep.Type},Modifier.fillMaxWidth(),true)
                    } else {
                        Label("出发时自动连接已添加的设备")
                        listOf("power" to power,"hr" to heart).filter {it.second.address!=null}.forEach { (kind,reading)->
                            SavedSensorCard(kind,reading) {
                                backwards=false;role=kind;fromSaved=true;showHelp=false;step=PairStep.Detail
                            }
                        }
                        val hasMissingData=(power.address!=null && power.value==null) || (heart.address!=null && heart.value==null)
                        if(hasMissingData)Action("连接我的设备",connectSaved,Modifier.fillMaxWidth(),true)
                    }
                    PeripheralBatterySettings(context.getSharedPreferences("settings", Context.MODE_PRIVATE))
                    Trouble(null,showHelp,{showHelp=!showHelp})
                    if(showHelp) {
                        Action("搜索附近的骑行传感器",{manual=true;fromSaved=false;search()},Modifier.fillMaxWidth())
                        if(ble.isActive)TextButton(onClick={ble.stop()}) {Text("断开全部设备")}
                    }
                }
                PairStep.Detail -> {
                    val reading=if(role=="power")power else heart
                    Head(reading.name ?: roleTitle(role),roleTitle(role))
                    Panel {
                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                            RoadSymbol(if(role=="power")RoadIcon.Power else RoadIcon.Heart,rc.green)
                            Text(reading.status.ifBlank {"等待连接"},color=rc.ink,fontSize=15.sp)
                        }
                        Digits(reading.value?.let {"$it ${unitFor(role)}"} ?: "— ${unitFor(role)}",32,rc.ink)
                        ValueRow("设备电量", reading.battery)
                        if(role=="power" && reading.value!=null && ble.cadence!=null)ValueRow("踏频","${ble.cadence} rpm")
                        if(reading.value==null)Label(if(role=="power")"转动曲柄唤醒功率计，然后连接。" else "戴好心率带或臂带。如果使用手表，请开启蓝牙心率广播。")
                        reading.address?.let {address->
                            Action(if(reading.value==null)"连接设备" else "检查实时读数",{
                                fromSaved=true;manual=false;test(role,address,reading.value==null)
                            },Modifier.fillMaxWidth(),reading.value==null)
                        }
                    }
                    if (role == "power" && reading.address != null) {
                        MeterManagementPanel(ble, reading.address, meterDetails, fouriiii,
                            canZero, inRide)
                    }
                    Trouble(role,showHelp,{showHelp=!showHelp})
                    if(showHelp)Panel {
                        Section("连接信息")
                        reading.address?.let {ValueRow("设备地址",it)}
                        Label("同名设备可通过地址区分。更换设备前，请先确认附近的传感器。")
                        Action("重新搜索",{manual=false;fromSaved=false;search()},Modifier.fillMaxWidth())
                    }
                    TextButton(onClick={remove=role}) {Text("移除设备",color=rc.muted)}
                }
                PairStep.Type -> {
                    Head("要连接哪种设备？")
                    DeviceChoice(roleTitle("power"), "连接支持标准蓝牙骑行功率服务的功率计。设备提供踏频时可一并记录。", "bolt") {
                        backwards=false;role = "power"; step = PairStep.Prepare
                    }
                    DeviceChoice(roleTitle("hr"), "连接支持标准蓝牙心率广播的心率带、臂带或手表。", "heart") {
                        backwards=false;role = "hr"; step = PairStep.Prepare
                    }
                }
                PairStep.Prepare -> {
                    val meter = role == "power"
                    Head(if (meter) "唤醒功率计" else "准备心率设备")
                    Panel {
                        Label(if (meter) "转动几圈曲柄，唤醒功率计。将手机靠近功率计。" else "戴好心率带或臂带，让传感器贴合皮肤。如果使用手表，在手表上开启蓝牙心率广播。")
                        HorizontalDivider(color = rc.line)
                        Label(if (meter) "如果是双边功率计，请按厂商说明完成左右配对，再搜索用于连接码表的设备。" else "设备需支持标准蓝牙心率服务。请在搜索和骑行期间保持心率传输开启。")
                    }
                    Action("检查手机连接条件", { backwards=false;step = PairStep.Phone }, Modifier.fillMaxWidth(), true)
                }
                PairStep.Phone -> {
                    Head("检查手机连接条件")
                    PhoneConditions(phone, {awaitingPermissionScan=true;scan()}, backToRide, onReady = { search() })
                }
                PairStep.Search -> {
                    val title = if (manual) "附近的传感器" else "搜索" + roleTitle(role)
                    Head(title)
                    if (!phone.ready) {
                        PhoneConditions(phone, {awaitingPermissionScan=true;scan()}, backToRide, onReady = { search() })
                    } else {
                        val candidates = found.filter { manual || it.role == role }
                        Panel {
                            Section(if (ble.scanning) "正在扫描…" else "扫描结果")
                            if (ble.scanStatus.isNotBlank()) Label(ble.scanStatus)
                            if (candidates.isEmpty()) Label(if (ble.scanning) "等待设备广播，请让手机靠近传感器。" else "未找到匹配设备。请确认传感器已唤醒，再试一次。")
                            else Label("请选择你的传感器。名称下方的蓝牙地址尾号可区分同名设备。")
                            if (!ble.scanning) Action("重新扫描", { search() }, Modifier.fillMaxWidth())
                        }
                        for (device in candidates) {
                            DeviceChoice(device.name, roleTitle(device.role) + "  ·  " + device.address.takeLast(5),
                                if (device.role == "power") "bolt" else "heart") { choose(device) }
                        }
                        if (!manual && sensor.address != null && candidates.none { it.address == sensor.address }) {
                            Action("检测已保存的设备", { fromSaved = false; test(role, sensor.address, false) }, Modifier.fillMaxWidth())
                        }
                        Trouble(if (manual) null else role, showHelp, { showHelp = !showHelp })
                    }
                }
                PairStep.Test -> {
                    val working = valid
                    Head("连接" + roleTitle(role), sensor.name)
                    Panel {
                        val title = when {
                            working -> "连接成功"
                            received -> "实时信号已中断"
                            sensor.status == "正在连接" -> "正在连接"
                            sensor.status.startsWith("已连接") || sensor.status == "接收中" -> "等待读数"
                            else -> sensor.status
                        }
                        Section(title)
                        Digits(if (valid) sensor.value.toString() + " " + unitFor(role) else "— " + unitFor(role), 31,
                            if (working) rc.green else rc.ink)
                        if (role == "power" && valid && ble.cadence != null) ValueRow("踏频", ble.cadence.toString() + " rpm")
                        if (sensor.status != title) Label("蓝牙状态  ·  " + sensor.status)
                        Label(if (role == "power") "轻踩踏板观察功率变化。静止时设备报告 0 W 也表示数据已到达。" else "让心率设备贴合皮肤，观察上方的心率读数是否更新。")
                    }
                    if (working) {
                        Action(if(onFinishPreparation==null) "完成" else "完成并返回准备出发", { if(onFinishPreparation!=null) onFinishPreparation() else { backwards=true;step=PairStep.Devices } }, Modifier.fillMaxWidth(), true)
                        Action("连接另一种设备", { backwards=true;manual = false; fromSaved = false; step = PairStep.Type }, Modifier.fillMaxWidth())
                    } else {
                        if (!phone.ready) PhoneConditions(phone, scan, backToRide, onReady = { search() })
                        else if (sensor.address != null) Action("重新连接此设备", { test(role, sensor.address, true) }, Modifier.fillMaxWidth(), true)
                        Action("重新选择设备", { fromSaved = false; search() }, Modifier.fillMaxWidth())
                    }
                    Trouble(role, showHelp, { showHelp = !showHelp })
                }
            }
        }
    }
    remove?.let { kind ->
        AlertDialog(onDismissRequest = { remove = null }, title = { Text("移除设备？") },
            text = { Text("之后可以重新扫描并连接这台" + roleTitle(kind) + "。") },
            confirmButton = { TextButton(onClick = { ble.forget(kind); remove = null;backwards=true;step=PairStep.Devices }) { Text("移除") } },
            dismissButton = { TextButton(onClick = { remove = null }) { Text("取消") } })
    }
    replacingAddress?.let { address ->
        AlertDialog(onDismissRequest = { replacingAddress = null }, title = { Text("更换" + roleTitle(replacementRole) + "？") },
            text = { Text("以后将优先连接所选设备（" + address + "）。") },
            confirmButton = { TextButton(onClick = { replacingAddress = null; test(replacementRole, address, true) }) { Text("更换并连接") } },
            dismissButton = { TextButton(onClick = { replacingAddress = null }) { Text("保留当前设备") } })
    }
}

@Composable private fun SavedSensorCard(kind:String,reading:SensorReading,open:()->Unit) {
    Row(Modifier.fillMaxWidth().clip(RoadShape.card).background(rc.surface).clickable(role=Role.Button,onClick=open)
        .padding(16.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(44.dp).clip(RoadShape.control).background(rc.green.copy(alpha=.08f)),contentAlignment=Alignment.Center) {
            RoadSymbol(if(kind=="power")RoadIcon.Power else RoadIcon.Heart,rc.green)
        }
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)) {
            Text(reading.name ?: roleTitle(kind),color=rc.ink,fontSize=16.sp,fontWeight=FontWeight.SemiBold,maxLines=2,
                overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            Text(roleTitle(kind)+" · "+if(reading.value!=null)"正在接收" else reading.status.ifBlank {"待连接"},
                color=rc.muted,fontSize=12.sp,maxLines=2)
            Label("电量 · " + reading.battery)
            reading.value?.let { Text("$it ${unitFor(kind)}",color=rc.ink,fontSize=22.sp,fontWeight=FontWeight.SemiBold,
                style=androidx.compose.ui.text.TextStyle(fontFeatureSettings="tnum")) }
        }
        RoadSymbol(RoadIcon.ChevronRight,rc.muted,Modifier.size(20.dp))
    }
}

@Composable
private fun DeviceChoice(title: String, detail: String, icon: String, choose: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(round).background(rc.surface).clickable(role = Role.Button, onClick = choose)
        .heightIn(min = 72.dp).padding(14.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(40.dp).clip(RoadShape.control).background(rc.green.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center) { RideIcon(icon, rc.green, Modifier.size(22.dp)) }
        Column(Modifier.weight(1f)) {
            Text(title, color = rc.ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Label(detail)
        }
        RoadSymbol(RoadIcon.ChevronRight,rc.muted,Modifier.size(20.dp))
    }
}

@Composable
private fun PhoneConditions(phone: PhoneCheck, grantAndScan: () -> Unit, backToRide: () -> Unit, onReady: () -> Unit) {
    val context = LocalContext.current
    val modern = Build.VERSION.SDK_INT >= 31
    if (!phone.hardware) {
        Panel {
            Section("当前设备无法扫描传感器")
            Label("手机未提供低功耗蓝牙（BLE）。你仍可使用手机定位记录骑行。")
            Action("返回骑行", backToRide, Modifier.fillMaxWidth(), true)
        }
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
            Action(if (modern) "允许附近设备" else "允许精确位置", grantAndScan, Modifier.fillMaxWidth(), true)
        }
        phone.bluetooth != true -> Action("打开蓝牙设置", { openPhoneSetting(context, Settings.ACTION_BLUETOOTH_SETTINGS) }, Modifier.fillMaxWidth(), true)
        phone.oldLocation == false -> Action("打开系统定位设置", { openPhoneSetting(context, Settings.ACTION_LOCATION_SOURCE_SETTINGS) }, Modifier.fillMaxWidth(), true)
        else -> Action("开始扫描", onReady, Modifier.fillMaxWidth(), true)
    }
}

@Composable
private fun Trouble(role: String?, expanded: Boolean, toggle: () -> Unit) {
    Action(if (expanded) "收起排查说明" else "搜不到或没有读数？", toggle, Modifier.fillMaxWidth())
    if (!expanded) return
    Panel {
        if (role != "hr") Label("功率计请检查电量，再转动几圈曲柄。双边型号请按厂商说明检查左右配对状态。")
        if (role != "power") Label("心率带或臂带请检查电量和佩戴位置。手表请确认已开启蓝牙心率广播。")
        Label("确认手机蓝牙已开启。如果传感器已连接其他手机或码表，可先在那台设备上断开，再靠近传感器重新扫描。")
    }
}

