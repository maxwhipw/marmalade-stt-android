"""The cleanup tagger's labelling and injector (stdlib only): python -m unittest test_tagger_data"""

import random
import unittest

import tagger_data as td


class Labels(unittest.TestCase):
    def test_words_case_and_marks(self):
        # "Björn" has a non-ASCII letter, so the whole sentence is skipped
        self.assertIsNone(td.labels("Björn is here."))
        words, case, punct = td.labels("Hello, Tom's friend said: \"I'm NASA's guest.\"")
        self.assertEqual(words, ["hello", "tom's", "friend", "said", "i'm", "nasa's", "guest"])
        self.assertEqual(case, [1, 1, 0, 0, 1, 2, 0])
        self.assertEqual(punct, [2, 0, 0, 5, 0, 0, 1])

    def test_digits_and_symbols_are_skipped(self):
        self.assertIsNone(td.labels("It costs $5."))
        self.assertIsNone(td.labels("Meet at 3 pm."))
        self.assertIsNone(td.labels("See www.example.com today."))

    def test_strip_matches_the_gold_raw_shape(self):
        self.assertEqual(td.strip("Well, I'm — uh — in-house; \"OK?\""), ["well", "i'm", "uh", "in-house", "ok"])

    def test_apply_round_trips_a_clean_sentence(self):
        s = "So, can we meet on Tuesday? I'll bring the slides."
        words, case, punct = td.labels(s)
        self.assertEqual(td.apply(words, [0] * len(words), case, punct), s)

    def test_apply_drops_deleted_words_and_capitalises_the_first_kept(self):
        self.assertEqual(td.apply(["uh", "we", "should", "i", "think"], [1, 0, 0, 0, 0], [0] * 5, [0, 0, 0, 0, 1]),
                         "We should I think.")


class Inject(unittest.TestCase):
    def test_deleting_the_inserted_words_gives_back_the_clean_words(self):
        rng = random.Random(5)
        vocab = ["window", "garden", "letter", "river"]
        clean = "we should meet on monday at three in the morning to talk about the garden".split()
        noisy = 0
        for _ in range(2000):
            spoken, delete, src = td.inject(clean, rng, vocab)
            self.assertTrue(td.check(clean, spoken, delete))
            self.assertEqual([clean[s] for s in src if s >= 0], clean)
            self.assertEqual([s == -1 for s in src], [bool(d) for d in delete])
            noisy += any(delete)
        self.assertTrue(1100 < noisy < 1500, noisy)  # about 65 % get noise

    def test_example_ignores_case_and_marks_of_inserted_words(self):
        rng = random.Random(1)
        group = [td.labels("Call Anna on Friday."), td.labels("She is in Paris.")]
        for _ in range(200):
            spoken, delete, case, punct = td.example(group, rng, ["lamp"], p_clean=0.0)
            for d, c, p in zip(delete, case, punct):
                self.assertEqual(d == 1, c == td.IGNORE)
                self.assertEqual(d == 1, p == td.IGNORE)
            kept = [(w, c, p) for w, d, c, p in zip(spoken, delete, case, punct) if not d]
            self.assertEqual(td.apply([k[0] for k in kept], [0] * len(kept), [k[1] for k in kept],
                                      [k[2] for k in kept]), "Call Anna on Friday. She is in Paris.")

    def test_corrections_use_a_word_of_the_same_class(self):
        rng = random.Random(3)
        for _ in range(50):
            w = td._wrong("monday", rng, ["lamp"])
            self.assertIn(w, td._CLASS_OF["monday"])
            self.assertNotEqual(w, "monday")

    def test_gold_texts_are_excluded(self):
        import json
        import tempfile
        from pathlib import Path

        with tempfile.TemporaryDirectory() as d:
            gold = Path(d) / "g.jsonl"
            gold.write_text(json.dumps({"raw": "uh what time is it", "references": ["What time is it?"]}) + "\n")
            text = Path(d) / "t.txt"
            text.write_text("What time is it?\nIt is late.\n")
            sentences, dropped = td.read_sentences([text], td.gold_exclusions([gold]))
            self.assertEqual([s[0] for s in sentences], [["it", "is", "late"]])
            self.assertEqual(dropped, 1)


if __name__ == "__main__":
    unittest.main()
