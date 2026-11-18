package cn.roadmeter

import java.nio.ShortBuffer
import java.security.MessageDigest
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VoicePackDspTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun activeSpeechGainIgnoresPaddingProtectsPeaksAndDoesNotRaiseNoise() {
        fun padded(level: Int) = ShortArray(4800) { i ->
            if (i in 960 until 3360) (if (i % 2 == 0) level else -level).toShort() else 0
        }
        val soft = VoicePackDsp.prepare(padded(2200)) {}
        val loud = VoicePackDsp.prepare(padded(8000)) {}
        assertArrayEquals(loud, soft)
        assertEquals(360 + 2400 + 480, soft.size)
        assertEquals(4125, soft.maxOrNull()!!.toInt())
        val impulse = padded(2200).also { it[2001] = Short.MIN_VALUE }
        assertEquals(29204, VoicePackDsp.prepare(impulse) {}.maxOf { abs(it.toInt()) })
        val noise = padded(50)
        assertArrayEquals(noise, VoicePackDsp.prepare(noise) {})
        val withBreath = padded(4000).also { it.fill(80, 240, 720) }
        assertTrue(VoicePackDsp.prepare(withBreath) {}.contains(83.toShort())) // quiet consonant survives
    }

    @Test fun joinsSuppressStepsButNeverOverlapExplicitPauses() {
        val mix = ShortBuffer.allocate(3000)
        val joiner = VoicePackDsp.Joiner(mix)
        joiner.append(ShortArray(600) { 5000 }); joiner.append(ShortArray(600) { -5000 })
        joiner.pause(240); joiner.append(ShortArray(600) { 4000 }); joiner.finishPhrase()
        assertEquals(1968, mix.position())
        assertEquals(0, mix[0].toInt()); assertEquals(0, mix[1967].toInt())
        assertTrue((1128 until 1368).all { mix[it] == 0.toShort() })
        assertTrue((1 until mix.position()).maxOf { abs(mix[it] - mix[it-1]) } < 220)
    }

    @Test fun mobileRenderMatchesDesktopPcmIncludingOddLengthTailAndRepeatedSpeechWindows() {
        val ids = listOf("label.power", "h.2", "tail.18", "unit.watt")
        val pattern = intArrayOf(1,-1,2,-2,3,-3,4,-4)
        val clips = ids.mapIndexed { j, id ->
            val file = folder.newFile("$id.wav")
            val data = FloatArray(1200 + 2173 + 1680) { i ->
                if (i in 1200 until 3373) pattern[(i-1200)%8] * (700+j*500) / 32767f else 0f
            }
            VoiceAudio.writeWav(file, VoicePcm(data))
            VoicePackClip(id, file.name, data.size.toLong(), VoicePackWav.sha256(file))
        }.associateBy { it.id }
        val pack = VoicePackManifest("test","test","","",9999,1,setOf("power"),emptySet(),clips)
        val output = folder.newFile("test.wav")
        val plan = VoicePackComposer.plan("功率218瓦。",pack)!!
        assertEquals(12816L, VoicePackWav.compose(folder.root,pack,plan,output))
        val hash = MessageDigest.getInstance("SHA-256").digest(output.readBytes().drop(44).toByteArray())
        assertEquals("b993ba91251f7313511ac308ac90466b774e96607262ef335ac4d1d2de75c8ea",
            hash.joinToString("") { "%02x".format(it.toInt() and 255) })
    }
}
