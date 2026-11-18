package cn.roadmeter.sensorsim

import java.util.ArrayDeque

/** Android requires waiting for a send callback before submitting the next notification. */
internal class NotifyQueue<P : Any, D>(private val peer: (P) -> D) {
    private val pending = ArrayDeque<P>()
    var inFlight: P? = null
        private set
    val idle get() = pending.isEmpty() && inFlight == null
    fun add(packet: P) { pending.add(packet) }
    fun next(): P? {
        if (inFlight != null) return null
        return pending.poll()?.also { inFlight = it }
    }
    fun complete(device: D): P? {
        val p = inFlight ?: return null
        if (peer(p) != device) return null
        inFlight = null
        return p
    }
    fun discardQueued(matches: (P) -> Boolean) { pending.removeAll(matches) }
    fun discardPeer(device: D): Boolean {
        pending.removeAll { peer(it) == device }
        return complete(device) != null
    }
    fun clear() {
        inFlight = null
        pending.clear()
    }
}
