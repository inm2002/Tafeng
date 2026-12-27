package cn.roadmeter

/** The interval bounded by the last and next real fixes, not a count of timer samples. */
internal data class RecordedGap(val fromSec: Long, val toSec: Long) {
    val durationSec get() = toSec - fromSec
}

/**
 * The map deliberately splits after 5 s. Only call out sustained missing positions here.
 * Estimate normal cadence from the whole file so regularly spaced sparse tracks stay quiet.
 * A pause may start or end inside a long loss of location. Check both active portions separately.
 */
internal fun recordedGaps(samples: List<Sample>, pauses: List<ReplayPause>): List<RecordedGap> {
    val intervals = IntArray(61)
    var count = 0
    var last: Sample? = null
    for (fix in samples) {
        if (!fix.hasRoutePosition()) continue
        val before = last
        last = fix
        if (before == null || fix.segment != before.segment) continue
        val delta = fix.timeMs - before.timeMs
        if (delta > 0) {
            intervals[(delta / 1000L).coerceAtMost(60L).toInt()]++
            count++
        }
    }
    var threshold = 15L
    if (count >= 2) {
        var remaining = (count + 1) / 2
        for (i in intervals.indices) {
            remaining -= intervals[i]
            if (remaining <= 0) {
                threshold = maxOf(threshold, 3L * i)
                break
            }
        }
    }
    val gaps = ArrayList<RecordedGap>()
    var pauseIndex = 0
    last = null
    for (fix in samples) {
        if (!fix.hasRoutePosition()) continue
        val before = last
        last = fix
        if (before == null || fix.timeMs - before.timeMs < threshold * 1000L) continue
        var from = before.timeMs
        fun addUntil(until: Long) {
            if (until - from < threshold * 1000L) return
            val start = before.elapsedSec + (from - before.timeMs) / 1000L
            val end = fix.elapsedSec - (fix.timeMs - until) / 1000L
            if (end - start >= threshold) gaps.add(RecordedGap(start, end))
        }
        while (pauseIndex < pauses.size) {
            val p = pauses[pauseIndex]
            if (p.startMs >= fix.timeMs) break
            val resume = p.resumeMs ?: Long.MAX_VALUE
            if (p.reason != "interrupted" && resume > from) {
                addUntil(p.startMs)
                from = minOf(resume, fix.timeMs)
            }
            if (resume > fix.timeMs) break
            pauseIndex++
        }
        addUntil(fix.timeMs)
    }
    return gaps
}
