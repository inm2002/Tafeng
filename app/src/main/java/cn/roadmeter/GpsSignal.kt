package cn.roadmeter

import kotlin.math.roundToInt

internal enum class GpsAccess { READY, NO_PERMISSION, NO_PROVIDER, DISABLED, UNAVAILABLE }

/** A receiver can be enabled without having a usable fix. Only Fix authorizes guidance. */
sealed class GpsSignal private constructor(
    val label: String,
    val compactLabel: String = "寻星",
    internal val access: GpsAccess = GpsAccess.READY,
    val needsAttention: Boolean = false
) {
    object Waiting : GpsSignal("等待定位", access = GpsAccess.UNAVAILABLE)
    object Searching : GpsSignal("正在搜索卫星")
    object PermissionRequired : GpsSignal("需要精确位置权限", "权限", GpsAccess.NO_PERMISSION, true)
    object PermissionRevoked : GpsSignal("定位权限已撤销", "权限", GpsAccess.NO_PERMISSION, true)
    object Disabled : GpsSignal("手机定位已关闭", "未开", GpsAccess.DISABLED, true)
    object Unsupported : GpsSignal("手机不支持卫星定位", access = GpsAccess.NO_PROVIDER, needsAttention = true)
    object Unavailable : GpsSignal("卫星定位不可用", access = GpsAccess.UNAVAILABLE, needsAttention = true)
    object Interrupted : GpsSignal("定位信号中断", "失联", needsAttention = true)
    object Inaccurate : GpsSignal("定位精度不足")
    object Outlier : GpsSignal("过滤定位跳点")

    data class Fix internal constructor(val accuracyM: Int?) : GpsSignal(
        accuracyM?.let { "卫星定位 ±$it m" } ?: "定位已就绪",
        accuracyM?.let { "±${it}m" } ?: "就绪"
    ) {
        val mapLabel get() = accuracyM?.let { "±$it m" } ?: "就绪"
    }
}

internal val Live.navigationFixReady get() = gps is GpsSignal.Fix

internal fun gnssAccuracyMeters(value: Float?) =
    value?.takeIf { it.isFinite() && it > 0f }?.roundToInt()?.coerceAtLeast(1)

internal fun gnssFixSignal(accuracyM: Float?) = GpsSignal.Fix(gnssAccuracyMeters(accuracyM))

internal fun gnssSubscriptionStatus(enabled: Boolean, previous: GpsSignal?) = when {
    !enabled -> GpsSignal.Disabled
    previous?.access == GpsAccess.READY -> previous
    else -> GpsSignal.Searching
}

/** A fix may precede (or replace) the platform's provider-enabled callback. Recheck only
 * a disabled subscription. A late enabled callback must not downgrade an accepted fix. */
internal inline fun GpsSignal.recheckReceiver(
    hasPermission: () -> Boolean,
    providerEnabled: () -> Boolean
): GpsSignal {
    if (this !== GpsSignal.Disabled) return this
    return try {
        when {
            !hasPermission() -> GpsSignal.PermissionRevoked
            providerEnabled() -> GpsSignal.Searching
            else -> this
        }
    } catch (_: SecurityException) {
        GpsSignal.PermissionRevoked
    } catch (_: RuntimeException) {
        // A transient service failure can be retried on the next fresh fix.
        this
    }
}
