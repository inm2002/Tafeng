package cn.roadmeter

import java.util.ArrayDeque
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class GnssStatusSubscriptionTest {
    private class Queue:Executor {
        private val tasks=ArrayDeque<Runnable>()
        override fun execute(command:Runnable) { tasks.addLast(command) }
        fun drain() { while(tasks.isNotEmpty()) tasks.removeFirst().run() }
    }

    private val worker=Queue()
    private val main=Queue()
    private val log=mutableListOf<String>()
    private fun subscription()=GnssStatusSubscription<String>(worker,main,
        register={ id ->
            log.add("register $id")
            when(id) {
                "denied" -> throw SecurityException()
                "vendor" -> throw IllegalStateException()
                else -> id!="unsupported"
            }
        },
        unregister={ id ->
            log.add("remove $id")
            if(id=="revoked") throw SecurityException()
        },
        failed={ log.add("failed $it") })

    @Test fun cancelledStartDoesNotTouchPlatformAndReentrantStartsCoalesce() {
        val sky=subscription()
        sky.start("old")
        sky.stop()
        sky.start("new")
        sky.start("duplicate")
        assertTrue(log.isEmpty())
        worker.drain()
        assertEquals(listOf("register new"),log)
        assertEquals("new",sky.current)
        sky.stop()
        sky.stop()
        assertNull(sky.current)
        worker.drain()
        assertEquals(listOf("register new","remove new"),log)
    }

    @Test fun stopWhileRegisterIsInFlightReleasesOnlyTheOldCallback() {
        lateinit var sky:GnssStatusSubscription<String>
        sky=GnssStatusSubscription(worker,main,register={ id ->
            log.add("register $id")
            if(id=="old") {
                sky.stop()
                assertNull(sky.current)
                sky.start("new")
            }
            true
        },unregister={log.add("remove $it")},failed={fail()})
        sky.start("old")
        worker.drain()
        assertEquals(listOf("register old","remove old","register new"),log)
        assertEquals("new",sky.current)
    }

    @Test fun latePermissionDenialCannotInvalidateNewSubscription() {
        val sky=subscription()
        sky.start("denied")
        worker.drain()
        sky.stop()
        sky.start("new")
        worker.drain()
        main.drain()
        assertEquals("new",sky.current)
        assertEquals(listOf("register denied","register new"),log)
    }

    @Test fun failuresAreDispatchedToMainAndMayBeRetried() {
        val sky=subscription()
        for(id in listOf("denied","vendor","unsupported")) {
            sky.start(id)
            worker.drain()
            assertEquals(id,sky.current)
            main.drain()
            assertNull(sky.current)
            assertEquals("failed ${id=="denied"}",log.last())
        }
        sky.start("revoked")
        worker.drain()
        sky.stop()
        sky.start("new")
        worker.drain()
        assertEquals("new",sky.current)
        assertEquals("register new",log.last())
    }

    @Test(timeout=6000) fun blockedVendorRemovalCannotBlockCallerOrOvertakeNextRegister() {
        val executor=Executors.newSingleThreadExecutor()
        val ready=CountDownLatch(1)
        val removing=CountDownLatch(1)
        val release=CountDownLatch(1)
        val next=CountDownLatch(1)
        val sky=GnssStatusSubscription<String>(executor,main,register={
            if(it=="old") ready.countDown() else next.countDown()
            true
        },unregister={
            removing.countDown()
            release.await(4,TimeUnit.SECONDS)
        },failed={fail()})
        try {
            sky.start("old")
            assertTrue(ready.await(2,TimeUnit.SECONDS))
            sky.stop()
            assertTrue(removing.await(2,TimeUnit.SECONDS))
            assertNull(sky.current)
            sky.start("new")
            assertEquals("new",sky.current)
            assertEquals(1L,next.count)
            release.countDown()
            assertTrue(next.await(2,TimeUnit.SECONDS))
        } finally {
            release.countDown()
            executor.shutdownNow()
        }
    }
}
