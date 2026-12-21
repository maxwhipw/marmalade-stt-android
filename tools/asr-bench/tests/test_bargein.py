"""#194 barge-in bench: onset, the voice lab's echo meter, EER, levels and the seeded picks."""
import unittest

import numpy as np

from asrbench import bargein as B
from asrbench import speaker_check as SC


class BargeinTest(unittest.TestCase):
    def test_onset_is_the_first_frame_near_the_loudest(self):
        x = np.r_[np.full(8000, 1e-4), np.full(8000, 0.1)].astype(np.float32)
        self.assertEqual(B.onset_of(x), 8000)
        x[4000:4160] = 0.01  # 20 dB under the loudest: counts
        self.assertEqual(B.onset_of(x), 4000)

    def test_eer_matches_the_speaker_check_one(self):
        rng = np.random.default_rng(3)
        for _ in range(20):
            same, diff = rng.normal(0.6, 0.15, 60), rng.normal(0.1, 0.15, 400)
            e, t = B.eer(same, diff)
            self.assertAlmostEqual(e, SC.eer(same, diff), places=9)
            self.assertAlmostEqual(abs(np.mean(same < t) - np.mean(diff >= t)), min(
                abs(np.mean(same < u) - np.mean(diff >= u)) for u in np.r_[same, diff]), places=9)

    def test_echo_meter_finds_a_delayed_reply_and_not_unrelated_speech(self):
        rng = np.random.default_rng(5)
        n = (B.METER_WINDOW + B.METER_MAX_LAG) * B.METER_FRAME

        def speechy(seed):  # noise bursts with pauses, like speech's loudness
            r = np.random.default_rng(seed)
            env = np.repeat(r.uniform(0, 1, n // 1600) > 0.4, 1600) * r.uniform(0.05, 0.3, n)
            return (r.standard_normal(n) * env).astype(np.float32)

        ref = speechy(1)
        lag = 40 * B.METER_FRAME  # 0.8 s late
        mic = np.r_[np.zeros(lag), ref[:-lag]].astype(np.float32) + rng.standard_normal(n).astype(np.float32) * 1e-3
        self.assertGreater(B.echo_r(B.envelope_db(mic), B.envelope_db(ref)), 0.9)
        other = speechy(2)
        self.assertLess(B.echo_r(B.envelope_db(other), B.envelope_db(ref)), 0.6)
        quiet = B.envelope_db(np.full(n, 1e-6, np.float32))  # no reply speech: no estimate
        self.assertIsNone(B.echo_r(B.envelope_db(mic), quiet))

    def test_mix_sets_the_echo_ratio_and_scales_everything_alike_on_clipping(self):
        n = 16000
        rng = np.random.default_rng(7)
        p = {"target": (rng.standard_normal(n) * 0.05).astype(np.float32), "other": np.zeros(n, np.float32),
             "echo": (rng.standard_normal(n) * 0.05).astype(np.float32), "floor": np.zeros(n, np.float32)}
        p["echo"] *= np.float32(B.rms(p["target"]) / B.rms(p["echo"]))  # parts() gives the echo at ESR 0 dB
        y, g = B.mix(p, -10.0)
        self.assertEqual(g, 1.0)
        self.assertAlmostEqual(20 * np.log10(B.rms(y - p["target"]) / B.rms(p["target"])), -10.0, places=3)
        y, g = B.mix({**p, "echo": p["echo"] * 40}, 0.0)
        self.assertLess(g, 1.0)
        self.assertAlmostEqual(float(np.abs(y).max()), 0.95, places=5)
        self.assertIs(B.esr_of({"raw-lo": -4.0, "raw-hi": 3.0}, "none"), None)
        self.assertEqual(B.esr_of({"raw-lo": -4.0, "raw-hi": 3.0}, "aec-hi"), 3.0 - B.AEC_ERLE)
        self.assertEqual(B.esr_of({"raw-lo": -4.0, "raw-hi": 3.0}, "aec-lo"), -4.0 - B.AEC_ERLE)
        self.assertEqual(B.esr_of({"raw-lo": -4.0, "raw-hi": 3.0}, "raw-lo"), -4.0)

    def test_speaker_picks_are_seeded_and_disjoint(self):
        lengths = {f"/s/{i}.flac": (5 + i % 4) * B.SR for i in range(30)}
        load = lambda f: np.r_[np.zeros(1600), np.full(lengths[f] - 1600, 0.1)].astype(np.float32)
        enrol, picked = B.pick_speaker("ls-1", list(lengths), load)
        self.assertGreaterEqual(lengths[enrol], B.ENROL_MIN * B.SR)
        self.assertEqual(len(picked), B.PER_SPEAKER)
        self.assertNotIn(enrol, [f for f, _ in picked])
        self.assertTrue(all(on == 1600 for _, on in picked))
        self.assertEqual((enrol, picked), B.pick_speaker("ls-1", list(lengths), load))
        self.assertNotEqual(picked, B.pick_speaker("ls-2", list(lengths), load)[1])

    def test_si_sdr_is_scale_invariant(self):
        rng = np.random.default_rng(9)
        ref = rng.standard_normal(4000)
        est = 0.3 * ref + 0.03 * rng.standard_normal(4000)
        self.assertAlmostEqual(B.si_sdr(est, ref), B.si_sdr(5 * est, ref), places=6)
        self.assertGreater(B.si_sdr(est, ref), 15)

    def test_cell_stats_counts_every_impostor_score(self):
        rows = [{"spk": f"s{i % 3}", "own": [0.5, 0.2], "imp": [[0.1, 0.3, 0.0], [0.3, 0.0, 0.0]], "imp1": [0.1, 0.4]}
                for i in range(6)]
        s = B.cell_stats(rows, 1)
        self.assertEqual((s["n"], s["n_imp"]), (6, 18))
        self.assertAlmostEqual(s["fr"], 1.0)  # 0.2 < 0.29
        self.assertAlmostEqual(s["fa"], 6 / 18)
        self.assertAlmostEqual(B.cell_stats(rows, 1, "own", "imp1")["fa"], 1.0)


class PairedFlipsTest(unittest.TestCase):
    def test_counts_and_exact_p(self):
        a = [True, True, True, False, False, True]
        b = [False, False, True, True, False, False]
        x, y, p = B.paired_flips(a, b)
        self.assertEqual((x, y), (3, 1))
        self.assertAlmostEqual(p, 2 * (1 + 4) / 16)  # two-sided binomial, n 4, k 1
        self.assertEqual(B.paired_flips([True], [True]), (0, 0, 1.0))


if __name__ == "__main__":
    unittest.main()
