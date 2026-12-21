"""run_166.sh's memory budget (#172): a fake python stands in for the decoders and records how many
ran at once."""

import subprocess
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent.parent

FAKE_PY = """#!/usr/bin/env bash
out="${@: -1}"
mkdir -p "$out/live"; touch "$out/live/$$"
echo "$(ls "$out/live" | wc -l) $*" >> "$out/starts"
sleep 10  # outlives the runner's 1 s pause between starts
rm "$out/live/$$"
"""


def run(tmp: Path, jobs: list[str], avail_gb: int = 50, **env: str) -> subprocess.CompletedProcess:
    py = tmp / "py"
    py.write_text(FAKE_PY)
    py.chmod(0o755)
    no_game = tmp / "no-game"
    no_game.write_text("#!/bin/sh\nexit 1\n")
    no_game.chmod(0o755)
    meminfo = tmp / "meminfo"
    meminfo.write_text(f"MemTotal: 65000000 kB\nMemAvailable: {avail_gb * 1048576} kB\n")
    (tmp / "jobs.txt").write_text("\n".join(jobs) + "\n")
    return subprocess.run(
        ["bash", str(HERE / "run_166.sh")], capture_output=True, text=True, timeout=120,
        env={"PATH": "/usr/bin:/bin", "WORK": str(tmp), "C": str(tmp), "JOBS": str(tmp / "jobs.txt"),
             "PY": str(py), "GAME_CHECK": str(no_game), "MIN_GAP": "0", "TICK": "0.2",
             "MEMINFO": str(meminfo), **env})


def starts(tmp: Path) -> list[tuple[int, str]]:
    path = tmp / "starts"
    if not path.exists():
        return []
    return [(int(n), rest) for n, rest in (line.split(" ", 1) for line in path.read_text().splitlines())]


class MemoryBudgetTest(unittest.TestCase):
    def setUp(self):
        self._dir = tempfile.TemporaryDirectory()
        self.tmp = Path(self._dir.name)

    def tearDown(self):
        self._dir.cleanup()

    def test_budget_caps_big_decoders(self):
        # 12 GB holds four turbo decoders at ~3 GB, though P would allow six
        r = run(self.tmp, ["decode --engine whisper-turbo --cells a"] * 5)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        s = starts(self.tmp)
        self.assertEqual(len(s), 5)
        self.assertEqual(max(n for n, _ in s), 4)

    def test_p_caps_small_decoders(self):
        # eight Ultra jobs at ~1.5 GB fit 12 GB; P=6 is the cap
        r = run(self.tmp, ["decode --engine parakeet-ultra --cells a"] * 8)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(max(n for n, _ in starts(self.tmp)), 6)

    def test_low_memory_gives_up_without_starting(self):
        r = run(self.tmp, ["turn --cells a"], avail_gb=10, GIVE_UP="1")
        self.assertEqual(r.returncode, 2, r.stdout + r.stderr)
        self.assertEqual(starts(self.tmp), [])
        self.assertIn("low memory", (self.tmp / "logs" / "run_166.done").read_text())
