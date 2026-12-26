package cn.roadmeter

import java.util.ArrayDeque
import org.junit.Assert.*
import org.junit.Test

class RecordingWritesTest {
    private val running=Checkpoint(17,10_000,21_999,11_999,10_360,44.1,6.0,2,
        1,10_000,0,0,0.0,"recording",true)

    @Test fun blockedIoDoesNotBlockCallerOrConfirmPauseEarly() {
        val disk = ArrayDeque<Runnable>()
        val ui = ArrayDeque<Runnable>()
        val queue = RecordingWriteQueue(disk::addLast, ui::addLast)
        val writes = RecordingWrites(running)
        val events = mutableListOf<String>()
        queue.execute { events.add("sample") }
        queue.boundary(writes, { events.add("pause") }) {
            assertNull(it)
            assertFalse(queue.pending)
            events.add("confirmed")
        }
        assertTrue(queue.pending)
        assertTrue(events.isEmpty())
        disk.removeFirst().run()
        disk.removeFirst().run()
        assertEquals(listOf("sample", "pause"), events)
        assertTrue(queue.pending)
        assertThrows(IllegalStateException::class.java) {
            queue.boundary(writes, { fail() }) { fail() }
        }
        ui.removeFirst().run()
        assertEquals(listOf("sample", "pause", "confirmed"), events)
    }

    @Test fun failedSampleCancelsPendingFinishBeforeAnySideEffect() {
        val disk = ArrayDeque<Runnable>()
        val queue = RecordingWriteQueue(disk::addLast, Runnable::run)
        val writes = RecordingWrites(running)
        val failure = IllegalStateException("disk full")
        var error: RuntimeException? = null
        queue.execute { writes.save(running) { throw failure } }
        queue.boundary(writes, { fail("finish must not run") }) { error = it }
        while (disk.isNotEmpty()) disk.removeFirst().run()
        assertSame(failure, error)
        assertSame(running, writes.committed)
        assertNull(writes.failure)
        assertFalse(queue.pending)
    }

    @Test fun transactionFailureDoesNotConfirmOrPreventRecovery() {
        val queue = RecordingWriteQueue(Runnable::run, Runnable::run)
        val writes = RecordingWrites(running)
        val failure = IllegalStateException("lap insert failed")
        queue.boundary(writes, { writes.save(running.copy(lapNumber=2)) { throw failure } }) {
            assertSame(failure, it)
        }
        assertSame(running, writes.committed)
        queue.boundary(writes, { writes.interrupt { _, _ -> } }) { assertNull(it) }
        assertEquals("recovery", writes.committed?.state)
    }

    @Test fun aReusedIdOrDifferentRideCannotAdvanceTheCheckpoint() {
        for(next in listOf(running.copy(start=running.start+1),running.copy(id=running.id+1))) {
            val writes=RecordingWrites(running)
            assertFalse(writes.save(next) { fail("unrelated ride must not be written") })
            assertSame(running,writes.committed)
            assertNotNull(writes.takeFailure())
        }
    }

    @Test fun finishingIsTerminalEvenIfALateTickOrSecondSaveArrives() {
        val writes=RecordingWrites(running)
        val saved=running.copy(state="saved")
        var saves=0
        assertTrue(writes.save(saved) { saves++ })
        for(late in listOf(saved,running)) {
            assertFalse(writes.save(late) { saves++ })
            assertNotNull(writes.takeFailure())
            assertSame(saved,writes.committed)
        }
        assertEquals(1,saves)
    }

    @Test fun failedSampleStopsQueuedTicksAndSaveUntilTheMainThreadHandlesTheFailure() {
        val writes=RecordingWrites(running)
        val stored=running.copy(last=23_000,elapsedMs=13_000,activeMs=11_361,distance=47.8)
        assertTrue(writes.save(stored) {})
        val failure=IllegalStateException("disk full")
        val next=stored.copy(last=24_000,elapsedMs=14_000,activeMs=12_361,distance=52.0)
        assertFalse(writes.save(next) { throw failure })
        assertFalse(writes.save(next.copy(last=25_000)) { fail("later tick skipped") })
        assertFalse(writes.save(next.copy(state="saved")) { fail("no partial finish") })
        assertSame(stored,writes.committed)
        assertSame(failure,writes.takeFailure())
        assertNull(writes.takeFailure())
        assertTrue(writes.interrupt { c,event ->
            assertEquals(stored.copy(state="recovery"),c)
            assertEquals(RideEvent(stored.last,false,"interrupted"),event)
        })
    }

    @Test fun failedStartupMarkerCanBeRetriedExactlyOnceAtTheLastDurableTimestamp() {
        val writes=RecordingWrites(running)
        assertFalse(writes.interrupt { _,_ -> error("unavailable") })
        assertSame(running,writes.committed)
        assertNotNull(writes.takeFailure())
        val events=mutableListOf<RideEvent>()
        repeat(3) {
            assertTrue(writes.interrupt { c,event ->
                assertEquals(running.copy(state="recovery"),c)
                events.add(event)
            })
        }
        assertEquals(listOf(RideEvent(21_999,false,"interrupted")),events)
        assertEquals(running.copy(state="recovery"),writes.committed)
    }

    @Test fun failedResumeAndFinishKeepThePausedRideAndDoNotInventAnotherStop() {
        for(state in listOf("paused","autoPaused","recovery")) {
            val paused=running.copy(state=state)
            val writes=RecordingWrites(paused)
            for(target in listOf("recording","saved")) {
                assertFalse(writes.save(paused.copy(state=target,segment=3)) { error("transaction rolled back") })
                assertNotNull(writes.takeFailure())
                assertTrue(writes.interrupt { _,_ -> fail("already stopped") })
                assertSame(paused,writes.committed)
            }
            val saved=paused.copy(state="saved")
            assertTrue(writes.save(saved) {})
            assertSame(saved,writes.committed)
        }
    }

    @Test fun failedLapCannotIncrementTheDisplayedLapOrLoseItsAccumulatedTime() {
        val writes=RecordingWrites(running)
        val next=running.copy(lapNumber=2,lapStart=running.last,lapElapsed=running.elapsedMs,
            lapDistance=running.distance,lapActive=running.activeMs)
        assertFalse(writes.save(next) { error("lap insert failed") })
        assertNotNull(writes.takeFailure())
        assertTrue(writes.interrupt { _,_ -> })
        assertEquals(running.copy(state="recovery"),writes.committed)
    }
}
