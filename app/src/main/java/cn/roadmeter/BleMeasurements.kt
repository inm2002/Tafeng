package cn.roadmeter

import kotlin.math.roundToInt

/** Bluetooth SIG Cycling Power Measurement (2A63) and Heart Rate Measurement (2A37). */
internal object BleMeasurements {
    data class Power(val watts: Int, val revolutions: Int?, val crankTime: Int?)

    private fun ByteArray.u8(i: Int) = this[i].toInt() and 0xff
    private fun ByteArray.u16(i: Int) = u8(i) or (u8(i + 1) shl 8)

    fun power(bytes: ByteArray): Power? {
        if (bytes.size < 4) return null
        val flags = bytes.u16(0)
        fun present(bit: Int) = flags and (1 shl bit) != 0
        var at = 4
        if (present(0)) at += 1 // Pedal power balance
        if (present(2)) at += 2 // Accumulated torque
        if (present(4)) at += 6 // Wheel revolutions and last wheel event time
        val crank = at
        if (present(5)) at += 4
        if (present(6)) at += 4
        if (present(7)) at += 4
        if (present(8)) at += 3
        if (present(9)) at += 2
        if (present(10)) at += 2
        if (present(11)) at += 2
        if (bytes.size < at) return null
        return Power(
            bytes.u16(2).toShort().toInt(),
            if (present(5)) bytes.u16(crank) else null,
            if (present(5)) bytes.u16(crank + 2) else null
        )
    }

    data class Heart(val bpm: Int?)
    fun heart(bytes: ByteArray): Int? = heartFrame(bytes)?.bpm

    /** Null denotes a malformed packet. A valid packet can explicitly report no skin contact. */
    fun heartFrame(bytes: ByteArray): Heart? {
        if (bytes.isEmpty()) return null
        val flags = bytes.u8(0)
        val wide = flags and 1 != 0
        val header = if (wide) 3 else 2
        val rrStart = header + if (flags and 8 != 0) 2 else 0
        if (bytes.size < rrStart) return null
        if (flags and 16 != 0 && (bytes.size < rrStart + 2 || (bytes.size - rrStart) % 2 != 0)) return null
        if (flags and 6 == 4) return Heart(null) // Sensor explicitly reports no skin contact.
        return Heart((if (wide) bytes.u16(1) else bytes.u8(1)).takeIf { it > 0 })
    }
}

/** Device event clock is uint16 in 1/1024 s, cumulative revolutions are uint16. */
internal class CrankCadence {
    private var revolutions: Int? = null
    private var stamp = 0
    private var lastEventAt = 0L
    private var rpm: Int? = null
    private var coasting = false

    fun reset() {
        revolutions = null
        coasting = false
        rpm = null
    }

    fun onPacket(revs: Int, event: Int, now: Long): Int? {
        val old = revolutions
        if (old == revs && event == stamp) {
            // Repeated crank timestamps indicate coasting only while packets still arrive.
            val stopAfterMs = rpm?.let { (105_000L / it + 250L).coerceAtLeast(1_450L) } ?: 4_000L
            if (now - lastEventAt >= stopAfterMs) coasting = true
            return if (coasting) 0 else rpm
        }
        val ticks = (event - stamp) and 0xffff
        val turns = (revs - (old ?: revs)) and 0xffff
        rpm = if (old != null && !coasting && now - lastEventAt < 30_000 && ticks > 0 && turns > 0) {
            (turns * 60.0 * 1024 / ticks).roundToInt().takeIf { it in 1..300 }
        } else null
        coasting = false
        revolutions = revs
        stamp = event
        lastEventAt = now
        return rpm
    }
}
