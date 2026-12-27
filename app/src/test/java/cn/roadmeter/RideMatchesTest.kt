package cn.roadmeter

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RideMatchesTest {
    private val ride = Ride(1L, 0L, 200_000L, 200L, 200L, 1200.0, 0.0, null, null, null, null, null, "saved")
    private val other = ride.copy(id = 2L)

    private fun point(index: Int, x: Double, y: Double): Sample {
        val time = index * 1000L
        return Sample(time, index.toLong(), index * 6.0, 21.6, null, null, null, null, null,
            Math.toDegrees(y / 6371000), Math.toDegrees(x / 6371000), 1,
            fixObservedMs = time, horizontalAccuracyM = 5.0)
    }

    private fun line(shift: (Double) -> Double = { 0.0 }) = (0..200).map { i ->
        point(i, i * 6.0, shift(i * 6.0))
    }
    private val normal = line()
    private fun group(anchor: List<Sample> = normal) = RideMatchGroup(ride).also {
        assertTrue(it.add(ride, anchor.asSequence(), emptyList()) {})
    }
    private fun RideMatchGroup.test(samples: List<Sample>, activity: Ride = other, events: List<RideEvent> = emptyList()) =
        add(activity, samples.asSequence(), events) {}

    @Test fun requiresActualFullRidesAndRejectsSimulationOrPartialData() {
        val match = group()
        assertFalse(match.test(normal, ride))
        assertFalse(match.test(normal, other.copy(isSimulated = true)))
        assertFalse(match.test(normal, other.copy(status = "recording")))
        assertFalse(match.test(normal, other.copy(endMs = null)))
        assertFalse(match.test(normal, other.copy(distanceM = Double.NaN)))
        assertFalse(match.test(normal, other.copy(distanceM = 1260.0)))
        assertFalse(match.test(normal.drop(10)))
        assertFalse(match.test(normal.dropLast(10)))
        assertFalse(match.test(emptyList()))
        assertFalse(match.test(normal.map { it.copy(horizontalAccuracyM = 99.0) }))
        assertFalse(match.test(normal.map { it.copy(lat = null, lon = null) }))
        assertFalse(match.test(normal.map { it.copy(lon = Double.NaN) }))
        assertFalse(match.test(normal.map { it.copy(lon = 0.0) }))
    }

    @Test fun speedSamplingRateFixNoiseAndSmallDistanceDriftAreIndependent() {
        val slow = line { 4 * sin(it / 40) }.map {
            val time = it.timeMs * 2
            it.copy(distanceM = it.distanceM * 1.015, timeMs = time, fixObservedMs = time)
        }
        assertTrue(group().test(slow, other.copy(endMs = 400000, distanceM = 1218.0)))
        assertTrue(group().test(normal.filterIndexed { i, _ -> i % 3 == 0 || i == 200 }))
        assertTrue(group().test(normal.mapIndexed { i, s -> if (i == 80) s.copy(lat = null, lon = null) else s }))
    }

    @Test fun aLocalOdometerBiasOnALongRideCanBeAlignedWithoutChangingRoads() {
        val length = 77_196.0
        val source = ride.copy(distanceM = length, endMs = 12_866_000L, elapsedSec = 12866, movingSec = 12866)
        val reference = (0..12866).map { i -> point(i, i * 6.0, 0.0) }
        val match = RideMatchGroup(source)
        assertTrue(match.test(reference, source))
        // At the halfway point, normalising by total distance alone leaves a 77 m error.
        for ((id, bias) in listOf(.004, -.004).withIndex()) {
            val activity = source.copy(id = 10L + id, distanceM = length * (1 + bias / 2))
            val drift = reference.map { s -> s.copy(distanceM = s.distanceM + minOf(s.distanceM, length / 2) * bias) }
            assertTrue(match.test(drift, activity))
            val parallel = drift.map { it.copy(lat = Math.toDegrees(19.0 / 6371000)) }
            assertFalse(match.test(parallel, activity.copy(id = 100L + id)))
            val detour = drift.map { s ->
                val offset = maxOf(0.0, 48.0 - abs(s.distanceM - length / 2) / 3)
                s.copy(lat = Math.toDegrees(offset / 6371000))
            }
            assertFalse(match.test(detour, activity.copy(id = 200L + id)))
        }
    }

    @Test fun theTraceMustCoverBothEndsAndLeaveTheStartArea() {
        assertFalse(group().test(normal, other.copy(endMs = 221000L)))
        assertTrue(group().test(normal, other.copy(endMs = 221000L), listOf(RideEvent(200001, false, "manual"))))
        val waiting = normal.map { it.copy(timeMs = it.timeMs + 21000, fixObservedMs = it.timeMs + 21000) }
        assertFalse(group().test(waiting, other.copy(endMs = 221000L)))
        val wandering = (0..200).map { point(it, if (it % 2 == 0) 0.0 else 6.0, 0.0) }
        assertFalse(RideMatchGroup(ride).test(wandering, ride))
        val match = group()
        assertTrue(match.nearEndpoints(0.0, 0.0, 0.0, normal.last().lon!!))
        assertFalse(match.nearEndpoints(0.0, normal.last().lon!!, 0.0, 0.0))
    }

    @Test fun reversedLoopsSwappedLobesAndIdenticalEndpointsAreNotEvidenceOfASharedRoute() {
        fun loop(direction: Int) = (0..200).map { i ->
            val angle = direction * i * Math.PI / 100
            point(i, 190 * cos(angle), 190 * sin(angle))
        }
        assertFalse(group(loop(1)).test(loop(-1)))
        fun lobes(order: Int) = (0..200).map { i ->
            val angle = i * Math.PI / 50
            val side = if (i < 100) order else -order
            point(i, side * 95 * (1 - cos(angle)), 95 * sin(angle))
        }
        assertFalse(group(lobes(1)).test(lobes(-1)))
        val match = group()
        assertFalse(match.test(line { maxOf(0.0, 52.0 - abs(it - 600) * .4) }))
        assertFalse(match.test(line { maxOf(0.0, minOf(24.0, 50.0 - abs(it - 520) * .3)) }))
        assertFalse(match.test(line { 19.0 }))
        assertTrue(match.test(normal))
    }

    @Test fun twoCloseMatchesMustAlsoBeComparableWithEachOther() {
        assertTrue(group().test(line { -9.0 }))
        val match = group()
        assertTrue(match.test(line { 9.0 }))
        assertFalse(match.test(line { -9.0 }, other.copy(id = 3)))
        assertTrue(match.test(line { 2.0 }, other.copy(id = 4)))
    }

    @Test fun measuredOutAndBackAndShortDatelineCrossingStayInOrder() {
        val back = (0..200).map { i -> point(i, 600.0 - abs(i - 100) * 6, 0.0) }
        assertTrue(group(back).test(back))
        fun cross(lat: Double) = normal.map {
            val lon = it.lon!! + 179.997
            it.copy(lat = lat, lon = if (lon > 180) lon - 360 else lon)
        }
        assertTrue(group(cross(0.0)).test(cross(.00002)))
    }

    @Test fun onlyVerifiedNearbyPauseCanBreakARecording() {
        val events = listOf(RideEvent(100000, false, "manual"), RideEvent(130000, true))
        val longer = other.copy(endMs = 230000)
        val paused = normal.mapIndexed { i, s ->
            if (i <= 100) s else s.copy(segment = 2, timeMs = s.timeMs + 30000, fixObservedMs = s.timeMs + 30000)
        }
        assertTrue(group().test(paused, longer, events))
        assertFalse(group().test(paused, longer))
        assertFalse(group().test(paused.map { it.copy(segment = 1) }, longer, events))
        assertFalse(group().test(paused.filterIndexed { i, _ -> i <= 100 || i >= 104 }, longer, events))
        assertFalse(group().test(normal.filterIndexed { i, _ -> i !in 50..60 }))
        assertFalse(group().test(normal, events = listOf(RideEvent(100000, false, "interrupted"))))
    }

    @Test(expected = InterruptedException::class)
    fun callerCanCancelMidTrack() {
        var checks = 0
        group().add(other, normal.asSequence(), emptyList()) { if (++checks > 1) throw InterruptedException() }
    }
}
