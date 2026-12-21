"""#199: report_199's language heuristic, run_199.sh's job list and the GGUF backend's protocol (with a fake
cohere2_serve)."""

import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

import numpy as np

from asrbench import cohere2 as C
from asrbench.report_199 import wrong_language

HERE = Path(__file__).resolve().parent.parent

FAKE_SERVE = f"""#!{sys.executable}
import sys
model, threads = sys.argv[1:]
out = sys.stdout.buffer
out.write(b"ready\\n"); out.flush()
inp = sys.stdin.buffer
while True:
    line = inp.readline()
    if not line:
        break
    lang, mode, n = line.decode().split()
    inp.read(4 * int(n))
    text = f"{{lang}} {{mode}} {{n}} {{model.rsplit('/', 1)[-1]}} {{threads}}".encode()
    out.write(f"{{19 if n == '7' else 0}} {{len(text)}}\\n".encode() + text); out.flush()
"""


class WrongLanguageTest(unittest.TestCase):
    def test_latin_languages_by_common_words(self):
        self.assertTrue(wrong_language("The cat is on the table and the dog is in the house.", "es"))
        self.assertFalse(wrong_language("El gato está en la mesa y el perro en la casa.", "es"))
        self.assertTrue(wrong_language("Le chat est sur la table et le chien dans la maison.", "es"))
        self.assertFalse(wrong_language("Der Hund ist nicht im Haus, und die Katze auch nicht.", "de"))
        self.assertFalse(wrong_language("Paris", "en"))  # too few words to tell

    def test_scripts(self):
        self.assertTrue(wrong_language("我们今天去公园散步了", "ja"))  # no kana: Chinese
        self.assertFalse(wrong_language("今日は公園を散歩しました", "ja"))
        self.assertTrue(wrong_language("今日は公園を散歩しました", "zh"))
        self.assertFalse(wrong_language("오늘 공원에 갔습니다", "ko"))
        self.assertTrue(wrong_language("We went to the park today", "ko"))
        self.assertFalse(wrong_language("Η γάτα είναι στο τραπέζι", "el"))
        self.assertTrue(wrong_language("Сегодня мы гуляли в парке", "pl"))
        self.assertFalse(wrong_language("", "en"))


class Run199Test(unittest.TestCase):
    def test_jobs(self):
        with tempfile.TemporaryDirectory() as work:
            fake = Path(work) / "harness"
            fake.mkdir()
            (fake / "run_199.sh").write_text((HERE / "run_199.sh").read_text())
            (fake / "run_166.sh").write_text('#!/bin/sh\nmkdir -p "$LOGS"; echo ", 0 failed" > "$LOGS/run_166.done"\n')
            for f in ("run_199.sh", "run_166.sh"):
                (fake / f).chmod(0o755)
            subprocess.run([str(fake / "run_199.sh")], check=True, env={
                "WORK": work, "PHASE": "ladder gguf auto today disfl", "COHERE2_SERVE": "x", "PATH": "/usr/bin:/bin"})
            jobs = (Path(work) / "logs-199" / "jobs-ladder+gguf+auto+today+disfl.txt").read_text().splitlines()
        self.assertEqual(len(jobs), 6 * 3 + 4 * 3 + 6 * 3 + 5 + 5)
        # every (engine, mode, set) once
        cells = [(j.split()[1], "--auto" in j, "clean" in j, s) for j in jobs for s in j.split()
                 if s.startswith(("fleurs-", "ls-", "disfl", "ami-"))]
        self.assertEqual(len(cells), len(set(cells)))
        big = [i for i, j in enumerate(jobs) if "cohere-transcribe-2-0-fp32 " in j]
        self.assertEqual(len(big), 6)
        self.assertTrue(all(b - a > 1 for a, b in zip(big, big[1:])))  # spread through the queue
        self.assertIn("--engine cohere-transcribe-2-0-nano-int8 --transcript-mode clean disfl ami-ihm", jobs)
        self.assertIn("--engine parakeet-ja-ctc fleurs-ja", jobs)


class GgufBackendTest(unittest.TestCase):
    def test_protocol(self):
        with tempfile.TemporaryDirectory() as d:
            serve = Path(d) / "serve"
            serve.write_text(FAKE_SERVE)
            serve.chmod(0o755)
            os.environ["COHERE2_SERVE"] = str(serve)
            try:
                e = C.ENGINES["cohere-transcribe-2-0-nano-gguf-q8_0"]
                self.assertEqual((e.gguf, e.model_subdir), ("cohere-transcribe-2.0-nano-Q8_0.gguf", "cohere2-gguf"))
                rec = C.transcriber(e, Path(d), "de", num_threads=2, transcript_mode="clean")
                self.assertEqual(rec.transcribe(np.zeros(1600, np.float32)),
                                 "de clean 1600 cohere-transcribe-2.0-nano-Q8_0.gguf 2")
                self.assertEqual(rec.loops_stopped, 0)
                rec.transcribe(np.zeros(7, np.float32))  # the fake's "repetition stopped"
                self.assertEqual(rec.loops_stopped, 1)
                self.assertEqual(rec.transcribe(np.zeros(0, np.float32)), "")
                rec.close()
                auto = C.transcriber(e, Path(d))
                self.assertTrue(auto.transcribe(np.ones(3, np.float32)).startswith("- verbatim 3 "))
                auto.close()
            finally:
                del os.environ["COHERE2_SERVE"]

    def test_onnx_engines_unchanged(self):
        self.assertEqual(C.ENGINES["cohere-transcribe-2-0-int8"].gguf, "")
        self.assertEqual(len(C.ENGINES), 12)  # 10 exports and the app's two catalog entries (#202)


if __name__ == "__main__":
    unittest.main()
