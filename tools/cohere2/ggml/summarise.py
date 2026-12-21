#!/usr/bin/env python3
"""Tables for RUNTIMES.md from run_matrix.sh output, plus a JSONL with one line per run.

usage: summarise.py SAMPLES_2B.json SAMPLES_NANO.json OUT.jsonl RUN_DIR [RUN_DIR ...]
Each RUN_DIR holds <variant>-<quant>-t<threads>.jsonl (cohere2_bench) and .time (GNU time -v); the
directory name labels the build/set (e.g. native, avx2, auto, clean).
"""
import collections
import json
import re
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from score import score, summary  # noqa: E402

QUANTS = ["F16", "Q8_0", "Q6_K", "Q5_K_M", "Q4_K_M"]


def load_runs(samples, run_dirs):
    runs = []
    for run_dir in map(Path, run_dirs):
        for f in sorted(run_dir.glob("*.jsonl")):
            m = re.match(r"(cohere-transcribe-2\.0(?:-nano)?)-(.+)-t(\d+)$", f.stem)
            lines = [json.loads(l) for l in f.open(encoding="utf-8") if l.strip()]
            meta = next((l for l in lines if l.get("summary")), None)
            if not m or meta is None:
                continue
            mode = "clean" if meta["clean"] else "verbatim"
            res = summary(score(samples["CohereLabs/" + m.group(1)], [l for l in lines if not l.get("summary")], mode))
            rss = int(re.search(r"Maximum resident set size \(kbytes\): (\d+)", f.with_suffix(".time").read_text()).group(1))
            meta = {k: v for k, v in meta.items() if k not in ("summary", "model")}
            runs.append({"set": run_dir.name, "variant": m.group(1), "quant": m.group(2), **meta,
                         "peak_rss_kb": rss, "mode": mode, **res})
    return runs


def speed_table(runs):
    g = collections.defaultdict(dict)
    for r in runs:
        if r["set"] in ("native", "avx2"):
            g[(r["variant"], r["set"], r["quant"])][r["threads"]] = r
    print("| Model | Build | Quant | RTF (× real time), 1 thread | 4 threads | 6 threads | 8 threads "
          "| Encode / decode s, 4 threads | Load ms | Peak RSS MB |")
    print("|---|---|---|---:|---:|---:|---:|---:|---:|---:|")
    for variant in ("cohere-transcribe-2.0-nano", "cohere-transcribe-2.0"):
        for build in ("native", "avx2"):
            for q in QUANTS:
                t = g.get((variant, build, q))
                if not t:
                    continue
                def cell(n):
                    if n not in t:
                        return "–"
                    x = 1 / t[n]["rtf"]
                    return f"{t[n]['rtf']:.3f} ({x:.1f}×)" if x < 10 else f"{t[n]['rtf']:.3f} ({x:.0f}×)"
                r4 = t[4]
                name = "Nano" if variant.endswith("nano") else "2B"
                print(f"| {name} | {build} | {q} | {cell(1)} | {cell(4)} | {cell(6)} | {cell(8)} "
                      f"| {r4['encode_s']:.1f} / {r4['decode_s']:.1f} | {r4['load_ms']:.0f} "
                      f"| {r4['peak_rss_kb'] / 1024:,.0f} |")


def text_table(runs):
    print("| Model | Set | Quant | Exact /28 | Exact or = NeMo | CER % vs reference | FLEURS WER % | FLEURS CER zh/ja % |")
    print("|---|---|---|---:|---:|---:|---:|---:|")
    order = {"native": 0, "avx2": 1, "auto": 2, "clean": 3}
    for r in sorted(runs, key=lambda r: (r["variant"].endswith("nano") is False, order.get(r["set"], 9),
                                         QUANTS.index(r["quant"]))):
        if r["threads"] != 8 or r["set"] not in order:
            continue
        name = "Nano" if r["variant"].endswith("nano") else "2B"
        print(f"| {name} | {r['set']} | {r['quant']} | {r['exact']} | {r['exact_or_nemo']} | {100 * r['cer']:.2f} "
              f"| {100 * r['fleurs_wer_spaced']:.2f} | {100 * r['fleurs_cer_zh_ja']:.2f} |")


def main():
    samples = {}
    for path in sys.argv[1:3]:
        d = json.load(open(path, encoding="utf-8"))
        samples[d["model"]] = {s["sample_id"]: s for s in d["samples"]}
    runs = load_runs(samples, sys.argv[4:])
    with open(sys.argv[3], "w", encoding="utf-8") as out:
        for r in runs:
            out.write(json.dumps({k: round(v, 5) if isinstance(v, float) else v for k, v in r.items()}) + "\n")
    speed_table(runs)
    print()
    text_table(runs)


if __name__ == "__main__":
    main()
