package cn.roadmeter

/** Select real GNSS measurement timestamps for the recording path. The display can use every fix.
 * [timeMs] is elapsed realtime after the caller's freshness and segment-start checks. */
internal class RecordFixClock {
    private var lastSeenMs = -1L
    private var anchorMs = -1L
    private var selectedMs = -1L
    private var selectedSlot = -1L

    fun take(timeMs: Long): Boolean {
        if (timeMs <= lastSeenMs) return false
        val inputInterval = timeMs - lastSeenMs
        lastSeenMs = timeMs
        // A native ~1 Hz fix or the first fix after silence already has the desired spacing.
        if (selectedMs < 0 || inputInterval >= 900L) {
            anchorMs = timeMs
            selectedMs = timeMs
            selectedSlot = 0
            return true
        }

        // Anchor fast inputs to measurement-time slots. A near-second input can arrive earlier,
        // especially just after a late one. Bursts must not count twice across a slot boundary.
        val elapsed = timeMs - anchorMs
        val earliest = if (inputInterval >= 800L) 800L else 900L
        val slot = elapsed / 1000L + if (elapsed % 1000L >= earliest) 1L else 0L
        if (slot <= selectedSlot || timeMs - selectedMs < 800L) return false
        selectedMs = timeMs
        selectedSlot = slot
        return true
    }

    /** The new recording segment takes its first fresh fix immediately. Elapsed time never rewinds. */
    fun reset() {
        anchorMs = -1L
        selectedMs = -1L
        selectedSlot = -1L
    }
}
