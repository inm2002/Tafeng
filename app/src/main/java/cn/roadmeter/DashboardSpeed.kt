package cn.roadmeter

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/** Display-only estimator. Coordinates are metres in one local east/north frame; times are monotonic. */
internal class DashboardSpeed {
    private data class Fix(val time: Long, val x: Double, val y: Double, val accuracy: Double,
                           val speed: Double?, val stopCandidate: Boolean)
    private data class Velocity(val x: Double, val y: Double, val error: Double, val span: Double) {
        val speed = hypot(x, y)
        fun agrees(other: Velocity, cosine: Double) = x * other.x + y * other.y > cosine * speed * other.speed
    }

    private val fixes = ArrayDeque<Fix>()
    private val filter = VelocityFilter()
    private var periodMs = 1000.0
    private var trustedAt: Long? = null
    private var trustedSpeed = 0.0
    private var pendingSpike: Double? = null
    private var value: Double? = null
    var observedMs = 0L
        private set
    var validUntilMs = 0L
        private set
    var source = "unavailable"
        private set

    fun speedMps(nowMs: Long): Double? = value?.takeIf { nowMs in observedMs..validUntilMs }

    fun reset() {
        fixes.clear()
        filter.reset()
        periodMs = 1000.0
        trustedAt = null
        pendingSpike = null
        publish(null, 0L, "unavailable")
    }

    private fun publish(speed: Double?, stamp: Long, origin: String) {
        value = speed?.takeIf { it in 0.0..40.0 }
        source = if (value == null) "unavailable" else origin
        observedMs = if (value == null) 0L else stamp
        validUntilMs = if (value == null) 0L else stamp + max(1500.0, 2.5 * periodMs).toLong()
    }

    fun update(timeMs: Long, x: Double, y: Double, accuracyM: Double, speedMps: Double?, speedErrorMps: Double?) {
        if (timeMs < 0 || !x.isFinite() || !y.isFinite() || accuracyM !in 0.0..30.0) return
        var previous = fixes.lastOrNull()
        if (previous != null) {
            val elapsed = timeMs - previous.time
            if (elapsed <= 0) return
            if (elapsed > 5000) {
                reset()
                previous = null
            } else if (elapsed in 100..2000) {
                periodMs = 0.8 * periodMs + 0.2 * elapsed
            }
        }
        val speed = speedMps?.takeIf { it in 0.0..40.0 && (speedErrorMps == null || speedErrorMps in 0.0..2.0) }
        val stopCandidate = speed != null && speed <= 0.12 && speedErrorMps != null &&
            speedErrorMps in 0.0..0.65 && accuracyM <= 8.0
        val fix = Fix(timeMs, x, y, max(accuracyM, 0.5), speed, stopCandidate)
        while (fixes.isNotEmpty() && (timeMs - fixes.first().time > 12_000 || fixes.size >= 512)) fixes.removeFirst()
        fixes.addLast(fix)
        val filtered = filter.update(fix)
        val normal = fit(fix, 4000)

        if (speed != null && speedErrorMps != null && speedErrorMps in 0.0..2.0 &&
            !contradicted(fix, previous, normal)) {
            val reading = when {
                speed + 1.5 * speedErrorMps < 0.56 -> 0.0
                speed > speedErrorMps -> speed
                else -> null
            }
            if (reading != null) {
                val age = trustedAt?.let { timeMs - it }
                val abrupt = age != null && age < 2500 && abs(reading - trustedSpeed) > 5.0 * age / 1000 + 1 + speedErrorMps
                val confirmed = previous != null && timeMs - previous.time <= 1500 &&
                    pendingSpike?.let { abs(reading - it) <= 1.0 } == true
                if (abrupt && !confirmed) {
                    pendingSpike = reading
                    if (source == "native" && age != null && age <= 1000) {
                        validUntilMs = minOf(validUntilMs, observedMs + 1000)
                    } else publish(null, 0L, "unavailable")
                    return
                }
                pendingSpike = null
                trustedAt = timeMs
                trustedSpeed = reading
                publish(reading, timeMs, "native")
                return
            }
        }
        pendingSpike = null
        // A zero with moderate speed uncertainty alone cannot distinguish a stop from
        // a slow climb. Once nearby fixes confirm it, don't show pre-braking motion
        // from the 4–6 second position fit while the rider is already stationary.
        if (fix.stopCandidate && confirmedStop(fix)) {
            trustedAt = timeMs
            trustedSpeed = 0.0
            publish(0.0, timeMs, "native_checked")
            return
        }
        val previousSpeed = previous?.speed
        if (speed != null && speedErrorMps == null && previous != null && previousSpeed != null && normal != null && normal.span >= 3.0) {
            val dt = (timeMs - previous.time) / 1000.0
            if (dt <= 2 && abs(speed - previousSpeed) <= 4 * dt + 0.7) {
                val checked = when {
                    speed <= 0.45 && previousSpeed <= 0.45 && normal.speed <= max(1.4, 1.6 * normal.error) -> 0.0
                    speed > 0.45 && normal.speed > normal.error && abs(speed - normal.speed) <= 1.2 + 1.6 * normal.error -> speed
                    else -> null
                }
                if (checked != null && (checked <= 3.0 / 3.6 || displacementSupported(fix, normal))) {
                    publish(checked, timeMs, "native_checked")
                    return
                }
            }
        }
        publish(positionSpeed(fix, normal, filtered), timeMs, "position")
    }

    private fun confirmedStop(last: Fix): Boolean {
        for (i in fixes.size - 2 downTo 0) {
            val prior = fixes[i]
            val age = last.time - prior.time
            if (fixes[i + 1].time - prior.time > 1600 || !prior.stopCandidate) return false
            // Deliberately tighter than the horizontal accuracy radius. Nearby samples
            // drifting steadily in one direction should still use the movement estimator.
            if (hypot(last.x - prior.x, last.y - prior.y) > 0.12 + 0.30 * age / 1000.0) return false
            // Some receivers repeat a coordinate between one-second position updates.
            if (age >= 1000) return true
        }
        return false
    }

    /** Compare the velocity fit with native speeds over the same period, not just the last fix. */
    private fun contradicted(fix: Fix, previous: Fix?, normal: Velocity?): Boolean {
        val current = fix.speed ?: return false
        val last = previous?.speed ?: return false
        if (normal == null || normal.span < 3.5 || fix.time - previous.time > 2000) return false
        if (!(current < 0.45 && last < 0.45 && normal.speed > 3.0) &&
            !(current > 3.0 && last > 3.0 && normal.speed < 1.5)) return false
        var prior: Fix? = null
        var integral = 0.0
        var duration = 0L
        for (point in fixes) {
            if (fix.time - point.time > 4000) continue
            val dt = prior?.let { point.time - it.time }
            val v = point.speed
            val old = prior?.speed
            if (dt != null && dt <= 2000 && v != null && old != null) {
                integral += (v + old) * 0.5 * dt
                duration += dt
            }
            prior = point
        }
        return duration >= 3500 && abs(integral / duration - normal.speed) > max(2.0, 1.75 * normal.error)
    }

    /** Weighted fit with a position-error floor: four nearby fixes are not four independent measurements. */
    private fun fit(last: Fix, window: Long): Velocity? {
        var n = 0
        var weight = 0.0
        var t = 0.0
        var x = 0.0
        var y = 0.0
        var accuracy = 0.0
        var first = last.time
        for (p in fixes) {
            val age = last.time - p.time
            if (age > window) continue
            val w = 1.0 / (p.accuracy * p.accuracy)
            if (n++ == 0) first = p.time
            weight += w
            t -= age / 1000.0 * w
            x += (p.x - last.x) * w
            y += (p.y - last.y) * w
            accuracy += p.accuracy
        }
        val span = (last.time - first) / 1000.0
        if (n < 3 || span < 1.99) return null
        t /= weight
        x /= weight
        y /= weight
        var tt = 0.0
        var tx = 0.0
        var ty = 0.0
        var variance = 0.0
        for (p in fixes) {
            if (last.time - p.time > window) continue
            val dt = (p.time - last.time) / 1000.0 - t
            val dx = p.x - last.x - x
            val dy = p.y - last.y - y
            val w = 1.0 / (p.accuracy * p.accuracy)
            tt += w * dt * dt
            tx += w * dt * dx
            ty += w * dt * dy
            variance += w * (dx * dx + dy * dy)
        }
        val vx = tx / tt
        val vy = ty / tt
        val residual = (variance - vx * tx - vy * ty).coerceAtLeast(0.0)
        val error = max(0.85 * accuracy / n / span, 1.8 * sqrt(residual / (n - 2) / tt))
        return Velocity(vx, vy, error, span)
    }

    private fun positionSpeed(last: Fix, normal: Velocity?, filtered: Velocity?): Double? {
        if (normal == null || filtered == null) return null
        val stable = fit(last, 6000) ?: return null
        val slow = stable.speed
        var estimate: Double? = null
        if (last.accuracy > 4.5) {
            if (last.accuracy <= 9 && stable.span >= 5.5 && slow < 0.75 * stable.error &&
                normal.speed < 0.8 * normal.error && filtered.speed < 0.85 * filtered.error) return 0.0
            if (normal.agrees(filtered, 0.6) && slow >= 2.3 * stable.error && normal.speed >= 1.7 * normal.error) {
                estimate = normal.speed
            } else if (last.accuracy <= 9) {
                val long = fit(last, 12_000)
                if (long != null && long.span >= 10) {
                    if (long.speed in 0.8..2.7 && long.speed > 1.6 * long.error && slow > 0.65 && long.agrees(stable, 0.75))
                        estimate = 0.7 * long.speed + 0.3 * slow
                    else if (long.speed + long.error < 1.05 && slow < 1 && normal.speed < 1.4) return 0.0
                }
            }
        } else {
            if (stable.span >= 4 && slow < max(0.55, stable.error) && normal.speed < max(0.85, normal.error)) return 0.0
            if (!normal.agrees(filtered, 0.6) || normal.speed < normal.error) return null
            val quick = fit(last, 2000)
            estimate = when {
                quick != null && quick.speed > 2.8 * quick.error && quick.agrees(normal, 0.8) ->
                    0.65 * quick.speed + 0.35 * filtered.speed
                slow < 1.9 && stable.span >= 4 && stable.error < 0.95 && slow > 1.3 * stable.error -> slow
                else -> 0.65 * normal.speed + 0.35 * filtered.speed
            }
        }
        return estimate?.takeIf { it <= 3.0 / 3.6 || displacementSupported(last, normal) }
    }

    private fun displacementSupported(last: Fix, direction: Velocity): Boolean =
        displaced(last, direction, 4000L, max(11.0, 2.2 * last.accuracy)) ||
            displaced(last, direction, 12_000L, max(13.5, 2.5 * last.accuracy))

    private fun displaced(last: Fix, direction: Velocity, window: Long, minimum: Double): Boolean {
        var ax = 0.0; var ay = 0.0; var a = 0
        var bx = 0.0; var by = 0.0; var b = 0
        for (p in fixes) {
            when (last.time - p.time) {
                in 0..1000L -> { bx += p.x; by += p.y; b++ }
                in window - 1000..window -> { ax += p.x; ay += p.y; a++ }
            }
        }
        if (a == 0 || b == 0) return false
        val dx = bx / b - ax / a
        val dy = by / b - ay / a
        val length = hypot(dx, dy)
        return length >= minimum && dx * direction.x + dy * direction.y > 0.7 * length * direction.speed
    }

    /** Constant-velocity filter; its velocity is only used when an independent position fit agrees. */
    private class VelocityFilter {
        private var at: Long? = null
        private var x = 0.0; private var y = 0.0
        private var vx = 0.0; private var vy = 0.0
        private var pp = 0.0; private var pv = 0.0; private var vv = 0.0
        fun reset() { at = null }
        fun update(p: Fix): Velocity? {
            val prior = at
            at = p.time
            val sigma = max(0.5, 0.55 * p.accuracy)
            if (prior == null) {
                x = p.x; y = p.y; vx = 0.0; vy = 0.0
                pp = sigma * sigma; pv = 0.0; vv = 16.0
                return null
            }
            val h = (p.time - prior) / 1000.0
            val q = 1.5
            val pp1 = pp + 2 * h * pv + h * h * vv + q * h * h * h / 3
            val pv1 = pv + h * vv + q * h * h / 2
            val vv1 = vv + q * h
            val innovation = pp1 + sigma * sigma * max(1.0, 0.75 / h)
            val k1 = pp1 / innovation
            val k2 = pv1 / innovation
            x += h * vx; y += h * vy
            val dx = p.x - x; val dy = p.y - y
            x += k1 * dx; y += k1 * dy; vx += k2 * dx; vy += k2 * dy
            pp = (1 - k1) * pp1; pv = (1 - k1) * pv1; vv = (vv1 - k2 * pv1).coerceAtLeast(0.0)
            return Velocity(vx, vy, sqrt(vv), h)
        }
    }
}
