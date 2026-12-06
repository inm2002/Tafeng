package cn.roadmeter

import java.util.Random
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

class RidePressureHealthTest {
    @Test fun changingTimestampsCannotHideAStuckPressureDuringAConfirmedClimbOrDescent() {
        for (direction in listOf(-1, 1)) {
            val health = RidePressureHealth()
            for (i in 0..35) health.observe(i * 1000L, 5.0, false, 223.0 + (i % 2) * 0.02,
                75.0 + i * direction * 0.35, 3.0)
            assertTrue(health.stuck)
            health.breakContinuity()
            repeat(20) { health.observe(40_000L + it * 1000, 4.0, false, 220.0, null, null) }
            assertTrue("missing GNSS cannot rehabilitate a known stuck sensor", health.stuck)
        }
    }

    @Test fun noiseStopsBreaksAndAnIsolatedAltitudeDatumStepCannotCondemnTheBarometer() {
        val random = Random(9)
        val health = RidePressureHealth()
        for (i in 0..599) {
            val height = 150.0 + random.nextGaussian() * 1.3 + if(i >= 300) 15.0 else 0.0
            health.observe(i * 1000L, 4.0, false, 0.0, height, 3.0)
            assertFalse("flat + datum step at fix $i", health.stuck)
        }
        for (i in 600..799) {
            val stopped = i < 700
            health.observe(i * 1000L, if(stopped) 0.0 else 4.0, false, 0.0, i.toDouble(), if(stopped) 2.0 else 11.0)
            assertFalse(health.stuck)
        }
        for (i in 800..899) {
            health.observe(i * 1000L, 5.0, i % 7 == 0, 0.0, i * 0.35, 2.0)
            assertFalse(health.stuck)
        }
    }

    @Test fun recoveryNeedsASustainedMatchingPressureTrendAndKeepsAWorkingBarometer() {
        val health = RidePressureHealth()
        for (i in 0..30) health.observe(i * 1000L, 5.0, false, 0.0, 80.0 + i * .4, 3.0)
        assertTrue(health.stuck)
        for (i in 31..75) {
            val pressure = if (i < 45) 50.0 else -10.0
            health.observe(i * 1000L, 5.0, false, pressure, 80.0 + i * .4, 3.0)
            assertTrue("pressure level jump cannot indicate recovery at $i", health.stuck)
        }
        for (i in 76..100) health.observe(i * 1000L, 5.0, false, -10.0 + (i-75)*.4, 80.0 + i*.4, 3.0)
        assertFalse(health.stuck)
        for (i in 101..250) {
            health.observe(i * 1000L, 5.0, false, i*.3, 80.0 + i*.4, 3.0)
            assertFalse(health.stuck)
        }
    }

    @Test fun cleanSatelliteGradeBuildsDuringFirstFewFixesAndFollowsBothSidesOfACrest() {
        val terrain = Terrain()
        fun put(i: Int, z: Double) = terrain.push(i * 5.0, z, "卫星·椭球高", 3.0)
        repeat(4) { put(it, 80.0 + it*.30); assertNull(terrain.grade) }
        put(4,81.2)
        assertEquals(6.0,terrain.grade!!,.01)
        for (i in 5..20) put(i, 80.0 + i*.30)
        for (i in 21..28) put(i, 86.0 - (i-20)*.30)
        assertEquals(-6.0,terrain.grade!!,.01)
    }

    @Test fun noisyAndCoarseShortWindowsCannotInventAConfidentGradeWhileStopped() {
        val noisy = Terrain()
        val coarse = Terrain()
        for (i in 0..14) {
            noisy.push(i * 5.0, 100.0 + if(i%2==0) 1.5 else -1.5,"卫星·椭球高",3.0)
            coarse.push(i * 5.0,100.0 + i*.25,"卫星·椭球高",9.0)
            assertNull(noisy.grade)
            assertNull(coarse.grade)
        }
        val flat = Terrain()
        for (i in 0..30) flat.push(i*4.0, 55.0 + (i%2)*.12,"卫星·椭球高",4.0)
        repeat(20) { assertEquals(0.0,flat.push(120.0,55.0 + it,"卫星·椭球高",4.0),.0) }
        assertTrue(abs(flat.grade!!) < .5)
    }

    @Test fun scatterAcrossAnEntireFlatRideUsuallyKeepsTheLongerBaseline() {
        val grades = mutableListOf<Double>()
        for (seed in 1L..8L) {
            val random = Random(seed)
            val terrain = Terrain()
            for (i in 0..400) {
                val z = 125.0 + 1.3 * random.nextGaussian() + .45 * kotlin.math.sin(i / 21.0)
                terrain.push(i * 5.0, z, "卫星·平均海平面", 3.0)
                if (i > 30) terrain.grade?.let { grades.add(abs(it)) }
            }
        }
        val p95 = grades.sorted()[(grades.size * .95).toInt()]
        assertTrue("noisy flat-road 95th percentile $p95%",p95 < 2.2)
    }
}
