#!/usr/bin/env python3
"""Can a small end-of-dictation gate change, made only while DF3 is on, undo its extra early ends? (#169)

    cd $WORK/harness   # tools/asr-bench; the manifests' audio paths are relative to a directory one level under $WORK
    PYTHONPATH=. python <this> run   --work $WORK --out $C --cells REGEX [--variants t0.5-s1.2,...] [--workers 6]
    PYTHONPATH=. python <this> score --out $C --cells REGEX [--variants ...]

#172 turned French, German and Turkish off only because, with road noise at 5 dB, the Pause 1.2 s gate
ended a dictation before its last stretch of speech more often with DF3 on (fr 1.5 -> 4.5 %, de 6.5
-> 10.5 %, tr 3.5 -> 7.5 %). This replays that gate (`turn.turn_session`, Pause mode: Silero alone)
on the same streams, `prep/softagc` and `prep/df3-al6` of a cleanup bench directory (`cleanup.prep`),
with the DF3 stream's gate changed:

- a variant `tX-sY` is Silero's threshold X and Pause's minimum silence Y s; `t0.5-s1.2` is the app;
- today (softagc) always runs the app's gate; DF3 runs every variant.

`run` writes `gate/<cand>/<cell>.jsonl` (one line per clip: each variant's turns; resumable).
`score` compares each DF3 variant with today, per cell, as #172 judged the gate (`df3_langs.gate_tests`:
early and missed ends against #166's reference and against the reference taken after DF3, and the
median end delay; 95 % paired bootstrap), and prints a table per variant.
"""

import argparse
import json
import os
import re
from pathlib import Path

import numpy as np

BASE = "t0.5-s1.2"
VARIANTS = [BASE, "t0.45-s1.2", "t0.4-s1.2", "t0.35-s1.2", "t0.5-s1.3", "t0.5-s1.4", "t0.5-s1.5", "t0.4-s1.4"]
CANDS = ("softagc", "df3-al6")


def parse(variant: str) -> tuple[float, float]:
    m = re.fullmatch(r"t([\d.]+)-s([\d.]+)", variant)
    if not m:
        raise SystemExit(f"bad variant {variant!r}: want tX-sY")
    return float(m.group(1)), float(m.group(2))


def vad(work: Path, threshold: float, min_silence: float):
    """backends.silero_vad (the app's SherpaSileroVad) with the threshold as a parameter."""
    from asrbench.backends import MAX_UTTERANCE_SECONDS, SAMPLE_RATE, VAD_WINDOW_SIZE, native, require_vad_reset

    require_vad_reset()  # turn_session resets the model at each segment end (patch 0014, #239)
    s = native()
    config = s.VadModelConfig()
    config.silero_vad.model = str(work / "silero_vad.onnx")
    config.silero_vad.threshold = threshold
    config.silero_vad.min_silence_duration = min_silence
    config.silero_vad.min_speech_duration = 0.25
    config.silero_vad.window_size = VAD_WINDOW_SIZE
    config.silero_vad.max_speech_duration = MAX_UTTERANCE_SECONDS
    config.sample_rate = SAMPLE_RATE
    config.num_threads = 1
    config.provider = "cpu"
    return s.VoiceActivityDetector(config, buffer_size_in_seconds=60)


def _cell(job) -> str:
    from asrbench.run import read_jsonl
    from asrbench.turn import TurnConfig, turn_session

    work, out, cand, cell, ids, variants = job
    dst = out / "gate" / cand / f"{cell}.jsonl"
    dst.parent.mkdir(parents=True, exist_ok=True)
    done = {x["id"] for x in read_jsonl(dst)}
    vads = {v: vad(work, *parse(v)) for v in variants}
    k = 0
    with dst.open("a") as f:
        for i in ids:
            src = out / "prep" / cand / f"{i}.npy"
            if i in done or not src.exists():
                continue
            y = np.load(src)
            modes = {}
            for v in variants:
                res = turn_session(None, vads[v], TurnConfig(parse(v)[1]), stream=y)
                modes[v] = [{"start": t.start, "end": t.end, "at": round(t.at, 3), "reason": t.reason} for t in res.turns]
            f.write(json.dumps({"id": i, "modes": modes}) + "\n")
            k += 1
    return f"{cand} {cell}: {k} new"


def run(args) -> None:
    from multiprocessing import Pool

    from asrbench.cleanup import load_manifest

    rows = [r for r in load_manifest(args.out, args.cells) if not r["cond"].get("real") and r["cond"]["kind"] != "silence"]
    by_cell: dict[str, list[str]] = {}
    for r in rows:
        by_cell.setdefault(r["cell"], []).append(r["id"])
    variants = args.variants.split(",")
    jobs = [(args.work, args.out, cand, cell, ids, [BASE] if cand == "softagc" else variants)
            for cell, ids in by_cell.items() for cand in CANDS]
    with Pool(args.workers) as pool:
        for line in pool.imap_unordered(_cell, jobs):
            print(line, flush=True)


def score(args) -> None:
    from asrbench import df3_langs as L
    from asrbench.cleanup import load_manifest
    from asrbench.run import read_jsonl

    refs = {x["id"]: x["ref"] for x in read_jsonl(args.out / "turn" / "_ref.jsonl")}
    refs_df3 = {x["id"]: x["ref"] for x in read_jsonl(args.out / "turn" / "_ref_df3.jsonl")}
    cells = list(dict.fromkeys(r["cell"] for r in load_manifest(args.out, args.cells)))
    variants = args.variants.split(",")

    def rows(cand: str, cell: str, variant: str) -> list[dict]:
        return [{"id": x["id"], "ref": refs.get(x["id"]), "modes": {L.GATE_MODE: x["modes"][variant]}}
                for x in read_jsonl(args.out / "gate" / cand / f"{cell}.jsonl") if variant in x["modes"]]

    fmt = lambda t: (f"{t['var']:.1f} ({t['diff']:+.1f}{'▲' if t['lo'] > 0 else '▼' if t['hi'] < 0 else ''})"
                     if t else "–")
    print("Pause 1.2 s gate, DF3 (each variant) against today (the app's gate). Early / missed ends in % of"
          " clips (Δ points; ▲▼ = the 95 % paired interval excludes 0), against #166's reference; early"
          " against the DF3 reference; median end delay in s (Δ).\n")
    summary: dict[str, list[str]] = {v: [] for v in variants}
    for cell in cells:
        base = rows("softagc", cell, BASE)
        if not base:
            continue
        print(f"### {cell} (today: early {np.mean([L.C.turn_score(x['ref'], x['modes'][L.GATE_MODE])['early'] for x in base if x['ref']]) * 100:.1f} %)\n")
        print("| DF3 gate | clips | early | early (DF3 ref) | missed | median delay |")
        print("|---|---|---|---|---|---|")
        for v in variants:
            t = L.gate_tests(base, rows("df3-al6", cell, v), refs_df3)
            if not t:
                continue
            d = t.get("delay")
            delay = f"{d['var']:.2f} ({d['diff']:+.2f})" if d else "–"
            print(f"| {v} | {t['early']['n']} | {fmt(t['early'])} | {fmt(t.get('early_df3ref'))} | {fmt(t['missed'])} | {delay} |")
            worse = [k for k in ("early", "missed") if t[k]["lo"] > 0 and not (k == "early" and t.get("early_df3ref", {}).get("lo", 1) <= 0)]
            if d and d["lo"] > 0 and d["diff"] >= 0.25:
                worse.append("delay")
            if worse:
                summary[v].append(f"{cell} ({', '.join(worse)})")
        print()
    print("## Cells where the DF3 gate is significantly worse than today\n")
    for v in variants:
        print(f"- {v}: {', '.join(summary[v]) or 'none'}")


def main() -> None:
    os.environ.setdefault("ORT_DISABLE_TELEMETRY", "1")
    ap = argparse.ArgumentParser()
    ap.add_argument("cmd", choices=["run", "score"])
    ap.add_argument("--work", type=Path)
    ap.add_argument("--out", type=Path, required=True)
    ap.add_argument("--cells", required=True)
    ap.add_argument("--variants", default=",".join(VARIANTS))
    ap.add_argument("--workers", type=int, default=6)
    args = ap.parse_args()
    {"run": run, "score": score}[args.cmd](args)


if __name__ == "__main__":
    main()
