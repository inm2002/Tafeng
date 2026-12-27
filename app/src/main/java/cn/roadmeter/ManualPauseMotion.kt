package cn.roadmeter

/** Consumes accepted fixes only. This detector never calls resume() or modifies the recorded track. */
internal class ManualPauseMotion {
    private var start = 0L
    private var last = 0L
    private var origin: RoutePoint? = null
    private var count = 0
    private var shownAt: Long? = null

    private fun clearWindow() {
        start = 0
        last = 0
        count = 0
        origin = null
    }

    fun reset() {
        shownAt = null
        clearWindow()
    }

    fun visible(now: Long) = shownAt?.let { now - it in 0L until 15_000L } == true

    fun accept(now: Long, fixMs: Long, speedKmh: Double?, accuracy: Double?, lat: Double?, lon: Double?) {
        if (shownAt != null || fixMs <= last) return
        if (now - fixMs !in 0L..2500L || accuracy == null || accuracy !in 0.0..15.0 ||
            lat == null || lon == null || lat !in -90.0..90.0 || lon !in -180.0..180.0 ||
            speedKmh == null || speedKmh !in 8.0..65.0) {
            clearWindow()
            return
        }
        if (fixMs - last > 3_000L || fixMs - start > 20_000L) clearWindow()
        last = fixMs
        val from = origin
        if (from == null) {
            origin = RoutePoint(lat, lon)
            start = fixMs
            count = 1
            return
        }
        count++
        val duration = fixMs - start
        if (count < 6 || duration < 9_000L) return
        // A rotating speed reading or drifting stationary position alone is insufficient.
        val displacement = 1000 * weatherDistanceKm(from.lat, from.lon, lat, lon)
        if (displacement in maxOf(28.0, 2.0 * accuracy, duration * .002)..duration * .019) {
            shownAt = now
            clearWindow()
        }
    }
}
