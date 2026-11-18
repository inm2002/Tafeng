package cn.roadmeter

import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

internal fun riderProfile(p:SharedPreferences):RiderPhysicsProfile? {
    val rider=p.getFloat("riderMassKg",0f).toDouble()
    val bike=p.getFloat("bikeMassKg",0f).toDouble()
    if(rider !in 25.0..250.0 || bike !in 3.0..80.0)return null
    return RiderPhysicsProfile(rider,bike,p.getFloat("cdaM2",.32f).toDouble(),
        p.getFloat("crr",.004f).toDouble(),p.getFloat("driveEfficiency",.97f).toDouble())
}

@Composable internal fun RiderProfileDialog(p:SharedPreferences,close:()->Unit) {
    var rider by rememberSaveable { mutableStateOf(p.getFloat("riderMassKg",0f).takeIf { it>0 }?.let { decimal(it.toDouble()) } ?: "") }
    var bike by rememberSaveable { mutableStateOf(p.getFloat("bikeMassKg",10f).toString()) }
    var cda by rememberSaveable { mutableStateOf(p.getFloat("cdaM2",.32f).toString()) }
    var crr by rememberSaveable { mutableStateOf(p.getFloat("crr",.004f).toString()) }
    var efficiency by rememberSaveable { mutableStateOf(p.getFloat("driveEfficiency",.97f).toString()) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    val fields=listOf(rider,bike,cda,crr,efficiency)
    val firstInvalid=fields.indices.firstOrNull { !riderFields[it].accepts(fields[it]) } ?: -1
    val focus=remember { List(5) { FocusRequester() } }
    var attempt by remember { mutableIntStateOf(0) }
    var target by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) { if(attempt>0)focus[target].requestFocus() }
    @Composable fun Field(index:Int,change:(String)->Unit) {
        val value=fields[index]
        val field=riderFields[index]
        val showError=(value.isNotBlank() || attempt>0) && !field.accepts(value)
        OutlinedTextField(value,{if(it.length<=8 && it.all { c->c.isDigit()||c=='.' })change(it)},
            label={Text(field.label)},modifier=Modifier.fillMaxWidth().focusRequester(focus[index]),
            singleLine=true,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal),
            isError=showError,supportingText=if(showError) ({Text("请输入 "+field.hint)}) else null)
    }
    AlertDialog(onDismissRequest=close,title={Text("骑手与车辆")},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            Label("用于风阻与坡度功率估算，不会修改功率计读数。参数在开始骑行时保存。")
            Field(0){rider=it}
            Field(1){bike=it}
            TextButton(onClick={advanced=!advanced}) { Text(if(advanced) "收起进阶参数" else "进阶参数") }
            if(advanced) {
                Field(2){cda=it}
                Field(3){crr=it}
                Field(4){efficiency=it}
                Label("默认值是参考假设，骑姿、轮胎和路面都会改变结果；没有实测校准时仅用于理解阻力。")
            }
        }
    },confirmButton={TextButton(onClick={
        if(firstInvalid>=0) {
            if(firstInvalid>=2)advanced=true
            target=firstInvalid
            attempt++
            return@TextButton
        }
        p.edit().putFloat("riderMassKg",rider.toFloat()).putFloat("bikeMassKg",bike.toFloat())
            .putFloat("cdaM2",cda.toFloat()).putFloat("crr",crr.toFloat()).putFloat("driveEfficiency",efficiency.toFloat()).apply()
        close()
    }){Text("保存")}},dismissButton={TextButton(onClick=close){Text("取消")}})
}

private data class RiderField(val label:String,val range:ClosedFloatingPointRange<Double>,val hint:String) {
    fun accepts(value:String)=value.toDoubleOrNull()?.let {it in range}==true
}

private val riderFields=listOf(
    RiderField("骑手体重（kg）",25.0..250.0,"25–250 kg"),
    RiderField("车与随身装备（kg）",3.0..80.0,"3–80 kg"),
    RiderField("风阻面积 CdA（m²）",0.1..1.0,"0.1–1.0 m²"),
    RiderField("滚阻系数 Crr",0.001..0.03,"0.001–0.03"),
    RiderField("传动效率",0.8..1.0,"0.8–1.0")
)

