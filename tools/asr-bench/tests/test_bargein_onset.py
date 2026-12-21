"""#195 barge-in onset: the voice lab's sustained-speech rule, block flags and the latency summaries."""
import unittest

import numpy as np

from asrbench import bargein as B
from asrbench import bargein_onset as O

T, F = True, False


class FakeVad:
    """Probability = 1 when the window holds any sample above 0.5, else 0; logs the windows it saw."""

    def __init__(self):
        self.seen = []

    def reset(self):
        self.seen = []

    def prob(self, w):
        self.seen.append(len(w))
        return 1.0 if np.max(np.abs(w)) > 0.5 else 0.0


class TriggersTest(unittest.TestCase):
    def test_three_voiced_blocks_trigger_at_the_third(self):
        self.assertEqual(O.triggers([F, T, T, T, F]), [(1, 3)])
        self.assertEqual(O.t_end((1, 3)), 0.4)

    def test_gaps_up_to_200_ms_keep_the_candidate(self):
        self.assertEqual(O.triggers([T, F, F, T, T]), [(0, 4)])  # 200 ms unvoiced: not more than ONSET_GAP

    def test_more_than_200_ms_unvoiced_drops_it(self):
        self.assertEqual(O.triggers([T, T, F, F, F, T, F]), [])
        self.assertEqual(O.triggers([T, T, F, F, F, T, T, T]), [(5, 7)])

    def test_starts_again_after_a_trigger(self):
        self.assertEqual(O.triggers([T] * 7), [(0, 2), (3, 5)])
        self.assertEqual(O.triggers([]), [])


class BlockFlagsTest(unittest.TestCase):
    def test_a_window_counts_in_the_block_that_completes_it(self):
        x = np.zeros(3 * O.BLOCK, np.float32)
        x[1540:1560] = 1.0  # inside window 3 (1536-2048), which block 1 completes
        vad = FakeVad()
        self.assertEqual(O.block_flags(vad, x), [F, T, F])
        self.assertEqual(len(vad.seen), (3 * O.BLOCK) // O.WINDOW)  # windows run on across blocks
        x = np.zeros(3 * O.BLOCK, np.float32)
        x[1000:1010] = 1.0  # window 1 (512-1024) completes in block 0
        self.assertEqual(O.block_flags(FakeVad(), x), [T, F, F])

    def test_only_whole_blocks(self):
        self.assertEqual(len(O.block_flags(FakeVad(), np.zeros(O.BLOCK * 2 + 700, np.float32))), 2)


class SummaryTest(unittest.TestCase):
    def test_latency_and_early_triggers(self):
        pre = B.PRE
        start = int(pre * 10)  # PRE in blocks
        self.assertEqual(O.speech_outcome([[2, 4]]), (None, True))  # 0.5 s: before the speaker
        lat, early = O.speech_outcome([[2, 4], [start, start + 2]])
        self.assertAlmostEqual(lat, 0.3)
        self.assertTrue(early)
        # a run that began before the speaker's block isn't theirs, even if it ends after they start
        self.assertEqual(O.speech_outcome([[start - 1, start + 1]]), (None, True))
        lat, early = O.speech_outcome([[start - 1, start + 1], [start + 2, start + 4]])
        self.assertAlmostEqual(lat, 0.5)
        self.assertTrue(early)
        rows = [{"k": [[start, start + 2]]}, {"k": [[start + 1, start + 5]]}, {"k": []}, {"k": [[1, 3]]}]
        c = O.latency_cell(rows, "k")
        self.assertAlmostEqual(c["never"], 0.5)
        self.assertAlmostEqual(c["early"], 0.25)
        self.assertAlmostEqual(c["med"], 0.45)
        self.assertAlmostEqual(O.latency_cell(rows, "k", window=0.4)["trig"], 0.25)  # a window cuts the late one
        late = [{**r, "lead": pre + 0.05} for r in rows]  # the speaker 50 ms into the block
        self.assertAlmostEqual(O.latency_cell(late, "k")["med"], 0.4)

    def test_lead_is_seeded_inside_one_block(self):
        leads = [O.lead_of(f"t{i}") for i in range(200)]
        self.assertTrue(all(B.PRE <= v < B.PRE + 0.1 for v in leads))
        self.assertEqual(O.lead_of("t1"), O.lead_of("t1"))
        self.assertGreater(len(set(leads)), 150)
        self.assertAlmostEqual(O.per_minute([{"k": [[0, 2], [5, 7]]}, {"k": []}], "k"), 2 / (2 * B.STREAM / 60))

    def test_voiced_span(self):
        x = np.r_[np.zeros(1600), np.full(4800, 0.1), np.zeros(3200)].astype(np.float32)
        self.assertEqual(O.voiced_span(x), (1600, 6400))


class ArmEchoTest(unittest.TestCase):
    def test_media_is_flat_and_call_starts_late_with_a_low_band_first_second(self):
        rng = np.random.default_rng(2)
        e = (rng.standard_normal(int(B.STREAM * B.SR)) * 0.1).astype(np.float32)
        m = O.arm_echo(e, "media")
        self.assertAlmostEqual(20 * np.log10(B.rms(m) / B.rms(e)), O.FLOOR_DB, places=3)
        c = O.arm_echo(e, "call-s1")
        at = int(O.REPLY_AT * B.SR)
        self.assertFalse(np.any(c[:at]))
        after = c[at + B.SR:]
        np.testing.assert_allclose(after, e[B.SR: B.SR + len(after)] * np.float32(10 ** (O.FLOOR_DB / 20)), rtol=1e-5)
        s1 = c[at: at + B.SR]
        self.assertAlmostEqual(20 * np.log10(B.rms(s1) / B.rms(e)), O.LOW_DB, delta=1.0)  # the low band dominates
        spec = np.abs(np.fft.rfft(s1)) ** 2
        f = np.fft.rfftfreq(len(s1), 1 / B.SR)
        self.assertGreater(spec[f < O.LOW_HZ].sum() / spec.sum(), 0.9)


class PartsLevelTest(unittest.TestCase):
    def test_a_given_level_sets_the_noise_and_echo_not_the_clip(self):
        import tempfile
        from pathlib import Path

        from scipy.io import wavfile

        with tempfile.TemporaryDirectory() as d:
            rng = np.random.default_rng(4)
            src, rir = (str(Path(d) / n) for n in ("c.wav", "r.wav"))
            wavfile.write(src, B.SR, (rng.standard_normal(B.SR) * 0.01).astype(np.float32))
            wavfile.write(rir, B.SR, np.r_[1.0, np.zeros(99)].astype(np.float32))

            class A:
                x = (rng.standard_normal(20 * B.SR) * 0.2).astype(np.float32)
                playing = np.ones(20 * B.SR, bool)

            t = {"src": src, "onset": 0, "echo": {"start": 0, "rir": rir}}
            p = B.parts(t, "clean", A)
            self.assertAlmostEqual(B.rms(p["echo"]), B.rms(p["target"][int(B.PRE * B.SR):][: B.SR]), places=4)
            q = B.parts({**t, "level": 0.04}, "clean", A)
            self.assertAlmostEqual(B.rms(q["echo"]), 0.04, places=4)
            np.testing.assert_array_equal(p["target"], q["target"])


if __name__ == "__main__":
    unittest.main()
