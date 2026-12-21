"""session.SoftAgc against the app's SoftAgc.kt, and #170's variants (needs the venv)."""

import json
import unittest

import numpy as np

from asrbench import cleanup as C
from asrbench.session import SoftAgc
from asrbench.softagc_parity import FIXTURE, HOP, digest, python_out, streams


def run(x: np.ndarray, **kw) -> np.ndarray:
    g = SoftAgc(**kw)
    return np.concatenate([g.process(x[i:i + HOP].copy()) for i in range(0, len(x), HOP)])


def hop_gains_db(x: np.ndarray, y: np.ndarray) -> np.ndarray:
    """Each hop's gain in dB; 0 for an all-zero hop (the syllable envelope has gaps)."""
    return np.array([20 * np.log10(np.abs(y[i:i + HOP]).max() / np.abs(x[i:i + HOP]).max())
                     if np.abs(x[i:i + HOP]).max() > 0 else 0.0 for i in range(0, len(x), HOP)])


class KotlinParityTest(unittest.TestCase):
    def test_matches_the_kotlin_outputs(self):
        # Hashes of SoftAgc.kt's own output on the same streams (softagc_parity --write): bit-exact.
        want = json.loads(FIXTURE.read_text())
        self.assertEqual(want["hop"], HOP)
        for name, x in streams().items():
            with self.subTest(name):
                self.assertEqual(digest(python_out(x)), want["sha256"][name])

    def test_default_is_the_shipped_variant(self):
        # #176 shipped #170's agc-r03m20 as the defaults.
        for name, x in streams().items():
            np.testing.assert_array_equal(run(x, **C.AGC_VARIANTS["agc-r03m20"]), python_out(x))
            np.testing.assert_array_equal(run(x, below_speech=None, release=0.3, max_gain=20.0), python_out(x))

    def test_pause_gain_rises_slowly_and_stops_at_20_db(self):
        # #176: after speech, a quiet pause's gain rises at most 0.3 dB/s and never past +20 dB.
        rng = np.random.default_rng(176)
        speech = (rng.standard_normal(HOP) * 10 ** (-30 / 20)).astype(np.float32)
        floor = (rng.standard_normal(600 * HOP) * 10 ** (-70 / 20)).astype(np.float32)
        x = np.concatenate([speech, floor])
        y = run(x)
        rms_db = lambda h: 20 * np.log10(np.sqrt(np.mean(h.astype(np.float64) ** 2)))
        g = np.array([rms_db(y[i:i + HOP]) - rms_db(x[i:i + HOP]) for i in range(0, len(x), HOP)])
        self.assertAlmostEqual(g[0], 10.0, delta=0.01)  # the hop's RMS is -30 dBFS within noise
        self.assertLessEqual(np.diff(g).max(), 0.03 + 1e-6)
        self.assertLessEqual(g.max(), 20.0 + 1e-6)
        self.assertAlmostEqual(g[100], 13.0, delta=0.01)  # 10 s into the pause
        self.assertAlmostEqual(g[-1], 20.0, delta=0.01)


OLD = C.AGC_VARIANTS["agc-r3m30"]  # SoftAgc before #176, which #170's variants were compared against


class VariantTest(unittest.TestCase):
    def setUp(self):
        self.x = streams()["background"]  # user at -25 dBFS 2 s, background at -45 for 8 s, user, background

    def test_the_old_gain_lifts_the_background_to_the_user(self):
        g = hop_gains_db(self.x, run(self.x, **OLD))
        # 3 dB/s release: by the end of the 8 s background stretch the gain is near +25 dB.
        self.assertGreater(g[int(9.9 * 10)], 20)
        # The shipped gain (#176) has risen only 2.4 dB over the user's 5 dB by then.
        self.assertLess(hop_gains_db(self.x, python_out(self.x))[int(9.9 * 10)], 8)

    def test_below_speech_caps_the_pause_gain(self):
        today = hop_gains_db(self.x, run(self.x, **OLD))
        for d in (0.0, 6.0, 12.0):
            g = hop_gains_db(self.x, run(self.x, below_speech=d, **OLD))
            if d >= 6:  # the user's own speech, whose hops vary by less than d: no change
                np.testing.assert_allclose(g[5:20], today[5:20], atol=1e-4)
            # In the background stretch the gain rises at most d dB (+ the memory's 0.5 dB/s) over the user's.
            self.assertLess(g[25:100].max(), today[5:20].max() + d + 0.5 * 10 + 1)
            self.assertLess(g[99], today[99])

    def test_below_speech_leaves_quiet_speech_at_full_gain(self):
        # A quiet talker never raises the memory far enough to bind: identical to today.
        x = streams()["quiet"]
        for d in (6.0, 12.0):
            np.testing.assert_array_equal(run(x, below_speech=d), python_out(x))
            np.testing.assert_array_equal(run(x, below_speech=d, **OLD), run(x, **OLD))

    def test_slower_release_and_lower_max_gain(self):
        today = hop_gains_db(self.x, run(self.x, **OLD))
        self.assertLess(hop_gains_db(self.x, run(self.x, release=1.0, max_gain=30.0))[99], today[99] - 10)
        self.assertLessEqual(hop_gains_db(self.x, run(self.x, max_gain=20.0, release=3.0)).max(), 20 + 1e-4)

    def test_every_bench_variant_is_a_candidate(self):
        for name, kw in C.AGC_VARIANTS.items():
            self.assertTrue(C.known(name))
            self.assertTrue(C.known(name + "+df3-al6"))
            SoftAgc(**kw)
        self.assertFalse(C.known("agc-nope"))
        self.assertTrue(C.known("vl-live+df3-al6"))
        for chain in ("df3-al6+agc-r03m20", "df3-al6+softagc", "agc-m20+none"):  # a gain step after another step
            self.assertFalse(C.known(chain), chain)


if __name__ == "__main__":
    unittest.main()
