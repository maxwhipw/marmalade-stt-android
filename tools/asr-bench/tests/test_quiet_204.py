"""#204: quiet and pseudo-whispered sets, short pieces, the 1.2.3 SoftAgc and the report's letter check."""

import unittest

import numpy as np

from asrbench.quiet_sets import pink_noise, quiet_copy, short_chunks, whisperise
from asrbench.report_204 import _cyrillic, _foreign
from asrbench.session import SAMPLE_RATE, SOFT_AGC_1_2_3, SoftAgc, mic_hops, rms_db


def tone(seconds: float, db: float = -25.0, hz: float = 220.0) -> np.ndarray:
    t = np.arange(int(seconds * SAMPLE_RATE)) / SAMPLE_RATE
    return (np.sqrt(2) * 10 ** (db / 20) * np.sin(2 * np.pi * hz * t)).astype(np.float32)


class QuietSetsTest(unittest.TestCase):
    def test_pink_noise_level(self):
        self.assertAlmostEqual(rms_db(pink_noise(SAMPLE_RATE * 2, -70.0, seed=1)), -70.0, places=2)

    def test_quiet_copy_turns_down_from_normal_level(self):
        x = tone(2.0, db=-40.0)
        self.assertAlmostEqual(rms_db(quiet_copy(x, 0, None, seed=0)), -25.0, places=1)
        self.assertAlmostEqual(rms_db(quiet_copy(x, 30, None, seed=0)), -55.0, places=1)

    def test_whisperise_keeps_level_and_drops_the_tone(self):
        x = tone(1.0)
        y = whisperise(x, seed=3)
        self.assertAlmostEqual(rms_db(y), rms_db(x), delta=1.5)
        # A pure tone is all in one bin; the noise-excited copy spreads it.
        peak_share = lambda s: np.max(np.abs(np.fft.rfft(s)) ** 2) / np.sum(np.abs(np.fft.rfft(s)) ** 2)
        self.assertGreater(peak_share(x), 0.9)
        self.assertLess(peak_share(y), 0.5)

    def test_short_chunks_cut_in_pauses(self):
        gap = np.zeros(int(0.3 * SAMPLE_RATE), np.float32)
        x = np.concatenate([tone(1.0), gap, tone(1.5), gap, tone(5.0), gap, tone(0.3)])
        pieces = short_chunks(x)
        # Cut in the middles of the pauses: 1.0 s and 1.5 s phrases, the 5 s one left out (over 3 s), the
        # last one kept short.
        self.assertEqual([(round(a / SAMPLE_RATE, 2), round(b / SAMPLE_RATE, 2)) for a, b in pieces],
                         [(0.0, 1.14), (1.14, 2.94), (8.24, 8.7)])


class SoftAgc123Test(unittest.TestCase):
    def test_mic_hops_takes_soft_agc_arguments(self):
        quiet = tone(2.0, db=-65.0)
        now = [g for g, _ in mic_hops(quiet, 0.0, 0.0, soft_agc=True)]
        old = [g for g, _ in mic_hops(quiet, 0.0, 0.0, soft_agc=SOFT_AGC_1_2_3)]
        # Today's SoftAgc stops at +20 dB, 1.2.3's at +30.
        self.assertAlmostEqual(rms_db(np.concatenate(now)) - rms_db(quiet), SoftAgc.MAX_GAIN_DB, delta=0.5)
        self.assertAlmostEqual(rms_db(np.concatenate(old)) - rms_db(quiet), 30.0, delta=0.5)


class LettersTest(unittest.TestCase):
    def test_foreign_letters(self):
        self.assertFalse(_foreign("Zażółć gęślą jaźń, quiz Xavier."))
        self.assertTrue(_foreign("Chociaż még bajem"))  # Hungarian é
        self.assertTrue(_foreign("Hostý z aleatovany"))  # Slovak ý
        self.assertTrue(_foreign("Может не рассказать?"))
        self.assertTrue(_cyrillic("Может"))
        self.assertFalse(_cyrillic("może"))


if __name__ == "__main__":
    unittest.main()
