"""#261: report_261 reads EngineRatings.kt's SCORES back, ports its markers, and scores the text the app shows."""

import json
import re
import tempfile
import unittest
from pathlib import Path

from asrbench import report_261 as r

RATINGS = Path(__file__).resolve().parents[3] / "app/src/main/java/app/marmalade/stt/install/EngineRatings.kt"


@unittest.skipUnless(RATINGS.exists(), "needs the repo checkout around tools/asr-bench")
class RatingsTest(unittest.TestCase):
    def setUp(self):
        self.kt = RATINGS.read_text()
        self.table = r.parse_scores(self.kt)

    def test_every_language_and_cell_is_read(self):
        langs = re.findall(r'^\s+"([a-z]+)" to (?:fleurs|fleursSvq|LanguageScores)\(', self.kt, re.M)
        self.assertEqual(sorted(self.table), sorted(langs))
        en = self.table["en"]
        self.assertEqual(en["sets"], ["LibriSpeech clean", "LibriSpeech other", "FLEURS", "AMI"])
        self.assertFalse(en["characters"])
        self.assertEqual(len(en["scores"]["parakeet-ultra"]), 4)
        self.assertEqual(self.table["gu"]["sets"], ["FLEURS", "SVQ"])
        self.assertTrue(self.table["gu"]["characters"])
        self.assertEqual(set(self.table["gu"]["scores"]), {r.OMNI, r.TURBO})
        self.assertEqual(self.table["zh"]["sets"], ["FLEURS", "AISHELL-1"])
        self.assertTrue(self.table["ja"]["characters"])
        self.assertFalse(self.table["hy"]["characters"])
        for lang, t in self.table.items():
            for engine, errors in t["scores"].items():
                self.assertEqual(len(errors), len(t["sets"]), (lang, engine))
                self.assertIn(engine, r.SHORT, engine)

    def test_star_bars_match_the_kotlin(self):
        for fun, lang, chars in (("englishStars", "en", False), ("fleursStars", "de", False), ("cerStars", "ja", True)):
            body = self.kt[self.kt.index(f"fun {fun}("):]
            body = body[:body.index("else -> 1")]
            for bar, stars in re.findall(r"<= (\d+\.\d+) -> (\d)", body):
                self.assertEqual(r.scale(lang, chars, float(bar)), int(stars), (fun, bar))
                self.assertEqual(r.scale(lang, chars, float(bar) + 0.01), int(stars) - 1, (fun, bar))
        self.assertIn("const val MARGIN_POINTS = 2.0", self.kt)
        self.assertIn("const val MARGIN_RATIO = 1.2", self.kt)
        self.assertIn("const val NEAR_BEST_MIN_STARS = 3", self.kt)

    def test_near_best_lifts_a_hard_language(self):
        table = {"hi": {"sets": ["FLEURS"], "characters": False,
                        "scores": {"a": [14.4], "b": [31.2], "c": [16.0]}}}
        self.assertEqual(r.stars(table, "hi", "a"), 3)  # 2 by its scale, but the best
        self.assertEqual(r.stars(table, "hi", "c"), 3)  # within 2 points of it
        self.assertEqual(r.stars(table, "hi", "b"), 1)


class ShownTest(unittest.TestCase):
    def test_sigma_only_for_the_engines_that_read_it(self):
        row = {"hyp": "ο κύριο<unk> Αντώνη<unk>", "finals": ["ο κύριο<unk> Αντώνη<unk>"]}
        self.assertEqual(r.shown(row, "parakeet-ultra", "el"), "ο κύριος Αντώνης")
        self.assertEqual(r.shown(row, "cohere-transcribe-2-nano", "el"), "ο κύριο Αντώνη")

    def test_unk_between_letters_becomes_a_space(self):
        row = {"hyp": "островов<unk>FKP<unk>, стоимость"}
        self.assertEqual(r.shown(row, "parakeet-ultra", "ru"), "островов FKP, стоимость")

    def test_text_past_qwen3s_end_token_goes(self):
        # TextPipelineTest's cases (#57).
        for text, want in (("Hello there.<|im_end|>#", "Hello there."), ("<|endoftext|>#system", ""), ("<|zh|>你好", "你好")):
            self.assertEqual(r.shown({"hyp": text, "finals": [text]}, r.QWEN, "zh"), want)
        self.assertIn("here", r.shown({"hyp": "Type <|endoftext|> here."}, r.TURBO, "en"))

    def test_loops_cut_per_final(self):
        loop = " ".join(["и это"] * 8)
        row = {"hyp": f"Привет. {loop}", "finals": ["Привет.", loop]}
        self.assertLess(len(r.shown(row, "whisper-turbo", "ru").split()), 6)

    def test_omnilingual_gets_the_script_fold(self):
        row = {"hyp": "सर्व प्रतम"}
        self.assertEqual(r.shown(row, r.OMNI, "gu"), "સર્વ પ્રતમ")
        self.assertEqual(r.shown(row, r.TURBO, "gu"), "सर्व प्रतम")


class FilesTest(unittest.TestCase):
    def test_run_files(self):
        res = Path("R")
        self.assertEqual(r.run_file(res, r.TURBO, "fleurs-kk").name, "fleurs-kk@auto@spoken.jsonl")
        self.assertEqual(r.run_file(res, r.TURBO, "svq-ta").name, "svq-ta@auto@spoken.jsonl")
        self.assertEqual(r.run_file(res, r.TURBO, "fleurs-gu").name, "fleurs-gu.jsonl")
        self.assertEqual(r.run_file(res, r.OMNI, "fleurs-kk").name, "fleurs-kk.jsonl")
        self.assertEqual(r.run_file(res, "kulak-tdt", "fleurs-tr-400").name, "fleurs-tr-400@itn.jsonl")
        self.assertEqual(r.set_id("en", "FLEURS"), "fleurs-en")
        self.assertEqual(r.set_id("tr", "FLEURS"), "fleurs-tr-400")
        self.assertEqual(r.set_id("ko", "Zeroth-Korean"), "zeroth-ko")

    def test_rescore_flags_missing_and_short_runs(self):
        with tempfile.TemporaryDirectory() as d:
            work = Path(d)
            (work / "data/fleurs-de").mkdir(parents=True)
            (work / "data/fleurs-de/manifest.jsonl").write_text("{}\n{}\n")
            (work / "res/parakeet-ultra").mkdir(parents=True)
            rows = [{"id": "1", "ref": "ein Haus", "hyp": "ein Haus", "lang": "de"}]
            (work / "res/parakeet-ultra/fleurs-de.jsonl").write_text("".join(json.dumps(x) + "\n" for x in rows))
            old = {"de": {"sets": ["FLEURS"], "characters": False,
                          "scores": {"parakeet-ultra": [5.5], "canary-1b-v2": [5.5]}}}
            new, problems = r.rescore(work, work / "res", old, {})
            self.assertEqual(new["de"]["scores"], {"parakeet-ultra": [0.0]})
            self.assertIn("parakeet-ultra/fleurs-de.jsonl: 1 of 2 clips", problems)
            self.assertIn("missing canary-1b-v2/fleurs-de.jsonl", problems)

    def test_paired_diff_is_ultra_minus_canary_on_shared_clips(self):
        with tempfile.TemporaryDirectory() as d:
            res = Path(d)
            ref = "ett hus och en bil"
            for engine, hyps in (("parakeet-ultra", ["ett hus och en", "ett hus", "x"]),
                                 ("canary-1b-v2", ["ett hus och en bil", "ett hus och en bil"])):
                (res / engine).mkdir()
                rows = [{"id": str(i), "ref": ref, "hyp": h, "lang": "sv"} for i, h in enumerate(hyps)]
                (res / engine / "fleurs-sv.jsonl").write_text("".join(json.dumps(x) + "\n" for x in rows))
            p = r.paired_diff(res, *r.CANARY_PAIR, "fleurs-sv", "sv", False)
            self.assertEqual(p["n"], 2)  # clip 2 only Ultra decoded
            self.assertAlmostEqual(p["diff"], 40.0)  # 1 + 3 errors over 10 words, Canary none
            self.assertGreater(p["lo"], 0)


class CantoneseTest(unittest.TestCase):
    def test_script_is_folded_and_counted_apart(self):
        rows = [{"id": "1", "ref": "植物透過光合作用從陽光中獲取養分。", "hyp": "植物透过光合作用从阳光中获取养分，"}]
        e, n = r.clip_errors(rows, "yue", True)
        self.assertEqual((e.sum(), n.sum()), (0, 16))
        self.assertEqual(r.simplified_share(rows), 100.0)
        self.assertEqual(r.simplified_share([dict(rows[0], hyp=rows[0]["ref"])]), 0.0)


class DetectTest(unittest.TestCase):
    def test_wrong_finals(self):
        from asrbench.report_261_detect import greek_wrong, wrong_finals
        self.assertTrue(greek_wrong("This is English"))
        self.assertFalse(greek_wrong("Αυτό είναι το iPhone"))
        rows = [{"id": "1", "hyp": "x", "finals": ["Dzień dobry wszystkim", "Good morning to you", "Tak."]},
                {"id": "2", "hyp": "Bardzo dobrze to jest"}]
        labels = {"1": ["pl", "en", "mi"], "2": ["pl"]}
        self.assertEqual(wrong_finals(rows, labels, "pl"), (1, 3, 1))  # "Tak." is too short to count

    def test_qwen3_verdicts(self):
        with tempfile.TemporaryDirectory() as d:
            res = Path(d)
            ref = "selamat pagi semua orang di sini"
            for engine, tag, hyps in ((r.QWEN, "", ["selamat pagi semua orang di sini"] * 20),
                                      (r.TURBO, "", ["selamat pagi semua orang"] * 20)):
                (res / engine).mkdir()
                rows = [{"id": str(i), "ref": ref, "hyp": h, "lang": "ms"} for i, h in enumerate(hyps)]
                (res / engine / f"fleurs-ms{tag}@auto@spoken.jsonl" if engine == r.TURBO else
                 res / engine / "fleurs-ms.jsonl").write_text("".join(json.dumps(x) + "\n" for x in rows))
            new = {"ms": {"scores": {r.QWEN: [0.0], r.TURBO: [33.3]}}}
            (v,) = r.qwen3_verdicts(res, new)
            self.assertEqual((v["lang"], v["metric"], v["verdict"]), ("ms", "WER", "better"))


if __name__ == "__main__":
    unittest.main()
