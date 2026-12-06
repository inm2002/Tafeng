package cn.roadmeter

internal const val rideEventVoiceKey = "rideEventVoiceEnabled"
internal const val disconnectVoiceKey = "disconnectVoiceEnabled"

// The ordering also matches the translations of fixed clips in PackFallbackWords.
internal enum class RideVoiceEvent(val phrase: String, val clip: String, val role: String? = null) {
    Start("开始骑行", "ride.started"), Pause("骑行已暂停", "ride.paused"),
    Resume("继续骑行", "ride.resumed"), Finish("骑行已结束", "ride.finished"), Lap("已记圈", "lap"),
    PowerDisconnected("功率计已断开", "power.disconnected", "power"),
    HeartDisconnected("心率设备已断开", "heart_rate.disconnected", "hr");

    val setting get() = if (role == null) rideEventVoiceKey else disconnectVoiceKey
}

/** Pending confirmations wait for navigation, but never describe a state the rider already left. */
internal class RideEventQueue {
    private data class Pending(val event: RideVoiceEvent, val time: Long, val address: String?)
    private val pending = mutableListOf<Pending>()
    private val lastDisconnect = mutableMapOf<Pair<String, String>, Long>()

    fun clear() { pending.clear(); lastDisconnect.clear() }

    fun hasPendingStart(now:Long) = pending.any { it.event==RideVoiceEvent.Start && now-it.time in 0..12_000 }

    fun offer(event: RideVoiceEvent, now: Long, address: String? = null, enabled: Boolean = true) {
        if (event == RideVoiceEvent.Start) clear()
        if (event == RideVoiceEvent.Pause || event == RideVoiceEvent.Resume) {
            pending.removeAll { it.event == RideVoiceEvent.Start || it.event == RideVoiceEvent.Pause || it.event == RideVoiceEvent.Resume }
        }
        pending.removeAll { it.event == event }
        if (enabled) pending.add(Pending(event, now, address))
    }

    fun next(now: Long, enabled: (RideVoiceEvent) -> Boolean, disconnected: (String, String) -> Boolean): RideVoiceEvent? {
        while (pending.isNotEmpty()) {
            val item = pending.removeAt(0)
            if (now - item.time !in 0..12_000 || !enabled(item.event)) continue
            val role = item.event.role
            if (role != null) {
                val address = item.address ?: continue
                val key = role to address
                if (!disconnected(role, address) || lastDisconnect[key]?.let { now - it < 30_000 } == true) continue
                lastDisconnect[key] = now
            }
            return item.event
        }
        return null
    }
}
