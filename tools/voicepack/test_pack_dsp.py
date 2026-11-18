import array
import hashlib
import sys
import tempfile
import unittest
from pathlib import Path

from pack_core import compose, read_pcm, write_pcm
from pack_dsp import Joiner, prepare


class VoicePackDspTests(unittest.TestCase):
    def test_gain_is_gated_and_peak_limited(self):
        def padded(level):
            return array.array('h', [0]*960 + [level,-level]*1200 + [0]*1440)
        quiet, loud = prepare(padded(2200)), prepare(padded(8000))
        self.assertEqual(quiet, loud)
        self.assertEqual(360 + 2400 + 480, len(quiet))
        self.assertEqual(4125, max(quiet))
        impulse = padded(2200)
        impulse[2001] = -32768
        self.assertEqual(29204, max(map(abs, prepare(impulse))))
        self.assertEqual(padded(50), prepare(padded(50)))

    def test_short_joins_and_silence(self):
        mix = Joiner()
        for n in (1, 2, 3, 4, 5, 10, 31):
            mix.append(prepare(array.array('h', [0] * n)))
            mix.pause(24)
        mix.finish_phrase()
        self.assertEqual(sum((1, 2, 3, 4, 5, 10, 31)) + 7*24, len(mix.pcm))
        self.assertFalse(any(mix.pcm))

    def test_preview_matches_mobile_pcm(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            paths = {}
            pattern = (1, -1, 2, -2, 3, -3, 4, -4)
            for j, key in enumerate(('label.power', 'h.2', 'tail.18', 'unit.watt')):
                pcm = array.array('h', [0]*1200 + [pattern[i % 8]*(700+j*500) for i in range(2173)] + [0]*1680)
                paths[key] = root / (key + '.wav')
                write_pcm(paths[key], pcm)
            output = root / 'preview.wav'
            compose(paths, [('power', '218')], output)
            result = read_pcm(output)
            self.assertEqual(12816, len(result))
            if sys.byteorder != 'little':
                result.byteswap()
            self.assertEqual('b993ba91251f7313511ac308ac90466b774e96607262ef335ac4d1d2de75c8ea',
                             hashlib.sha256(result.tobytes()).hexdigest())


if __name__ == '__main__':
    unittest.main()
