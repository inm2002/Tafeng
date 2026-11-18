package cn.roadmeter

/** Readiness is advice, not a prerequisite for recording. Zero power is a valid fresh sample. */
internal data class RideReadiness(val gpsReady:Boolean,val powerReady:Boolean?,val heartReady:Boolean?) {
    val ready get()=gpsReady && powerReady!=false && heartReady!=false
    val pendingSensors get()=powerReady==false || heartReady==false
}

internal fun rideReadiness(gps:GnssDetail,powerSelected:Boolean,heartSelected:Boolean,power:Int?,heart:Int?):RideReadiness {
    val fix=gps.fix
    val ready=gps.access==GpsAccess.READY && gps.freshFix && fix!=null && fix.rejection==null && !fix.mock &&
        fix.accuracy?.let {it.isFinite() && it in 0f..25f}==true
    return RideReadiness(ready,if(powerSelected)power!=null else null,if(heartSelected)heart!=null && heart>0 else null)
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

internal fun preparationStartLabel(canRecord:Boolean,readiness:RideReadiness):String=when {
    !canRecord -> "允许精确位置"
    readiness.gpsReady -> "开始骑行"
    readiness.powerReady==true || readiness.heartReady==true -> "使用传感器开始"
    else -> "先开始计时"
}

internal fun preparationGpsTitle(gps:GnssDetail,ready:Boolean)=when(gps.access) {
    GpsAccess.NO_PERMISSION->"需要精确位置权限"
    GpsAccess.DISABLED->"手机定位已关闭"
    GpsAccess.NO_PROVIDER->"这台设备没有卫星接收器"
    GpsAccess.UNAVAILABLE->"定位暂不可用"
    GpsAccess.READY->when {
        ready->"定位已就绪"
        gps.fix?.mock==true->"当前为模拟定位"
        !gps.freshFix->"正在寻找卫星"
        gps.fix?.rejection!=null->"正在确认定位质量"
        else->"正在提高定位精度"
    }
}
