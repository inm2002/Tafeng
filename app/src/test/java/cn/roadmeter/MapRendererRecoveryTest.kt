package cn.roadmeter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class MapRendererRecoveryTest {
    @Test fun onlyTheFirstMapYieldsToAnImminentRecordingDeadline() {
        val clock = RecordingClock()
        assertEquals(30L, clock.take(30_001))
        val dueIn = clock.delayMs(30_632)
        assertEquals(368L, coldMapWaitMs(false, dueIn))
        assertEquals(0L, coldMapWaitMs(true, dueIn))
        assertEquals(0L, coldMapWaitMs(false, null))
        assertEquals(0L, coldMapWaitMs(false, clock.delayMs(30_015)))
        assertEquals(31L, clock.take(31_000))
    }

    @Test fun firstEvictionWaitsForForegroundThenAllowsOneRebuild() {
        val evicted=MapRendererRecovery().lost(0,crashed=false)
        assertEquals(MapRendererRecovery.Phase.WaitingForForeground,evicted.phase)
        assertSame(evicted,evicted.lost(0,crashed=false))
        val recovered=evicted.resume()
        assertEquals(MapRendererRecovery(1),recovered)
        assertSame(recovered,recovered.resume())
        val repeated=recovered.lost(1,crashed=false)
        assertEquals(MapRendererRecovery.Phase.NeedsRetry,repeated.phase)
        assertSame(repeated,repeated.resume())
        assertEquals(MapRendererRecovery(2),repeated.resume(manual=true))
    }

    @Test fun rendererCrashNeverAutomaticallyReloadsTheSameContent() {
        var recovery=MapRendererRecovery()
        repeat(5) { generation ->
            val crashed=recovery.lost(generation,crashed=true)
            assertEquals(MapRendererRecovery.Phase.NeedsRetry,crashed.phase)
            assertSame(crashed,crashed.resume())
            recovery=crashed.resume(manual=true)
            assertEquals(MapRendererRecovery(generation+1),recovery)
        }
    }

    @Test fun multipleMapsRecoverIndependentlyAndOldCallbacksDoNothing() {
        val history=MapRendererRecovery().lost(0,crashed=false)
        val live=MapRendererRecovery().lost(0,crashed=false).resume()
        assertEquals(MapRendererRecovery.Phase.WaitingForForeground,history.phase)
        assertSame(live,live.lost(0,crashed=true))
        assertEquals(MapRendererRecovery(1),history.resume())
    }
}
