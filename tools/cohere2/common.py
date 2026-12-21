"""Helpers shared by the #199 scripts: the model repo's test clips and a plain edit distance."""

import json
import wave
from pathlib import Path

import numpy as np


def read_wav(path: Path) -> np.ndarray:
    """16 kHz mono 16-bit PCM WAV (the model repo's tests/audio) -> float32 in [-1, 1)."""
    with wave.open(str(path)) as w:
        assert (w.getframerate(), w.getnchannels(), w.getsampwidth()) == (16_000, 1, 2), path
        return np.frombuffer(w.readframes(w.getnframes()), np.int16).astype(np.float32) / 32768.0


def test_clips(src: Path, limit: int | None = None) -> list[dict]:
    """tests/samples.json's entries, each with its audio under "samples"."""
    rows = json.loads((src / "tests" / "samples.json").read_text())["samples"][:limit]
    for s in rows:
        s["samples"] = read_wav(src / "tests" / s["audio"])
    return rows


def edits(a: list, b: list) -> int:
    prev = list(range(len(b) + 1))
    for i, x in enumerate(a, 1):
        cur = [i]
        for j, y in enumerate(b, 1):
            cur.append(min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + (x != y)))
        prev = cur
    return prev[-1]
