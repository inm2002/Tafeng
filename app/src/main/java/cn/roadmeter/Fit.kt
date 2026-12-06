package cn.roadmeter

import java.io.ByteArrayOutputStream
import java.util.TimeZone
import kotlin.math.roundToLong

/** The standard FIT Activity subset used by the recorder. Numeric fields are little endian. */
object Fit {
    private enum class Type(val code: Int, val bytes: Int, val min: Long, val missing: Long) {
        ENUM(0, 1, 0, 255), U8(2, 1, 0, 255), U16(0x84, 2, 0, 65535),
        I16(0x83, 2, -32768, 32767), I32(0x85, 4, Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()),
        U32(0x86, 4, 0, 0xffffffffL)
    }

    private class Message(val local: Int, val global: Int, vararg val fields: Pair<Int, Type>) {
        fun define(out: ByteArrayOutputStream) {
            out.write(0x40 or local)
            out.write(0)
            out.write(0)
            out.little(global.toLong(), 2)
            out.write(fields.size)
            for ((field, type) in fields) {
                out.write(field)
                out.write(type.bytes)
                out.write(type.code)
            }
        }

        fun write(out: ByteArrayOutputStream, vararg values: Number?) {
            require(values.size == fields.size)
            out.write(local)
            fields.forEachIndexed { index, (_, type) ->
                val raw = values[index]?.toDouble()?.takeIf { it.isFinite() }?.roundToLong()
                val value = raw?.takeIf { it >= type.min && it < type.missing } ?: type.missing
                out.little(value, type.bytes)
            }
        }
    }

    private fun ByteArrayOutputStream.little(value: Long, size: Int) {
        repeat(size) { write((value ushr (it * 8)).toInt() and 255) }
    }

    private val file = Message(0, 0, 0 to Type.ENUM, 1 to Type.U16, 2 to Type.U16, 4 to Type.U32)
    private val event = Message(1, 21, 253 to Type.U32, 0 to Type.ENUM, 1 to Type.ENUM)
    private val record = Message(2, 20, 253 to Type.U32, 0 to Type.I32, 1 to Type.I32, 2 to Type.U16,
        3 to Type.U8, 4 to Type.U8, 5 to Type.U32, 6 to Type.U16, 7 to Type.U16, 9 to Type.I16)
    private val lap = Message(3, 19, 254 to Type.U16, 253 to Type.U32, 2 to Type.U32, 7 to Type.U32,
        8 to Type.U32, 9 to Type.U32, 25 to Type.ENUM)
    private val session = Message(4, 18, 254 to Type.U16, 253 to Type.U32, 2 to Type.U32, 5 to Type.ENUM,
        6 to Type.ENUM, 7 to Type.U32, 8 to Type.U32, 9 to Type.U32, 14 to Type.U16, 15 to Type.U16, 16 to Type.U8,
        17 to Type.U8, 20 to Type.U16, 21 to Type.U16, 22 to Type.U16, 25 to Type.U16, 26 to Type.U16)
    private val activity = Message(5, 34, 253 to Type.U32, 0 to Type.U32, 1 to Type.U16,
        2 to Type.ENUM, 3 to Type.ENUM, 4 to Type.ENUM, 5 to Type.U32)

    private fun timestamp(ms: Long) = ms / 1000 - 631065600L
    private fun coordinate(deg: Double?): Long? {
        if(deg==null || deg !in -180.0..180.0) return null
        val normalized=if(deg==180.0) -180.0 else deg
        return (normalized*2147483648.0/180.0).roundToLong().coerceAtMost(Int.MAX_VALUE.toLong()-1)
    }
    /** Fold timer events through sequential lap boundaries without rounding away subsecond efforts. */
    private class Timer(private val events: List<RideEvent>) {
        private var index=0
        private var runningSince: Long?=null
        private var elapsed=0L
        fun at(boundary: Long): Long {
            while(index<events.size && events[index].timeMs<=boundary) {
                val ev=events[index++]
                if(ev.running) { if(runningSince==null) runningSince=ev.timeMs }
                else {
                    runningSince?.let { elapsed+=(ev.timeMs-it).coerceAtLeast(0) }
                    runningSince=null
                }
            }
            return elapsed+(runningSince?.let { (boundary-it).coerceAtLeast(0) } ?: 0L)
        }
    }
    private fun speed(kmh: Double?) = kmh?.times(1000.0 / 3.6)

    fun encode(ride: Ride, samples: List<Sample>, laps: List<Lap>, events: List<RideEvent>): ByteArray {
        val end = requireNotNull(ride.endMs) { "请先结束骑行" }
        require(laps.isNotEmpty()) { "骑行缺少圈记录" }
        val data = ByteArrayOutputStream()
        file.define(data)
        file.write(data, 4, 255, 1, timestamp(ride.startMs))
        listOf(event, record, lap, session, activity).forEach { it.define(data) }

        // Store supplies ordered lists. Merge them to keep message timestamps monotonic.
        val timer=Timer(events)
        var e = 0
        var s = 0
        var l = 0
        while (e < events.size || s < samples.size || l < laps.size) {
            val next = minOf(events.getOrNull(e)?.timeMs ?: Long.MAX_VALUE,
                samples.getOrNull(s)?.timeMs ?: Long.MAX_VALUE, laps.getOrNull(l)?.endMs ?: Long.MAX_VALUE)
            val ev=events.getOrNull(e)
            val subsequent=events.getOrNull(e+1)
            // At a stop the last measurement belongs to the interval that just ended.
            val recordBeforeStop=ev?.running==false && samples.getOrNull(s)?.timeMs==next &&
                !(subsequent?.timeMs==next && subsequent.running)
            if (ev?.timeMs == next && !recordBeforeStop) {
                val item = events[e++]
                // Taking manual control of an automatic pause changes its reason, not the timer.
                if(e==1 || events[e-2].running!=item.running)
                    event.write(data, timestamp(next), 0, if (item.running) 0 else 4)
            } else if (samples.getOrNull(s)?.timeMs == next) {
                val item = samples[s++]
                record.write(data, timestamp(next), coordinate(item.lat), coordinate(item.lon),
                    item.altitudeM?.let { (it + 500) * 5 }, item.hr, item.cadence, item.distanceM * 100,
                    speed(item.speedKmh), item.power, item.grade?.times(100))
            } else {
                val item = laps[l++]
                val lapStart=timer.at(item.startMs)
                val lapActive=if(events.firstOrNull()?.running==true) timer.at(item.endMs)-lapStart else item.movingSec*1000
                lap.write(data, l - 1, timestamp(next), timestamp(item.startMs), item.endMs-item.startMs,
                    lapActive, item.distanceM * 100, 2)
            }
        }
        // A ride can finish before the first periodic sample. FIT activities require a record.
        if (samples.isEmpty()) {
            record.write(data, timestamp(end), null, null, null, null, null, ride.distanceM * 100, null, null, null)
        }
        session.write(data, 0, timestamp(end), timestamp(ride.startMs), 2, 7, end-ride.startMs,
            ride.timerMs, ride.distanceM * 100, speed(ride.avgSpeedKmh), speed(ride.maxSpeedKmh), ride.avgHr, ride.maxHr,
            ride.avgPower, ride.maxPower, ride.recordedAscent(samples.any { it.altitudeM!=null || it.grade!=null }), 0, laps.size)
        activity.write(data, timestamp(end), ride.timerMs, 1, 0, 26, 1,
            timestamp(end) + TimeZone.getDefault().getOffset(end) / 1000)

        val output = ByteArrayOutputStream(data.size() + 16)
        output.write(14)
        output.write(0x10)
        output.little(2100, 2)
        output.little(data.size().toLong(), 4)
        output.write(".FIT".toByteArray(Charsets.US_ASCII))
        output.little(crc(output.toByteArray()).toLong(), 2)
        val content = data.toByteArray()
        output.write(content)
        // A header including its own CRC has a running CRC of zero.
        output.little(crc(content).toLong(), 2)
        return output.toByteArray()
    }

    private fun crc(bytes: ByteArray): Int {
        var crc = 0
        for (b in bytes) {
            crc = crc xor (b.toInt() and 255)
            repeat(8) { crc = if (crc and 1 == 1) (crc ushr 1) xor 0xa001 else crc ushr 1 }
        }
        return crc
    }
}
