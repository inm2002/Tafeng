package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class RideMessageWindowTest {
    @Test fun duplicateIsSuppressedButChangedTextIsNew() {
        val window=RideMessageWindow()
        assertTrue(window.accept("same",1000))
        assertFalse(window.accept("same",2000))
        assertTrue(window.accept("changed",2001))
        assertTrue(window.accept("same",32000))
    }
    @Test fun historyIsBoundedAndClockResetDoesNotBlockFutureMessages() {
        val window=RideMessageWindow()
        repeat(65) {assertTrue(window.accept("$it",1000))}
        assertTrue(window.accept("0",1001))
        assertTrue(window.accept("0",10))
    }
}
