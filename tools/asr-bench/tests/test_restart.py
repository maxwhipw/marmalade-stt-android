"""asrbench.restart: Phantoms.cutRestart's port (#77), on TextPipelineTest.restarts' cases."""

import re
import subprocess
import tempfile
import unittest
from pathlib import Path

from asrbench.backends import LOOP_FLAG_PATCH, build_patches, require_loop_flag
from asrbench.restart import cut_restart

SETUP = Path(__file__).resolve().parents[1] / "setup.sh"
PATCHES = Path(__file__).resolve().parents[3] / "third_party/patches"

PIPELINE_TEST = (Path(__file__).resolve().parents[3]
                 / "textproc/src/test/kotlin/app/marmalade/stt/textproc/TextPipelineTest.kt")
JA = "昆虫学者はこの昆虫群について昆虫という名称を正式な意味で使用しています。"


class RestartTest(unittest.TestCase):
    def test_cases(self):
        cases = [
            (JA + "昆虫学者は", JA),
            ("文明とは、人々の文化のことです。文明とは、文明とは", "文明とは、人々の文化のことです。"),
            ("文明とは、人々の文化のことです。文明とは、", "文明とは、人々の文化のことです。"),
            ("Well, I think so. Well,", "Well, I think so."),
            ("Apija je glavni grad Samoe. Ima 40.000 stanovnika. Apija", "Apija je glavni grad Samoe. Ima 40.000 stanovnika."),
            ("कैलिफोर्निया के गवर्नर ने बिल पर हस्ताक्षर किए। कैलिफोर्निया के", "कैलिफोर्निया के गवर्नर ने बिल पर हस्ताक्षर किए।"),
            ("Well, I think so. It works. well I", "Well, I think so. It works."),
            ("But it is true. I hate him. I hate him.", None),
            ("That one. That one", None),
            (JA + JA[:-1], None),
            ("बच्चे कभी कभी", None),
            ("今日はいろいろ考えました。いろいろ", None),
            ("いろいろ考えました。いろいろ", "いろいろ考えました。"),
            ("It was very very good. Very very", None),
            ("I went home. I went.", None),
            ("كيف حالك اليوم. كيف حالك؟", None),
            ("I went home. I went…", None),
            ('I went home. "I went."', None),
            ("I went home. Then we", None),
            ("Sundarbans is big. Sundar", None),
            ("I went home and I", None),
            ("私は行きました。私", None),
            ("", None),
        ]
        for text, expected in cases:
            self.assertEqual(cut_restart(text), text if expected is None else expected, text)

    @unittest.skipUnless(PIPELINE_TEST.exists(), "needs the repo checkout around tools/asr-bench")
    def test_same_cases_as_the_app(self):
        # Every input and expected text of the Kotlin test, through the port (the JA constant expanded).
        body = re.search(r"fun restarts\(\) \{(.*?)\n    \}\n", PIPELINE_TEST.read_text(), re.S).group(1)
        literal = r'(ja \+ ja\.dropLast\(1\)|ja \+ "[^"]*"|ja|"(?:[^"\\]|\\.)*")'
        triples = re.findall(r'Triple\("[^"]*",\s*' + literal + r',\s*' + literal + r'\)', body)
        self.assertGreaterEqual(len(triples), 23)

        def value(lit: str) -> str:
            if lit == "ja":
                return JA
            if lit == "ja + ja.dropLast(1)":
                return JA + JA[:-1]
            if lit.startswith("ja + "):
                return JA + lit[6:-1]
            return lit[1:-1].replace('\\"', '"')
        for text, expected in triples:
            self.assertEqual(cut_restart(value(text)), value(expected), text)


class LoopFlagBuildTest(unittest.TestCase):
    """#159: the trim waits for patch 0012's flag, so a Whisper run refuses a build without it."""

    def record(self, text: str | None) -> Path:
        venv = Path(self.enterContext(tempfile.TemporaryDirectory()))
        if text is not None:
            (venv / "sherpa-patches").write_text(text)
        return venv

    def test_refuses_a_build_without_the_patch(self):
        for text in (None, "8987babed2d099aa\n",  # no record; a record from before #159 (the hash only)
                     "1234\nsherpa-onnx/0007-whisper-loop-guard.patch\n"):
            with self.subTest(text=text), self.assertRaises(SystemExit) as e:
                require_loop_flag(self.record(text))
            self.assertIn("--no-restart-trim", str(e.exception.code))

    @unittest.skipUnless(PATCHES.is_dir(), "needs the repo checkout around tools/asr-bench")
    def test_setup_records_the_repos_patches(self):
        self.assertTrue((PATCHES / LOOP_FLAG_PATCH).is_file())
        # The record setup.sh writes comes from patch-record.sh (#250).
        self.assertIn('patch_record="$("$HERE/patch-record.sh" "$PATCH_ROOT")"', SETUP.read_text())
        out = subprocess.run([SETUP.parent / "patch-record.sh", PATCHES], capture_output=True, text=True,
                             check=True).stdout
        venv = self.record(out)
        names = sorted(f"{d}/{f.name}" for d in ("sherpa-onnx", "kaldi-native-fbank") for f in (PATCHES / d).glob("*.patch"))
        self.assertEqual(sorted(build_patches(venv)), names)
        require_loop_flag(venv)


if __name__ == "__main__":
    unittest.main()
