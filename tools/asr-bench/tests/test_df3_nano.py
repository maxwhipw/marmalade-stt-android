"""#203: DF3 under Cohere Nano: the plan, the corpus rows, the pooled interval and a cell's completeness (needs the venv)."""

import json
import re
import tempfile
import unittest
from pathlib import Path

import numpy as np

from asrbench import cleanup as C
from asrbench import cohere2
from asrbench import df3_langs as D
from asrbench import df3_nano as N

KOTLIN = Path(__file__).resolve().parents[3] / "app/src/main/java/app/marmalade/stt/speech/Df3Denoiser.kt"


def write(path: Path, rows: list[dict]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text("".join(json.dumps(r) + "\n" for r in rows))


class PlanTest(unittest.TestCase):
    def test_every_language_of_the_nano(self):
        self.assertEqual(set(N.LANGS), set(cohere2.LANGUAGES))
        self.assertIn(N.ENGINE, D.IN_DF3_NANO)
        self.assertEqual(C.engine_hint(cohere2.ENGINES[N.ENGINE], "el"), "el")

    @unittest.skipUnless(KOTLIN.exists(), "needs the app's sources")
    def test_todays_defaults_match_the_app(self):
        block = re.search(r"DEFAULT_ON_LANGUAGES = setOf\((.*?)\)", KOTLIN.read_text(), re.S).group(1)
        on = set(re.findall(r'"(\w+)"', block))
        self.assertEqual(set(N.DEFAULT_ON), on & set(N.LANGS))

    def test_cell_names(self):
        self.assertEqual((N.language("mix-road-0"), N.name_in_language("mix-road-0")), ("en", "mix-road-0"))
        self.assertEqual((N.language("ko-svq-media"), N.name_in_language("ko-svq-media")), ("ko", "svq-media"))
        self.assertTrue(N.has_gate("es-quiet"))
        self.assertFalse(N.has_gate("mix-meet-10") or N.has_gate("ja-svq-clean") or N.has_gate("mix-svq-bg"))
        self.assertEqual((N.default_size("es-road5"), N.default_size("ja-svq-clean"), N.default_size("mix-road-0")),
                         (100, 200, None))


class CorpusTest(unittest.TestCase):
    def rows(self, n=400, **sizes):
        fl = [{"id": f"u{i}", "src": f"/c{i}.wav", "text": f"text {i}", "set": "fleurs-es"} for i in range(n)]
        return N.fleurs_cells("es", fl, {f"es-{k}": v for k, v in sizes.items()}, lambda p: 16_000,
                              {"road": ["/r.wav"], "kitchen": ["/k.wav"]}, ["/rir.wav"], ["/m.wav"])

    def test_cells_share_their_clips_and_quiet_is_the_clean_clips_turned_down(self):
        rows = self.rows()
        ids = {c: [D.clip_key(r["id"]) for r in rows if r["cell"] == f"es-{c}"] for c in N.CELLS}
        self.assertEqual({c: len(v) for c, v in ids.items()}, N.CELLS)
        self.assertEqual(ids["quiet"], ids["clean"])
        self.assertEqual(ids["road5"], ids["clean"][:100])
        self.assertEqual({r["cond"]["dbfs"] for r in rows if r["cell"] == "es-quiet"}, {C.QUIET_DBFS})
        self.assertEqual({r["cond"]["snr"] for r in rows if r["cell"] == "es-road0"}, {0})

    def test_a_bigger_cell_keeps_its_clips_and_only_the_tv_cell_spares_the_pool(self):
        small, big = self.rows(), self.rows(clean=400)
        a, b = ([r["id"] for r in rows if r["cell"] == "es-clean"] for rows in (small, big))
        self.assertEqual(b[:200], a)
        self.assertEqual(len(b), 400)  # the TV pool's clips too
        with self.assertRaises(SystemExit):
            self.rows(tv5=300)

    def test_mix_cells(self):
        got = N.mix_cells([{"id": "road-0/x", "cell": "road-0"}, {"id": "road-20/x", "cell": "road-20"}])
        self.assertEqual(got, [{"id": "mix-road-0/x", "cell": "mix-road-0"}])


class ScoreTest(unittest.TestCase):
    def test_pooled_counts_each_language_once(self):
        n = np.full(50, 10.0)
        same = (np.ones(50), np.ones(50), n)
        worse = (np.ones(500), np.full(500, 2.0), np.full(500, 10.0))
        p = N.pooled([same, worse])
        self.assertAlmostEqual(p["diff"], 5.0)  # the mean of 0 and +10, not weighted by the 10x bigger set
        self.assertEqual((p["langs"], p["lo"], p["hi"]), (2, 5.0, 5.0))

    def test_a_cell_is_complete_with_both_candidates_and_its_gate(self):
        with tempfile.TemporaryDirectory() as tmp:
            d = Path(tmp)
            write(d / "corpus" / "manifest.jsonl", [{"id": "a", "cell": "es-clean"}, {"id": "b", "cell": "es-clean"}])
            both = [{"id": "a"}, {"id": "b"}]
            for c in D.CANDS:
                write(d / "results" / N.ENGINE / c / "es-clean.jsonl", both)
            self.assertFalse(N.complete(d, "es-clean"))
            for c in D.CANDS:
                write(d / "turn" / c / "es-clean.jsonl", both)
            self.assertTrue(N.complete(d, "es-clean"))
            write(d / "results" / N.ENGINE / "df3-al6" / "es-clean.jsonl", both[:1])
            self.assertFalse(N.complete(d, "es-clean"))

    def test_english_goes_through_its_own_normaliser(self):
        self.assertEqual(N.tokens("I'm twenty.", "en"), N.tokens("I am 20", "en"))
        self.assertEqual(N.tokens("東京へ、行く。", "ja"), "東 京 へ 行 く")


if __name__ == "__main__":
    unittest.main()
