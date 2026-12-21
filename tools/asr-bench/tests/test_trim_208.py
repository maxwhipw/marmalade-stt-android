"""#208: GigaAM's decodes keep 0.2 s of the quiet after the last word (backends.trim_trailing_quiet), as the app's
NearSilence.trimTrailingQuiet; the app's constant and the harness's match."""

import re
import unittest
from pathlib import Path

import numpy as np

from asrbench import engines as E
from asrbench.backends import SAMPLE_RATE, TRAILING_QUIET_KEEP_SAMPLES, trim_trailing_quiet

BACKENDS = Path(__file__).resolve().parents[3] / "app/src/main/java/app/marmalade/stt/speech/SherpaBackends.kt"


def word_then_pause(tail_s: float) -> np.ndarray:
    word = (0.35 * np.sin(2 * np.pi * 220 * np.arange(SAMPLE_RATE) / SAMPLE_RATE)).astype(np.float32)
    floor = (np.random.default_rng(14).standard_normal(int(tail_s * SAMPLE_RATE)) * 3.16e-4).astype(np.float32)
    return np.concatenate([word, floor])


class TrimTrailingQuiet(unittest.TestCase):
    def test_keeps_the_word_and_0_2_s_of_the_pause(self):
        self.assertEqual(len(trim_trailing_quiet(word_then_pause(1.0), TRAILING_QUIET_KEEP_SAMPLES)), SAMPLE_RATE + 3_200)

    def test_a_short_pause_and_a_quiet_word_stay(self):
        x = word_then_pause(0.1)
        self.assertEqual(len(trim_trailing_quiet(x, 3_200)), len(x))
        quiet = (0.035 * np.sin(2 * np.pi * 300 * np.arange(8_000) / SAMPLE_RATE)).astype(np.float32)
        y = np.concatenate([word_then_pause(0.0), quiet, np.zeros(16_000, np.float32)])
        self.assertEqual(len(trim_trailing_quiet(y, 3_200)), SAMPLE_RATE + 8_000 + 3_200)
        self.assertEqual(len(trim_trailing_quiet(np.zeros(100, np.float32), 3_200)), 100)

    def test_only_gigaam_trims(self):
        self.assertEqual({e.id for e in E.ENGINES + E.CANDIDATES if e.trims_trailing_quiet},
                         {"gigaam-v4-rnnt", "gigaam-multilingual-v2-rnnt"})

    @unittest.skipUnless(BACKENDS.exists(), "needs the repo checkout around tools/asr-bench")
    def test_keep_is_the_apps(self):
        app = re.search(r"TRAILING_QUIET_KEEP_SAMPLES = ([0-9_]+)", BACKENDS.read_text()).group(1)
        self.assertEqual(TRAILING_QUIET_KEEP_SAMPLES, int(app.replace("_", "")))


if __name__ == "__main__":
    unittest.main()
