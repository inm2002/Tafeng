package cn.roadmeter

import android.os.PowerManager
import java.util.Locale

/** Branding selects help text only. It cannot tell us which restrictions are active. */
internal enum class RideBackgroundGuide(val steps: String, val searchSettings: Boolean) {
    Xiaomi("在踏风的应用信息中，将「省电策略」设为「无限制」。", false),
    HuaweiHonor("在设置中搜索「应用启动管理」，关闭踏风的自动管理，勾选「允许后台活动」。", true),
    Oppo("在设置中搜索「应用耗电管理」，为踏风开启「允许完全后台行为」。", true),
    Vivo("在设置中搜索「后台耗电管理」或「后台高耗电」，允许踏风后台高耗电。", true),
    General("在踏风的应用信息中，检查「电池」是否允许后台运行。", false)
}

internal fun rideBackgroundGuide(brand: String?, manufacturer: String?): RideBackgroundGuide {
    fun guide(name: String?) = when (name?.trim()?.lowercase(Locale.ROOT)) {
        "xiaomi", "redmi", "poco" -> RideBackgroundGuide.Xiaomi
        "huawei", "honor" -> RideBackgroundGuide.HuaweiHonor
        "oppo", "oneplus", "realme" -> RideBackgroundGuide.Oppo
        "vivo", "iqoo" -> RideBackgroundGuide.Vivo
        else -> null
    }
    return guide(brand) ?: guide(manufacturer) ?: RideBackgroundGuide.General
}

internal enum class RideNotificationIssue { AppBlocked, ChannelBlocked }

// A ride channel may not exist until the first ride. Only flag explicit blocks.
internal fun rideNotificationIssue(appEnabled: Boolean?, channelEnabled: Boolean?) = when {
    appEnabled == false -> RideNotificationIssue.AppBlocked
    channelEnabled == false -> RideNotificationIssue.ChannelBlocked
    else -> null
}

internal fun ridePowerSaveMessage(powerSave: Boolean?, locationMode: Int?): String? {
    if (powerSave != true) return null
    return when (locationMode) {
        PowerManager.LOCATION_MODE_GPS_DISABLED_WHEN_SCREEN_OFF,
        PowerManager.LOCATION_MODE_ALL_DISABLED_WHEN_SCREEN_OFF -> "省电模式会在熄屏后暂停 GPS 定位。"
        PowerManager.LOCATION_MODE_THROTTLE_REQUESTS_WHEN_SCREEN_OFF -> "省电模式会在熄屏后降低定位频率。"
        else -> "省电模式已开启。"
    }
}
