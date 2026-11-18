package cn.roadmeter

import java.io.File
import java.util.zip.ZipFile
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Optional release check on the local Studio-produced sample (not an archive import test).
 * Exercises the production Kotlin planner and PCM renderer, with no Android audio driver. */
class VoicePackDeliveryParityTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun shippedPreviewMatchesPhoneRenderer() {
        val path = System.getenv("TAFENG_QA_VOICEPACK").orEmpty()
        assumeTrue("Set TAFENG_QA_VOICEPACK to a Studio-produced Chinese sample", path.isNotEmpty())
        ZipFile(File(path)).use { zip ->
            val root = temporary.root
            val keys = zip.entries().asSequence().map { it.name }.filter {
                VoicePackArchive.safePath(it) && it.startsWith("audio/")
            }.map { it.removePrefix("audio/").removeSuffix(".wav") }.toSet()
            val pack = VoicePackManifest("qa", "qa", "", "", 9999, 1,
                setOf("distance", "speed", "power", "heart_rate"), emptySet(),
                keys.associateWith { VoicePackClip(it, "$it.wav", 0L, "") })
            val plan = requireNotNull(VoicePackComposer.plan(VOICE_PACK_PREVIEW, pack))
            val used = plan.filterIsInstance<VoicePackPart.Clip>().map { it.id }.distinct()
            val clips = used.associateWith { id ->
                val file = File(root, "$id.wav")
                val entry = requireNotNull(zip.getEntry("audio/$id.wav"))
                require(entry.size in 44..(VOICE_PACK_RATE * 60L + 65536))
                zip.getInputStream(entry).use { input -> file.outputStream().use { input.copyTo(it) } }
                VoicePackClip(id, file.name, VoicePackWav.inspect(file).frames, VoicePackWav.sha256(file))
            }
            val output = File(root, "actual.wav")
            val frames = VoicePackWav.compose(root, pack.copy(clips = clips), plan, output)
            assertTrue(frames > VOICE_PACK_RATE)
            val preview = requireNotNull(zip.getEntry("audio/preview.summary.wav"))
            require(preview.size == output.length())
            assertArrayEquals(zip.getInputStream(preview).use { it.readBytes() }, output.readBytes())
        }
    }
}
