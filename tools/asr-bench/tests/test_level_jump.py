"""asrbench.level_jump (#239): the clip builder and scoring, and the check that refuses a VAD
built without sherpa patch 0014."""

import os
import unittest
from pathlib import Path
from unittest import mock

import numpy as np

from asrbench import level_jump as L
from asrbench.backends import VAD_RESET_PATCH, VAD_WITHOUT_RESET_ENV, require_vad_reset

PATCHES = Path(__file__).resolve().parents[3] / "third_party/patches"
SR = 16_000


def tone(seconds: float, dbfs: float, f: float = 440.0) -> np.ndarray:
    t = np.arange(int(seconds * SR)) / SR
    return (np.sqrt(2) * 10 ** (dbfs / 20) * np.sin(2 * np.pi * f * t)).astype(np.float32)


def padded(x: np.ndarray, before: float, after: float, floor_db: float = -90.0) -> np.ndarray:
    rng = np.random.default_rng(1)
    n = lambda s: (rng.standard_normal(int(s * SR)) * 10 ** (floor_db / 20)).astype(np.float32)
    return np.concatenate([n(before), x, n(after)])


class TrimTest(unittest.TestCase):
    def test_keeps_the_speech_and_50_ms_either_side(self):
        x = padded(tone(1.0, -30), 0.5, 0.7)
        y = L.trim(x)
        self.assertAlmostEqual(len(y) / SR, 1.1, delta=0.03)
        self.assertGreater(L.at_dbfs(y, -25).max(), 0)

    def test_keeps_a_quiet_word_within_35_db(self):
        x = np.concatenate([tone(1.0, -20), np.zeros(SR, np.float32), tone(0.5, -50)])
        self.assertGreater(len(L.trim(padded(x, 0.3, 0.3))) / SR, 2.5)


class JumpClipTest(unittest.TestCase):
    def test_levels_and_split(self):
        loud, quiet = padded(tone(2.0, -40), 0.4, 0.4), padded(tone(1.5, -10, 300), 0.2, 0.6)
        for drop in L.DROPS_DB:
            with self.subTest(drop=drop):
                x, split = L.jump_clip(loud, quiet, drop)
                a, b = x[:split], x[split:]
                db = lambda s: 10 * np.log10(np.mean(np.square(s, dtype=np.float64)))
                self.assertAlmostEqual(db(a), L.LOUD_DBFS, delta=0.01)
                self.assertAlmostEqual(db(b), L.LOUD_DBFS - drop, delta=0.01)
                self.assertAlmostEqual(split / SR, 2.1, delta=0.03)  # no pause added


class ScoringTest(unittest.TestCase):
    def test_coverage(self):
        self.assertEqual(L.coverage([(0, 100)], 100, 200), 0.0)
        self.assertEqual(L.coverage([(0, 150), (180, 100)], 100, 200), 0.7)
        self.assertEqual(L.coverage([], 100, 200), 0.0)

    def test_kept(self):
        self.assertEqual(L.kept("The crust is thick. The hospital, has.", "The hospital has"), 1.0)
        self.assertAlmostEqual(L.kept("The crust is thick.", "Muhammad was deeply interested"), 0.0)
        self.assertEqual(L.kept("anything", ""), 1.0)

    def test_budget_covers_every_drop(self):
        self.assertEqual(set(L.BUDGET), set(L.DROPS_DB))


class VadResetBuildTest(unittest.TestCase):
    """A VAD from a build without patch 0014's reset_model is refused, unless the old VAD is asked for."""

    class Module:
        def __init__(self, has_reset_model: bool):
            self.VoiceActivityDetector = type("V", (), {"reset_model": lambda self: None} if has_reset_model else {})

    def test_refuses_a_build_without_reset_model(self):
        with mock.patch.dict(os.environ, {VAD_WITHOUT_RESET_ENV: ""}), self.assertRaises(SystemExit) as e:
            require_vad_reset(self.Module(False))
        self.assertIn(VAD_WITHOUT_RESET_ENV, str(e.exception.code))

    def test_allows_one_when_asked_or_patched(self):
        with mock.patch.dict(os.environ, {VAD_WITHOUT_RESET_ENV: "1"}):
            require_vad_reset(self.Module(False))
        with mock.patch.dict(os.environ, {VAD_WITHOUT_RESET_ENV: ""}):
            require_vad_reset(self.Module(True))

    @unittest.skipUnless(PATCHES.is_dir(), "needs the repo checkout around tools/asr-bench")
    def test_the_patch_is_in_the_repo(self):
        self.assertTrue((PATCHES / VAD_RESET_PATCH).is_file())


if __name__ == "__main__":
    unittest.main()
