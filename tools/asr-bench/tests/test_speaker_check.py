"""#187 speaker check: speaker labels, folds, impostor picks and the threshold arithmetic."""
import unittest

import numpy as np

from asrbench import speaker_check as SC


def row(rid: str, set_name: str, partner: str = "/p.wav", cell: str = "clean") -> dict:
    return {"id": f"{cell}/{rid}", "cell": cell, "set": set_name, "partner": partner}


class SpeakerCheckTest(unittest.TestCase):
    def test_speakers_come_from_the_reader_or_the_meeting_speaker(self):
        self.assertEqual(SC.speaker_of(row("ls-clean-908-157963-0024", "ls-clean")), "ls-908")
        self.assertEqual(SC.speaker_of(row("ami-ihm-AMI_EN2002c_H03_MEE073_0072240_0072566", "ami-ihm")), "ami-MEE073")
        self.assertIsNone(SC.speaker_of(row("dictation-d01", "dictation")))

    def test_impostor_is_another_speaker_of_the_same_corpus_and_fold(self):
        rows = [row(f"ls-clean-{s}-1-{u}", "ls-clean", f"/{s}-{u}.wav") for s in range(100, 140) for u in range(2)]
        rows.append(row("ami-ihm-AMI_X_H00_MEE001_1_2", "ami-ihm"))
        for r in rows[:10]:
            imp = SC.impostor_of(r, rows)
            self.assertEqual(imp["set"], r["set"])
            self.assertNotEqual(SC.speaker_of(imp), SC.speaker_of(r))
            self.assertEqual(SC.fold_of(SC.speaker_of(imp)), SC.fold_of(SC.speaker_of(r)))
            self.assertEqual(imp, SC.impostor_of(r, rows))  # seeded: the same pick every run
        self.assertIsNone(SC.impostor_of(rows[-1], rows))  # the only AMI speaker has no impostor

    def test_threshold_lets_through_at_most_the_asked_share(self):
        diff = np.linspace(-1, 1, 200)
        for fa in (0.0, 0.05, 0.1):
            t = SC.threshold_at(diff, fa)
            self.assertLessEqual(np.mean(diff >= t), fa + 1e-9)
            self.assertGreater(np.mean(diff >= t - 2e-6), fa - 1 / len(diff))  # and no stricter than needed

    def test_wespeaker_features_are_mean_subtracted(self):
        try:
            import kaldi_native_fbank as knf
        except ImportError:
            self.skipTest("kaldi_native_fbank not installed")
        x = np.random.default_rng(3).standard_normal(16_000).astype(np.float32) * 0.1
        f = SC.wespeaker_fbank(knf, x)
        self.assertEqual(f.shape, (98, 80))  # 25 ms frames every 10 ms
        np.testing.assert_allclose(f.mean(0), 0, atol=1e-4)

    def test_eer_of_separable_and_identical_scores(self):
        self.assertEqual(SC.eer(np.array([0.8, 0.9]), np.array([0.1, 0.2])), 0.0)
        self.assertAlmostEqual(SC.eer(np.linspace(0, 1, 101), np.linspace(0, 1, 101)), 0.5, delta=0.02)


if __name__ == "__main__":
    unittest.main()
