package cn.roadmeter.sensorsim

import org.junit.Assert.*
import org.junit.Test

class TestFramesTest {
    private fun word(p: ByteArray,i: Int)=(p[i].toInt() and 255) or ((p[i+1].toInt() and 255) shl 8)
    @Test fun pedallingWrapsCountersAndCoastingKeepsTheLastEventWhileHeartContinues() {
        val source = TestFrames()
        val frames = List(7) { source.step(false) }
        for ((a,b) in frames.zipWithNext()) {
            assertEquals(1,(word(b.first,4)-word(a.first,4)) and 65535)
            assertEquals(1024,(word(b.first,6)-word(a.first,6)) and 65535)
        }
        val old = frames.last().first
        val coast = source.step(true)
        assertEquals(0,word(coast.first,2))
        assertEquals(word(old,4),word(coast.first,4))
        assertEquals(word(old,6),word(coast.first,6))
        assertNotEquals(frames.last().second[1], coast.second[1])
        val restart = source.step(false).first
        assertEquals(2048,(word(restart,6)-word(old,6)) and 65535)
        assertEquals(32,word(restart,0))
    }
}
