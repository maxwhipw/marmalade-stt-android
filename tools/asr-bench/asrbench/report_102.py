"""The #102 report's tables: TranscribePsy-250M-EU against Ultra, 110M and Canary.

    python -m asrbench.report_102 --work .. --results results-102 [--json OUT]

Prints the markdown tables of `docs/benchmarks/2026-10-transcribepsy.md` from `run_102.sh`'s results: WER per
engine and set (as `score.py`: normalised, 95 % bootstrap half-width), paired differences (as `paired.py`,
2000 resamples, bold where the interval excludes 0), errors pooled over the 13 non-Canary European sets, and
the int8 − fp32 control. `--json` writes every engine's per-set statistics, the pairs and the pooled figures.
"""
import argparse
import json
from pathlib import Path

from .paired import compare, per_utterance_errors
from .score import wer_stats

TP, TP_EN, SUB = "transcribepsy-250m-eu", "transcribepsy-250m-eu-en", "transcribepsy-250m-eu-sub"
ULTRA, P110, CANARY = "parakeet-ultra", "parakeet-tdt-110m-en", "canary-180m-flash"
ENGINES = [TP, TP_EN, SUB, ULTRA, P110, CANARY]
EN = ["ls-clean", "ls-other", "ami-ihm", "fleurs-en"]
CANARY_ML = ["fleurs-es", "fleurs-de", "fleurs-fr", "vox-es", "vox-de", "vox-fr"]
OTHER_EU = ["fleurs-it", "fleurs-pt", "vox-it", "fleurs-pl", "fleurs-nl", "fleurs-sv", "fleurs-cs", "fleurs-uk",
            "fleurs-ru", "fleurs-fi", "fleurs-ro", "fleurs-el", "fleurs-hu"]
SUB_SETS = EN + CANARY_ML + ["fleurs-it", "fleurs-pt", "vox-it", "fleurs-pl", "fleurs-nl"]
FP32_SETS = ["ls-other", "fleurs-de", "fleurs-pl"]


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", type=Path, required=True)
    ap.add_argument("--results", default="results-102")
    ap.add_argument("--json", type=Path)
    args = ap.parse_args()
    res = args.work / args.results

    def rows(engine: str, s: str):
        f = res / engine / f"{s}.jsonl"
        return [json.loads(line) for line in f.read_text().splitlines() if line.strip()] if f.exists() else None

    stats = {e: {s: wer_stats(r, True) for s in EN + CANARY_ML + OTHER_EU + [f"{x}@fp32" for x in FP32_SETS]
                 if (r := rows(e, s))} for e in ENGINES}
    pairs: dict[str, dict] = {}

    def cell(e: str, s: str) -> str:
        st = stats[e].get(s)
        return f"{st['wer']:.2f} ±{st['ci95']:.2f}" if st else "–"

    def pair(base: str, var: str, s: str, base_tag: str = "") -> str:
        a, b = rows(base, s + base_tag), rows(var, s)
        if not a or not b:
            return "–"
        c = compare(a, b)
        pairs[f"{var} − {base}{base_tag} @ {s}"] = {k: c[k] for k in ("n", "base", "var", "diff", "lo", "hi")}
        bold = "**" if c["lo"] > 0 or c["hi"] < 0 else ""
        return f"{bold}{c['diff']:+.2f}{bold} ({c['lo']:+.2f} … {c['hi']:+.2f})"

    def n(s: str) -> int:
        return (stats[ULTRA].get(s) or stats[TP].get(s) or {}).get("n", 0)

    print("## English\n\n| Set | n | TP | TP-en | Sub | Ultra | 110M | Canary |\n|---|---|---|---|---|---|---|---|")
    for s in EN:
        print(f"| {s} | {n(s)} | " + " | ".join(cell(e, s) for e in (TP, TP_EN, SUB, ULTRA, P110, CANARY)) + " |")
    print("\n| Set | TP-en − Ultra | TP-en − 110M | TP-en − Canary | TP − TP-en |\n|---|---|---|---|---|")
    for s in EN:
        print(f"| {s} | {pair(ULTRA, TP_EN, s)} | {pair(P110, TP_EN, s)} | {pair(CANARY, TP_EN, s)} | "
              f"{pair(TP_EN, TP, s)} |")
    print("\n## Canary's languages\n\n| Set | n | TP | Sub | Ultra | Canary | TP − Ultra | TP − Canary |\n"
          "|---|---|---|---|---|---|---|---|")
    for s in CANARY_ML:
        print(f"| {s} | {n(s)} | {cell(TP, s)} | {cell(SUB, s)} | {cell(ULTRA, s)} | {cell(CANARY, s)} | "
              f"{pair(ULTRA, TP, s)} | {pair(CANARY, TP, s)} |")
    print("\n## Other European languages\n\n| Set | n | TP | Ultra | TP − Ultra |\n|---|---|---|---|---|")
    for s in OTHER_EU:
        print(f"| {s} | {n(s)} | {cell(TP, s)} | {cell(ULTRA, s)} | {pair(ULTRA, TP, s)} |")

    pooled = {}
    for e in (TP, ULTRA):
        errors = words = 0.0
        for s in OTHER_EU:
            r = rows(e, s)
            err, w = per_utterance_errors(r, r[0]["lang"])
            errors, words = errors + err.sum(), words + w.sum()
        pooled[e] = round(float(100 * errors / words), 2)
    print(f"\nPooled over the {len(OTHER_EU)} sets: {pooled}")

    print("\n## EU-sub\n\n| Set | n | Sub | TP (best path) | Ultra | Sub − TP | Sub − Ultra |\n|---|---|---|---|---|---|---|")
    for s in SUB_SETS:
        tp = TP_EN if s in EN else TP
        print(f"| {s} | {n(s)} | {cell(SUB, s)} | {cell(tp, s)} | {cell(ULTRA, s)} | {pair(tp, SUB, s)} | "
              f"{pair(ULTRA, SUB, s)} |")
    print("\n## int8 − fp32 (TP)\n\n| Set | int8 | fp32 | int8 − fp32 |\n|---|---|---|---|")
    for s in FP32_SETS:
        print(f"| {s} | {cell(TP, s)} | {cell(TP, s + '@fp32')} | {pair(TP, TP, s, '@fp32')} |")

    if args.json:
        args.json.write_text(json.dumps({"wer": stats, "paired": pairs, "pooled_other_eu": pooled},
                                        indent=1, ensure_ascii=False) + "\n")


if __name__ == "__main__":
    main()
