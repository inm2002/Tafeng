package cn.roadmeter

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException

@Composable internal fun ComputeCapabilitiesPage() {
    val app=LocalContext.current.applicationContext
    var system by remember(app) {mutableStateOf(readDeviceComputeBasics())}
    var systemFailed by remember {mutableStateOf(false)}
    var systemRequest by remember {mutableIntStateOf(0)}
    LaunchedEffect(app,systemRequest) {
        systemFailed=false
        try {system=readDeviceComputeInfo(app,forceRefresh=systemRequest>0)}
        catch(e:CancellationException) {throw e}
        catch(_:Exception) {systemFailed=true}
    }
    Page {
        Panel {
            Section(system.deviceName)
            DeviceSpec("芯片",system.soc)
            val cores=system.cpuCores.takeIf {it>0}?.let {" · 应用可用 ${it} 个逻辑核心"}.orEmpty()
            val primaryArch=when(val abi=system.cpuArchitecture.substringBefore(" / ")) {
                "arm64-v8a" -> "ARM 64 位"
                "armeabi-v7a","armeabi" -> "ARM 32 位"
                "x86_64" -> "x86 64 位"
                "x86" -> "x86 32 位"
                else -> abi
            }
            DeviceSpec("CPU 架构",primaryArch+cores)
            DeviceSpec("GPU",system.gpuRenderer)
            DeviceSpec("图形接口",system.vulkan)
            DeviceSpec("NPU / DSP",system.neuralDevices)
            if(systemFailed) {
                Label("部分硬件资料暂未读取。")
                TextButton(onClick={systemRequest++}) {Text("重新读取硬件资料")}
            }
        }
    }
}

@Composable private fun DeviceSpec(label:String,value:String) {
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp),
        verticalAlignment=Alignment.Top) {
        Text(label,Modifier.weight(.34f),color=rc.muted,fontSize=14.sp)
        Text(value,Modifier.weight(.66f),color=rc.ink,fontSize=15.sp,fontWeight=FontWeight.Medium)
    }
}
