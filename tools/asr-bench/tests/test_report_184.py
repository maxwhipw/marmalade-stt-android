"""#184: report_184's fold is the app's IndicScripts rule (the same cases as IndicScriptsTest)."""

import json
import tempfile
import unittest
from pathlib import Path

from asrbench.report_184 import fold, report, rows_from_bench

HERE = Path(__file__).resolve().parents[3]


class FoldTest(unittest.TestCase):
    def test_the_apps_cases(self):
        self.assertEqual(fold("सर्व प्रतम महभारत", "gu"), "સર્વ પ્રતમ મહભારત")
        self.assertEqual(fold("ಎಂತ", "te"), "ఎంత")
        self.assertEqual(fold("చట్టం", "kn"), "ಚಟ್ಟಂ")
        self.assertEqual(fold("नमस्ते।", "gu"), "નમસ્તે।")  # the danda stays
        self.assertEqual(fold("खग", "ta"), "खग")  # Tamil has no kha or ga
        self.assertEqual(fold("یہ اردو ہے", "gu"), "یہ اردو ہے")
        self.assertEqual(fold("नमस्ते", "ur"), "नमस्ते")
        self.assertEqual(fold("खाना கடை", "ta"), "खाना கடை")  # a run moves whole or not at all
        self.assertEqual(fold("कृष्ण नमसते", "pa"), "कृष्ण ਨਮਸਤੇ")
        self.assertEqual(fold("ਪੰਜਾਬ", "gu"), "ਪੰਜਾਬ")  # tippi: each script's own sign
        self.assertEqual(fold("ਪੱਕਾ", "gu"), "ਪੱਕਾ")
        self.assertEqual(fold("ज़", "ml"), "ज़")  # Malayalam's 0x3C is a virama
        self.assertEqual(fold("रवि", "as"), "ৰৱি")
        self.assertEqual(fold("राम", "bn"), "রাম")
        for text, lang in (("ౘా", "ne"), ("বৎসর", "ne"), ("ಹೞೆ", "ml"), ("ക഼", "kn")):  # not the same letter there
            self.assertEqual(fold(text, lang), text)
        self.assertEqual(fold("ಕ಼", "te"), "క఼")
        self.assertEqual(fold("शहर", "pa"), "\u0a38\u0a3c\u0a39\u0a30")  # NFC after the move
        self.assertEqual(fold("\u0a28\u0a3c", "ne"), "\u0929")
        self.assertEqual(fold("खा\u200cना", "ta"), "खा\u200cना")  # joiners stay in the run
        self.assertEqual(fold("खा\u200cना", "gu"), "ખા\u200cના")

    def test_blocks_match_the_app(self):
        kt = (HERE / "textproc/src/main/kotlin/app/marmalade/stt/textproc/IndicScripts.kt").read_text()
        from asrbench.report_184 import BLOCKS
        for lang, block in BLOCKS.items():
            self.assertIn(f'"{lang}" to 0x{block:04X}', kt, lang)

    def test_bench_json_rows_and_report(self):
        with tempfile.TemporaryDirectory() as d:
            d = Path(d)
            (d / "gu001.txt").write_text("સર્વ પ્રથમ\n")
            (d / "gu002.txt").write_text("છે\n")
            (d / "b.json").write_text(json.dumps({"turns": [{"decodes": [
                {"clip": "gu001", "text": "सर्व प्रथम"}, {"clip": "gu002", "text": "છે"},
                {"clip": "gu001", "text": "repeat ignored"}, {"clip": "gujarat", "text": "not a clip of the set"}]}]}))
            rows = rows_from_bench(d / "b.json", d, "gu")
            self.assertEqual([r["hyp"] for r in rows], ["सर्व प्रथम", "છે"])
            out = report("b gu", rows)
            self.assertIn("1 texts changed", out)
            self.assertIn("CER", out)


if __name__ == "__main__":
    unittest.main()
