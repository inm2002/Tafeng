package cn.roadmeter

import android.content.SharedPreferences
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*

@Composable internal fun SettingsIndex(prefs:SharedPreferences, profile:()->Unit, maps:()->Unit,
    courses:(()->Unit)?, weather:()->Unit, diagnostics:()->Unit, battery:()->Unit, open:(SettingsArea)->Unit) {
    var section by rememberSaveable { mutableIntStateOf(0) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var editFtp by rememberSaveable { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    DisposableEffect(prefs) {
        val listener=SharedPreferences.OnSharedPreferenceChangeListener {_,_-> revision++ }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose {prefs.unregisterOnSharedPreferenceChangeListener(listener)}
    }
    val config=LocalConfiguration.current
    val wide = config.screenWidthDp / LocalDensity.current.fontScale > 650 && config.screenWidthDp>config.screenHeightDp
    val rider = remember(revision){riderProfile(prefs)}
    val count = remember(revision){overviewFields(prefs).size}
    val auto = remember(revision){prefs.getBoolean("autoPause",false)}
    val ftp = remember(revision){prefs.getInt("ftp",0)}
    val voice = remember(revision){voiceDistanceLabel(readVoiceDistanceMeters(prefs))}
    val settings:@Composable ()->Unit = {
        Column {
            BoxWithConstraints(Modifier.fillMaxWidth().selectableGroup()) {
                val tabWidth=maxWidth/3
                val offset by animateDpAsState(tabWidth*section,label="设置分类")
                HorizontalDivider(Modifier.align(Alignment.BottomCenter),color=fieldRule)
                Row {
                    listOf("骑行","地图","应用").forEachIndexed {index,title->
                        Box(Modifier.weight(1f).heightIn(min=48.dp)
                            .selectable(selected=section==index,role=Role.Tab,onClick={section=index}),
                            contentAlignment=Alignment.Center) {
                            Text(title,color=if(section==index)fieldInk else fieldMuted,fontSize=15.sp,
                                fontWeight=if(section==index)FontWeight.Bold else FontWeight.Normal)
                        }
                    }
                }
                Box(Modifier.align(Alignment.BottomStart).offset(x=offset).width(tabWidth),contentAlignment=Alignment.Center) {
                    Spacer(Modifier.width(25.dp).height(3.dp).background(fieldOrange,RoundedCornerShape(2.dp)))
                }
            }
            when(section) {
                0 -> {
                    FieldSetting("码表布局",if(count==4)"大字四格" else "紧凑六格",RoadIcon.Layers){editing=true}
                    FieldSetting("语音播报",voice,RoadIcon.Speaker){open(SettingsArea.Voice)}
                    Row(Modifier.fillMaxWidth().toggleable(value=auto,role=Role.Switch,onValueChange={prefs.edit().putBoolean("autoPause",it).apply()})
                        .heightIn(min=52.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                        RoadSymbol(RoadIcon.Pause,fieldMuted,Modifier.size(19.dp))
                        Text("自动暂停",Modifier.weight(1f),color=fieldInk,fontSize=16.sp)
                        Switch(auto,onCheckedChange=null,colors=SwitchDefaults.colors(checkedTrackColor=fieldInk,checkedThumbColor=fieldPaper))
                    }
                    HorizontalDivider(color=fieldRule)
                    FieldSetting("功率阈值 FTP",if(ftp>0)"$ftp W" else "未设置",RoadIcon.Power){editFtp=true}
                    FieldSetting("骑行与显示","主题、常亮与免打扰",RoadIcon.Sun){open(SettingsArea.Ride)}
                }
                1 -> {
                    if(courses!=null)FieldSetting("我的路书","GPX",RoadIcon.Route,courses)
                    FieldSetting("离线地图","管理地图包",RoadIcon.Layers,maps)
                    FieldSetting("骑行天气","查看预报",RoadIcon.Cloud,weather)
                    FieldSetting("地图与环境","卫星和数据源",RoadIcon.Location){open(SettingsArea.Map)}
                }
                else -> {
                    FieldSetting("手机与帮助","权限与示例",RoadIcon.Info){open(SettingsArea.Support)}
                    FieldSetting("电量分析","",RoadIcon.Battery,battery)
                    FieldSetting("问题反馈","导出诊断",RoadIcon.Share,diagnostics)
                    FieldSetting("关于踏风","版本与许可",RoadIcon.Info){open(SettingsArea.About)}
                }
            }
        }
    }
    Column(Modifier.fillMaxSize().background(fieldPaper).verticalScroll(rememberScrollState())
        .padding(horizontal=20.dp,vertical=14.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Text("设置",fontSize=29.sp,color=fieldInk,fontWeight=FontWeight.Bold)
        if(wide) Row(horizontalArrangement=Arrangement.spacedBy(24.dp)) {
            Box(Modifier.weight(.9f)){RiderCover(rider,profile)};Box(Modifier.weight(1.1f)){settings()}
        } else {RiderCover(rider,profile);settings()}
    }
    if(editing) DashboardLayoutEditor(prefs,onSaved={editing=false},close={editing=false})
    if(editFtp) FtpEditor(prefs){editFtp=false}
}

@Composable private fun RiderCover(rider:RiderPhysicsProfile?,edit:()->Unit) {
    val ink=Color(0xFF2E342C)
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp)).background(Color(0xFFE4DCCD))
        .clickable(role=Role.Button,onClickLabel="编辑骑手与车辆",onClick=edit)) {
        Image(painterResource(R.drawable.bike_profile),null,Modifier.matchParentSize(),contentScale=ContentScale.Fit,alignment=Alignment.CenterEnd)
        Column(Modifier.padding(14.dp).heightIn(min=108.dp).fillMaxWidth(.43f),verticalArrangement=Arrangement.Center) {
            Text("骑手与车辆",color=ink,fontSize=19.sp,fontWeight=FontWeight.Bold)
            Spacer(Modifier.height(4.dp))
            Text(rider?.let{"${decimal(it.riderMassKg)} kg · 骑手"} ?: "体重与装备",color=ink,fontSize=12.sp)
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text("编辑资料",fontWeight=FontWeight.Medium,fontSize=13.sp,color=ink)
                RoadSymbol(RoadIcon.ChevronRight,ink,Modifier.size(14.dp))
            }
        }
    }
}

@Composable private fun FieldSetting(label:String,value:String,icon:RoadIcon,open:()->Unit) {
    Row(Modifier.fillMaxWidth().clickable(role=Role.Button,onClick=open).heightIn(min=52.dp).padding(vertical=7.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        RoadSymbol(icon,fieldMuted,Modifier.size(19.dp))
        Text(label,Modifier.weight(1f),color=fieldInk,fontSize=16.sp)
        Text(value,color=fieldMuted,fontSize=13.sp)
        RoadSymbol(RoadIcon.ChevronRight,fieldMuted,Modifier.size(14.dp))
    }
    HorizontalDivider(color=fieldRule)
}
