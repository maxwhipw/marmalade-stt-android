"""Is `session.SoftAgc` the app's SoftAgc.kt, sample for sample? (#170)

    softagc-parity/build.sh $CLASSES                      # compile SoftAgc.kt + a runner (needs a JDK)
    python -m asrbench.softagc_parity --classes $CLASSES [--write] [--npy a.npy b.npy ...]

Runs the Kotlin on `streams()` (synthetic, seeded: a quiet first word, a pause long enough for the
release, a background talker under the user, hops near clipping, digital zeros, a short last hop)
and compares its float32 output with the Python's. `--write` records the Kotlin outputs' SHA-256 in
`tests/fixtures/softagc_kotlin.json`; `tests/test_softagc_parity.py` checks the Python against those
hashes without a JDK. `--npy`: also compare on given streams (e.g. a cleanup bench's
`prep/_pre/<id>.npy`, the high-passed mic streams), without recording them.
"""

import argparse
import hashlib
import json
import subprocess
import sys
import tempfile
from pathlib import Path

import numpy as np

SR = 16_000
HOP = 1_600
FIXTURE = Path(__file__).resolve().parents[1] / "tests" / "fixtures" / "softagc_kotlin.json"


def _speech(rng: np.random.Generator, seconds: float, dbfs: float) -> np.ndarray:
    """Noise under a 4 Hz syllable envelope, at an RMS of `dbfs`."""
    n = int(seconds * SR)
    t = np.arange(n) / SR
    env = np.clip(np.sin(2 * np.pi * 4 * t + rng.uniform(0, 6)), 0, None) ** 2
    x = rng.standard_normal(n) * env
    return (x * (10 ** (dbfs / 20) / np.sqrt(np.mean(x * x)))).astype(np.float32)


def _floor(rng: np.random.Generator, seconds: float, dbfs: float = -70.0) -> np.ndarray:
    return (rng.standard_normal(int(seconds * SR)) * 10 ** (dbfs / 20)).astype(np.float32)


def streams() -> dict[str, np.ndarray]:
    r = [np.random.default_rng(170 + k) for k in range(4)]
    return {
        "dictation": np.concatenate([_floor(r[0], 0.5), _speech(r[0], 2.0, -35), _floor(r[0], 1.5),
                                     _speech(r[0], 1.7, -42), _floor(r[0], 1.0)]),
        "background": np.concatenate([_floor(r[1], 0.3), _speech(r[1], 2.0, -25), _speech(r[1], 8.0, -45),
                                      _speech(r[1], 1.5, -27), _speech(r[1], 3.0, -48)]),
        "loud": np.concatenate([np.zeros(4000, np.float32), _speech(r[2], 1.0, -6), np.zeros(2 * HOP, np.float32),
                                _speech(r[2], 1.0, -50), _floor(r[2], 0.2)[:2345]]),
        "quiet": np.concatenate([_floor(r[3], 0.5, -85), _speech(r[3], 4.0, -57), _floor(r[3], 0.5, -85)]),
    }


def python_out(x: np.ndarray) -> np.ndarray:
    from .session import SoftAgc

    g = SoftAgc()
    return np.concatenate([g.process(x[i:i + HOP].copy()) for i in range(0, len(x), HOP)])


def kotlin_out(classes: Path, x: np.ndarray) -> np.ndarray:
    with tempfile.TemporaryDirectory(prefix="c170kt-") as d:
        src, dst = Path(d) / "in.f32", Path(d) / "out.f32"
        x.astype("<f4").tofile(src)
        subprocess.run(["java", "-cp", f"{classes}:{(classes / 'stdlib.txt').read_text().strip()}", "SoftAgcRunKt",
                        str(src), str(dst), str(HOP)], check=True)
        return np.fromfile(dst, "<f4")


def digest(y: np.ndarray) -> str:
    return hashlib.sha256(y.astype("<f4").tobytes()).hexdigest()


def compare(name: str, k: np.ndarray, p: np.ndarray) -> bool:
    diff = int(np.count_nonzero(k != p))
    print(f"{name}: {len(k)} samples, {diff} differ, max |diff| {float(np.abs(k - p).max()) if len(k) else 0.0:.3e}")
    return diff == 0 and len(k) == len(p)


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--classes", type=Path, required=True, help="build.sh's output dir")
    ap.add_argument("--write", action="store_true", help="record the Kotlin outputs' hashes in the fixture")
    ap.add_argument("--npy", type=Path, nargs="*", default=[])
    args = ap.parse_args()
    ok, hashes = True, {}
    for name, x in streams().items():
        k = kotlin_out(args.classes, x)
        ok &= compare(name, k, python_out(x))
        hashes[name] = digest(k)
    for path in args.npy:
        x = np.load(path).astype(np.float32)
        ok &= compare(path.name, kotlin_out(args.classes, x), python_out(x))
    if args.write:
        FIXTURE.parent.mkdir(parents=True, exist_ok=True)
        FIXTURE.write_text(json.dumps({"hop": HOP, "sha256": hashes}, indent=1) + "\n")
        print(f"wrote {FIXTURE}")
    sys.exit(0 if ok else 1)


if __name__ == "__main__":
    main()
