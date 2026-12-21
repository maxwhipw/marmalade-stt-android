"""Cohere Transcribe 2's pipeline pieces (#199): prompt ids, detokenisation, front-end shapes, token budget.

The ONNX export's parity with PyTorch is checked by tools/cohere2/export_onnx.py
on real clips (it needs torch); these need numpy and, for the front-end,
kaldi-native-fbank (in the harness venv).
"""

import tempfile
import unittest
from pathlib import Path

import numpy as np

from asrbench import cohere2 as C

try:
    import kaldi_native_fbank  # noqa: F401
    HAVE_KNF = True
except ImportError:
    HAVE_KNF = False

# tokenizer.json's ids for the symbols the tests use (the 2B and Nano share the vocabulary).
IDS = {"<unk>": 0, "<|nospeech|>": 1, "<pad>": 2, "<|endoftext|>": 3, "<|startoftranscript|>": 4, "<|pnc|>": 5,
       "<|startofcontext|>": 7, "<|unklang|>": 21, "<|ar|>": 28, "<|zh|>": 50, "<|en|>": 62, "<|de|>": 76,
       "<|verbatim|>": 221, "<|clean|>": 222, "▁the": 527, "lo": 1089, "▁Hello": 10073, "▁": 13764}


def vocab() -> C.Vocab:
    """A 16384-symbol tokens.txt with the real ids above, the byte-fallback block at 255..510, fillers elsewhere."""
    syms = [f"x{i}" for i in range(16384)]
    for i in range(256):
        syms[255 + i] = f"<0x{i:02X}>"
    for s, i in IDS.items():
        syms[i] = s
    with tempfile.TemporaryDirectory() as d:
        p = Path(d) / "tokens.txt"
        p.write_text("".join(f"{s} {i}\n" for i, s in enumerate(syms)), encoding="utf-8")
        return C.Vocab.load(p)


class Prompt(unittest.TestCase):
    def test_matches_samples_json(self):
        # tests/samples.json of the model repo: "decoder_prompt_ids": [13764, 7, 4, 5, 221, 28] for ar, verbatim.
        self.assertEqual(vocab().prompt("ar"), [13764, 7, 4, 5, 221, 28])
        self.assertEqual(vocab().prompt("ar", "clean"), [13764, 7, 4, 5, 222, 28])

    def test_auto_language_is_unklang(self):
        self.assertEqual(vocab().prompt(""), [13764, 7, 4, 5, 221, 21])

    def test_rejects_unknown(self):
        with self.assertRaises(ValueError):
            vocab().prompt("hi")
        with self.assertRaises(ValueError):
            vocab().prompt("en", "tidy")


class Decode(unittest.TestCase):
    def test_leading_mark_is_a_space_and_text_is_stripped(self):
        self.assertEqual(vocab().decode([10073, 527]), "Hello the")
        self.assertEqual(vocab().decode([1089, 527]), "lo the")

    def test_byte_fallback_joins_utf8(self):
        self.assertEqual(vocab().decode([10073, 13764, 255 + 0xC3, 255 + 0xA9]), "Hello é")

    def test_special_tokens_dropped(self):
        self.assertEqual(vocab().decode([1, 10073, 3, 0, 2]), "Hello")

    def test_reads_tokens_txt_ids(self):
        v = vocab()
        self.assertEqual(v.ids["<|endoftext|>"], 3)
        self.assertEqual(len(v.symbols), 16384)
        self.assertIn(21, v.special)
        self.assertNotIn(13764, v.special)


class Budget(unittest.TestCase):
    def test_rate_and_cap(self):
        self.assertEqual(C.token_budget(16_000 * 10, 506), 110)
        self.assertEqual(C.token_budget(16_000 * 60, 506), 506)
        # Greek on FLEURS runs at 6.8 tokens/s: more than sherpa v1's 6 per second.
        self.assertGreater(C.token_budget(16_000 * 25, 506), 25 * 6.8)


@unittest.skipUnless(HAVE_KNF, "kaldi-native-fbank not installed")
class Features(unittest.TestCase):
    def test_frame_counts(self):
        x = np.random.default_rng(0).standard_normal(16_000 + 123).astype(np.float32) * 0.1
        self.assertEqual(C.features(x, "sherpa").shape, ((len(x) + 80) // 160, 128))
        self.assertEqual(C.features(x, "fixed").shape, (len(x) // 160, 128))
        self.assertEqual(C.features(x, "cohere").shape, (len(x) // 160, 128))

    def test_normalised_per_bin(self):
        x = np.random.default_rng(1).standard_normal(32_000).astype(np.float32) * 0.1
        for frontend, ddof in (("sherpa", 0), ("cohere", 1)):  # population vs sample variance
            f = C.features(x, frontend)
            np.testing.assert_allclose(f.mean(axis=0), 0, atol=1e-4)
            np.testing.assert_allclose(f.std(axis=0, ddof=ddof), 1, atol=1e-3)

    def test_cohere_log_guard_and_zero_padding(self):
        # Digital silence before the speech: log(0 + 2^-24) there, not knf's log(FLT_EPSILON) floor.
        x = np.random.default_rng(4).standard_normal(16_000).astype(np.float32) * 0.1
        x[:4000] = 0
        f = C.features(x, "cohere")
        self.assertEqual(len(np.unique(f[2:20, 5])), 1)  # constant over the silent frames
        self.assertLess(float(f[2:20, 5].max()), float(f[40:, 5].min()))

    def test_frontends_differ(self):
        x = np.random.default_rng(2).standard_normal(16_000).astype(np.float32) * 0.1
        a, b = C.features(x, "sherpa"), C.features(x, "fixed")
        self.assertGreater(float(np.abs(a[:len(b)] - b).max()), 0.01)
        o = C.fbank_options("fixed")
        self.assertEqual(o.frame_opts.window_type, "hanning")
        self.assertEqual(o.mel_opts.high_freq, 0)
        self.assertEqual(C.fbank_options("sherpa").mel_opts.high_freq, -400)

    def test_digital_silence_has_no_signal(self):
        self.assertFalse(C.has_signal(C.features(np.zeros(16_000, np.float32))))
        x = np.random.default_rng(3).standard_normal(16_000).astype(np.float32)
        x[:8000] *= 0.001
        self.assertTrue(C.has_signal(C.features(x)))


class Engines(unittest.TestCase):
    def test_ids(self):
        self.assertIn("cohere-transcribe-2-0-int8", C.ENGINES)
        self.assertIn("cohere-transcribe-2-0-nano-fp32", C.ENGINES)
        self.assertTrue(all(e.family == C.COHERE2 and e.takes_language_hint for e in C.ENGINES.values()))


if __name__ == "__main__":
    unittest.main()
