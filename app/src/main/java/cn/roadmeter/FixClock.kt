package cn.roadmeter

/** Return the fix time in Android elapsed-realtime nanos, or null for a stale/untrusted fix. */
internal fun fixElapsedNanos(raw: Long, fixWallMs: Long, nowNanos: Long, nowWallMs: Long): Long? {
    if (raw <= 0 || nowNanos <= 0) return null
    if (raw <= nowNanos) return raw.takeIf { nowNanos - it <= 5_000_000_000L }
    // Some injected GNSS providers report Unix nanoseconds in the elapsedRealtime field.
    // A slightly future or genuinely old monotonic fix must never be made fresh by its wall clock.
    if (raw - nowNanos <= 60_000_000_000L || fixWallMs <= 0 || nowWallMs <= 0) return null
    val ageMs = nowWallMs - fixWallMs
    if (ageMs !in -200L..5_000L) return null
    return (nowNanos - ageMs.coerceAtLeast(0L) * 1_000_000L).takeIf { it > 0L }
}
