"""gpl-guard.sh fails on espeak/piper strings wherever they are in the library (#304)."""

import subprocess
import tempfile
import unittest
from pathlib import Path

GUARD = Path(__file__).resolve().parents[1] / "gpl-guard.sh"


class GplGuardTest(unittest.TestCase):
    def guard(self, content: bytes | None) -> subprocess.CompletedProcess:
        site = Path(self.enterContext(tempfile.TemporaryDirectory()))
        if content is not None:
            (site / "sherpa_onnx/lib").mkdir(parents=True)
            (site / "sherpa_onnx/lib/_sherpa_onnx.so").write_bytes(content)
        return subprocess.run([GUARD, site], capture_output=True, text=True)

    # Megabytes of other strings after the match: more than a pipe holds.
    FILLER = b"some_other_symbol_name\0" * 100_000

    def test_a_clean_library_passes(self):
        self.assertEqual(self.guard(self.FILLER).returncode, 0)

    def test_a_match_near_the_start_of_a_large_library_fails(self):
        for word in (b"espeak_bar", b"libpiper_phonemize"):
            out = self.guard(b"\0" + word + b"\0" + self.FILLER)
            self.assertEqual(out.returncode, 1, word)
            self.assertIn("strings found", out.stderr)

    def test_no_library_fails(self):
        self.assertIn("no sherpa-onnx library", self.guard(None).stderr)


if __name__ == "__main__":
    unittest.main()
