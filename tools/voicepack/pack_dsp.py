"""24 kHz mono PCM playback DSP. Mirror VoicePackDsp.kt, including integer rounding."""
import array
import math

WINDOW = 240
EDGE = 72


def prepare(pcm: array.array) -> array.array:
    if not pcm:
        raise ValueError("空白音频")
    levels = []
    peak = 0
    for i in range(0, len(pcm), WINDOW):
        block = pcm[i:i + WINDOW]
        peak = max(peak, max(block), -min(block))
        levels.append(math.sqrt(sum(x*x for x in block) / len(block)))
    strongest = max(levels)
    if strongest < 256:
        return pcm
    trim_gate = max(6, strongest * 0.006)
    voiced = [w for w, value in enumerate(levels) if value >= trim_gate]
    start = max(0, voiced[0] * WINDOW - 360)
    end = min(len(pcm), (voiced[-1] + 1) * WINDOW + 480)
    level_gate = max(64, strongest * 0.1)
    energy, frames = 0.0, 0
    for w, value in enumerate(levels):
        if value >= level_gate:
            n = min(WINDOW, len(pcm) - w * WINDOW)
            energy += value * value * n
            frames += n
    gain = min(2, max(0.25, 4125 / math.sqrt(energy / frames)), 29204 / peak)
    return array.array('h', (math.floor(x * gain + 0.5) for x in pcm[start:end]))


def _edge(length):
    return min(EDGE, length // 4)


def _weight(i, length):
    t = 0.5 if length == 1 else i / (length - 1)
    return t * t * (3.0 - 2.0 * t)

def _quiet_edge(length, sample):
    n = 0
    while n < min(length, WINDOW * 8) and abs(sample(n)) <= 32:
        n += 1
    return n if WINDOW <= n < length else 0


class Joiner:
    def __init__(self):
        self.pcm = array.array('h')
        self.previous_length = 0
        self.inserted_silence = 0

    def append(self, pcm):
        if self.inserted_silence:
            trim = min(self.inserted_silence, _quiet_edge(len(pcm), pcm.__getitem__))
            if trim:
                del self.pcm[-trim:]
            self.inserted_silence = 0
        n = min(_edge(self.previous_length), _edge(len(pcm)))
        end = len(self.pcm)
        for i in range(n):
            w = _weight(i, n)
            pos = end - n + i
            self.pcm[pos] = math.floor(self.pcm[pos] * (1.0 - w) + pcm[i] * w + 0.5)
        self.pcm.extend(pcm[n:])
        if not self.previous_length:
            for i in range(_edge(len(pcm))):
                self.pcm[end+i] = math.floor(pcm[i] * _weight(i, _edge(len(pcm))) + 0.5)
        self.previous_length = len(pcm)

    def finish_phrase(self):
        fade = _edge(self.previous_length)
        for i in range(fade):
            self.pcm[-i-1] = math.floor(self.pcm[-i-1] * _weight(i, fade) + 0.5)
        self.previous_length = 0

    def pause(self, frames):
        if frames:
            tail = _quiet_edge(self.previous_length, lambda i: self.pcm[-1-i])
            self.finish_phrase()
            self.inserted_silence = max(0, frames - tail)
            self.pcm.extend(array.array('h', [0]) * self.inserted_silence)
