"""#209: report_209's lost/won word count and its stand-in for the app's filler rule."""

import unittest

from asrbench.report_209 import lost_won, remove_fillers, report


def row(i: str, ref: str, hyp: str, lang: str = "en") -> dict:
    return {"id": i, "ref": ref, "hyp": hyp, "lang": lang}


class Report209Test(unittest.TestCase):
    def test_lost_and_won_count_reference_words_each_side_gets_right(self):
        v = row("a", "the cat sat on the mat", "the cat sat on the mat")
        c = row("a", "the cat sat on the mat", "the cat sat the mat")
        self.assertEqual((1, 0), lost_won(v, c))
        self.assertEqual((0, 1), lost_won(c, v))
        # A filler verbatim wrote and clean dropped is no reference word: nothing lost.
        self.assertEqual((0, 0), lost_won(row("b", "so we go", "so um we go"), row("b", "so we go", "so we go")))

    def test_cjk_counts_characters(self):
        v = row("z", "我们今天去公园", "我们今天去公园", "zh")
        c = row("z", "我们今天去公园", "我们去公园", "zh")
        self.assertEqual((2, 0), lost_won(v, c))

    def test_filler_rule_takes_whole_fillers_only(self):
        self.assertEqual("So we go.", remove_fillers("So um, we go."))
        self.assertEqual("Uh-huh, the umbrella.", remove_fillers("Uh-huh, the umbrella."))
        self.assertEqual("we go", remove_fillers("Hmm we go"))
        self.assertEqual("", remove_fillers("Um."))

    def test_report_on_sets_with_and_without_references(self):
        base = [row("1", "a b c", "a b c"), row("2", "d e", "um d e")]
        var = [row("1", "a b c", "a c"), row("2", "d e", "d e")]
        r = report(base, var)
        self.assertEqual((2, 1, 0, 5), (r["changed"], r["lost"], r["won"], r["ref_tokens"]))
        self.assertEqual(["1"], [i for i, _, _ in r["losses"]])
        silent = report([row("s", "", "Thank you.")], [row("s", "", "")])
        self.assertFalse(silent["refs"])
        self.assertEqual((0, 1), silent["empty"])


if __name__ == "__main__":
    unittest.main()
