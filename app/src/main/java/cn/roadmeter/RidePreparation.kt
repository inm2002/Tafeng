package cn.roadmeter

import kotlin.math.roundToInt

/** Readiness is advice, not a prerequisite for recording. Zero power is a valid fresh sample. */
internal data class RideReadiness(val gpsReady:Boolean,val powerReady:Boolean?,val heartReady:Boolean?) {
    val ready get()=gpsReady && powerReady!=false && heartReady!=false
    val pendingSensors get()=powerReady==false || heartReady==false
    val reportingSensors get()=when {
        powerReady==true && heartReady==true -> "功率和心率"
        powerReady==true -> "功率"
        heartReady==true -> "心率"
        else -> null
    }
}

private fun GnssDetail.readyFix()=fix?.takeIf {
    access==GpsAccess.READY && freshFix && it.rejection==null && !it.mock &&
        it.accuracy?.let { accuracy -> accuracy.isFinite() && accuracy in 0f..25f }==true
}

internal fun rideReadiness(gps:GnssDetail,powerSelected:Boolean,heartSelected:Boolean,power:Int?,heart:Int?):RideReadiness {
    return RideReadiness(gps.readyFix()!=null,if(powerSelected)power!=null else null,if(heartSelected)heart!=null && heart>0 else null)
}

/** Riders can join mid-course. This is a straight-line reference, never a navigation instruction. */
internal fun courseStartDistance(gps:GnssDetail,start:RoutePoint):Double? {
    val fix=gps.readyFix() ?: return null
    return (1000*weatherDistanceKm(fix.lat,fix.lon,start.lat,start.lon)).takeIf { it.isFinite() }
}
internal fun courseStartHint(gps:GnssDetail,start:RoutePoint):String? {
    val meters=courseStartDistance(gps,start) ?: return null
    if(meters<=50.0)return "已在起点附近"
    val rounded=(meters/10).roundToInt()*10.0
    val distance=if(rounded>=100_000)"${(rounded/1000).roundToInt()} km" else courseDistanceLabel(rounded)
    return "直线距起点约 $distance"
}

internal enum class RidePauseAction(val label:String) {
    Pause("暂停"), KeepPaused("保持暂停"), Resume("继续");

    companion object {
        fun forState(state:String)=when(state) {
            "autoPaused" -> KeepPaused
            "paused","recovery" -> Resume
            else -> Pause
        }
    }
}

internal enum class StartAction { RECORD, PERMISSION, LOCATION_SETTINGS, DEVICES }
internal data class RideStart(val action:StartAction, val label:String, val hint:String?)

/** The foreground service decides whether we can start. Permissions are not sensor readings. */
internal fun rideStart(canRecord:Boolean,access:GpsAccess,readiness:RideReadiness,
    hasCourse:Boolean=false,hasTarget:Boolean=false,firstLocationRequest:Boolean=false):RideStart {
    // Older Android versions allow a connected-device service even without a paired sensor.
    val requestLocation = firstLocationRequest && access==GpsAccess.NO_PERMISSION && readiness.reportingSensors==null
    if(!canRecord || requestLocation)return when(access) {
        GpsAccess.NO_PERMISSION ->
            RideStart(StartAction.PERMISSION,"允许精确位置",null)
        GpsAccess.NO_PROVIDER ->
            RideStart(StartAction.DEVICES,"连接骑行设备","这台设备没有卫星定位，可使用蓝牙传感器记录")
        else ->
            RideStart(StartAction.LOCATION_SETTINGS,"打开定位设置","开启手机定位，或连接蓝牙设备进行室内骑行")
    }
    val enabled=access==GpsAccess.READY
    val sensors=readiness.reportingSensors
    if(enabled && readiness.gpsReady) {
        val hint = when {
            !readiness.pendingSensors -> null
            sensors != null -> "将记录路线、速度、距离、$sensors"
            else -> "将记录路线、速度和距离，设备连接后补充读数"
        }
        return RideStart(StartAction.RECORD,"开始骑行",hint)
    }
    // A selected course must not hide the actual sensor readings or promise a fix when GPS is off.
    val action=when {
        sensors!=null -> "使用传感器开始"
        enabled -> "先开始计时"
        else -> "仅计时"
    }
    val now=if(sensors==null)"先计时" else "先记录$sensors"
    val locationTask=when {
        hasCourse && hasTarget -> "导航和赛段计时"
        hasTarget -> "赛段计时"
        hasCourse -> "导航"
        else -> null
    }
    val hint=when {
        locationTask!=null && enabled -> "$now，定位后可用$locationTask"
        locationTask!=null -> "$now，当前无法使用$locationTask"
        enabled -> "$now，定位后自动记录路线和速度"
        sensors!=null -> "记录时间和$sensors，当前无法记录路线"
        else -> "当前没有定位或设备读数，暂时只记录时间"
    }
    return RideStart(StartAction.RECORD,action,hint)
}

internal fun preparationGpsTitle(gps:GnssDetail,ready:Boolean)=when(gps.access) {
    GpsAccess.NO_PERMISSION->"需要精确位置权限"
    GpsAccess.DISABLED->"手机定位已关闭"
    GpsAccess.NO_PROVIDER->"这台设备没有卫星接收器"
    GpsAccess.UNAVAILABLE->"定位暂不可用"
    GpsAccess.READY->when {
        ready->"定位已就绪"
        !gps.freshFix->"正在寻找卫星"
        gps.fix?.mock==true->"当前为模拟定位"
        gps.fix?.rejection!=null->"正在确认定位质量"
        else->"正在提高定位精度"
    }
}
