"""report_267: the paired difference and the audit's lossless rule."""
import unittest

import numpy as np

from asrbench.report_267 import compare, difference, other_script, verdict

NONE = {"empty": 0, "runaway": 0, "script": 0}


def row(i, ref, hyp, lang="vi"):
    return {"id": str(i), "lang": lang, "ref": ref, "hyp": hyp}


def cell(lo, hi, lang="hi", after=NONE):
    return {"lang": lang, "lo": lo, "hi": hi, "failures": [NONE, after]}


class Report267Test(unittest.TestCase):
    def test_difference_is_variant_minus_shipped(self):
        d = difference([(np.zeros(50), np.ones(50), np.full(50, 10.0))])
        self.assertEqual((d["base"], d["var"], d["diff"], d["lo"], d["hi"]), (0, 10, 10, 10, 10))

    def test_compare_pairs_by_id_and_refuses_unfinished_runs(self):
        base = [row(1, "một hai", "một hai"), row(2, "ba bốn", "ba bốn")]
        c, _ = compare(base, [row(2, "ba bốn", "ba năm"), row(1, "một hai", "một hai")])
        self.assertEqual((c["n"], c["changed"], c["diff"]), (2, 1, 25))
        with self.assertRaises(SystemExit):
            compare(base, base[:1])

    def test_characters_are_counted_where_the_languages_bar_does(self):
        base, var = [row(1, "தமிழ் நாடு", "தமிழ் நாடு", "ta")], [row(1, "தமிழ் நாடு", "தமிழ் நாட", "ta")]
        d = compare(base, var, characters=True)[0]["diff"]
        self.assertTrue(0 < d < 20, d)  # one of about ten characters, not one of two words

    def test_verdict(self):
        ok = {"fleurs-hi": cell(-0.5, 0.9)}
        self.assertEqual(verdict(ok, {"WER": cell(-0.1, 0.2)}, ["hi"]), [])
        self.assertEqual(verdict({"fleurs-hi": cell(0.1, 0.9)}, {}, ["hi"]), ["fleurs-hi clearly worse"])
        self.assertEqual(verdict({"fleurs-hi": cell(-0.5, 1.2)}, {}, ["hi"]), ["hi: could be +1.20 worse"])
        self.assertEqual(verdict(ok, {"CER": cell(0.01, 0.2)}, []), ["pooled CER clearly worse"])
        self.assertEqual(verdict(ok, {}, ["ar"]), ["ar: no FLEURS cell"])
        self.assertEqual(verdict({"fleurs-hi": cell(-1, 0, after=NONE | {"empty": 1})}, {}, ["hi"]), ["empty texts 0 -> 1"])

    def test_other_script(self):
        self.assertTrue(other_script("hello there", "hi"))
        for text, lang in (("नमस्ते hi", "hi"), ("", "hi"), ("カタカナ", "ja"), ("தமிழ்", "ta"), ("jambo", "sw")):
            self.assertFalse(other_script(text, lang))


if __name__ == "__main__":
    unittest.main()
