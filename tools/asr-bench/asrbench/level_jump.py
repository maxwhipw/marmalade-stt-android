"""Level jumps: quieter speech straight after louder speech, with no pause (#239).

    python -m asrbench.level_jump prepare --work $WORK   # builds data/level-jump from fleurs-en
    python -m asrbench.level_jump check --work $WORK     # the VAD alone; exits 1 below BUDGET
    python -m asrbench.run --work $WORK --engine parakeet-ultra level-jump   # decode the set
    python -m asrbench.level_jump score --work $WORK --results results parakeet-ultra

Silero carries its recurrent state across segments. Before sherpa patch 0014, right after loud
speech it kept speech 20 dB or more quieter below its threshold: the segment closed about a second
into the quieter speech and no onset came for the rest, so none of it was decoded (a 28 s clip of
three FLEURS sentences at their own levels came back as its first sentence). The same quiet
sentences on their own were detected and transcribed in full. Patch 0014 gives the model a fresh
state after each segment.

Run from a harness copy one level under $WORK, as run.py (the manifests' audio paths are `../raw/...`).
Each clip is a FLEURS-en sentence at -25 dBFS RMS followed at once by another `drop_db` quieter
(both cut to their speech, `trim`). `check` runs the app's VAD over every clip as `offline_session`
feeds it (the AGC stand-in, or `--soft-agc` for a mic without a platform AGC) and measures how much
of the quieter sentence its segments cover. Run it after any change to the VAD, its settings or its
patches. A venv without patch 0014's `reset_model` is refused (`ASRBENCH_VAD_WITHOUT_RESET=1` measures it anyway:
coverage then falls to 0.57 at 20 dB and 0.22 at 30 dB).

The first ~1.2 s of the quieter sentence can still be lost: Silero hears it as the minimum silence
that ends the louder segment, and the fresh state only starts at that segment's end (the session resets
the model when the segment closes, `session.feed_vads`).
"""

import argparse
import json
import random
import re
import sys
from pathlib import Path

import numpy as np

from .backends import SAMPLE_RATE, VAD_WINDOW_SIZE, silero_vad
from .session import feed_vads

LOUD_DBFS = -25.0
DROPS_DB = (0, 10, 20, 30)
PAIRS = 20
SEED = 239
SET = "level-jump"
# The least mean coverage of the quieter sentence (share of its samples inside a VAD segment) per
# drop. Measured 2026-12-19 (#239) on the host, AGC stand-in / SoftAgc: with patch 0014 0.87/0.87,
# 0.87/0.88, 0.86/0.85, 0.81/0.80 at 0/10/20/30 dB; without it 0.87/0.87, 0.85/0.86, 0.57/0.55,
# 0.22/0.26. The budget is 0.05 under the lowest with the patch. At 0 dB the cover isn't 1: the
# segments start ~0.3 s after the onset and end at the last speech, inside trim's margins.
BUDGET = {0: 0.82, 10: 0.82, 20: 0.80, 30: 0.75}
# And no single pair below this (#239 review): a mean can hide one pair that lost its quieter sentence.
PAIR_FLOOR = 0.5

_TRIM_FRAME = 320  # 20 ms
_TRIM_RANGE_DB = 35.0  # frames this far below the loudest count as speech
_TRIM_MARGIN = 800  # 50 ms kept around the speech


def trim(x: np.ndarray) -> np.ndarray:
    """`x` cut to its speech: from the first to the last 20 ms frame within 35 dB of the loudest,
    plus 50 ms each side."""
    n = len(x) // _TRIM_FRAME
    if n == 0:
        return x
    e = 10 * np.log10(np.mean(np.square(x[:n * _TRIM_FRAME].reshape(n, _TRIM_FRAME), dtype=np.float64), axis=1)
                      + 1e-12)
    on = np.flatnonzero(e > e.max() - _TRIM_RANGE_DB)
    return x[max(on[0] * _TRIM_FRAME - _TRIM_MARGIN, 0):min((on[-1] + 1) * _TRIM_FRAME + _TRIM_MARGIN, len(x))]


def at_dbfs(x: np.ndarray, dbfs: float) -> np.ndarray:
    """`x` scaled to `dbfs` RMS."""
    rms = float(np.sqrt(np.mean(np.square(x, dtype=np.float64))))
    return (x * (10 ** (dbfs / 20) / rms)).astype(np.float32) if rms > 0 else x


def jump_clip(loud: np.ndarray, quiet: np.ndarray, drop_db: float) -> tuple[np.ndarray, int]:
    """The two sentences, trimmed, at LOUD_DBFS and drop_db below it with no pause; and where the
    quieter one starts."""
    a, b = at_dbfs(trim(loud), LOUD_DBFS), at_dbfs(trim(quiet), LOUD_DBFS - drop_db)
    return np.concatenate([a, b]), len(a)


def coverage(segments: list[tuple[int, int]], lo: int, hi: int) -> float:
    """The share of [lo, hi) inside the (start, length) segments, which don't overlap."""
    inside = sum(max(0, min(s + n, hi) - max(s, lo)) for s, n in segments)
    return inside / (hi - lo) if hi > lo else 0.0


def words(text: str) -> list[str]:
    return re.sub(r"[^a-z0-9' ]", " ", text.lower()).split()


def kept(hyp: str, second: str) -> float:
    """The share of the quieter sentence's words found in the transcript (bag of words: the first
    sentence's words count too, so this is an upper bound)."""
    have, want = set(words(hyp)), words(second)
    return sum(w in have for w in want) / len(want) if want else 1.0


def prepare(work: Path) -> None:
    from .make_synthetic import write_wav
    from .run import load_audio, read_jsonl

    src = read_jsonl(work / "data" / "fleurs-en" / "manifest.jsonl")
    if not src:
        raise SystemExit("needs the fleurs-en set (prepare_data fleurs-en)")
    rng = random.Random(SEED)
    pairs = [rng.sample(src, 2) for _ in range(PAIRS)]
    audio_dir, data_dir = work / "raw" / SET, work / "data" / SET
    audio_dir.mkdir(parents=True, exist_ok=True)
    data_dir.mkdir(parents=True, exist_ok=True)
    rows = []
    for drop in DROPS_DB:
        for j, (a, b) in enumerate(pairs):
            x, split = jump_clip(load_audio(a["audio"]), load_audio(b["audio"]), drop)
            name = f"jump{drop}-{j:02d}"
            write_wav(audio_dir / f"{name}.wav", x)
            rows.append({"id": name, "audio": f"../raw/{SET}/{name}.wav", "text": f"{a['text']} {b['text']}",
                         "lang": "en", "drop_db": drop, "split": split, "second": b["text"]})
    (data_dir / "manifest.jsonl").write_text("".join(json.dumps(r, ensure_ascii=False) + "\n" for r in rows))
    print(f"{len(rows)} clips in {data_dir}")


def vad_segments(vad, hops: list[np.ndarray]) -> list[tuple[int, int]]:
    """The (start, length) of every segment the VAD closes over the hops, then its flush, in samples
    from the first hop, fed in whole windows as `offline_session` feeds it (`feed_vads`: the model
    starts fresh at each segment end)."""
    vad.reset()
    buf = np.concatenate(hops)
    segments = []
    for i in range(0, len(buf) - VAD_WINDOW_SIZE, VAD_WINDOW_SIZE):  # offline_session's `offset + W < len`
        feed_vads(vad, buf[i:i + VAD_WINDOW_SIZE])
        while not vad.empty():
            segments.append((vad.front.start, len(vad.front.samples)))
            vad.pop()
    vad.flush()
    while not vad.empty():
        segments.append((vad.front.start, len(vad.front.samples)))
        vad.pop()
    return segments


def check(work: Path, soft_agc: bool) -> dict[int, list[float]]:
    """Per drop, each pair's cover of its quieter sentence."""
    from .run import load_audio, read_jsonl
    from .session import agc, mic_hops

    rows = read_jsonl(work / "data" / SET / "manifest.jsonl")
    if not rows:
        raise SystemExit(f"no {SET} set: run `python -m asrbench.level_jump prepare --work {work}` first")
    vad = silero_vad(work / "silero_vad.onnx")
    lead = 0.5
    by_drop: dict[int, list[float]] = {}
    for r in rows:
        x = load_audio(r["audio"])
        x = x if soft_agc else agc(x)
        hops = [h for h, _ in mic_hops(x, 1.0, lead, soft_agc)]
        start = int(lead * SAMPLE_RATE)
        c = coverage(vad_segments(vad, hops), start + r["split"], start + len(x))
        by_drop.setdefault(r["drop_db"], []).append(c)
    return dict(sorted(by_drop.items()))


def score(work: Path, results: str, engines: list[str]) -> None:
    from .run import read_jsonl

    man = {r["id"]: r for r in read_jsonl(work / "data" / SET / "manifest.jsonl")}
    for engine in engines:
        for f in sorted((work / results / engine).glob(f"{SET}*.jsonl")):
            by_drop: dict[int, list[float]] = {}
            for r in read_jsonl(f):
                m = man[r["id"]]
                by_drop.setdefault(m["drop_db"], []).append(kept(r["hyp"], m["second"]))
            print(f"{engine} {f.stem}: second sentence's words kept, mean (clips below 0.5): "
                  + ", ".join(f"{d} dB {np.mean(v):.2f} ({sum(k < 0.5 for k in v)})" for d, v in sorted(by_drop.items())))


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("cmd", choices=["prepare", "check", "score"])
    ap.add_argument("--work", type=Path, required=True)
    ap.add_argument("--results", default="results", help="score: the results directory under $WORK")
    ap.add_argument("engines", nargs="*", help="score: engine ids")
    args = ap.parse_args()
    if args.cmd == "prepare":
        prepare(args.work)
    elif args.cmd == "score":
        score(args.work, args.results, args.engines or ["parakeet-ultra"])
    else:
        failed = False
        for soft in (False, True):
            got = check(args.work, soft)
            print(("SoftAgc" if soft else "AGC stand-in") + ": quieter sentence covered, mean (least pair): "
                  + ", ".join(f"{d} dB {np.mean(c):.2f} ({min(c):.2f})" for d, c in got.items()))
            low = [f"{d} dB mean {np.mean(c):.2f} < {BUDGET[d]}" for d, c in got.items() if np.mean(c) < BUDGET[d]]
            low += [f"{d} dB a pair at {min(c):.2f} < {PAIR_FLOOR}" for d, c in got.items() if min(c) < PAIR_FLOOR]
            if low:
                failed = True
                print("  below the budget: " + "; ".join(low))
        sys.exit(1 if failed else 0)


if __name__ == "__main__":
    main()
