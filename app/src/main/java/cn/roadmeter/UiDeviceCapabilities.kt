package cn.roadmeter

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.IconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import java.util.Locale

@Composable
internal fun DeviceCapabilitiesScreen(onBack: () -> Unit) {
    var tab by rememberSaveable {mutableIntStateOf(0)}
    BackHandler(onBack=onBack)
    Column(Modifier.fillMaxSize()) {
        SettingsHeader("手机能力",onBack)
        Choices(listOf("处理器","传感器与权限"),tab,{tab=it},Modifier.padding(horizontal=18.dp,vertical=8.dp))
        if(tab==0) ComputeCapabilitiesPage()
        else SensorCapabilitiesPage()
    }
}

@Composable private fun SensorCapabilitiesPage() {
    val context = LocalContext.current
    val lifecycle = LocalView.current.findViewTreeLifecycleOwner()?.lifecycle
    var phone by remember(context) { mutableStateOf(readDeviceCapabilities(context)) }
    var settingsMessage by remember { mutableStateOf<String?>(null) }
    DisposableEffect(context, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) phone = readDeviceCapabilities(context)
        }
        lifecycle?.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer) }
    }
    fun open(action: String) {
        settingsMessage = if (openCapabilitySetting(context, action)) null else "此手机无法直接打开该设置，请到系统设置中调整后返回。"
    }
    Page {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Section("传感器与权限")
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { phone = readDeviceCapabilities(context); settingsMessage = "已更新手机状态" }) {
                RoadSymbol(RoadIcon.Refresh, rc.green, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp)); Text("刷新")
            }
        }
        settingsMessage?.let { Label(it, color = rc.green) }

        Panel {
            CapabilityHeading("定位与海拔",RoadIcon.Location) {
                Text("定位就绪表示权限和系统开关可用。到室外获得有效定位后，踏风开始记录轨迹、速度和距离。")
                Text(when(phone.barometer) {
                    true -> "气压计可以记录相对高度变化。绝对海拔需要可靠的卫星高度校准。"
                    false -> "未配备气压计时，踏风仍可使用质量达标的卫星高度。"
                    null -> "高度变化需要稳定的定位或气压数据。"
                })
                Text("坡度需要一段连续的移动与高度变化，静止或信号较弱时可能暂缺。")
            }
            val locationState=if(phone.gps==CapabilityState.READY) "权限与开关已就绪" else capabilityLabel(phone.gps)
            CapabilityLabel("GPS 卫星定位",locationState,phone.gps==CapabilityState.READY)
            when(phone.gps) {
                CapabilityState.MISSING_PERMISSION -> Label("允许精确位置后可记录路线和速度。")
                CapabilityState.UNSUPPORTED -> Label("本机无法记录卫星轨迹。")
                CapabilityState.UNAVAILABLE -> Label("请检查系统定位服务后刷新。")
                CapabilityState.DISABLED -> Label("打开定位后可在室外搜星。")
                CapabilityState.READY -> Unit
            }
            when (phone.gps) {
                CapabilityState.MISSING_PERMISSION -> CapabilityAction("打开应用权限设置", { open(Settings.ACTION_APPLICATION_DETAILS_SETTINGS) })
                CapabilityState.DISABLED, CapabilityState.UNAVAILABLE -> CapabilityAction("打开定位设置", { open(Settings.ACTION_LOCATION_SOURCE_SETTINGS) })
                else -> Unit
            }
            HorizontalDivider(color = rc.line)
            CapabilityLabel("气压计", sensorLabel(phone.barometer), phone.barometer == true)
        }

        Panel {
            CapabilityHeading("蓝牙与骑行传感器",RoadIcon.Bluetooth) {
                Text("在「设备」中添加功率计或心率设备。踏频取决于功率计是否广播，手表需要开启蓝牙心率广播。")
            }
            CapabilityLabel("低功耗蓝牙 BLE",capabilityLabel(phone.bluetooth),phone.bluetooth==CapabilityState.READY)
            Label(when(phone.bluetooth) {
                CapabilityState.READY -> "可在「设备」中连接传感器。"
                CapabilityState.UNSUPPORTED -> "手机无法连接蓝牙骑行传感器。"
                CapabilityState.UNAVAILABLE -> "请检查系统蓝牙设置后刷新。"
                CapabilityState.MISSING_PERMISSION -> if(phone.modernBluetoothPermissions)
                    "搜索传感器需要附近设备权限。" else "当前系统需要精确位置权限，并开启定位。"
                CapabilityState.DISABLED -> when {
                    phone.bluetoothEnabled==false && phone.legacyBluetoothLocationEnabled==false -> "请同时打开蓝牙和系统定位。"
                    phone.bluetoothEnabled==false -> "打开蓝牙后可搜索设备。"
                    else -> "当前系统需要开启定位才能搜索设备。"
                }
            })
            when (phone.bluetooth) {
                CapabilityState.MISSING_PERMISSION -> CapabilityAction("打开应用权限设置", { open(Settings.ACTION_APPLICATION_DETAILS_SETTINGS) })
                CapabilityState.DISABLED, CapabilityState.UNAVAILABLE -> {
                    if (phone.bluetoothEnabled != true) CapabilityAction("打开蓝牙设置", { open(Settings.ACTION_BLUETOOTH_SETTINGS) })
                    if (phone.legacyBluetoothLocationEnabled == false) CapabilityAction("打开定位设置", { open(Settings.ACTION_LOCATION_SOURCE_SETTINGS) })
                }
                else -> Unit
            }
            HorizontalDivider(color = rc.line)
            CapabilityLabel("实测功率 / 踏频", "需外接功率计", false)
            CapabilityLabel("心率", "需手表广播或心率带", false)
        }

        Panel {
            CapabilityHeading("温度与电量",RoadIcon.Temperature) {
                Text("骑行气温取自附近天气预报。")
                Text("用电量按骑行期间整部手机的电量变化统计。")
            }
            CapabilityLabel("环境温度传感器",sensorLabel(phone.ambientTemperatureSensor),phone.ambientTemperatureSensor==true)
            HorizontalDivider(color = rc.line)
            val hasBattery=phone.batteryLevelPercent!=null || phone.batteryTemperatureC!=null
            CapabilityLabel("系统电池信息",if(hasBattery) "可读取" else "暂未提供",hasBattery)
            val batteryText = listOfNotNull(phone.batteryLevelPercent?.let { "电量 $it%" },
                phone.batteryTemperatureC?.let { "电池温度 ${String.format(Locale.CHINA, "%.1f", it)} ℃" }).joinToString(" · ")
            if (batteryText.isNotEmpty()) Text(batteryText, color = rc.ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        }

        Panel {
            CapabilityHeading("附近天气",RoadIcon.Cloud) {
                Text("天气预报需要有效位置和网络。离线时可查看已缓存的预报及更新时间。")
            }
            CapabilityLabel("气温、风与降水","天气预报 · 需网络与定位",false)
        }
    }
}

private fun capabilityLabel(state: CapabilityState) = when (state) {
    CapabilityState.READY -> "已就绪"
    CapabilityState.UNSUPPORTED -> "手机不支持"
    CapabilityState.UNAVAILABLE -> "暂不可用"
    CapabilityState.MISSING_PERMISSION -> "缺少权限"
    CapabilityState.DISABLED -> "系统开关关闭"
}

private fun sensorLabel(available: Boolean?) = when (available) {
    true -> "已检测到"
    false -> "未配备"
    null -> "暂无法确认"
}

@Composable internal fun CapabilityHeading(title:String,icon:RoadIcon?=null,help:@Composable ColumnScope.()->Unit) {
    var open by rememberSaveable(title) {mutableStateOf(false)}
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        if(icon!=null) RoadSymbol(icon,rc.green,Modifier.size(24.dp))
        Text(title,Modifier.weight(1f),color=rc.ink,fontSize=18.sp,fontWeight=FontWeight.SemiBold)
        IconButton(onClick={open=true},modifier=Modifier.size(48.dp)) {
            RoadSymbol(RoadIcon.Info,rc.muted,Modifier.size(20.dp),contentDescription="查看${title}说明")
        }
    }
    if(open) AlertDialog(onDismissRequest={open=false},shape=RoadShape.sheet,title={Text(title+"说明")},
        text={Column(Modifier.heightIn(max=360.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp),content=help)},
        confirmButton={TextButton(onClick={open=false}) {Text("知道了")}})
}

@Composable private fun CapabilityLabel(title: String, status: String, ready: Boolean) {
    // Stacked label/status remains readable at large system font sizes and narrow widths.
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, color = rc.ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        val color = if (ready) rc.green else rc.muted
        Text(status, Modifier.clip(RoadShape.small).background(color.copy(alpha = .09f)).padding(horizontal = 9.dp, vertical = 4.dp),
            color = color, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable private fun CapabilityAction(label: String, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(label, color = rc.green, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
}

private fun openCapabilitySetting(context: Context, action: String): Boolean = try {
    context.startActivity(Intent(action).apply {
        if (action == Settings.ACTION_APPLICATION_DETAILS_SETTINGS) data = Uri.parse("package:${context.packageName}")
    })
    true
} catch (_: ActivityNotFoundException) { false } catch (_: SecurityException) { false }
