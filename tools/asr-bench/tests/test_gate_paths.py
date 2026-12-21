"""#250: the merge gate runs this suite when a file it mirrors changes, so its trigger list
(tools/dev/asr-bench-paths.txt) must cover every repo file the harness reads or ports."""

import re
import subprocess
import unittest
from pathlib import Path

HARNESS = Path(__file__).resolve().parents[1]
REPO = HARNESS.parents[1]
PATHS = REPO / "tools/dev/asr-bench-paths.txt"


def gate_paths() -> list[str]:
    return [line.strip().rstrip("/") for line in PATHS.read_text().splitlines()
            if line.strip() and not line.startswith("#")]


def harness_references(sources: list[Path]) -> set[str]:
    """Repo paths in the harness's code: quoted app/, textproc/ or third_party/ paths, ../-relative ones,
    `parents[3] / "a" / "b"` chains, and the names of Kotlin files (ported code names its Kotlin source in a comment)."""
    refs, names = set(), set()
    for src in sources:
        text = src.read_text()
        refs |= set(re.findall(r'"((?:app|textproc|third_party)/[\w./-]+)"', text))
        refs |= set(re.findall(r'(?:\.\./)+((?:app|textproc|third_party)/[\w./-]+)', text))  # shell: $HERE/../../app/...
        for chain in re.findall(r'parents\[3\]((?:\s*/\s*"[^"]+")+)', text):
            refs.add("/".join(re.findall(r'"([^"]+)"', chain)))
        names |= set(re.findall(r"\b([A-Z]\w+\.kt)\b", text))
    return refs | {f"*/{name}" for name in names}


@unittest.skipUnless((REPO / ".git").exists() and PATHS.is_file(), "needs the repo checkout around tools/asr-bench")
class GatePathsTest(unittest.TestCase):
    def test_every_file_the_harness_mirrors_is_in_the_gates_list(self):
        sources = [p for p in HARNESS.rglob("*") if p.suffix in (".py", ".sh") and p.is_file()]
        covered = gate_paths()
        missing = []
        for ref in sorted(harness_references(sources)):
            files = subprocess.run(["git", "-C", REPO, "ls-files", "--", ref if ref.startswith("*") else f"{ref}*"],
                                   capture_output=True, text=True, check=True).stdout.split()
            missing += [f for f in files if not any(f == p or f.startswith(p + "/") for p in covered)]
        self.assertEqual(missing, [], f"add these to {PATHS.relative_to(REPO)}")

    def test_the_finder_sees_the_known_mirrors(self):
        refs = harness_references([HARNESS / "tests/test_df3_langs.py", HARNESS / "tests/test_restart.py"])
        self.assertIn("app/src/test/resources/recommender-snapshot.txt", refs)
        self.assertIn("third_party/patches", refs)
        self.assertIn("*/TextPipelineTest.kt", refs)
        sh = harness_references([HARNESS / "softagc-parity/build.sh"])
        self.assertTrue(any(r.startswith("app/src/main/java/app/marmalade/stt/speech") for r in sh), sh)


if __name__ == "__main__":
    unittest.main()
