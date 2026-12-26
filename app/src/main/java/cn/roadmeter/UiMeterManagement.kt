package cn.roadmeter

import androidx.compose.foundation.layout.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Keep the label readable even if the device reports a long firmware or model string.
@Composable private fun MeterProperty(label:String,value:String) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if(maxWidth.value/LocalDensity.current.fontScale<215f) {
            Column(verticalArrangement=Arrangement.spacedBy(3.dp)) {
                Label(label)
                Text(value,color=rc.ink,fontWeight=FontWeight.Medium,fontSize=15.sp)
            }
        } else {
            Row(Modifier.fillMaxWidth().heightIn(min=32.dp),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                Label(label)
                Text(value,Modifier.weight(1f),color=rc.ink,fontWeight=FontWeight.Medium,fontSize=15.sp,
                    textAlign=TextAlign.End)
            }
        }
    }
}

@Composable
internal fun MeterManagementPanel(ble: Ble, address: String, details: MeterDetails?, branded: Boolean,
                                 canZero: Boolean, inRide: Boolean) {
    var confirmZero by rememberSaveable(address) { mutableStateOf(false) }
    if (details != null || branded) Panel {
        Section(if (branded) "4iiii 功率计" else "功率计信息")
        if (details?.reading == true) Label("正在读取设备信息…")
        details?.maker?.let { MeterProperty("制造商", it) }
        details?.model?.let { MeterProperty("型号", it) }
        details?.firmware?.let { MeterProperty("固件版本", it) }
        if (details == null) Label("连接功率计后可查看设备信息。")
        if (details?.reading == false && details.model == null && details.firmware == null)
            Label("设备未报告型号和固件版本")
        if (details?.zeroSupported == true) {
            if (canZero) Action("零点校准", { confirmZero = true }, Modifier.fillMaxWidth())
            else if (inRide) Label("结束骑行后可进行零点校准")
            else if (!details.reading && !details.calibrating) Label("读完电量后可进行校准")
        } else if (details?.reading == false && details.result == null) {
            Label("当前连接未确认支持标准零点校准")
        }
        details?.result?.let { Label(it) }
        if (details?.needsReconnect == true && !inRide)
            Action("重新连接功率计", { ble.select("power", address) }, Modifier.fillMaxWidth())
    }
    if(confirmZero && !canZero) LaunchedEffect(Unit) { confirmZero=false }
    if (confirmZero && canZero) AlertDialog(
        onDismissRequest = { confirmZero = false },
        title = { Text("开始零点校准？") },
        text = { Text(if (branded) "下车并保持车身直立，将非驱动侧曲柄转到最低点。松开踏板，保持曲柄静止。"
            else "下车并卸下踏板负荷，按厂商要求摆放曲柄，保持车辆静止。") },
        confirmButton = { TextButton(enabled = canZero, onClick = { confirmZero = false; ble.calibrateMeter() }) { Text("开始校准") } },
        dismissButton = { TextButton(onClick = { confirmZero = false }) { Text("取消") } }
    )
}
