package cn.roadmeter

import java.nio.ShortBuffer
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Playback-only processing of 24 kHz mono PCM; never changes installed samples or hashes.
 * Keep constants, rounding and window boundaries in sync with tools/voicepack/pack_dsp.py. */
internal object VoicePackDsp {
    private const val WINDOW = VOICE_PACK_RATE / 100 // 10 ms
    private const val EDGE = VOICE_PACK_RATE * 3 / 1000

    fun prepare(samples: ShortArray, cancelled: () -> Unit): ShortArray {
        require(samples.isNotEmpty())
        val levels = DoubleArray((samples.size + WINDOW - 1) / WINDOW)
        var peak = 0
        for (w in levels.indices) {
            if (w % 32 == 0) cancelled()
            val start = w * WINDOW
            val end = minOf(start + WINDOW, samples.size)
            var energy = 0L
            for (i in start until end) {
                val x = samples[i].toInt()
                peak = maxOf(peak, abs(x))
                energy += x.toLong() * x
            }
            levels[w] = sqrt(energy.toDouble() / (end - start))
        }
        val strongest = levels.maxOrNull()!!
        // Leave silence / near-silent room tone alone rather than amplifying it into a syllable.
        if (strongest < 256.0) return samples
        val trimGate = maxOf(6.0, strongest * 0.006)
        val start = maxOf(0, levels.indexOfFirst { it >= trimGate } * WINDOW - 360) // protect 15 ms of attack
        val end = minOf(samples.size, (levels.indexOfLast { it >= trimGate } + 1) * WINDOW + 480)
        val levelGate = maxOf(64.0, strongest * 0.1)
        var energy = 0.0
        var frames = 0
        for (w in levels.indices) if (levels[w] >= levelGate) {
            val n = minOf(WINDOW, samples.size - w * WINDOW)
            energy += levels[w] * levels[w] * n
            frames += n
        }
        // One gain for the whole recording preserves its internal dynamics; no pumping or clipping.
        val gain = minOf((4125.0 / sqrt(energy / frames)).coerceIn(0.25, 2.0), 29204.0 / peak)
        return ShortArray(end - start) { i ->
            if (i % 8192 == 0) cancelled()
            (samples[start + i] * gain).roundToInt().toShort()
        }
    }

    private fun edge(length: Int) = minOf(EDGE, length / 4)
    private fun weight(i: Int, length: Int): Double {
        val t = if (length == 1) 0.5 else i.toDouble() / (length - 1)
        return t * t * (3.0 - 2.0 * t)
    }

    /** [out] is bounded up front by raw plan duration. Only overlap clips with no explicit pause. */
    class Joiner(private val out: ShortBuffer) {
        private var previousLength = 0
        private var insertedSilence = 0

        // Count only sustained room-level samples. A zero crossing in a consonant is not a pause.
        private inline fun quietEdge(length: Int, sample: (Int) -> Short): Int {
            var n = 0
            while (n < minOf(length, WINDOW * 8) && abs(sample(n).toInt()) <= 32) n++
            return if (n >= WINDOW && n < length) n else 0
        }

        fun append(pcm: ShortArray) {
            if (insertedSilence > 0) {
                val lead = quietEdge(pcm.size) { pcm[it] }
                out.position(out.position() - minOf(lead, insertedSilence))
                insertedSilence = 0
            }
            val n = minOf(edge(previousLength), edge(pcm.size))
            val end = out.position()
            for (i in 0 until n) {
                val w = weight(i, n)
                val p = end - n + i
                out.put(p, (out.get(p) * (1.0 - w) + pcm[i] * w).roundToInt().toShort())
            }
            out.put(pcm, n, pcm.size - n)
            if (previousLength == 0) for (i in 0 until edge(pcm.size)) {
                out.put(end + i, (pcm[i] * weight(i, edge(pcm.size))).roundToInt().toShort())
            }
            previousLength = pcm.size
        }

        fun finishPhrase() {
            val end = out.position()
            val fade = edge(previousLength)
            for (i in 0 until fade) {
                val p = end - 1 - i
                out.put(p, (out.get(p) * weight(i, fade)).roundToInt().toShort())
            }
            previousLength = 0
        }

        fun pause(frames: Int) {
            if (frames == 0) return
            val end = out.position()
            val tail = quietEdge(previousLength) { out[end - 1 - it] }
            finishPhrase()
            insertedSilence = (frames - tail).coerceAtLeast(0)
            out.position(end + insertedSilence)
        }
    }
}
