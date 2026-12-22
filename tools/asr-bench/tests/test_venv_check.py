"""#250: the suite fails on a venv built from other patches than the repo's (asrbench.venv_check)."""

import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

from asrbench import venv_check

PATCHES = Path(__file__).resolve().parents[3] / "third_party/patches"


class VenvCheckTest(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.root = self.tmp / "patches"
        for d in ("sherpa-onnx", "kaldi-native-fbank"):
            (self.root / d).mkdir(parents=True)
        (self.root / "sherpa-onnx/0001-a.patch").write_text("a\n")
        self.venv = self.tmp / "venv"
        self.venv.mkdir()

    def record(self, first_line: str) -> None:
        (self.venv / "sherpa-patches").write_text(f"{first_line}\nsherpa-onnx/0001-a.patch\n")

    def test_a_matching_record_passes(self):
        self.record(venv_check.patch_set(self.root))
        self.assertIsNone(venv_check.problem(self.venv, self.root))

    def test_a_wrong_hash_is_stale_and_says_how_to_rebuild(self):
        want = venv_check.patch_set(self.root)
        self.record("0123456789abcdef")
        why = venv_check.problem(self.venv, self.root)
        self.assertIn("0123456789abcdef", why)
        self.assertIn(want, why)
        self.assertIn(f"WORK={self.tmp.resolve()} VENV=venv ", why)
        self.assertIn("setup.sh", why)

    def test_a_changed_patch_makes_the_venv_stale(self):
        self.record(venv_check.patch_set(self.root))
        (self.root / "sherpa-onnx/0001-a.patch").write_text("a, changed\n")
        self.assertIsNotNone(venv_check.problem(self.venv, self.root))

    def test_a_venv_built_from_other_sources_is_stale(self):
        # #304: a bump of sherpa-onnx or kaldi-native-fbank that leaves the patches alone.
        record = venv_check.repo_record(self.root)
        (self.venv / "sherpa-patches").write_text(record)
        self.assertIsNone(venv_check.problem(self.venv, self.root))
        pin = venv_check.pins(record)["kaldi-native-fbank"]
        (self.venv / "sherpa-patches").write_text(record.replace(pin, "0" * 40))
        why = venv_check.problem(self.venv, self.root)
        self.assertIn(f"kaldi-native-fbank {'0' * 40} (the repo pins {pin})", why)

    def test_a_record_without_commits_is_from_the_first_pins(self):
        self.record(venv_check.patch_set(self.root))
        with mock.patch.dict(venv_check.PINS_BEFORE_304, {"sherpa-onnx": "0" * 40}):
            self.assertIn("sherpa-onnx " + "0" * 40, venv_check.problem(self.venv, self.root))

    @unittest.skipUnless((PATCHES.parents[1] / ".git").exists(), "needs the repo checkout around tools/asr-bench")
    def test_the_pins_are_the_apps_submodules(self):
        for name, commit in venv_check.pins(venv_check.repo_record(PATCHES)).items():
            out = subprocess.run(["git", "-C", PATCHES.parents[1], "ls-files", "-s", f"third_party/{name}"],
                                 capture_output=True, text=True, check=True).stdout
            self.assertEqual(out.split()[1], commit, name)

    def test_no_record_or_no_patches_is_a_problem(self):
        self.assertIn("no sherpa-patches record", venv_check.problem(self.venv, self.root))
        self.assertIn("can't be checked", venv_check.problem(self.venv, self.tmp / "nowhere"))

    def test_no_patches_hash_empty_input(self):
        (self.root / "sherpa-onnx/0001-a.patch").unlink()
        self.assertEqual(venv_check.patch_set(self.root), "e3b0c44298fc1c14")  # sha256 of b""

    def test_a_missing_patch_directory_is_a_problem_not_a_crash(self):
        (self.root / "kaldi-native-fbank").rmdir()
        self.assertIn("can't be checked", venv_check.problem(self.venv, self.root))

    def test_the_cli_exits_1_on_a_stale_venv(self):
        self.record("0123456789abcdef")
        out = subprocess.run([sys.executable, "-m", "asrbench.venv_check", "--venv", self.venv],
                             cwd=Path(__file__).resolve().parents[1], capture_output=True, text=True,
                             env={"PATCH_ROOT": str(self.root), "PATH": "/usr/bin:/bin"})
        self.assertEqual(out.returncode, 1, out.stderr)
        self.assertIn("STALE VENV", out.stderr)


class ThisVenvTest(unittest.TestCase):
    @unittest.skipUnless(PATCHES.is_dir(), "needs the repo checkout around tools/asr-bench")
    @unittest.skipUnless((Path(sys.prefix) / "sherpa-patches").is_file(), "not a setup.sh venv")
    def test_this_venv_is_built_from_the_repos_patches(self):
        why = venv_check.problem(Path(sys.prefix), PATCHES)
        if why:
            self.fail(why)


if __name__ == "__main__":
    unittest.main()
