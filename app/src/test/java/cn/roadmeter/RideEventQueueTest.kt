package cn.roadmeter

import org.junit.Assert.*
import org.junit.Test

class RideEventQueueTest {
    private val queue = RideEventQueue()
    private fun next(at: Long) = queue.next(at, { true }, { _, _ -> true })

    @Test fun allSevenRuntimePhrasesResolveToTheirEstablishedPackClips() {
        val events = RideVoiceEvent.entries.map { it.clip }.toSet()
        val clips = events.associate { event ->
            val id = "event.$event"
            id to VoicePackClip(id, "audio/$id.wav", 2_400, "0".repeat(64))
        }
        val pack = VoicePackManifest("events", "事件", "", "", 9_999, 1, emptySet(), events, clips)
        for (event in RideVoiceEvent.entries) {
            val expected = listOf(VoicePackPart.Clip("event.${event.clip}"))
            assertEquals(expected, VoicePackComposer.plan(event.phrase, pack))
            assertNull(VoicePackComposer.plan(event.phrase, pack.copy(events=emptySet())))
            assertFalse(VoicePackComposer.systemText(event.phrase, "ja-JP").isNullOrBlank())
        }
    }

    @Test fun pauseAndResumeSupersedeDelayedStateAndOnlyPlayOnce() {
        queue.offer(RideVoiceEvent.Start, 100)
        queue.offer(RideVoiceEvent.Pause, 200)
        assertEquals(RideVoiceEvent.Pause, next(210))
        assertNull(next(220))
        queue.offer(RideVoiceEvent.Pause, 500)
        queue.offer(RideVoiceEvent.Resume, 900)
        assertEquals(RideVoiceEvent.Resume, next(901))
        queue.offer(RideVoiceEvent.Pause, 1_000)
        queue.offer(RideVoiceEvent.Resume, 1_100, enabled=false)
        assertNull(next(1_100))
    }

    @Test fun staleLapAndReplacedRideAreNotReplayed() {
        queue.offer(RideVoiceEvent.Lap, 100)
        assertNull(next(13_000))
        queue.offer(RideVoiceEvent.Lap, 15_000)
        queue.offer(RideVoiceEvent.Start, 16_000)
        assertEquals(RideVoiceEvent.Start, next(16_001))
        assertNull(next(16_002))
    }

    @Test fun retriesQuickRecoveryAndMutedDevicesDoNotRepeatDisconnects() {
        queue.offer(RideVoiceEvent.PowerDisconnected, 100, "meter")
        queue.offer(RideVoiceEvent.HeartDisconnected, 105, "hr")
        assertEquals(RideVoiceEvent.HeartDisconnected, queue.next(120, { true }, { _, address -> address == "hr" }))
        queue.offer(RideVoiceEvent.HeartDisconnected, 1_000, "hr")
        assertNull(next(1_000))
        queue.offer(RideVoiceEvent.PowerDisconnected, 1_300, "meter")
        assertNull(queue.next(1_300, { it.setting != disconnectVoiceKey }, { _, _ -> true }))
        queue.offer(RideVoiceEvent.HeartDisconnected, 32_000, "hr")
        assertEquals(RideVoiceEvent.HeartDisconnected, next(32_000))
        queue.clear()
        queue.offer(RideVoiceEvent.HeartDisconnected, 32_500, "hr")
        assertEquals(RideVoiceEvent.HeartDisconnected, next(32_500))
    }
}
