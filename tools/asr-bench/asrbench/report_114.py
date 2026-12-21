"""The #114 report's tables: 4-bit repacks (tools/quant4) against the engine they come from.

    python -m asrbench.report_114 --work .. --engine parakeet-ultra --variants q4b32,q4b64 [--base TAG]
        [--base-engine ID] [--results results-114] [--json OUT]

`run_114.sh` decodes each set with the base engine (`<set>.jsonl`, or `<set>@<base>.jsonl` with `--base`)
and every variant (`<set>@<variant>.jsonl`). A variant written `<engine>/<tag>` comes from another engine's
results (`parakeet-ultra-fp32/` for its own files), and `--base-engine` takes the base from another engine
too. Prints, as markdown:

1. per set: the base's WER (as `score.py`: normalised, 95 % bootstrap half-width), each variant's, and each
   variant's paired difference from the base (as `paired.py`: 2000 resamples over utterances; bold where
   the interval excludes 0) with the number of utterances whose text changed;
2. pooled groups (English, SVQ, FLEURS in the other languages, VoxPopuli outside English): errors over
   words summed across the group's sets, the paired interval resampling utterances within each set.

Greek <unk> is read as ς before scoring, as the app does for Parakeet Ultra and Canary 1B v2 (#105, #112).
"""
import argparse
import json
from pathlib import Path

import numpy as np

from .paired import compare, per_utterance_errors
from .report_112 import as_app, cell, read
from .score import wer_stats

EN = ["ls-clean", "ls-other", "ami-ihm", "fleurs-en", "vox-en"]
SVQ = ["svq-bgspeech", "svq-clean"]
ESDEFR = ["fleurs-es", "fleurs-de", "fleurs-fr", "vox-es", "vox-de", "vox-fr"]
OTHER = ["fleurs-it", "fleurs-pt", "vox-it", "fleurs-pl", "fleurs-nl", "fleurs-sv", "fleurs-cs", "fleurs-uk",
         "fleurs-ru", "fleurs-fi", "fleurs-ro", "fleurs-el", "fleurs-hu", "fleurs-bg", "fleurs-hr", "fleurs-da",
         "fleurs-et", "fleurs-lv", "fleurs-lt", "fleurs-mt", "fleurs-sk", "fleurs-sl"]
SETS = EN + SVQ + ESDEFR + OTHER
GROUPS = {
    "English (5 sets)": EN,
    "SVQ background speech": ["svq-bgspeech"],
    "FLEURS, 24 other languages": [s for s in ESDEFR + OTHER if s.startswith("fleurs-")],
    "VoxPopuli de/es/fr/it": [s for s in ESDEFR + OTHER if s.startswith("vox-")],
}


def pooled(pairs: list[tuple[list[dict], list[dict]]]) -> dict:
    """Paired difference over several sets: errors / words summed, utterances resampled within each set.

    Each resample's error difference is divided by the group's word total, not by the resampled words as
    `compare` does, so a one-set group's interval can differ from that set's row in the last digit.
    """
    parts = []
    for base, var in pairs:
        a, b = {r["id"]: r for r in base}, {r["id"]: r for r in var}
        ids = [i for i in a if i in b]
        ea, n = per_utterance_errors([a[i] for i in ids], a[ids[0]]["lang"])
        eb, _ = per_utterance_errors([b[i] for i in ids], a[ids[0]]["lang"])
        parts.append((ea, eb, n))
    words = sum(p[2].sum() for p in parts)
    rng = np.random.default_rng(14)
    boot = []
    for _ in range(2000):
        d = 0.0
        for ea, eb, n in parts:
            s = rng.integers(0, len(n), len(n))
            d += eb[s].sum() - ea[s].sum()
        boot.append(d / words * 100)
    lo, hi = np.percentile(boot, [2.5, 97.5])
    ea_sum, eb_sum = sum(p[0].sum() for p in parts), sum(p[1].sum() for p in parts)
    return {"sets": len(parts), "words": int(words), "base": 100 * ea_sum / words, "var": 100 * eb_sum / words,
            "diff": 100 * (eb_sum - ea_sum) / words, "lo": lo, "hi": hi}


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", type=Path, required=True)
    ap.add_argument("--results", default="results-114")
    ap.add_argument("--engine", default="parakeet-ultra")
    ap.add_argument("--base", help="the base run's variant tag (none: the engine's own files)")
    ap.add_argument("--base-engine", help="the base run's engine (default: --engine)")
    ap.add_argument("--variants", required=True, help="comma-separated variant tags")
    ap.add_argument("--json", type=Path)
    args = ap.parse_args()
    variants = args.variants.split(",")
    def files(v: str | None, engine: str) -> dict:
        if v and "/" in v:
            engine, v = v.split("/", 1)
        tag = f"@{v}" if v else ""
        return {s: as_app(r) for s in SETS if (r := read(args.work / args.results / engine / f"{s}{tag}.jsonl"))}

    runs = {v: files(v, args.engine) for v in variants}
    base = files(args.base, args.base_engine or args.engine)
    out: dict = {"engine": args.engine, "base_engine": args.base_engine or args.engine, "base": args.base, "variants": variants, "sets": {}, "pooled": {}}

    print(f"| Set | n | base | {' | '.join(variants)} | {' | '.join(v + ' − base (changed)' for v in variants)} |")
    print("|---|---|---|" + "---|" * (2 * len(variants)))
    for s in SETS:
        if s not in base:
            continue
        st = wer_stats(base[s], True)
        row, wers, diffs = {"base": st}, [], []
        for v in variants:
            if s not in runs[v]:
                wers.append("–")
                diffs.append("–")
                continue
            row[v] = wer_stats(runs[v][s], True)
            row[f"vs_{v}"] = c = compare(base[s], runs[v][s])
            if not st["n"] == row[v]["n"] == c["n"]:  # a run cut short would score other utterances
                raise SystemExit(f"{s}: base {st['n']}, {v} {row[v]['n']}, paired {c['n']} utterances")
            wers.append(f"{row[v]['wer']:.2f}")
            diffs.append(f"{cell(c)} ({c['changed']})")
        out["sets"][s] = row
        print(f"| {s} | {st['n']} | {st['wer']:.2f} ±{st['ci95']:.2f} | {' | '.join(wers)} | {' | '.join(diffs)} |")

    print(f"\n| Pooled | sets | words | base | {' | '.join(variants)} | "
          f"{' | '.join(v + ' − base' for v in variants)} |")
    print("|---|---|---|---|" + "---|" * (2 * len(variants)))
    for name, sets in GROUPS.items():
        have = [s for s in sets if s in base]
        if not have:
            continue
        res = {v: pooled([(base[s], runs[v][s]) for s in have]) for v in variants
               if all(s in runs[v] for s in have)}
        out["pooled"][name] = res
        first = next(iter(res.values()), None)
        if first is None:
            continue
        print(f"| {name} | {len(have)} | {first['words']} | {first['base']:.2f} | "
              + " | ".join(f"{res[v]['var']:.2f}" if v in res else "–" for v in variants) + " | "
              + " | ".join(cell(res[v]) if v in res else "–" for v in variants) + " |")

    if args.json:
        args.json.write_text(json.dumps(out, indent=1, ensure_ascii=False, default=float) + "\n")


if __name__ == "__main__":
    main()
