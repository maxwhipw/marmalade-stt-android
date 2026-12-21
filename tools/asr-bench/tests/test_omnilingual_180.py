"""#180: Omnilingual ASR against Whisper turbo: the SVQ sets, the FLEURS flag and report_180's language pairs."""

import json
import subprocess
import tempfile
import unittest
from pathlib import Path

from asrbench import prepare_data
from asrbench.report_175 import FLEURS_TRAINED
from asrbench.report_180 import PAIRS, pair_rows

HERE = Path(__file__).resolve().parent.parent


class SetsTest(unittest.TestCase):
    def test_svq_sets_are_registered_with_pinned_files(self):
        for lang, (locale, digest) in prepare_data.SVQ_LOCALES.items():
            self.assertIn(f"svq-{lang}", prepare_data.SETS)
            self.assertRegex(digest, "^[0-9a-f]{64}$")
            self.assertTrue(locale.startswith(f"{lang}_"))

    def test_omnilingual_is_flagged_as_fleurs_trained(self):
        self.assertIn("omnilingual-300m-ctc-v2", FLEURS_TRAINED)

    def test_run_180_jobs(self):
        with tempfile.TemporaryDirectory() as work:
            # The queue runner itself is replaced by a no-op that marks the run done.
            fake = Path(work) / "harness"
            fake.mkdir()
            (fake / "run_180.sh").write_text((HERE / "run_180.sh").read_text())
            (fake / "run_166.sh").write_text('#!/bin/sh\nmkdir -p "$LOGS"; echo ", 0 failed" > "$LOGS/run_166.done"\n')
            for f in ("run_180.sh", "run_166.sh"):
                (fake / f).chmod(0o755)
            subprocess.run([str(fake / "run_180.sh")], check=True,
                           env={"WORK": work, "PHASE": "turbo omni svq pairs", "PATH": "/usr/bin:/bin"})
            jobs = (Path(work) / "logs-180" / "jobs-turbo+omni+svq+pairs.txt").read_text().splitlines()
        self.assertIn("--engine whisper-turbo --auto --spoken fleurs-ta", jobs)
        self.assertIn("--engine whisper-turbo fleurs-tr", jobs)
        self.assertNotIn("--engine whisper-turbo fleurs-ta", jobs)  # the app offers no Tamil hint
        self.assertIn("--engine whisper-turbo --hint ur fleurs-en", jobs)
        omni_sets = {s for j in jobs if "omnilingual" in j for s in j.split()[2:]}
        for s in ("fleurs-km", "fleurs-gu", "fleurs-en", "svq-id"):
            self.assertIn(s, omni_sets)
        # Turbo jobs alternate with the rest, so the memory budget doesn't hold the small ones back.
        self.assertIn("whisper-turbo", jobs[0])
        self.assertNotIn("whisper-turbo", jobs[1])


class PairsTest(unittest.TestCase):
    def test_one_engine_for_both_languages(self):
        work = Path(tempfile.mkdtemp())

        def write(engine, name, hyps, refs, lang):
            d = work / "r" / engine
            d.mkdir(parents=True, exist_ok=True)
            (d / f"{name}.jsonl").write_text("".join(
                json.dumps({"id": str(i), "lang": lang, "ref": r, "hyp": h}, ensure_ascii=False) + "\n"
                for i, (r, h) in enumerate(zip(refs, hyps))))

        ur = ["یہ اردو ہے", "ایک دو"]
        en = ["this is english", "one two"]
        write("omnilingual-300m-ctc-v2", "fleurs-ur", ["یہ اردو ہے", "एक दो"], ur, "ur")
        write("omnilingual-300m-ctc-v2", "fleurs-en", ["this is english", "one two"], en, "en")
        write("whisper-turbo", "fleurs-ur", ["یہ اردو ہے", "ایک دو"], ur, "ur")
        write("whisper-turbo", "fleurs-en@hint-ur", ["یہ انگریزی ہے", "one two"], en, "en")
        write("parakeet-ultra", "fleurs-en", ["this is english", "one two"], en, "en")
        rows = {r["setup"]: r for r in pair_rows(work, "r", "ur")}
        self.assertEqual(len(rows), len(PAIRS["ur"]))
        omni = rows["Omnilingual ASR"]
        self.assertEqual((omni["ur"]["other_script"], omni["en"]["other_script"]), (1, 0))
        self.assertEqual(omni["en"]["wer"], 0)
        self.assertAlmostEqual(omni["mean_wer"], omni["ur"]["wer"] / 2)
        set_to_urdu = rows["Whisper turbo, set to Urdu (the app's Urdu engine)"]
        self.assertEqual(set_to_urdu["en"]["other_script"], 1)  # English heard as Urdu
        self.assertEqual(set_to_urdu["ur"]["wer"], 0)
        # Ultra has no Urdu run: English only, no mean. Auto-detect had no runs at all.
        self.assertNotIn("ur", rows["Parakeet Ultra (the app's English engine)"])
        self.assertNotIn("mean_wer", rows["Parakeet Ultra (the app's English engine)"])
        self.assertNotIn("en", rows["Whisper turbo, auto-detect"])


if __name__ == "__main__":
    unittest.main()
