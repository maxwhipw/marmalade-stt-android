"""Inworld Voice Isolator v1 as an audio-cleanup candidate (#196), plus its speed and compute.

    $IVENV/bin/python -m asrbench.inworld prep  --out $C --weights $W --cands inw-off,inw-rt [--cells REGEX]
    $IVENV/bin/python -m asrbench.inworld speed --weights $W --threads 1,2,4,8 [--seconds 20]
    $IVENV/bin/python -m asrbench.inworld macs  --weights $W [--seconds 8]

Inworld's official PyTorch package (`inworld-voice-isolation` 1.0.0, Apache-2.0) and weights (Hugging Face
`inworld/voice-isolator` @ 9b0285b3: `denoiser.safetensors` offline, `denoiser_realtime.safetensors`
causal) need torch, so this runs in its own venv (`$IVENV`), not the harness venv. It imports nothing else
from asrbench, so `python -m asrbench.inworld` works there with only numpy, torch and the package.

**prep** reads the `softagc` streams `cleanup prep` made (`prep/softagc/<id>.npy`: the high-passed stream
through SoftAgc, 16 kHz) and writes `prep/<cand>/<id>.npy`, the way `cleanup.process` writes a candidate:
- `inw-off`: the offline checkpoint, `VoiceIsolator.isolate` (8 s chunks overlapping by 2 s, two-sided);
- `inw-rt`: the realtime checkpoint run as a live stream (`mode="streaming"`, 20 ms look-ahead, the card's
  setting), `isolate` running the stream over the clip as a live session would (its output is aligned
  with the input; a live path would hear it 63 ms late).
Both resample 16 -> 48 -> 16 kHz inside the package (torchaudio, kaiser_best) and run in float32 on the
CPU. `cleanup prep --cands inw-off+df3-al6,...` then chains DF3 on these files (it loads a chain's first
step from disk), and `cleanup decode` / `score` treat them like any candidate.

Only the part a WER decode reads is processed (`cleanup.wer_len`: lead + clip + 1 s; whole Krisp
recordings); the rest of the 5 s turn tail is copied through unchanged, so these files are not valid for
`cleanup turn` (end of dictation was not in #196's scope). `stats.jsonl` records `processed_s` and the
process's CPU seconds (all torch threads) per stream.

**speed** pushes 48 kHz audio into the realtime checkpoint's stream in 20 ms pieces, as a microphone
delivers it, and reports the real-time factor (wall time / audio time) and CPU time per audio second at
each thread count; also the offline checkpoint's `isolate` RTF. **macs** counts the multiply-accumulates
of one forward pass with torch's FlopCounterMode (matmuls, convolutions, attention); the selective scan's
elementwise recurrence and the STFT are not counted (both small next to the projections).
"""

import argparse
import json
import os
import re
import sys
import time
from pathlib import Path

import numpy as np

SR = 16_000
HOP = 1_600
LEAD = 0.5
TAIL_WER = 1.0
CANDS = {"inw-off": ("denoiser.safetensors", "offline"), "inw-rt": ("denoiser_realtime.safetensors", "streaming")}
LOOKAHEAD = 2  # frames of 10 ms: the realtime card's 20 ms


def wer_len(clip: int) -> int:
    """cleanup.wer_len, copied so this module needs no harness import: lead + clip + 1 s, whole hops."""
    lead, t = int(LEAD * SR), int(TAIL_WER * SR)
    return lead + clip + t + (-(lead + clip + t)) % HOP


def span(row: dict, n: int) -> int:
    """Samples of a stream to process: what `cleanup decode` reads (whole Krisp recordings)."""
    return n if row["cell"].startswith("krisp") else min(n, wer_len(row["clip"]))


def rows_of(out: Path, cells: str) -> list[dict]:
    path = out / "corpus" / "manifest.jsonl"
    rows = [json.loads(line) for line in path.read_text().splitlines() if line.strip()]
    return [r for r in rows if re.search(cells, r["cell"])]


def isolator(weights: Path, cand: str):
    from inworld import voice_isolation

    name, mode = CANDS[cand]
    kw = {"mode": "streaming", "lookahead_frames": LOOKAHEAD} if mode == "streaming" else {}
    return voice_isolation.VoiceIsolator(str(weights / name), device="cpu", precision="fp32", **kw)


def cpu_seconds() -> float:
    t = os.times()
    return t.user + t.system


def prep(args) -> None:
    import torch

    torch.set_num_threads(args.threads)
    rows = rows_of(args.out, args.cells)
    if args.shard:
        k, n = map(int, args.shard.split("/"))
        rows = rows[k::n]
    for cand in args.cands.split(","):
        iso = isolator(args.weights, cand)
        dst_dir = args.out / "prep" / cand
        dst_dir.mkdir(parents=True, exist_ok=True)
        t0, done = time.time(), 0
        with (dst_dir / f"stats{'-' + args.shard.replace('/', 'of') if args.shard else ''}.jsonl").open("a") as st:
            for r in rows:
                dst = dst_dir / f"{r['id']}.npy"
                src = args.out / "prep" / "softagc" / f"{r['id']}.npy"
                if dst.exists() or not src.exists():
                    continue
                x = np.load(src)
                m = span(r, len(x))
                c0, w0 = cpu_seconds(), time.time()
                y = np.asarray(iso.isolate(x[:m], SR), np.float32)
                c1, w1 = cpu_seconds(), time.time()
                y = np.concatenate([y[:m], x[m:]]).astype(np.float32)
                assert len(y) == len(x)
                dst.parent.mkdir(parents=True, exist_ok=True)
                tmp = dst.with_name(dst.name + ".part")
                with tmp.open("wb") as f:
                    np.save(f, y)
                tmp.replace(dst)
                st.write(json.dumps({"cand": cand, "id": r["id"], "cpu_s": round(c1 - c0, 3),
                                     "wall_s": round(w1 - w0, 3), "audio_s": round(len(y) / SR, 3),
                                     "processed_s": round(m / SR, 3)}) + "\n")
                st.flush()
                done += 1
                if done % 50 == 0:
                    print(f"{cand}: {done} in {time.time() - t0:.0f} s", flush=True)
        print(f"{cand}: {done} streams in {time.time() - t0:.0f} s", flush=True)


def speed(args) -> None:
    import torch

    rng = np.random.default_rng(196)
    n48 = int(args.seconds * 48_000)
    # speech-like level noise: the cost doesn't depend on the content (fixed bands, frames and attention)
    x48 = (rng.standard_normal(n48) * 0.05).astype(np.float32)
    x16 = x48[::3].copy()
    piece = int(args.piece_ms * 48)
    print(f"| threads | realtime stream, {args.piece_ms} ms pushes: RTF | CPU s per audio s | push p50 / p95 / max ms "
          f"| offline isolate RTF |\n|---|---|---|---|---|")
    rt, off = isolator(args.weights, "inw-rt"), isolator(args.weights, "inw-off")
    for th in [int(t) for t in args.threads.split(",")]:
        torch.set_num_threads(th)
        s = rt.stream()
        s.push(x48[:piece])  # warm-up outside the timing: first-call allocations
        s.flush()
        s = rt.stream()
        lat = []
        c0, w0 = cpu_seconds(), time.perf_counter()
        for i in range(0, n48, piece):
            p0 = time.perf_counter()
            s.push(x48[i:i + piece])
            lat.append(1000 * (time.perf_counter() - p0))
        s.flush()
        w1, c1 = time.perf_counter(), cpu_seconds()
        o0 = time.perf_counter()
        off.isolate(x16, SR)
        o1 = time.perf_counter()
        lat = np.array(lat)
        print(f"| {th} | {(w1 - w0) / args.seconds:.3f} | {(c1 - c0) / args.seconds:.2f} | "
              f"{np.percentile(lat, 50):.1f} / {np.percentile(lat, 95):.1f} / {lat.max():.1f} | "
              f"{(o1 - o0) / args.seconds:.3f} |", flush=True)


def macs(args) -> None:
    import torch
    from torch.utils.flop_counter import FlopCounterMode

    torch.set_num_threads(args.threads)
    x48 = torch.from_numpy((np.random.default_rng(196).standard_normal(int(args.seconds * 48_000)) * 0.05)
                           .astype(np.float32))
    for cand in CANDS:
        iso = isolator(args.weights, cand)
        params = sum(p.numel() for p in iso.model.parameters())
        with torch.inference_mode(), FlopCounterMode(display=False) as fc:
            if cand == "inw-off":
                iso.model.enhance(x48)
            else:
                s = iso.stream()
                for i in range(0, len(x48), 960):
                    s.push(x48[i:i + 960])
                s.flush()
        total = fc.get_total_flops() / 2  # FlopCounterMode counts a multiply-add as 2
        ops = {str(k): v / 2 for k, v in fc.get_flop_counts().get("Global", {}).items()}
        print(f"{cand}: {params / 1e6:.1f} M params, {total / 1e9 / args.seconds:.1f} GMAC per audio second "
              f"({args.seconds:.0f} s); by op (GMAC/s): " +
              ", ".join(f"{k} {v / 1e9 / args.seconds:.1f}" for k, v in sorted(ops.items(), key=lambda kv: -kv[1])),
              flush=True)


def main() -> None:
    os.environ.setdefault("HF_HUB_OFFLINE", "1")  # local weights only; nothing fetched at run time
    os.environ.setdefault("HF_HUB_DISABLE_TELEMETRY", "1")
    ap = argparse.ArgumentParser()
    ap.add_argument("cmd", choices=["prep", "speed", "macs"])
    ap.add_argument("--weights", type=Path, required=True, help="dir with Inworld's two .safetensors files")
    ap.add_argument("--out", type=Path, help="prep: the cleanup bench's output dir")
    ap.add_argument("--work", type=Path, help="ignored: run_166.sh's queue passes it to every job")
    ap.add_argument("--cands", default="inw-off,inw-rt")
    ap.add_argument("--cells", default="")
    ap.add_argument("--shard", help="prep: k/n, this process's share of the rows (parallel workers)")
    ap.add_argument("--threads", default="1", help="torch threads (speed: a comma list)")
    ap.add_argument("--seconds", type=float, default=20.0)
    ap.add_argument("--piece-ms", type=int, default=20)
    args = ap.parse_args()
    if args.cmd in ("prep", "macs"):
        args.threads = int(args.threads)
    if args.cmd == "prep" and args.out is None:
        sys.exit("prep needs --out")
    {"prep": prep, "speed": speed, "macs": macs}[args.cmd](args)


if __name__ == "__main__":
    main()
