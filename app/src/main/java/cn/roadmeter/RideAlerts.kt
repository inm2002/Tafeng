package cn.roadmeter

internal enum class RideAlert(val phrase: String, val event: String) {
    CadenceLow("踏频偏低", "cadence.low"),
    CadenceHigh("踏频偏高", "cadence.high"),
    PowerBattery("功率计电量低", "power.battery_low"),
    HeartBattery("心率设备电量低", "heart_rate.battery_low")
}

internal class CadenceAlerts {
    private var range: IntRange? = null
    private var zone: Int? = null
    private var since = 0L
    private var lastPacket: Long? = null
    private var announced: Int? = null

    fun update(rpm: Int?, packetMs: Long?, target: IntRange?): RideAlert? {
        if (target != range || target == null) {
            range = target
            zone = null
            announced = null
            lastPacket = null
        }
        if (target == null || rpm == null || rpm == 0 || packetMs == null) {
            zone = null
            return null
        }
        val current = when {
            rpm < target.first -> -1
            rpm > target.last -> 1
            else -> 0
        }
        val gap = lastPacket?.let { packetMs - it } ?: Long.MAX_VALUE
        if (current != zone || gap !in 0..3_000) {
            since = packetMs
            zone = current
        }
        lastPacket = packetMs
        val duration = packetMs - since
        if (current == 0 && duration >= 3_000) announced = null
        if (current == 0 || duration < 5_000 || announced == current) return null
        return if (current < 0) RideAlert.CadenceLow else RideAlert.CadenceHigh
    }

    fun delivered() { announced = zone }
}

internal class BatteryAlerts {
    private val announced = mutableSetOf<String>()
    private var limit = 0

    fun pending(address: String?, percent: Int?, threshold: Int): Boolean {
        if (limit != threshold) { announced.clear(); limit = threshold }
        if (address == null || percent == null || threshold == 0) return false
        if (percent >= (threshold + 5).coerceAtMost(100)) announced.remove(address)
        return percent <= threshold && address !in announced
    }

    fun delivered(address: String) { announced.add(address) }
}
