"""Is this venv's sherpa-onnx built from the repo's patches and pinned sources? (#250, #304)

setup.sh records what it built from in $VENV/sherpa-patches (patch-record.sh): the patch set's hash, the patch
names, and since #304 the sherpa-onnx and kaldi-native-fbank commits (native-pins.sh). Nothing rebuilds a venv when third_party/patches changes, so a shared venv can run
an old patch set for weeks: #245 then reported a Whisper loop the app had already fixed (#177's guard).
The suite (tests/test_venv_check.py), run.py and the merge gate refuse such a venv;
every other bench warns when it loads the native module (backends.native).

    python -m asrbench.venv_check            # this venv; exit 1 and the rebuild command when stale
    python -m asrbench.venv_check --venv DIR

PATCH_ROOT, as for setup.sh, points at the patches when the harness is copied out of the repo.
"""

import argparse
import os
import subprocess
import sys
from pathlib import Path

HARNESS = Path(__file__).resolve().parents[1]
# What every venv whose record names no commits was built from: the only pins setup.sh had until #304.
PINS_BEFORE_304 = {"sherpa-onnx": "11afbd009a7f8c08f4bcf2fc1b265d0df4670fbf",
                   "kaldi-native-fbank": "b09e686fe2084732ddd30d1ef80acfc0f13eaf01"}


def patch_root() -> Path:
    return Path(os.environ.get("PATCH_ROOT") or HARNESS.parents[1] / "third_party" / "patches")


def repo_record(root: Path) -> str:
    """What setup.sh would record now."""
    return subprocess.run([HARNESS / "patch-record.sh", root], capture_output=True, text=True, check=True).stdout


def patch_set(root: Path) -> str:
    """The patch set's hash, by setup.sh's rule."""
    return repo_record(root).split("\n", 1)[0]


def pins(record: str) -> dict[str, str]:
    """The source commits a record names: {"sherpa-onnx": …, "kaldi-native-fbank": …}."""
    return dict(line.split("@") for line in record.splitlines() if "@" in line) or PINS_BEFORE_304


def recorded_pins(venv: Path) -> dict[str, str] | None:
    record = venv / "sherpa-patches"
    return pins(record.read_text()) if record.is_file() else None


def recorded_patch_set(venv: Path) -> str | None:
    record = venv / "sherpa-patches"
    return record.read_text().split("\n", 1)[0] if record.is_file() else None


def problem(venv: Path | None = None, root: Path | None = None) -> str | None:
    """Why this venv doesn't match the repo's patches (with the rebuild command), or None when it does."""
    venv = Path(venv or sys.prefix).resolve()
    root = root or patch_root()
    rebuild = (f"Rebuild it: {'PATCH_ROOT=' + str(root) + ' ' if 'PATCH_ROOT' in os.environ else ''}"
               f"WORK={venv.parent} VENV={venv.name} {HARNESS / 'setup.sh'}")
    try:
        record = repo_record(root)
        want = record.split("\n", 1)[0]
    except subprocess.CalledProcessError:
        return (f"{root}: no sherpa-onnx/ and kaldi-native-fbank/ patch directories, so {venv} can't be checked "
                "(set PATCH_ROOT).")
    have = recorded_patch_set(venv)
    if have is None:
        return f"{venv}: no sherpa-patches record (not built by setup.sh); the repo's patch set is {want}. {rebuild}"
    if have != want:
        return (f"{venv}: its sherpa-onnx was built from patch set {have}, but {root} is patch set {want}, "
                f"so its results don't show what the app does. {rebuild}")
    built, pinned = recorded_pins(venv), pins(record)
    if built != pinned:
        moved = ", ".join(f"{k} {built.get(k)} (the repo pins {v})" for k, v in pinned.items() if built.get(k) != v)
        return f"{venv}: built from {moved}, so its results don't show what the app does. {rebuild}"
    return None


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__.split("\n", 1)[0])
    ap.add_argument("--venv", type=Path, help="default: the running interpreter's venv")
    args = ap.parse_args()
    why = problem(args.venv)
    if why:
        raise SystemExit(f"STALE VENV: {why}")
    venv = Path(args.venv or sys.prefix).resolve()
    print(f"{venv}: sherpa-onnx built from the repo's patch set {recorded_patch_set(venv)}")


if __name__ == "__main__":
    main()
