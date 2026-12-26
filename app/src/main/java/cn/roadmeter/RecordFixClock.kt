package cn.roadmeter

internal val TrackFix<*>.reliableMotionForTiming:Boolean
    get() = speedMps != null && speedMps > 1.0 && speedMps <= 40.0 &&
        speedErrorMps != null && speedErrorMps in 0.0..1.0

/** Select real GNSS measurement timestamps for the recording path. The display can use every fix.
 * [timeMs] is elapsed realtime after the caller's freshness and segment-start checks. */
internal class RecordFixClock {
    private var lastSeenMs = -1L
    private var anchorMs = -1L
    private var selectedMs = -1L
    private var selectedSlot = -1L
    private var selectedMoving = false

    fun take(timeMs: Long) = take(timeMs, false)

    fun take(timeMs: Long, reliableMoving: Boolean): Boolean {
        if (timeMs <= lastSeenMs) return false
        val inputInterval = timeMs - lastSeenMs
        lastSeenMs = timeMs
        // A native ~1 Hz fix or the first fix after silence already has the desired spacing.
        if (selectedMs < 0 || inputInterval >= 900L) {
            anchor(timeMs, reliableMoving)
            return true
        }

        // Anchor fast inputs to measurement-time slots. A near-second input can arrive earlier,
        // especially just after a late one. Bursts must not count twice across a slot boundary.
        val elapsed = timeMs - anchorMs
        val earliest = if (inputInterval >= 800L) 800L else 900L
        val slot = elapsed / 1000L + if (elapsed % 1000L >= earliest) 1L else 0L
        if (slot <= selectedSlot) return false
        // Some receivers mix 500, 700 and 1000 ms intervals. A late fix followed by
        // a real fix in the next slot can be less than 800 ms apart. Only relax
        // spacing for consecutive, reliably moving observations, never a burst.
        val sinceSelected = timeMs - selectedMs
        val movingPair = selectedMoving && reliableMoving && inputInterval == sinceSelected
        if (sinceSelected < 800L && !(movingPair && sinceSelected >= 650L)) return false
        selectedMs = timeMs
        selectedSlot = slot
        selectedMoving = reliableMoving
        return true
    }

    private fun anchor(timeMs: Long, moving: Boolean) {
        anchorMs = timeMs
        selectedMs = timeMs
        selectedSlot = 0
        selectedMoving = moving
    }

    fun canDefer(timeMs: Long, acceptedMs: Long) =
        selectedMoving && selectedMs == acceptedMs && timeMs == lastSeenMs && timeMs - selectedMs >= 450L

    fun acceptedDeferred(timeMs: Long) {
        check(timeMs == lastSeenMs)
        anchor(timeMs, true)
    }

    /** The new recording segment takes its first fresh fix immediately. Elapsed time never rewinds. */
    fun reset() {
        anchorMs = -1L
        selectedMs = -1L
        selectedSlot = -1L
        selectedMoving = false
    }
}

/** The receiver and the ride timer do not share a phase. Prefer immediate navigation fixes.
 * When an entire recording window would otherwise be skipped, try its latest reliable
 * moving observation once. Never reuse it in a later window or feed display-derived data. */
internal class RecordFixWindow<T> {
    val clock = RecordFixClock()
    private var selected = false
    private var pending: T? = null
    private var pendingMs = 0L

    inline fun select(timeMs: Long, moving: Boolean, acceptedMs: Long, recording: Boolean,
                      snapshot: () -> T): Boolean {
        pending = null
        if (clock.take(timeMs, moving)) {
            selected = true
            return true
        }
        if (recording && !selected && moving && clock.canDefer(timeMs, acceptedMs)) {
            pending = snapshot()
            pendingMs = timeMs
        }
        return false
    }

    fun finish(nowMs: Long): T? {
        selected = false
        val candidate = pending
        pending = null
        return candidate?.takeIf { nowMs - pendingMs in 0L..1_500L }
    }

    fun reset() {
        pending = null
        selected = false
        clock.reset()
    }
}
