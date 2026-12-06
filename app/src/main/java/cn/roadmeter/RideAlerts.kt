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

/** A playback attempt belongs to one condition on one ride. Only a completed sentence acknowledges it. */
internal class RideSensorAlerts {
    internal data class Condition(val alert: RideAlert, val address: String, val range: IntRange)
    internal class Attempt(val condition: Condition)

    private var owner: Long? = null
    private var cadenceDevice: String? = null
    private var cadence = CadenceAlerts()
    private var battery = BatteryAlerts()
    private var eligible = emptyList<Condition>()
    private var playing: Attempt? = null
    private val retryAfter = mutableMapOf<Condition, Long>()

    /** Returns true when the speech in progress has lost its device, settings or ride. */
    fun update(rideId: Long?, recording: Boolean, power: String?, powerPercent: Int?,
               heart: String?, heartPercent: Int?, limit: Int, rpm: Int?, crankMs: Long?, target: IntRange?): Boolean {
        val previous = playing
        if (owner != rideId) {
            owner = rideId
            battery = BatteryAlerts()
            cadence = CadenceAlerts()
            retryAfter.clear()
            playing = null
        }
        if (cadenceDevice != power) {
            cadenceDevice = power
            cadence = CadenceAlerts()
        }
        val active = recording && rideId != null
        val cadenceAlert = cadence.update(rpm, crankMs, target.takeIf { active && power != null })
        eligible = buildList {
            val threshold = limit..limit
            if (battery.pending(power, powerPercent, limit) && active && power != null)
                add(Condition(RideAlert.PowerBattery, power, threshold))
            if (battery.pending(heart, heartPercent, limit) && active && heart != null)
                add(Condition(RideAlert.HeartBattery, heart, threshold))
            if (cadenceAlert != null && power != null && target != null)
                add(Condition(cadenceAlert, power, target))
        }
        retryAfter.keys.retainAll(eligible)
        if (playing?.condition !in eligible) playing = null
        return previous != null && playing == null
    }

    fun next(now: Long): Attempt? {
        if (playing != null) return null
        val condition = eligible.firstOrNull { now >= (retryAfter[it] ?: 0L) } ?: return null
        return Attempt(condition).also { playing = it }
    }

    fun playback(attempt: Attempt, state: VoicePlayback, now: Long) {
        if (playing !== attempt) return
        val condition = attempt.condition
        when (state) {
            VoicePlayback.Finished -> {
                when (condition.alert) {
                    RideAlert.PowerBattery, RideAlert.HeartBattery -> battery.delivered(condition.address)
                    RideAlert.CadenceLow, RideAlert.CadenceHigh -> cadence.delivered()
                }
                eligible = eligible - condition
                retryAfter.remove(condition)
            }
            VoicePlayback.Stopped -> retryAfter[condition] = now + 2_500L
            VoicePlayback.Failed -> retryAfter[condition] = now + 60_000L
            else -> return
        }
        playing = null
    }
}
