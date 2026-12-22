"""#305's report: which clips the old 128-token cap cut, and what the new cells do to the stars."""

import copy
import unittest

from asrbench import report_261 as r
from asrbench.report_305 import cap_counts, star_changes


class Report305Test(unittest.TestCase):
    def test_a_clip_is_cut_when_a_decode_needed_more_than_128_tokens(self):
        rows = [{"decodes": [[10.0, 190, 128, ""]]},                     # just fitted
                {"finals": ["ok", "a<|endoftext|>b"], "decodes": [[4.0, 128, 30, ""], [12.0, 222, 129, ""]]},  # its second decode was cut
                {"decodes": [[5.0, 128, 128, ""]]},                      # at the app's own cap
                {}]                                                      # nothing decoded
        c = cap_counts(rows)
        self.assertEqual((c["clips"], c["decodes"], c["clips_cut"], c["at_app_cap"], c["most_tokens"], c["past_end"]),
                         (4, 4, 1, 1, 129, 1))
        self.assertAlmostEqual(c["max_rate"], 25.6)

    def test_star_changes_reach_the_other_engines(self):
        old = {"th": {"sets": ["FLEURS"], "characters": True, "scores": {r.QWEN: [16.0], r.TURBO: [15.5]}}}
        new = copy.deepcopy(old)
        new["th"]["scores"][r.QWEN] = [9.0]
        self.assertEqual(star_changes(old, new), [{"lang": "th", "engine": r.TURBO, "old": 3, "new": 1}])


if __name__ == "__main__":
    unittest.main()
