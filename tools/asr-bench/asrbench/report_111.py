"""The #111 report's tables: Canary 180M Flash before and after the shipped sherpa-onnx patches 0008/0009.

    python -m asrbench.report_111 --work .. --results results-111 [--r109 results-109] [--json OUT]

`run_111.sh` decodes Canary 180M's 11 sets twice: `@app` with the app's patches 0001-0007 (the app before
#111) and `@fix` with 0001-0009 (0008 the language backport, 0009 NeMo's decoder positions). Prints:

1. the paired table: WER per set (as `score.py`: normalised, 95 % bootstrap half-width), the difference
   fix − app (as `paired.py`, 2000 resamples, bold where the interval excludes 0), utterances worse/better,
   hypotheses changed, loops (`loops.find_loop`), runaways (`score.wer_stats`) and clips with a
   `<|special|>` token in the text;
2. the app's quality rows (`EngineQuality.SCORES`): the WER of the text the app shows (each Final through
   `Phantoms.cutLoops`, `loops.shown`) on the sets those rows use, rounded as there;
3. with `--r109`, how many hypotheses differ from #109's runs of the same model: `@app` against #109's app
   column (0001-0007 + the language backport: what 0008 alone changes) and `@fix` against `@nemopos`
   (#109's harness copies of the same two fixes). ONNX Runtime's threaded maths isn't bit-exact from run
   to run, so a few changed hypotheses are noise.
"""
import argparse
import json
from pathlib import Path

from .loops import find_loop, shown
from .paired import compare
from .score import wer_stats

C180 = "canary-180m-flash"
SETS = ["ls-clean", "ls-other", "ami-ihm", "fleurs-en", "vox-en",
        "fleurs-es", "fleurs-de", "fleurs-fr", "vox-es", "vox-de", "vox-fr"]
# EngineQuality.SCORES: language -> the sets of its row, in order.
QUALITY = {"en": ["ls-clean", "ls-other", "fleurs-en", "ami-ihm"],
           "es": ["fleurs-es"], "de": ["fleurs-de"], "fr": ["fleurs-fr"]}


def read(f: Path) -> list[dict] | None:
    return [json.loads(x) for x in f.read_text().splitlines() if x.strip()] if f.exists() else None


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", type=Path, required=True)
    ap.add_argument("--results", default="results-111")
    ap.add_argument("--r109", help="#109's results directory, to count hypotheses that differ from its runs")
    ap.add_argument("--json", type=Path)
    args = ap.parse_args()
    d = args.work / args.results / C180
    runs = {tag: {s: r for s in SETS if (r := read(d / f"{s}@{tag}.jsonl"))} for tag in ("app", "fix")}
    out: dict = {"sets": {}, "quality": {}, "vs109": {}}

    print("| Set | n | app (0001–0007) | fixed (0001–0009) | fixed − app | Worse / better | Changed | "
          "Loops | Runaways | Special tokens |")
    print("|---|---|---|---|---|---|---|---|---|---|")
    tot = {"n": 0, "loops": [0, 0], "runaway": [0, 0], "special": [0, 0]}
    for s in SETS:
        a, b = runs["app"].get(s), runs["fix"].get(s)
        if not (a and b):
            continue
        sa, sb, c = wer_stats(a, True), wer_stats(b, True), compare(a, b)
        loops = [sum(find_loop(r["hyp"])[0] for r in x) for x in (a, b)]
        special = [sum("<|" in r["hyp"] for r in x) for x in (a, b)]
        runaway = [sa["runaway"], sb["runaway"]]
        bold = "**" if c["lo"] > 0 or c["hi"] < 0 else ""
        print(f"| {s} | {c['n']} | {sa['wer']:.2f} ±{sa['ci95']:.2f} | {sb['wer']:.2f} ±{sb['ci95']:.2f} | "
              f"{bold}{c['diff']:+.2f}{bold} ({c['lo']:+.2f} … {c['hi']:+.2f}) | {c['worse']} / {c['better']} | "
              f"{c['changed']} | {loops[0]} → {loops[1]} | {runaway[0]} → {runaway[1]} | "
              f"{special[0]} → {special[1]} |")
        tot["n"] += c["n"]
        for k, v in (("loops", loops), ("runaway", runaway), ("special", special)):
            tot[k] = [tot[k][0] + v[0], tot[k][1] + v[1]]
        out["sets"][s] = {"app": sa, "fix": sb, "paired": c, "loops": loops, "special": special}
    print(f"\nAll sets: {tot['n']} clips; loops {tot['loops'][0]} → {tot['loops'][1]}, runaways "
          f"{tot['runaway'][0]} → {tot['runaway'][1]}, clips with special tokens "
          f"{tot['special'][0]} → {tot['special'][1]}.")
    out["totals"] = tot

    print("\n## EngineQuality.SCORES rows (WER of the shown text, cutLoops applied)\n")
    print("| Language | Sets | app | fixed |")
    print("|---|---|---|---|")
    for lang, sets in QUALITY.items():
        row = {}
        for tag in ("app", "fix"):
            vals = [wer_stats([{**r, "hyp": shown(r)} for r in runs[tag][s]], True)["wer"]
                    for s in sets if s in runs[tag]]
            row[tag] = [round(v, 1) for v in vals] if len(vals) == len(sets) else None
        out["quality"][lang] = row
        cells = [", ".join(f"{v:.1f}" for v in row[t]) + (f" (mean {sum(row[t]) / len(row[t]):.2f})"
                 if len(sets) > 1 else "") if row[t] else "–" for t in ("app", "fix")]
        print(f"| {lang} | {', '.join(sets)} | {cells[0]} | {cells[1]} |")

    if args.r109:
        d109 = args.work / args.r109 / C180
        print("\n## Against #109's runs (hypotheses that differ)\n")
        for tag, tag109, what in (("app", "", "0001–0007 vs #109's 0001–0007 + language backport"),
                                  ("fix", "@nemopos", "0001–0009 vs #109's two harness patches")):
            changed = n = 0
            for s in SETS:
                a, b = runs[tag].get(s), read(d109 / f"{s}{tag109}.jsonl")
                if a and b:
                    c = compare(b, a)
                    changed, n = changed + c["changed"], n + c["n"]
            out["vs109"][tag] = {"changed": changed, "n": n}
            print(f"- {what}: {changed} of {n} hypotheses differ")

    if args.json:
        args.json.write_text(json.dumps(out, indent=1, ensure_ascii=False) + "\n")


if __name__ == "__main__":
    main()
