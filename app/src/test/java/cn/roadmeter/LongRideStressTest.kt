package cn.roadmeter

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

/** Accelerated sensor time. The in-memory sink replaces SQLite, not the recording or analysis logic. */
class LongRideStressTest {
    private val start = 1_700_000_000_000L
    private val bootMs = Int.MAX_VALUE - 5_000L

    @Test fun nineHoursOfMotionWithTunnelsLunchAndAWriteInterruption() {
        val samples = ArrayList<Sample>(32_400)
        val events = mutableListOf(RideEvent(start, true))
        val laps = mutableListOf<Lap>()
        val slots = RecordingClock()
        val fixes = RecordFixClock()
        val powerGate = ObservationGate()
        val totals = RideTotals()
        val trends = RideTrends()
        var c = Checkpoint(1, start, start, 0, 0, 0.0, 0.0, 1, 1, start, 0, 0, 0.0, "recording")
        val writes = RecordingWrites(c)
        for (hour in 1..9) {
            val blockStart = c.elapsedMs
            slots.resume(blockStart)
            fixes.reset()
            val motion = GnssMotion<Double> { a,b -> abs(b-a) }
            assertTrue(fixes.take(bootMs + blockStart))
            motion.update(TrackFix(0.0, bootMs + blockStart, 3.0, 6.0, .2))
            for (second in 1..3600) {
                val elapsed = blockStart + second * 1000L
                val stamp = bootMs + elapsed
                // Supply 2 Hz fixes, except for a tunnel from 855 s to 945 s. The
                // speed is 6 ± 2 m/s with a five-minute period, symmetric around 900 s.
                if (second !in 856..945) assertFalse(fixes.take(stamp - 500))
                val phase = 2 * PI * second / 300
                val position = 6 * second + (1 - cos(phase)) * 300 / PI
                val fix = if (second in 856..944) null else {
                    assertTrue(fixes.take(stamp))
                    requireNotNull(motion.update(TrackFix(position, stamp, 3.0, 6 + 2 * sin(phase), .2)))
                }
                assertEquals(second == 945, fix?.gap == true)
                val distance = c.distance + (fix?.meters ?: 0.0)
                val segment = if (fix?.gap == true) c.segment + 1 else c.segment
                val speed = fix?.mps?.times(3.6)
                val lateMs = (second * 31L) % 100
                val slot = requireNotNull(slots.take(elapsed + lateMs))
                assertEquals(elapsed / 1000, slot)
                assertNull(slots.take(elapsed + lateMs + 1))
                // Repeated values from an old BLE packet must not fill a 30 s dropout.
                val packet = if (second in 601..630) stamp - (second - 600) * 1000L else stamp
                val power = when {
                    !powerGate.accept(packet, bootMs + blockStart) -> null
                    hour == 9 && second > 2400 -> 280
                    second % 300 < 15 -> 0
                    else -> 140 + second % 75
                }
                val hr = 120 + second % 40
                val next = c.copy(last = start + elapsed + lateMs, elapsedMs = elapsed + lateMs,
                    activeMs = (hour - 1) * 3_600_000L + second * 1000L + lateMs,
                    distance = distance, segment = segment)
                val sample = Sample(next.last, slot, distance, speed, null, null, power, null, hr,
                    fix?.let { 30.0 + ((hour - 1) * 21_600 + position) / 111_200 }, fix?.let { 120.0 }, segment)
                assertTrue(writes.save(next) { samples.add(sample) })
                c = next
                totals.add(power, hr, speed)
                trends.record(slot, power, speed)
                if (second % 60 == 0) {
                    assertEquals(60, trends.powerSeries.size)
                    assertEquals(power, trends.powerSeries.last())
                    assertEquals(speed, trends.speedSeries.last())
                }
            }

            // The last tick coincides with each lap press. The previous rest belongs
            // to this lap's elapsed time, never its active time or distance.
            val lap = Lap(hour, c.lapStart, c.last, c.distance - c.lapDistance,
                (c.elapsedMs - c.lapElapsed) / 1000, (c.activeMs - c.lapActive) / 1000)
            assertEquals(21_600.0 - 90 * 6, lap.distanceM, .001)
            assertEquals(3600L, lap.movingSec)
            laps.add(lap)
            if (hour == 9) break
            val restMs = when (hour) {
                4 -> 3_600_000L
                7 -> 120_000L
                else -> 30_000L
            }
            if (hour == 7) {
                val failure = IllegalStateException("simulated storage failure")
                val failed = c.copy(last = c.last + 1000, elapsedMs = c.elapsedMs + 1000, activeMs = c.activeMs + 1000)
                assertFalse(writes.save(failed) { throw failure })
                assertFalse(writes.save(failed.copy(state = "saved")) { fail("cannot save through a failure") })
                assertSame(c, writes.committed)
                assertSame(failure, writes.takeFailure())
                assertTrue(writes.interrupt { _,event -> events.add(event) })
                assertEquals(RideEvent(c.last, false, "interrupted"), events.last())
            } else {
                assertTrue(writes.save(c.copy(state = "paused")) { events.add(RideEvent(c.last, false, "manual")) })
            }
            trends.pauseAt(c.elapsedMs / 1000)
            val stopped = requireNotNull(writes.committed)
            c = stopped.copy(state = "recording", segment = stopped.segment + 1,
                lapNumber = hour + 1, lapStart = stopped.last, lapDistance = stopped.distance,
                lapElapsed = stopped.elapsedMs, lapActive = stopped.activeMs,
                last = stopped.last + restMs, elapsedMs = stopped.elapsedMs + restMs)
            assertTrue(writes.save(c) { events.add(RideEvent(c.last, true)) })
            trends.advance(c.elapsedMs / 1000)
            if (restMs >= 60_000) assertTrue(trends.speedSeries.all { it == null })
        }
        assertTrue(writes.save(c.copy(state = "saved")) { events.add(RideEvent(c.last, false, "finish")) })
        val saved = requireNotNull(writes.committed)
        assertEquals("saved", saved.state)
        assertEquals(36_300_000L, saved.elapsedMs)
        assertEquals(32_400_000L, saved.activeMs)
        assertEquals(189_540.0, saved.distance, .001)
        assertEquals(32_400, samples.size)
        assertEquals(270, samples.count { it.power == null })
        assertEquals(9 * 89, samples.count { it.lat == null })
        assertEquals(21.06, totals.avgSpeedKmh(saved.distance, saved.activeMs)!!, .0001)
        assertEquals(28.8, totals.speedMax!!, .0001)
        assertEquals(samples.mapNotNull { it.power }.average(), totals.avgPower!!, .0001)
        assertEquals(139.5, totals.avgHr!!, .0001)

        val ride = Ride(saved.id, saved.start, saved.last, saved.elapsedMs / 1000, saved.activeMs / 1000,
            saved.distance, saved.ascent, totals.avgPower, totals.powerMax, totals.avgHr, 159, totals.speedMax, saved.state)
        val report = trainingReview(ride, samples, laps, 220)
        assertEquals(18, report.route.size)
        assertEquals(32_130, report.zoneCounts.sum())
        assertEquals(PowerEffort(1200, 280.0, 35_101), report.efforts.single { it.seconds == 1200 })
        assertEquals(ride.movingSec, report.laps.sumOf { it.lap.movingSec })
        assertEquals(ride.elapsedSec, report.laps.sumOf { it.lap.elapsedSec })
        report.laps.forEachIndexed { i,lap ->
            assertEquals(i * 3600, lap.firstSample)
            assertEquals((i + 1) * 3600, lap.afterLastSample)
        }
        events.chunked(2).dropLast(1).forEach { (_,stop) ->
            assertNull(replaySampleAt(samples, (stop.timeMs - start) / 1000 + 1))
        }
        assertEquals(7, replayPauses(ride, events).size) // interruptions are gaps, not user pauses
        val trace = trainingTrace(samples, TrainingMetric.POWER, 0, report.endSec, bins = 360)
        assertTrue(trace.points.size <= 360 * 4)
        assertEquals(32_130, trace.count)
        assertEquals(280.0, trace.high, 0.0)
        assertEquals(0.0, trace.low, 0.0)
        assertEquals(27, trace.points.last().run)
        val fit = ByteBuffer.wrap(Fit.encode(ride, samples, laps, events)).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(fit.capacity(), fit.getInt(4) + 16)
        assertEquals(".FIT", String(fit.array(), 8, 4, Charsets.US_ASCII))
        // The timer in the final FIT activity frame precedes the 2-byte session count,
        // three enum fields, 4-byte local timestamp and 2-byte file CRC.
        val timerOffset = fit.capacity() - (4 + 2 + 3 + 4 + 2)
        assertEquals(ride.timerMs, fit.getInt(timerOffset).toLong())
    }

    @Test fun nineHoursOfCyclingPowerPacketsAcrossBothSixteenBitRollovers() {
        val crank = CrankCadence()
        val bytes = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        for (second in 0..32_400) {
            // 80 rpm, 768 device ticks per revolution. Reconnect after a 45 s radio gap.
            if (second in 15_000..15_044) continue
            val turns = second * 4 / 3
            bytes.clear()
            bytes.putShort(32).putShort(210).putShort((35_000 + turns).toShort()).putShort((turns * 768).toShort())
            val packet = requireNotNull(BleMeasurements.power(bytes.array()))
            val rpm = crank.onPacket(packet.revolutions!!, packet.crankTime!!, bootMs + second * 1000L)
            if (second == 0 || second == 15_045) assertNull(rpm) else assertEquals(80, rpm)
        }
    }
}
