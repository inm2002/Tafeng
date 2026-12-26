package cn.roadmeter

internal val dashboardMetricNames = linkedMapOf(
    "hr" to "心率", "cadence" to "踏频", "grade" to "当前坡度",
    "distance" to "骑行距离", "ascent" to "累计爬升", "altitude" to "海拔",
    "speedAvg" to "平均速度", "speedMax" to "最高速度",
    "power" to "瞬时功率", "powerAvg" to "平均功率", "powerMax" to "最高功率",
    "lapTime" to "本圈计时", "lapDistance" to "本圈距离",
    "pressure" to "手机气压", "temperature" to "当地气温", "wind" to "当地风速",
    "headwind" to TrainingMetric.HEADWIND.label, "resistance" to TrainingMetric.RESISTANCE_POWER.label, "estimate3" to threeSecondPowerEstimateLabel, "estimate30" to thirtySecondPowerEstimateLabel
)
/** The position is also the existing dashboard.start.page preference. */
internal enum class DashboardPage(val title: String) {
    Overview("总览"), Training("训练"), Climb("爬坡"), Map("地图");

    fun readoutCount(overviewCount: Int) = if (this == Overview) overviewCount else 6
}
internal val dashboardPageNames = DashboardPage.entries.map { it.title }
internal val defaultDashboardFields = listOf("hr", "cadence", "grade", "distance", "ascent", "altitude")

/** Layout depends on the selected devices, never on a single missing packet. */
internal data class DashboardEquipment(val powerMeter:Boolean, val heartRate:Boolean, val canEstimate:Boolean) {
    val lapTraining get() = !powerMeter && !canEstimate
    val hasMapSensors get() = !lapTraining || heartRate
}

/** The displayed clock rounds at ride boundaries. Use the exact active interval for the average. */
internal val Live.lapAverageKmh:Double?
    get() {
        val active=lapMovingMs ?: (lapMovingSec * 1000L)
        // The first fix after a lap press may span both laps. Wait for several seconds of movement.
        return if (active>=5000L && lapDistanceM>0 && lapDistanceM.isFinite())
            rideAverageSpeed(lapDistanceM, active, null) else null
    }

/** Choose once when opening the ride. A lost signal must never rearrange the rider's fields. */
internal fun recommendedDashboardFields(powerMeter:Boolean,heartRate:Boolean):List<String> = listOf(
    if(heartRate) "hr" else "ascent", if(powerMeter) "cadence" else "speedMax",
    "grade","distance",if(heartRate) "ascent" else "lapDistance","altitude"
)

internal enum class OverviewSecondary(val label:String) {
    Auto("自动"), Average("平均速度"), Power("功率");

    /** Preview and a ride with neither reading start on the configured instrument. */
    fun showsAverage(equipment: DashboardEquipment, live: Live? = null): Boolean = when (this) {
        Average -> true
        Power -> false
        Auto -> when {
            live?.displayPower3s != null -> false // Includes zero watts and valid estimates.
            live?.rideAvgSpeedKmh != null -> true
            else -> equipment.lapTraining
        }
    }
}

internal fun dashboardOverviewCount(storedCount: Int, hasSavedFields: Boolean): Int = when (storedCount) {
    4, 6 -> storedCount
    else -> if (hasSavedFields) 6 else 4
}

/** Keep existing preferences usable after a field is renamed or removed. */
internal fun normalizedDashboardFields(csv: String?): List<String> {
    val known = csv.orEmpty().split(',').map(String::trim).filter { it in dashboardMetricNames }
    return (known + defaultDashboardFields).distinct().take(defaultDashboardFields.size)
}

internal fun replaceDashboardField(fields: List<String>, position: Int, chosen: String): List<String> {
    if (position !in fields.indices || chosen !in dashboardMetricNames) return fields
    val next = fields.toMutableList()
    val previous = fields.indexOf(chosen)
    if (previous >= 0) next[previous] = fields[position]
    next[position] = chosen
    return next
}
