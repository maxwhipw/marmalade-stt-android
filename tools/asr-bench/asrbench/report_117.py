"""The #117 report's tables: both Canary engines with the cross-attention K/V in the encoder, paired.

    python -m asrbench.report_117 --work .. --results results-117 [--json OUT]

`run_117.sh` decodes each engine's sets three times in one venv (the repo's patches, 0011 included):
`@base` the files before #117 (as the ids canary-180m-flash-v4 and canary-1b-v2-v12), `@kv` cross_kv.py's
(the decoder's cross-attention keys and values computed once in the encoder), `@kv8` the same plus the int8
output projection. Per engine and set: the shipped WER
(normalised, as `score.py`), then for each variant the difference against it (`paired.py`, 2000 resamples,
bold where the 95 % interval excludes 0) and how many hypotheses changed. Then the totals, and with
`--earlier` (`canary-180m-flash=results-111@fix,canary-1b-v2=results-112@encmm`) how many of the shipped
files' hypotheses differ between this run and an earlier one of the same files and patches 0001-0009:
ONNX Runtime's threaded maths isn't bit-exact run to run, so that count is the noise floor.
"""
import argparse
import json
from pathlib import Path

from .paired import compare
from .score import wer_stats

SETS_180M = ["ls-clean", "ls-other", "ami-ihm", "fleurs-en", "vox-en",
             "fleurs-es", "fleurs-de", "fleurs-fr", "vox-es", "vox-de", "vox-fr"]
SETS = {
    "canary-180m-flash": SETS_180M,
    "canary-1b-v2": SETS_180M + [
        "fleurs-it", "fleurs-pt", "vox-it", "fleurs-pl", "fleurs-nl", "fleurs-sv", "fleurs-cs", "fleurs-uk",
        "fleurs-ru", "fleurs-fi", "fleurs-ro", "fleurs-el", "fleurs-hu", "fleurs-bg", "fleurs-hr", "fleurs-da",
        "fleurs-et", "fleurs-lv", "fleurs-lt", "fleurs-mt", "fleurs-sk", "fleurs-sl"],
}
VARIANTS = ("kv", "kv8")
BASE = {"canary-180m-flash": "canary-180m-flash-v4", "canary-1b-v2": "canary-1b-v2-v12"}


def read(f: Path) -> list[dict] | None:
    return [json.loads(x) for x in f.read_text().splitlines() if x.strip()] if f.exists() else None


def cell(c: dict) -> str:
    bold = "**" if c["lo"] > 0 or c["hi"] < 0 else ""
    return f"{bold}{c['diff']:+.2f}{bold} ({c['lo']:+.2f} … {c['hi']:+.2f}), {c['changed']} changed"


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", type=Path, required=True)
    ap.add_argument("--results", default="results-117")
    ap.add_argument("--earlier", default="", help="engine=results-dir@variant,... for the noise floor")
    ap.add_argument("--json", type=Path)
    args = ap.parse_args()
    earlier = dict(x.split("=", 1) for x in args.earlier.split(",") if x)
    out: dict = {}
    for engine, sets in SETS.items():
        d = args.work / args.results / engine
        runs = {t: {s: r for s in sets if (r := read(d / f"{s}@{t}.jsonl"))} for t in VARIANTS}
        old = args.work / args.results / BASE[engine]  # the shipped files run as the pre-#117 id
        runs["base"] = {s: r for s in sets if (r := read(old / f"{s}@base.jsonl"))}
        if not runs["base"]:
            continue
        print(f"\n## {engine}\n")
        print("| Set | n | shipped | cross K/V once − shipped | + int8 logits − shipped |")
        print("|---|---|---|---|---|")
        tot = {"n": 0, **{t: {"changed": 0, "n": 0} for t in VARIANTS}}
        out[engine] = {"sets": {}}
        for s in sets:
            base = runs["base"].get(s)
            if not base:
                continue
            row = {"base": wer_stats(base, True)}
            cells = []
            for t in VARIANTS:
                var = runs[t].get(s)
                if var:
                    row[t] = compare(base, var)
                    tot[t]["changed"] += row[t]["changed"]
                    tot[t]["n"] += row[t]["n"]
                cells.append(cell(row[t]) if t in row else "–")
            tot["n"] += len(base)
            out[engine]["sets"][s] = row
            print(f"| {s} | {len(base)} | {row['base']['wer']:.2f} | {' | '.join(cells)} |")
        print("\nChanged hypotheses: " + ", ".join(f"{t} {tot[t]['changed']} of {tot[t]['n']}" for t in VARIANTS))
        if engine in earlier:
            res, tag = earlier[engine].split("@")
            changed = n = 0
            for s in sets:
                a, b = read(args.work / res / engine / f"{s}@{tag}.jsonl"), runs["base"].get(s)
                if a and b:
                    c = compare(a, b)
                    changed, n = changed + c["changed"], n + c["n"]
            tot["noise"] = {"changed": changed, "n": n, "against": earlier[engine]}
            print(f"Shipped files, this run against {earlier[engine]}: {changed} of {n} hypotheses differ")
        out[engine]["totals"] = tot
    if args.json:
        args.json.write_text(json.dumps(out, indent=1, ensure_ascii=False) + "\n")


if __name__ == "__main__":
    main()
