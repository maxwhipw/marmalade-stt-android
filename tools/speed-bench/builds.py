#!/usr/bin/env python3
"""Compare two builds of the same engine on a phone, clip by clip (#111).

paired.py compares engines inside one run. A build change (a sherpa-onnx patch, say) needs two runs, one per
APK, so run them alternately (before, after, before, after) and pass the files in pairs:

    builds.py before1.json after1.json [before2.json after2.json ...] [--refs DIR]

Per clip: the median decode time of the run's timed decodes, and whether the text is the same. Per pair: the
geometric mean of the after/before time ratios, and with --refs (the WAVs' .txt references, for their word
counts) the WER pooled over the clips. Each run is one engine's turn; the first engine in each file counts.
"""
import argparse
import json
import math
import statistics
from collections import defaultdict
from pathlib import Path


def load(path: str) -> dict:
    run = json.loads(Path(path).read_text())
    r = run["results"][0]
    per = defaultdict(list)
    for d in r["decodes"]:
        per[d["clip"]].append(d)
    return {"name": Path(path).stem, "probe": run["probeMs"],  # the median of the run's probes
            "clips": {c: {"ms": statistics.median(d["decodeMs"] for d in ds), "texts": {d["text"] for d in ds},
                          "wer": statistics.mean(d["wer"] for d in ds if d["wer"] is not None)
                          if any(d["wer"] is not None for d in ds) else None}
                      for c, ds in per.items()}}


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("files", nargs="+", help="before/after result files, in pairs")
    ap.add_argument("--refs", type=Path, help="directory with <clip>.txt references (word counts for pooled WER)")
    args = ap.parse_args()
    if len(args.files) % 2:
        raise SystemExit("pass the files in before/after pairs")
    runs = [load(f) for f in args.files]
    clips = sorted(set.intersection(*(set(r["clips"]) for r in runs)))
    words = {c: len((args.refs / f"{c}.txt").read_text().split()) for c in clips} if args.refs else None

    print("| Clip | " + " | ".join(r["name"] for r in runs) + " | Text |")
    print("|---|" + "---|" * len(runs) + "---|")
    for c in clips:
        texts = [r["clips"][c]["texts"] for r in runs]
        same = all(len(t) == 1 for t in texts) and len(set.union(*texts)) == 1
        print(f"| {c} | " + " | ".join(f"{r['clips'][c]['ms']:.0f}" for r in runs) + f" | {'same' if same else 'differs'} |")
    for i in range(0, len(runs), 2):
        b, a = runs[i], runs[i + 1]
        ratios = [a["clips"][c]["ms"] / b["clips"][c]["ms"] for c in clips]
        line = (f"pair {i // 2 + 1}: probe {b['probe']:.0f} / {a['probe']:.0f} ms; decode after/before geomean "
                f"{math.exp(statistics.mean(map(math.log, ratios))):.3f} (clips {min(ratios):.2f}–{max(ratios):.2f})")
        if words and all(r["clips"][c]["wer"] is not None for r in (a, b) for c in clips):
            n = sum(words.values())
            pooled = [100 * sum(r["clips"][c]["wer"] * words[c] for c in clips) / n for r in (b, a)]
            line += f"; WER {pooled[0]:.2f} -> {pooled[1]:.2f} over {n} words"
        print(line)
    for c in clips:
        texts = {r["name"]: sorted(r["clips"][c]["texts"]) for r in runs}
        if len({json.dumps(t) for t in texts.values()}) > 1:
            print(f"\n{c}:")
            for name, t in texts.items():
                print(f"  {name}: {t}")


if __name__ == "__main__":
    main()
