#!/usr/bin/env python3
"""The stateful DF3 export in the #166 cleanup bench, as the app runs it (#169).

    python bench_slice.py prep    --out C --onnx df3_stream.onnx --cells '^(clean|road-0|tv-0)$'
    (decode with the harness: python -m asrbench.cleanup decode ... --cands softagc,df3-al6,df3s-al6)
    python bench_slice.py compare --out C --harness HARNESS --engine parakeet-ultra --cells ...

`prep` writes the candidate `df3s-al6` next to the bench's own: each clip's `prep/softagc` stream
(after the high-pass and SoftAgc) through a numpy mirror of the app's `Df3Denoiser`: the app's
`Resampler` (16 -> 48 kHz), whole 10 ms frames through the export with libDF's silent-frame rule, the
`Resampler` back to 16 kHz, and the first hop's padding. Unlike the bench's `df3-al6` (the
`deep-filter` binary with its delay cut, -D), nothing is compensated: the stream comes out about
41 ms late, as it would in the app.

`compare` prints, per cell, each candidate's WER and the paired deltas (95 % bootstrap, the
bench's `paired`): df3-al6 and df3s-al6 against softagc, and df3s-al6 against df3-al6.
"""

import argparse
import math
import os
import sys
from pathlib import Path

import numpy as np

HOP = 480  # DF3's frame (export.HOP; not imported, so `compare` runs without torch)
MIC_HOP = 1_600
CAND = "df3s-al6"

# app/src/main/java/app/marmalade/stt/speech/Resampler.kt
ZERO_CROSSINGS = 16
ROLLOFF = 0.9
RESOLUTION = 512


def _kernel_table() -> np.ndarray:
    u = np.arange(ZERO_CROSSINGS * RESOLUTION + 1) / RESOLUTION
    with np.errstate(invalid="ignore", divide="ignore"):
        sinc = np.where(u == 0, 1.0, np.sin(np.pi * u) / (np.pi * u))
    x = u / ZERO_CROSSINGS
    k = sinc * (0.42 + 0.5 * np.cos(np.pi * x) + 0.08 * np.cos(2 * np.pi * x))
    k[u >= ZERO_CROSSINGS] = 0.0
    return k.astype(np.float32).astype(np.float64)  # the Kotlin table is FloatArray


KERNEL = _kernel_table()


def reach(fr: int, to: int) -> int:
    return math.ceil(ZERO_CROSSINGS / (ROLLOFF * min(1.0, to / fr)))


def resample(x: np.ndarray, fr: int, to: int, n_out: int) -> np.ndarray:
    """Resampler.kt's first n_out outputs (process + flush give the same values; the stream only
    decides when each comes out)."""
    cutoff = ROLLOFF * min(1.0, to / fr)
    r = reach(fr, to)
    xd = x.astype(np.float64)
    out = np.empty(n_out, np.float32)
    j = np.arange(-r + 1, r + 1)
    for a in range(0, n_out, 20_000):
        i = np.arange(a, min(n_out, a + 20_000))
        pos = i * fr
        center, frac = pos // to, (pos % to) / to
        k = center[:, None] + j[None, :]
        u = np.abs(-j[None, :] + frac[:, None]) * cutoff
        xi = u * RESOLUTION
        ii = np.minimum(xi.astype(np.int64), len(KERNEL) - 2)
        w = np.where(u >= ZERO_CROSSINGS, 0.0, KERNEL[ii] + (xi - ii) * (KERNEL[ii + 1] - KERNEL[ii]))
        valid = (k >= 0) & (k < len(x))
        s = (np.where(valid, xd[np.clip(k, 0, len(x) - 1)], 0.0) * w).sum(1)
        out[i] = np.clip(s / w.sum(1), -1.0, 1.0)
    return out


def first_hop_padding() -> int:
    """Df3Denoiser.padding: how short the first hop's output comes up."""
    up = 3 * (MIC_HOP - reach(16_000, 48_000))
    frames = up // HOP * HOP
    down = math.ceil((frames - reach(48_000, 16_000)) / 3)
    return MIC_HOP - down


def app_denoise(sess, x16: np.ndarray, atten: float = 6.0) -> np.ndarray:
    from parity import stream

    n = len(x16)
    hops = n // MIC_HOP
    fed = hops * MIC_HOP
    # What the up-sampler has produced once every hop is in, cut to whole frames.
    up = resample(x16[:fed], 16_000, 48_000, 3 * (fed - reach(16_000, 48_000)))
    up = up[:len(up) // HOP * HOP]
    y48 = stream(sess, up, atten)
    down = resample(y48, 48_000, 16_000, math.ceil((len(y48) - reach(48_000, 16_000)) / 3))
    out = np.concatenate([np.zeros(first_hop_padding(), np.float32), down])[:fed]
    return np.pad(out, (0, n - len(out)))


def prep(args) -> None:
    """Runs in the export's venv, without the harness's dependencies: reads the manifest itself."""
    import json
    import re

    import onnxruntime as ort

    so = ort.SessionOptions()
    so.intra_op_num_threads = 1
    sess = ort.InferenceSession(str(args.onnx), so, providers=["CPUExecutionProvider"])
    with (args.out / "corpus" / "manifest.jsonl").open() as f:
        rows = [r for r in map(json.loads, f) if re.search(args.cells, r["cell"])]
    done = 0
    for r in rows:
        dst = args.out / "prep" / CAND / f"{r['id']}.npy"
        if dst.exists():
            continue
        x = np.load(args.out / "prep" / "softagc" / f"{r['id']}.npy")
        dst.parent.mkdir(parents=True, exist_ok=True)
        tmp = dst.with_name(dst.name + ".part")  # as cleanup.save_npy: no truncated file counts as done
        with tmp.open("wb") as f:
            np.save(f, app_denoise(sess, x))
        tmp.replace(dst)
        done += 1
    print(f"prep {CAND}: {done} new of {len(rows)}; padding {first_hop_padding()} samples")


def compare(args) -> None:
    sys.path.insert(0, str(args.harness))
    from asrbench.cleanup import load_manifest, paired
    from asrbench.run import read_jsonl

    cells = list(dict.fromkeys(r["cell"] for r in load_manifest(args.out, args.cells)))
    res = lambda cand, cell: read_jsonl(args.out / "results" / args.engine / cand / f"{cell}.jsonl")
    print(f"## {args.engine}\n")
    print("| cell | clips | softagc WER | df3-al6 − softagc | df3s-al6 − softagc | df3s-al6 − df3-al6 |")
    print("|---|---|---|---|---|---|")
    for cell in cells:
        base, ref, ours = res("softagc", cell), res("df3-al6", cell), res(CAND, cell)
        a, b, c = paired(base, ref), paired(base, ours), paired(ref, ours)
        f = lambda p: f"{p['diff']:+.2f} [{p['lo']:+.2f}, {p['hi']:+.2f}]"
        print(f"| {cell} | {a['n']} | {a['base']:.2f} | {f(a)} | {f(b)} | {f(c)} |")


def main() -> None:
    os.environ.setdefault("ORT_DISABLE_TELEMETRY", "1")
    ap = argparse.ArgumentParser()
    ap.add_argument("cmd", choices=["prep", "compare"])
    ap.add_argument("--out", type=Path, required=True)
    ap.add_argument("--harness", type=Path, help="compare: tools/asr-bench (its scoring)")
    ap.add_argument("--onnx", type=Path)
    ap.add_argument("--engine", default="parakeet-ultra")
    ap.add_argument("--cells", default=r"^(clean|road-0|tv-0)$")
    args = ap.parse_args()
    {"prep": prep, "compare": compare}[args.cmd](args)


if __name__ == "__main__":
    main()
