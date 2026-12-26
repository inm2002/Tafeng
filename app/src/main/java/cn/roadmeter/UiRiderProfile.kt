package cn.roadmeter

import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.sp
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

internal fun normalizedRiderInput(raw:String):String? {
    val text=raw.trim().replace(',','.').replace('，','.').replace('．','.')
    return text.takeIf {it.length<=8 && it.count {ch->ch=='.'}<=1 &&
        it.all {ch->ch in '0'..'9' || ch=='.'}}
}

internal fun riderDraftMass(rider:String,bike:String):Double? {
    if(!riderFields[0].accepts(rider) || !riderFields[1].accepts(bike))return null
    return rider.toDouble()+bike.toDouble()
}

@Composable internal fun RiderProfileEditor(p:SharedPreferences,close:()->Unit) {
    val activity=checkNotNull(LocalActivity.current)
    val original=remember(p) { riderFields.map { field->
        p.getFloat(field.key,field.default).takeIf {it>0f}?.toString().orEmpty()
    } }
    var values by rememberSaveable {mutableStateOf(original)}
    var advanced by rememberSaveable {mutableStateOf(false)}
    var leaving by rememberSaveable {mutableStateOf(false)}
    val mass=riderDraftMass(values[0],values[1])
    val firstInvalid=values.indices.firstOrNull { !riderFields[it].accepts(values[it]) }
    val changed=values!=original
    val focus=remember {List(values.size) {FocusRequester()}}
    var attempts by remember {mutableIntStateOf(0)}
    var target by remember {mutableIntStateOf(0)}
    fun leave() { if(changed) leaving=true else close() }
    fun save() {
        if(firstInvalid!=null) {
            if(firstInvalid>=2) advanced=true
            target=firstInvalid
            attempts++
            return
        }
        val editor=p.edit()
        riderFields.forEachIndexed {i,field->editor.putFloat(field.key,values[i].toFloat())}
        editor.apply()
        close()
    }
    ActivityFullscreenLayer(activity,::leave,screenName="rider_profile",immersive=false) {
        val focusManager=LocalFocusManager.current
        LaunchedEffect(attempts) { if(attempts>0) focus[target].requestFocus() }
        @Composable fun Field(index:Int) {
            val value=values[index]
            val field=riderFields[index]
            val error=(attempts>0 || value.isNotBlank()) && !field.accepts(value)
            val last=index==(if(advanced)4 else 1)
            fun advance() {if(last)focusManager.clearFocus() else focus[index+1].requestFocus()}
            OutlinedTextField(value,{raw->
                normalizedRiderInput(raw)?.let {v->values=values.toMutableList().apply {set(index,v)}}
            },label={Text(field.label)},modifier=Modifier.fillMaxWidth().focusRequester(focus[index]).onSettingsEnter(::advance),
                suffix=if(field.unit.isEmpty())null else ({Text(field.unit)}),
                singleLine=true,shape=RoadShape.control,
                keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal,imeAction=if(last)ImeAction.Done else ImeAction.Next),
                keyboardActions=KeyboardActions(onNext={advance()},
                    onDone={focusManager.clearFocus()}),
                isError=error,supportingText=if(error) ({Text("请输入 "+field.hint)}) else null)
        }
        Box(Modifier.fillMaxSize().background(rc.bg).safeDrawingPadding().imePadding()) {
            SettingsFrame("骑手与车辆",::leave,action={
                TextButton(enabled=changed,onClick=::save) {Text("保存")}
            }) {
                Page {
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
                        horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                            Label("人车总重")
                            if(mass!=null) Text("${decimal(mass)} kg",color=rc.ink,fontSize=25.sp,fontWeight=FontWeight.Bold)
                            else Section("填写重量后计算")
                        }
                        Box(Modifier.fillMaxWidth(.36f),contentAlignment=Alignment.CenterEnd) {
                            BikeIllustration(Modifier.widthIn(max=134.dp).aspectRatio(1.5f))
                        }
                    }
                    Panel {
                        Field(0)
                        Field(1)
                    }
                    Panel {
                        Row(Modifier.fillMaxWidth().clickable(role=Role.Button) {
                            focusManager.clearFocus();advanced=!advanced
                        }.semantics {stateDescription=if(advanced)"已展开" else "已收起"}.heightIn(min=48.dp),
                            verticalAlignment=Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Section("进阶参数")
                                Label("风阻、滚阻与传动效率")
                            }
                            Text(if(advanced)"收起" else "展开",color=rc.green,fontWeight=FontWeight.SemiBold)
                        }
                        if(advanced) {
                            HorizontalDivider(color=rc.line)
                            Field(2)
                            Field(3)
                            Field(4)
                            Label("传动效率示例　0.97 = 97%")
                            TextButton(enabled=(2..4).any {values[it]!=riderFields[it].default.toString()},onClick={
                                values=values.mapIndexed {i,v->if(i<2)v else riderFields[i].default.toString()}
                            }) { Text("恢复进阶默认值") }
                        }
                    }
                }
            }
        }
        if(leaving) RoadConfirmation("放弃资料修改？","这次修改还没有保存。","放弃修改","继续编辑",
            destructive=true,onDismiss={leaving=false},onConfirm=close)
    }
}

private data class RiderField(val key:String,val default:Float,val label:String,val unit:String,
                              val range:ClosedFloatingPointRange<Double>,val hint:String) {
    fun accepts(value:String)=value.toDoubleOrNull()?.let {it in range}==true
}

private val riderFields=listOf(
    RiderField("riderMassKg",0f,"骑手体重","kg",25.0..250.0,"25–250 kg"),
    RiderField("bikeMassKg",10f,"车辆与随身装备","kg",3.0..80.0,"3–80 kg"),
    RiderField("cdaM2",.32f,"风阻面积 CdA","m²",0.1..1.0,"0.1–1.0 m²"),
    RiderField("crr",.004f,"滚阻系数 Crr","",0.001..0.03,"0.001–0.03"),
    RiderField("driveEfficiency",.97f,"传动效率","",0.8..1.0,"0.8–1.0")
)

