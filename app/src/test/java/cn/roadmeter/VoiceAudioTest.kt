package cn.roadmeter

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class VoiceAudioTest {
    @get:Rule val folder=TemporaryFolder()
    private fun tone(seconds:Int=1)=FloatArray(VOICE_SAMPLE_RATE*seconds) { i -> (.3*sin(2*PI*440*i/VOICE_SAMPLE_RATE)).toFloat() }
    private fun expectRejected(action:()->Unit) {
        try { action();fail("Invalid audio should be rejected") } catch(_:IllegalArgumentException) { }
    }
    @Test fun referenceWavRoundTripPreservesMonoSamplesWithinQuantizationError() {
        val file=folder.newFile("reference.wav");val source=tone(2)
        VoiceAudio.writeWav(file,VoicePcm(source))
        assertEquals(44L+source.size*2,file.length())
        val actual=VoiceAudio.readWav(file)
        assertEquals(VOICE_SAMPLE_RATE,actual.sampleRate)
        assertEquals(source.size,actual.samples.size)
        assertTrue(source.indices.all {abs(source[it]-actual.samples[it])<.00005f})
        val quality=VoiceAudio.inspect(actual.samples)
        assertEquals(2.0,quality.durationSec,0.0)
        assertTrue(quality.rms>.1f)
    }
    @Test fun readerRejectsNonPcmStereoOrWrongDataChunkInsteadOfMisreadingThem() {
        val original=folder.newFile("original.wav")
        VoiceAudio.writeWav(original,VoicePcm(tone()))
        listOf(20 to 3,22 to 2,32 to 4).forEach { (offset,value) ->
            val altered=folder.newFile("bad-$offset.wav")
            val bytes=original.readBytes();ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putShort(offset,value.toShort())
            altered.writeBytes(bytes)
            expectRejected {VoiceAudio.readWav(altered)}
        }
        val missing=folder.newFile("missing-data.wav")
        missing.writeBytes(original.readBytes().also {it[36]='J'.code.toByte()})
        expectRejected {VoiceAudio.readWav(missing)}
    }
    @Test fun readerRejectsTruncationOddLengthAndEmptySamples() {
        val original=folder.newFile("reference.wav")
        VoiceAudio.writeWav(original,VoicePcm(tone()))
        val truncated=folder.newFile("truncated.wav");truncated.writeBytes(original.readBytes().dropLast(10).toByteArray())
        expectRejected {VoiceAudio.readWav(truncated)}
        val odd=folder.newFile("odd.wav");odd.writeBytes(original.readBytes().also {
            ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putInt(40,24001)
        })
        expectRejected {VoiceAudio.readWav(odd)}
        val empty=folder.newFile("empty.wav");empty.writeBytes(original.readBytes().copyOf(44).also {
            ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putInt(4,36).putInt(40,0)
        })
        expectRejected {VoiceAudio.readWav(empty)}
    }
    @Test fun silenceAndNonFiniteSamplesCannotBeUsedAsReference() {
        expectRejected {VoiceAudio.inspect(FloatArray(VOICE_SAMPLE_RATE))}
        expectRejected {VoiceAudio.inspect(floatArrayOf())}
        expectRejected {VoiceAudio.inspect(tone().also {it[50]=Float.NaN})}
        expectRejected {VoiceAudio.inspect(tone().also {it[50]=Float.POSITIVE_INFINITY})}
        assertTrue(VoiceAudio.inspect(FloatArray(VOICE_SAMPLE_RATE) {.999f}).warnings.any {it.contains("破音")})
    }
    @Test fun wavWriterRejectsInvalidRateAndNonFiniteSamples() {
        val file=folder.newFile("invalid.wav")
        expectRejected {VoiceAudio.writeWav(file,VoicePcm(tone(),0))}
        expectRejected {VoiceAudio.writeWav(file,VoicePcm(tone().also {it[1]=Float.NaN}))}
        expectRejected {VoiceAudio.writeWav(file,VoicePcm(tone().also {it[1]=Float.POSITIVE_INFINITY}))}
    }
    @Test fun resamplingMaintainsDurationAndHandlesEmptyInput() {
        val source=FloatArray(48000) {i -> (.3*sin(2*PI*220*i/48000)).toFloat()}
        val resampled=VoiceAudio.resample(source,48000,24000)
        assertEquals(24000,resampled.size)
        assertTrue(resampled.all {it.isFinite() && abs(it)<=.31f})
        assertEquals(0,VoiceAudio.resample(floatArrayOf(),48000,24000).size)
        expectRejected {VoiceAudio.resample(source,0,24000)}
    }
}
