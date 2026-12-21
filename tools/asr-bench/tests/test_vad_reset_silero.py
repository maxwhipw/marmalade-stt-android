"""The real Silero VAD over a level jump (#239): a sentence at -25 dBFS, then another 30 dB quieter with
no pause (LibriSpeech, tests/fixtures/librispeech). Without the model reset at each segment end, the
VAD covers none of the quieter sentence; with it, most of it (the first ~1.2 s stays lost, heard as
the minimum silence ending the louder segment). Measured 2026-12-19: 0.00 without, 0.65 with, for
the AGC stand-in and SoftAgc alike.

Needs the sherpa-onnx extension (a harness venv) and the app's bundled silero_vad.onnx; skipped
without them. A venv without patch 0014 fails here (silero_vad refuses it); with
ASRBENCH_VAD_WITHOUT_RESET=1 it runs the old VAD and fails the cover check."""

import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
MODEL = HERE.parents[2] / "app" / "src" / "main" / "assets" / "vad" / "silero_vad.onnx"
CLIPS = HERE / "fixtures" / "librispeech"

try:
    from asrbench.backends import native
    native()
    HAVE_SHERPA = True
except (ImportError, AttributeError, OSError):  # no sherpa_onnx (find_spec gives None) or its library won't load
    HAVE_SHERPA = False


@unittest.skipUnless(HAVE_SHERPA and MODEL.exists(), "needs a harness venv and the repo's bundled silero_vad.onnx")
class SileroLevelJumpTest(unittest.TestCase):
    def test_the_quieter_sentence_after_a_louder_one_is_detected(self):
        from asrbench.backends import SAMPLE_RATE, silero_vad
        from asrbench.level_jump import coverage, jump_clip, vad_segments
        from asrbench.run import load_audio
        from asrbench.session import agc, mic_hops

        vad = silero_vad(MODEL)
        loud = load_audio(str(CLIPS / "2830-3980-0040.flac"))
        quiet = load_audio(str(CLIPS / "2830-3980-0018.flac"))
        x, split = jump_clip(loud, quiet, 30)
        lead = 0.5
        start = int(lead * SAMPLE_RATE)
        for soft in (False, True):
            with self.subTest(soft_agc=soft):
                y = x if soft else agc(x)
                hops = [h for h, _ in mic_hops(y, 1.0, lead, soft)]
                cover = coverage(vad_segments(vad, hops), start + split, start + len(y))
                self.assertGreater(cover, 0.5)


if __name__ == "__main__":
    unittest.main()
