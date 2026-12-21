"""asrbench.token_rate and report_108 (#108): Whisper's BPE token count, the language lists, the script check."""

import base64
import re
import tempfile
import unittest
from pathlib import Path

from asrbench.report_108 import cut, script_class
from asrbench.token_rate import TURBO_FLEURS, WHISPER_MULTILINGUAL, WhisperBpe

ENGINE_RATINGS = Path(__file__).resolve().parents[3] / "app/src/main/java/app/marmalade/stt/install/EngineRatings.kt"


def toy_bpe(pieces: list[bytes]) -> WhisperBpe:
    """Every single byte, then `pieces` in merge order (rank = id)."""
    vocab = [bytes([b]) for b in range(256)] + pieces
    with tempfile.TemporaryDirectory() as d:
        path = Path(d) / "tokens.txt"
        path.write_text("".join(f"{base64.b64encode(p).decode()} {i}\n" for i, p in enumerate(vocab)))
        return WhisperBpe(path)


class TokenRateTest(unittest.TestCase):
    def test_count_merges_by_rank(self):
        bpe = toy_bpe([b"ab", b"abc", b" ab"])
        self.assertEqual(bpe.count("abc"), 1)  # a+b, then ab+c
        self.assertEqual(bpe.count("abd"), 2)  # ab, d
        self.assertEqual(bpe.count("abc abc"), 3)  # abc, then " abc" as " " + abc (no " abc" token)
        # A Bengali letter is 3 UTF-8 bytes, and a byte-level BPE with no merges for it pays all 3.
        self.assertEqual(bpe.count("ক"), 3)

    def test_fleurs_languages_are_turbos(self):
        self.assertEqual(TURBO_FLEURS["zh"], "cmn_hans_cn")
        self.assertEqual(TURBO_FLEURS["bn"], "bn_in")
        self.assertNotIn("ga", TURBO_FLEURS)  # Irish: in FLEURS, not in Whisper
        self.assertTrue(set(TURBO_FLEURS) <= WHISPER_MULTILINGUAL)

    @unittest.skipUnless(ENGINE_RATINGS.exists(), "needs the repo checkout around tools/asr-bench")
    def test_whisper_languages_are_the_apps(self):
        body = re.search(r"WHISPER_MULTILINGUAL = setOf\((.*?)\)", ENGINE_RATINGS.read_text(), re.S).group(1)
        self.assertEqual(WHISPER_MULTILINGUAL, set(re.findall(r'"([a-z]+)"', body)))

    def test_script_class(self):
        self.assertEqual(script_class("তরকারি হচ্ছে ভেষজ", "bn"), "own")
        self.assertEqual(script_class("જોદ્ય એટી શત્ત নাই", "bn"), "Gujarati")
        self.assertEqual(script_class("torkari hocche", "bn"), "Latin")
        self.assertEqual(script_class(" ... ", "bn"), "empty")
        self.assertEqual(script_class("เพื่อให้ได้", "lo"), "Thai")
        self.assertEqual(script_class("அவர்களின் USOC's", "ta"), "mixed")

    def test_cut_counts_the_decoders_own_limit(self):
        self.assertTrue(cut(224, 223))
        self.assertFalse(cut(224, 200))
        self.assertTrue(cut(900, 441))  # a budget past what the decoder holds stops at 443


if __name__ == "__main__":
    unittest.main()
