"""#175: the Shruti (Moonshine), Turkish Zipformer and Orukeet candidates, archive fetches, and report_175."""

import contextlib
import hashlib
import io
import json
import tarfile
import tempfile
import unittest
from pathlib import Path

from asrbench import engines as E
from asrbench import fetch_models
from asrbench.report_108 import script_class
from asrbench.report_175 import table


class CandidatesTest(unittest.TestCase):
    def test_shruti_is_one_moonshine_engine_per_language(self):
        self.assertEqual({e.id for e in E.SHRUTI},
                         {f"shruti-{x}" for x in "as bn gu hi kn ml mr ne pa sd ta te ur".split()})
        for e in E.SHRUTI:
            lang = e.id.split("-")[1]
            self.assertEqual((e.family, e.languages, e.takes_language_hint), (E.MOONSHINE, (lang,), False))
            # The roles backends.OfflineTranscriber reads, each a file in the language's sherpa-onnx folder.
            self.assertEqual([f.role for f in e.files],
                             ["preprocessor", "encoder", "uncached_decoder", "cached_decoder", "tokens"])
            self.assertTrue(all(f.path.startswith(f"{lang}/sherpa-onnx/") for f in e.files))
            self.assertEqual(e.url(e.file("tokens")), "https://huggingface.co/udgamlabs/Shruti-ONNX/resolve/"
                             f"a464a502cc732e4335313869e1ccf393ff8ba56b/{lang}/sherpa-onnx/tokens.txt")
            self.assertIn(e.id, E.BY_ID)
            self.assertNotIn(e, E.ENGINES)  # harness only

    def test_turkish_zipformer_streams_at_its_chunk(self):
        self.assertEqual(E.BY_ID["zipformer-tr-streaming-640ms"].chunk_ms, 640)
        self.assertEqual(E.BY_ID["zipformer-tr-streaming-320ms"].chunk_ms, 320)
        offline = E.BY_ID["zipformer-tr-offline"]
        self.assertEqual((offline.family, offline.streaming), (E.TRANSDUCER, False))
        # One decoder, joiner and tokens file serves all three exports.
        self.assertEqual(len({E.BY_ID[i].file("decoder").sha256 for i in (
            "zipformer-tr-streaming-640ms", "zipformer-tr-streaming-320ms", "zipformer-tr-offline")}), 1)

    def test_orukeet_runs_as_parakeet(self):
        e = E.BY_ID["orukeet"]
        self.assertEqual((e.family, e.languages), (E.NEMO_TRANSDUCER, E.EU25))
        self.assertEqual([f.name for f in e.files], ["encoder.int8.onnx", "decoder.int8.onnx", "joiner.int8.onnx",
                                                     "tokens.txt"])

    def test_omnilingual_comes_from_its_release_tarball(self):
        e = E.BY_ID["omnilingual-300m-ctc-v2"]
        self.assertEqual((e.family, e.takes_language_hint), (E.OMNILINGUAL_CTC, False))
        self.assertEqual(e.archive[2], 292_313_120)  # the v2 int8 file, not v1's 292,571,207
        self.assertTrue(e.archive[0].endswith("300M-ctc-v2-int8-2026-02-05.tar.bz2"))
        self.assertEqual([f.name for f in e.files], ["model.int8.onnx", "tokens.txt"])


def _engine_with_archive(tarball: Path, payload: dict[str, bytes], sha: str | None = None) -> E.Engine:
    return E.Engine(
        id="fake-archive", family=E.OMNILINGUAL_CTC, repo="x", revision="y", languages=("en",),
        files=[E.ModelFile(n.split(".")[0], f"z/{n}", hashlib.sha256(b).hexdigest(), len(b)) for n, b in payload.items()],
        archive=(tarball.as_uri(), sha or hashlib.sha256(tarball.read_bytes()).hexdigest(), tarball.stat().st_size),
    )


class ArchiveFetchTest(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp())
        self.payload = {"model.int8.onnx": b"onnx bytes", "tokens.txt": b"<blk> 0\n"}
        src = self.tmp / "src" / "pack-2026"
        src.mkdir(parents=True)
        for n, b in self.payload.items():
            (src / n).write_bytes(b)
        (src / "README.md").write_text("not wanted")
        self.tarball = self.tmp / "pack.tar.bz2"
        with tarfile.open(self.tarball, "w:bz2") as t:
            t.add(src, arcname="pack-2026")

    def test_extracts_the_files_flat_and_deletes_the_archive(self):
        e = _engine_with_archive(self.tarball, self.payload)
        with contextlib.redirect_stdout(io.StringIO()):
            fetch_models.fetch(e, self.tmp / "models")
        out = self.tmp / "models" / "fake-archive"
        self.assertEqual(sorted(p.name for p in out.iterdir()), ["model.int8.onnx", "tokens.txt"])
        self.assertEqual((out / "tokens.txt").read_bytes(), self.payload["tokens.txt"])

    def test_present_files_skip_the_download(self):
        e = _engine_with_archive(self.tarball, self.payload)
        out = self.tmp / "models" / "fake-archive"
        out.mkdir(parents=True)
        for n, b in self.payload.items():
            (out / n).write_bytes(b)
        self.tarball.unlink()  # a download would fail
        with contextlib.redirect_stdout(io.StringIO()):
            fetch_models.fetch(e, self.tmp / "models")

    def test_a_wrong_archive_hash_stops(self):
        e = _engine_with_archive(self.tarball, self.payload, sha="0" * 64)
        with self.assertRaises(SystemExit), contextlib.redirect_stdout(io.StringIO()):
            fetch_models.fetch(e, self.tmp / "models")
        self.assertFalse(any((self.tmp / "models" / "fake-archive").iterdir()))

    def test_a_member_that_differs_stops(self):
        e = _engine_with_archive(self.tarball, {**self.payload, "tokens.txt": b"other"})
        with self.assertRaises(SystemExit), contextlib.redirect_stdout(io.StringIO()):
            fetch_models.fetch(e, self.tmp / "models")


class Report175Test(unittest.TestCase):
    def setUp(self):
        self.work = Path(tempfile.mkdtemp())

    def write(self, engine, name, rows, rss=None):
        d = self.work / "results-175" / engine
        d.mkdir(parents=True, exist_ok=True)
        (d / f"{name}.jsonl").write_text("".join(json.dumps(r, ensure_ascii=False) + "\n" for r in rows))
        if rss:
            (d / f"{name}.meta.json").write_text(json.dumps({"peak_rss_mb": rss}))

    @staticmethod
    def rows(hyps, refs, lang):
        return [{"id": str(i), "lang": lang, "ref": r, "hyp": h, "decode_s": 1.0, "audio_s": 10.0}
                for i, (r, h) in enumerate(zip(refs, hyps))]

    def test_per_language_runs_baseline_and_flags(self):
        refs = ["नमस्ते दुनिया", "यह एक परीक्षण है", "1920 में"]
        self.write("whisper-turbo", "fleurs-hi@hint-hi", self.rows(["नमस्ते दुनिया", "यह परीक्षण है", "1920 में"], refs, "hi"))
        self.write("shruti-hi", "fleurs-hi", self.rows(["नमस्ते दुनिया", "यह एक परीक्षण है", "उन्नीस सौ बीस में"], refs, "hi"),
                   rss=300)
        out = table(self.work, "results-175", ["whisper-turbo/@hint-{lang}", "shruti-{lang}/", "nothing/"],
                    ["fleurs-hi"])
        self.assertEqual([r["run"] for r in out], ["whisper-turbo/@hint-hi", "shruti-hi/"])
        turbo, shruti = out
        self.assertNotIn("d_wer", turbo)  # the baseline
        self.assertTrue(shruti["fleurs_trained"])
        # #180: only on FLEURS sets; another set (SVQ) is outside its training data.
        self.write("shruti-hi", "svq-hi", self.rows(["नमस्ते दुनिया"], refs[:1], "hi"))
        self.assertFalse(table(self.work, "results-175", ["shruti-{lang}/"], ["svq-hi"])[0]["fleurs_trained"])
        self.assertEqual((shruti["peak_rss_mb"], shruti["rtf"]), (300, 0.1))
        self.assertEqual(shruti["latin_pct"], 0)
        self.assertAlmostEqual(turbo["wer"], 100 / 8)  # one deletion in 8 words
        self.assertAlmostEqual(shruti["wer"], 300 / 8)  # "1920" spelled out: a substitution and two insertions

    def test_no_digits_drops_clips_with_numbers(self):
        refs = ["bir iki", "1920 yılında"]
        self.write("whisper-turbo", "fleurs-tr", self.rows(["bir iki", "1920 yılında"], refs, "tr"))
        self.write("zipformer-tr-streaming-640ms", "fleurs-tr",
                   self.rows(["bir iki", "bin dokuz yüz yirmi yılında"], refs, "tr"))
        runs = ["whisper-turbo/", "zipformer-tr-streaming-640ms/"]
        self.assertGreater(table(self.work, "results-175", runs, ["fleurs-tr"])[1]["wer"], 0)
        clean = table(self.work, "results-175", runs, ["fleurs-tr"], no_digits=True)
        self.assertEqual([r["n"] for r in clean], [1, 1])
        self.assertEqual(clean[1]["wer"], 0)
        digits = table(self.work, "results-175", runs, ["fleurs-tr"], digits_only=True)  # #181
        self.assertEqual([r["n"] for r in digits], [1, 1])
        self.assertGreater(digits[1]["wer"], 0)


    def test_join_apostrophes(self):
        refs = ["Afrika'daki şehir"]
        self.write("zipformer-tr-streaming-640ms", "fleurs-tr", self.rows(["afrikadaki şehir"], refs, "tr"))
        runs = ["zipformer-tr-streaming-640ms/"]
        self.assertEqual(table(self.work, "results-175", runs, ["fleurs-tr"])[0]["wer"], 200 / 3)
        self.assertEqual(table(self.work, "results-175", runs, ["fleurs-tr"], join_apostrophes=True)[0]["wer"], 0)


    def test_latin_share(self):
        from asrbench.report_175 import latin_share
        self.assertEqual(latin_share([{"hyp": "television report में plant से"}]), 60)


class ScriptClassTest(unittest.TestCase):
    def test_new_languages(self):
        self.assertEqual(script_class("یہ اردو ہے", "ur"), "own")
        self.assertEqual(script_class("यह हिंदी है", "ur"), "Devanagari")
        self.assertEqual(script_class("merhaba dünya", "tr"), "own")
        self.assertEqual(script_class("ଓଡ଼ିଆ", "or"), "own")


class QueuedRunTest(unittest.TestCase):
    def test_out_becomes_results(self):
        from asrbench.queued_run import argv_for_run
        self.assertEqual(argv_for_run(["--engine", "orukeet", "fleurs-pl", "--work", "/w", "--out", "/w/results-175"]),
                         ["--engine", "orukeet", "fleurs-pl", "--work", "/w", "--results", "/w/results-175"])


if __name__ == "__main__":
    unittest.main()
