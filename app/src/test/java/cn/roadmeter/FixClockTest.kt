package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class FixClockTest {
    private val mono=3_200_000_000_000L
    private val wall=1_794_165_440_123L
    @Test fun ordinaryFixKeepsNanosecondsAndIgnoresSystemWallClock() {
        assertEquals(mono-2_700_035L,fixElapsedNanos(mono-2_700_035,0L,mono,wall))
        assertNull(fixElapsedNanos(mono-5_000_000_001,wall,mono,wall))
    }
    @Test fun unixNanosecondsFromEmulatorNormalizeWithoutLosingAge() {
        val first=fixElapsedNanos((wall-300)*1_000_000,wall-300,mono,wall)!!
        val second=fixElapsedNanos((wall+700)*1_000_000,wall+700,mono+1_200_000_000,wall+1200)!!
        assertEquals(mono-300_000_000L,first)
        assertEquals(1_000_000_000L,second-first)
    }
    @Test fun outOfWindowWallOrImplausibleMonotonicCannotCreateFreshFix() {
        assertNull(fixElapsedNanos(0,wall,mono,wall))
        assertNull(fixElapsedNanos(mono+10_000_000L,wall,mono,wall))
        assertNull(fixElapsedNanos(wall*1_000_000,wall-5_001,mono,wall))
        assertNull(fixElapsedNanos(wall*1_000_000,wall+1000,mono,wall))
        assertNull(fixElapsedNanos(wall*1_000_000,0,mono,wall))
    }
}
