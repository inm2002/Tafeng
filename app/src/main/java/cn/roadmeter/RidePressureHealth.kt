package cn.roadmeter

import java.util.ArrayDeque
import kotlin.math.abs
import kotlin.math.sign
import kotlin.math.sqrt

/** A sensor can deliver a perfectly fresh timestamp with the same stuck reading.
 * Check independent height changes along the road, never the absolute pressure or altitude. */
internal class RidePressureHealth {
    private data class Point(val distance: Double, val gnss: Double, val pressure: Double, val accuracy: Double)
    private val points = ArrayDeque<Point>()
    private var distance = 0.0
    private var lastTime: Long? = null
    var stuck = false
        private set

    fun breakContinuity() {
        points.clear()
        distance = 0.0
        lastTime = null
    }

    fun reset() {
        breakContinuity()
        stuck = false
    }

    fun observe(time: Long, step: Double, gap: Boolean, pressure: Double?, gnss: Double?, accuracy: Double?) {
        val elapsed = lastTime?.let { time - it }
        if (elapsed != null && elapsed <= 0) return
        if (gap || elapsed != null && elapsed > 5_000 || !step.isFinite() || step !in 0.5..100.0 ||
            pressure == null || !pressure.isFinite() || gnss == null || !gnss.isFinite() ||
            accuracy == null || accuracy !in 0.0..8.0) {
            breakContinuity()
            return
        }
        lastTime = time
        distance += step
        points.addLast(Point(distance, gnss, pressure, accuracy))
        while (points.size > 80 || distance - points.first.distance > 280.0) points.removeFirst()
        if (points.size < 9) return
        val all = points.toList()
        for (count in listOf(9, 17, 33, 65)) {
            if (count > all.size) break
            val window = all.subList(all.size - count, all.size)
            val span = distance - window.first().distance
            if (span < 25) continue
            val pressureRange = window.maxOf { it.pressure } - window.minOf { it.pressure }
            // A working pressure sensor has a noise floor. A very small tolerance admits
            // near-constant values without rejecting working sensors on an ordinary flat road.
            if ((!stuck && pressureRange > 0.12) || (stuck && pressureRange < 2.0)) continue
            val centerD = window.sumOf { it.distance } / count
            val xx = window.sumOf { (it.distance - centerD) * (it.distance - centerD) }
            val mean = window.sumOf { it.gnss } / count
            val slope = window.sumOf { (it.distance - centerD) * (it.gnss - mean) } / xx
            val rise = slope * span
            val noise = window.maxOf { it.accuracy }
            if (abs(rise) < maxOf(3.5, noise * 1.35) || abs(slope) > 0.38) continue
            val scatter = sqrt(window.sumOf {
                val error = it.gnss - mean - slope * (it.distance - centerD)
                error * error
            } / (count - 2))
            if (scatter > minOf(1.5, abs(rise) * 0.12)) continue
            // Require progress in both halves. An isolated step in GNSS datum or a pressure
            // jump followed by another plateau cannot prove either failure or recovery.
            val middle = count / 2
            val first = window.take(3)
            val mid = window.subList(middle - 1, middle + 2)
            val last = window.takeLast(3)
            fun median(part: List<Point>, value: (Point) -> Double) = part.map(value).sorted()[1]
            fun progression(partA: List<Point>, partB: List<Point>, value: (Point) -> Double) =
                (median(partB, value) - median(partA, value)) * sign(rise)
            if (progression(first, mid) { it.gnss } < abs(rise) * 0.15 ||
                progression(mid, last) { it.gnss } < abs(rise) * 0.15) continue
            if (stuck) {
                val a = progression(first, mid) { it.pressure }
                val b = progression(mid, last) { it.pressure }
                val expected = progression(first, last) { it.gnss }
                if (a < abs(rise) * 0.13 || b < abs(rise) * 0.13 ||
                    (a + b) / expected !in 0.55..1.65) continue
            }
            stuck = !stuck
            breakContinuity()
            return
        }
    }
}
