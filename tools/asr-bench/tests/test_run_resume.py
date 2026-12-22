"""run.py resumes only its own run (#304), and a row's language is the set's, not the hint's. No model: fakes."""

import json
import sys
import tempfile
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest import mock

import numpy as np

from asrbench import run


class FakeRecognizer:
    def __init__(self, engine, model_dir, hint, **kw):
        self.hint, self.tail, self.stream_options, self.provider, self.input_gain = hint, [], {}, "cpu", 1.0


def fake_session(audio, rec, *a, **kw):
    return SimpleNamespace(text=f"heard {rec.hint}", decode_seconds=0.1, segments=1, flushed_tail=False, near_silent=False,
                           finals=["heard"], rms_db=[-20.0])


class RunResumeTest(unittest.TestCase):
    ENGINE = "whisper-turbo"

    def setUp(self):
        self.work = Path(self.enterContext(tempfile.TemporaryDirectory()))
        (self.work / "data/fleurs-en").mkdir(parents=True)
        (self.work / "data/fleurs-en/manifest.jsonl").write_text("".join(
            json.dumps({"id": f"c{i}", "audio": "x.wav", "text": "it's twenty", "lang": "en"}) + "\n" for i in range(4)))
        self.models = self.work / "models" / self.ENGINE
        self.models.mkdir(parents=True)
        for f in run.E.BY_ID[self.ENGINE].files:
            (self.models / f.name).write_text("v1")
        for name, value in {"OfflineTranscriber": FakeRecognizer, "offline_session": fake_session,
                            "silero_vad": lambda *a: None, "load_audio": lambda p: np.zeros(1600, np.float32)}.items():
            self.enterContext(mock.patch.object(run, name, value))
        self.enterContext(mock.patch.object(run.venv_check, "problem", lambda: None))

    def run_it(self, *args):
        with mock.patch.object(sys, "argv", ["run", "--work", str(self.work), "--engine", self.ENGINE, *args, "fleurs-en"]):
            run.main()

    def rows(self, tag=""):
        return run.read_jsonl(self.work / "results" / self.ENGINE / f"fleurs-en{tag}.jsonl")

    def test_the_same_run_resumes(self):
        self.run_it("--limit", "2")
        self.run_it()
        self.assertEqual([r["id"] for r in self.rows()], ["c0", "c1", "c2", "c3"])

    def test_other_model_files_stop_it(self):
        self.run_it("--limit", "2")
        next(self.models.iterdir()).write_text("v2")  # the same size
        with self.assertRaisesRegex(SystemExit, "files was"):
            self.run_it()
        self.assertEqual(len(self.rows()), 2)

    def test_other_settings_stop_it(self):
        self.run_it("--limit", "2")
        for args, key in ((["--tail-silence", "2"], "tail_silence"), (["--threads", "4"], "threads")):
            with self.assertRaisesRegex(SystemExit, f"{key} was"):
                self.run_it(*args)

    def test_a_file_from_before_the_check_stops_it(self):
        self.run_it("--limit", "2")
        meta = self.work / "results" / self.ENGINE / "fleurs-en.meta.json"
        old = json.loads(meta.read_text())
        del old["files"]
        meta.write_text(json.dumps(old))
        with self.assertRaisesRegex(SystemExit, "doesn't say which model files"):
            self.run_it()

    def test_a_finished_file_and_its_meta_are_left_alone(self):
        self.run_it()
        meta = self.work / "results" / self.ENGINE / "fleurs-en.meta.json"
        before = meta.read_text()
        self.run_it("--threads", "4")
        self.assertEqual(meta.read_text(), before)

    def test_a_forced_hint_keeps_the_sets_language(self):
        self.run_it("--hint", "hi")
        row = self.rows("@hint-hi")[0]
        self.assertEqual((row["lang"], row["hint"], row["hyp"]), ("en", "hi", "heard hi"))


if __name__ == "__main__":
    unittest.main()
