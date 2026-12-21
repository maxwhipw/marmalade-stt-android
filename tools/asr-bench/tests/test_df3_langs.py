"""#172: DF3 6 dB across languages: the plan, the TV bed, tokens, statistics and the decision rule (needs the venv)."""

import io
import re
import unittest
from contextlib import redirect_stdout
from pathlib import Path
from types import SimpleNamespace

import numpy as np

from asrbench import cleanup as C
from asrbench import df3_langs as D
from asrbench import engines as E
from asrbench.session import mic_hops, online_session
from test_cleanup import row, tone
from test_session import FakeVad

SNAPSHOT = Path(__file__).resolve().parents[3] / "app" / "src" / "test" / "resources" / "recommender-snapshot.txt"


def t(diff: float, lo: float, hi: float, p: float, base: float = 0.0) -> dict:
    return {"n": 100, "base": base, "var": base + diff, "diff": diff, "lo": lo, "hi": hi, "p": p}


OK = t(0.1, -0.5, 0.7, 0.7)
CELL_OK = {"wer": OK, "last_del": OK, "first_del": OK}


class PlanTest(unittest.TestCase):
    def test_engines_exist_and_serve_their_languages(self):
        for lang, _, _, rec in D.LANGS:
            for e in D.engines_of(lang):
                self.assertIn(e, D.MODEL_DIRS)
                self.assertIsNotNone(C.engine_hint(E.BY_ID[e], lang), f"{e} {lang}")
            self.assertIn(D.TURBO, D.engines_of(lang))

    def test_engine_hint(self):
        turbo, ultra = E.BY_ID[D.TURBO], E.BY_ID[D.ULTRA]
        self.assertEqual(C.engine_hint(turbo, "tr"), "tr")
        self.assertEqual(C.engine_hint(turbo, "id"), "id")  # a hint since #173
        self.assertEqual(C.engine_hint(turbo, "fa"), "")  # offered without a hint: Auto
        self.assertEqual(C.engine_hint(ultra, "pt"), "pt")
        self.assertIsNone(C.engine_hint(ultra, "ja"))

    def test_turbo_fallback_runs_fewer_cells(self):
        self.assertEqual(D.cells_for(D.TURBO, "es"), ["clean", "road0"])
        self.assertEqual(D.cells_for(D.TURBO, "ru"), ["clean", "road0"])
        self.assertEqual(D.cells_for(D.TURBO, "id"), [*D.FLEURS_CELLS, *D.SVQ_CELLS])
        self.assertEqual(D.cells_for(D.TURBO, "th"), list(D.FLEURS_CELLS))
        self.assertEqual(D.cells_for(D.TURBO, "tr"), ["clean", "road0"])  # kulak's since #259
        self.assertEqual(D.cells_for(D.ULTRA, "fi"), [*D.FLEURS_CELLS, *D.SVQ_CELLS])

    @unittest.skipUnless(SNAPSHOT.exists(), "needs the repo's recommender snapshot")
    def test_recommended_engines_match_the_app(self):
        picks: dict[str, set[str]] = {}
        for line in SNAPSHOT.read_text().splitlines():
            if " current " in line:
                lang = line.split()[0]
                picks.setdefault(lang, set()).update(re.findall(r"[0-9.]+-[0-9.]+ ([a-z0-9-]+)", line.split(":", 1)[1]))
        alias = {D.C180: "canary-180m-flash", D.C1B: "canary-1b-v2"}  # fallback files, same engine
        for lang, _, _, rec in D.LANGS:
            if lang in D.APP_PICKS_SINCE_264:
                self.assertEqual(D.APP_PICKS_SINCE_264[lang], picks[lang], lang)
                continue
            self.assertEqual({alias.get(e, e) for e in rec}, picks[lang] - set(D.NOT_IN_PIPELINE), lang)

    def test_jobs_split_slow_engines_by_cell(self):
        buf = io.StringIO()
        with redirect_stdout(buf):
            D.jobs(SimpleNamespace(langs="nl", work=Path("/w")))
        lines = buf.getvalue().splitlines()
        c1b = [x for x in lines if f"--engine {D.C1B} " in x]
        self.assertEqual(len(c1b), len(D.cells_for(D.C1B, "nl")))
        self.assertEqual(len([x for x in lines if f"--engine {D.ULTRA} " in x]), 1)
        self.assertIn("--cells '^nl-(clean)$'", c1b[0])
        self.assertTrue(lines[-3].startswith("turn --cands softagc,df3-al6 --cells '^nl-(clean|road0|"))
        # Turbo's fallback rows come after everything else, on fewer clips.
        self.assertTrue(all(f"--engine {D.TURBO} " in x and x.endswith(f"--limit {D.TURBO_FALLBACK_N}") for x in lines[-2:]))

    def test_tv_pool_leaves_room_for_the_biggest_cell(self):
        self.assertEqual(D.tv_pool_size(900), D.TV_POOL)
        self.assertEqual(D.tv_pool_size(299), 99)  # ur_pk
        self.assertEqual(D.tv_pool_size(120), 50)

    def test_cell_sizes(self):
        self.assertEqual(D.cell_sizes(["es-road0=400", "ja-svq-media=300"]), {"es-road0": 400, "ja-svq-media": 300})


class TvBedTest(unittest.TestCase):
    def setUp(self):
        C._audio_cache.clear()
        C._audio_cache["/fake/clip.wav"] = tone(24_000)
        C._audio_cache["/fake/talk.wav"] = tone(20_000, 0.3)
        C._audio_cache["/fake/music.wav"] = np.random.default_rng(5).standard_normal(200_000).astype(np.float32)
        C._audio_cache["/fake/rir.wav"] = np.r_[np.float32(1.0), np.zeros(99, np.float32)]

    def cond(self, **kw):
        return {"kind": "tv", "snr": 5, "talk": [{"file": "/fake/talk.wav", "at": 2000}, {"file": "/fake/talk.wav", "at": 30_000}],
                "music": {"file": "/fake/music.wav", "start": 7}, "music_db": -12.0, "tv_rir": "/fake/rir.wav", **kw}

    def test_tv_is_at_the_snr_over_the_whole_stream_and_the_speaker_stays_dry(self):
        p = C.build(row(self.cond()))
        lead = int(C.LEAD * C.SR)
        clip = p["target"][lead:lead + 24_000]
        self.assertAlmostEqual(20 * np.log10(C.rms(clip) / C.rms(p["noise"])), 5.0, places=3)
        np.testing.assert_array_equal(clip, C._audio_cache["/fake/clip.wav"])  # tv_rir is the TV's room only
        self.assertFalse(np.any(p["bg"]))

    def test_music_sits_under_the_speech(self):
        n = C.stream_len(24_000)
        speech_only = C.tv_bed(self.cond(music_db=-200.0), n)
        both = C.tv_bed(self.cond(), n)
        music = both - speech_only
        self.assertAlmostEqual(20 * np.log10(C.rms(music) / C.rms(speech_only)), -12.0, places=2)

    def test_tv_spec_never_uses_the_target_sentence(self):
        import random
        pool = [{"src": "/fake/talk.wav", "text": "other"}, {"src": "/fake/clip.wav", "text": "same"}]
        spec = D.tv_spec(pool, "same", 100_000, random.Random(1), ["/fake/music.wav"], ["/fake/rir.wav"],
                         lambda p: len(C._audio_cache[p]))
        self.assertTrue(all(x["file"] == "/fake/talk.wav" and x["text"] == "other" for x in spec["talk"]))
        self.assertGreaterEqual(spec["talk"][-1]["at"] + 20_000, 100_000)  # it covers the whole stream


class TokensAndStatsTest(unittest.TestCase):
    def test_tokens(self):
        self.assertEqual(D.tokens("東京へ、行く。", "ja"), "東 京 へ 行 く")
        self.assertEqual(D.tokens("안녕 하세요", "ko"), "안 녕 하 세 요")
        self.assertEqual(D.tokens("नमस्ते, दुनिया!", "hi"), "नमस्ते दुनिया")  # marks kept, one word each
        self.assertEqual(D.tokens("Hola, Mundo.", "es"), "hola mundo")

    def test_omnilingual_texts_are_scored_after_the_apps_script_fold(self):
        # "ನಮಸ್ಕಾರ" (Kannada) written in Telugu letters: the app folds it back (#184), so the score does too.
        telugu = "".join(chr(ord(c) - 0x80) for c in "ನಮಸ್ಕಾರ")
        rows = [{"id": "x", "lang": "kn", "ref": "ನಮಸ್ಕಾರ", "hyp": telugu}]
        self.assertEqual(D.app_rows(D.OMNI, rows)[0]["hyp"], "ನಮಸ್ಕಾರ")
        self.assertEqual(D.app_rows(D.ULTRA, rows)[0]["hyp"], telugu)
        self.assertEqual(rows[0]["hyp"], telugu)  # the rows read are left as they are

    def test_utt_stats_on_characters(self):
        s = C.utt_stats({"ref": "東京へ行く", "hyp": "東京へ行", "lang": "ja"}, D.tokens)
        self.assertEqual((s["n"], s["del"], s["last_del"], s["first_del"]), (5, 1, True, False))

    def test_boot(self):
        a = np.zeros(50)
        b = np.r_[np.ones(10), np.zeros(40)]
        r = D.boot(a, b, np.full(50, 4.0))
        self.assertAlmostEqual(r["diff"], 100 * 10 / 200)
        self.assertGreater(r["lo"], 0)
        self.assertLess(r["p"], 0.01)
        same = D.boot(a, a, np.full(50, 4.0))
        self.assertEqual((same["diff"], same["p"]), (0.0, 1.0))

    def test_boot_median(self):
        a = np.linspace(1.0, 2.0, 40)
        r = D.boot_median(a, a + 0.5)
        self.assertAlmostEqual(r["diff"], 0.5)
        self.assertGreater(r["lo"], 0)

    def test_holm(self):
        self.assertEqual(D.holm([0.01, 0.04, 0.03]), [True, False, False])
        self.assertEqual(D.holm([0.001, 0.02, 0.04]), [True, True, True])
        self.assertEqual(D.holm([0.2, 0.001]), [False, True])


class VerdictTest(unittest.TestCase):
    def gate(self, **kw):
        g = {"early": OK, "missed": OK, "early_df3ref": OK, "missed_df3ref": OK, "delay": OK}
        return {"clean": {**g, **kw}}

    def test_clean_run_is_on(self):
        v = D.verdict("pt", {D.ULTRA: {"clean": CELL_OK}}, self.gate())
        self.assertEqual(v["verdict"], "on")

    def test_loss_surviving_holm_is_off_and_one_that_does_not_needs_more(self):
        bad = {**CELL_OK, "wer": t(1.5, 0.6, 2.4, 0.0001)}
        self.assertEqual(D.verdict("pt", {D.ULTRA: {"road0": bad}}, self.gate())["verdict"], "off")
        weak = {**CELL_OK, "wer": t(0.9, 0.05, 1.8, 0.04)}
        cells = {"clean": CELL_OK, "road0": weak, "road5": CELL_OK}
        v = D.verdict("pt", {D.ULTRA: cells}, self.gate())
        self.assertEqual(v["verdict"], "needs more")
        self.assertEqual(v["engines"][D.ULTRA]["losses"][0]["test"], "road0 wer")

    def test_worst_recommended_engine_decides_and_turbo_fallback_does_not(self):
        bad = {**CELL_OK, "wer": t(1.5, 0.6, 2.4, 0.0001)}
        v = D.verdict("es", {D.ULTRA: {"clean": CELL_OK}, D.C180: {"clean": bad}, D.TURBO: {"clean": bad}}, self.gate())
        self.assertEqual((v["engines"][D.ULTRA]["verdict"], v["engines"][D.C180]["verdict"], v["verdict"]),
                         ("on", "off", "off"))
        self.assertNotIn(D.TURBO, v["engines"])

    def test_fleurs_artefact_rule(self):
        early = t(15.0, 9.0, 21.0, 0.0001)
        # Up against #166's reference, flat against DF3's, no last words lost: reported, not counted.
        v = D.verdict("pt", {D.ULTRA: {"clean": CELL_OK}}, self.gate(early=early))
        self.assertEqual((v["verdict"], v["artefacts"]), ("on", ["clean early"]))
        # Up against both references: a loss.
        v = D.verdict("pt", {D.ULTRA: {"clean": CELL_OK}}, self.gate(early=early, early_df3ref=early))
        self.assertEqual(v["verdict"], "off")
        # Flat against DF3's, but last words are lost in that cell: a loss.
        lost = {**CELL_OK, "last_del": t(5.0, 1.0, 9.0, 0.003)}
        v = D.verdict("pt", {D.ULTRA: {"clean": lost}}, self.gate(early=early))
        self.assertIn("clean early", [x["test"] for x in v["engines"][D.ULTRA]["losses"]])

    def test_a_rerun_cell_is_judged_before_holm(self):
        weak = {**CELL_OK, "wer": t(0.9, 0.05, 1.8, 0.04)}
        cells = {"clean": CELL_OK, "road0": weak, "road5": CELL_OK}
        v = D.verdict("pt", {D.ULTRA: cells}, self.gate(), rerun={"road0"})
        self.assertEqual(v["verdict"], "off")
        self.assertTrue(v["engines"][D.ULTRA]["losses"][0]["rerun"])
        # the bigger cell no longer shows it: on
        v = D.verdict("pt", {D.ULTRA: {**cells, "road0": CELL_OK}}, self.gate(), rerun={"road0"})
        self.assertEqual(v["verdict"], "on")
        # a rerun of another cell leaves Holm in charge here
        v = D.verdict("pt", {D.ULTRA: cells}, self.gate(), rerun={"road5"})
        self.assertEqual(v["verdict"], "needs more")

    def test_cells_not_fully_run_are_incomplete(self):
        v = D.verdict("pt", {D.ULTRA: {"clean": CELL_OK}}, self.gate(), {D.ULTRA: ["road0"]})
        self.assertEqual((v["verdict"], v["engines"][D.ULTRA]["missing"]), ("incomplete", ["road0"]))

    def test_missing_cells(self):
        n_cell = {**D.FLEURS_CELLS}
        wer = {D.ULTRA: {c: {"wer": {**OK, "n": n}} for c, n in n_cell.items()}}
        # every turn row run (gate_run), whatever the gate tests saw: complete
        self.assertEqual(D.missing_cells("pt", wer, dict(n_cell), n_cell), {D.ULTRA: []})
        self.assertEqual(D.missing_cells("pt", wer, {**n_cell, "tv5": 60}, n_cell), {D.ULTRA: ["gate tv5"]})
        wer[D.ULTRA]["road0"]["wer"]["n"] = 150
        self.assertEqual(D.missing_cells("pt", wer, dict(n_cell), n_cell), {D.ULTRA: ["road0"]})

    def test_rerun_cells_by_manifest_or_results(self):
        n_cell = {**D.FLEURS_CELLS, **dict.fromkeys(D.SVQ_CELLS, 0)}
        wer = {D.ULTRA: {c: {"wer": {**OK, "n": n}} for c, n in D.FLEURS_CELLS.items()}}
        gate_run = dict(D.FLEURS_CELLS)
        self.assertEqual(D.rerun_cells("pt", wer, gate_run, n_cell), set())
        self.assertEqual(D.rerun_cells("pt", wer, gate_run, {**n_cell, "clean": 400}), {"clean"})
        # the manifest lost an earlier --more, but the results still have the bigger cell
        wer[D.ULTRA]["road5"]["wer"]["n"] = 200
        self.assertEqual(D.rerun_cells("pt", wer, gate_run, n_cell), {"road5"})
        self.assertEqual(D.rerun_cells("pt", wer, {**gate_run, "tv5": 200}, n_cell), {"road5", "tv5"})

    def test_small_delays_are_not_losses(self):
        v = D.verdict("pt", {D.ULTRA: {"clean": CELL_OK}}, self.gate(delay=t(0.1, 0.05, 0.15, 0.0001)))
        self.assertEqual(v["verdict"], "on")
        v = D.verdict("pt", {D.ULTRA: {"clean": CELL_OK}}, self.gate(delay=t(0.4, 0.2, 0.6, 0.0001)))
        self.assertEqual(v["verdict"], "off")


class OnlineHopsTest(unittest.TestCase):
    def test_online_session_on_given_hops_matches_mic_hops(self):
        class Rec:
            def create_stream(self):
                return type("S", (), {"fed": 0, "input_finished": lambda s: None})()

            def accept(self, s, x):
                s.fed += len(x)

            def decode(self, s):
                pass

            def text(self, s):
                return f"fed{s.fed}"

        x = np.concatenate([np.zeros(8000, np.float32), tone(16_000, 0.5), np.zeros(16_000, np.float32)])
        a = online_session(x, Rec(), FakeVad())
        b = online_session(None, Rec(), FakeVad(), hops=list(mic_hops(x, 1.0, 0.5)))
        self.assertEqual(a.finals, b.finals)
        self.assertTrue(a.finals)


if __name__ == "__main__":
    unittest.main()
