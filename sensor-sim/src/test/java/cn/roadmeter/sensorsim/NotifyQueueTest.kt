package cn.roadmeter.sensorsim

import org.junit.Assert.*
import org.junit.Test

class NotifyQueueTest {
    private val queue = NotifyQueue<Pair<String,String>, String> { it.first }
    @Test fun aTimedOutPeerCannotClearOrAcknowledgeAnotherPeersNotifications() {
        queue.add("A" to "power")
        queue.add("A" to "heart")
        queue.add("B" to "heart")
        assertEquals("A" to "power",queue.next())
        assertNull(queue.next())
        assertTrue(queue.discardPeer("A"))
        assertEquals("B" to "heart",queue.next())
        assertNull(queue.complete("A"))
        assertFalse(queue.discardPeer("A"))
        assertEquals("B" to "heart",queue.complete("B"))
        assertTrue(queue.idle)
        queue.add("A" to "new subscription")
        assertEquals("A" to "new subscription",queue.next())
    }
    @Test fun explicitStopClearsOutstandingAndQueuedPackets() {
        queue.add("A" to "power")
        queue.add("B" to "heart")
        queue.next()
        queue.clear()
        assertTrue(queue.idle)
        assertNull(queue.complete("A"))
        assertNull(queue.next())
    }
}
