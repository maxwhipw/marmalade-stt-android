"""The #112 report's tables: the Canary 1B v2 files the app ships, on #109's sets.

    python -m asrbench.report_112 --work .. --results results-112 --r109 results-109 [--json OUT]

`run_112.sh` decodes every #109 set with the MatMul-only files (`@encmm`: export.py --matmul-only, the
encoder's Conv layers fp32), the repo's sherpa patches 0001-0009. Prints:

1. per set: the shipped files' WER (as `score.py`: normalised, 95 % bootstrap half-width) against #109's
   k2-fsa-recipe files with the same decoder fix (`@nemopos`) and against Parakeet Ultra (#109's run),
   paired (as `paired.py`, 2000 resamples, bold where the interval excludes 0); Greek with `<unk>` read as
   ς, as the app does for this engine (`unkAsFinalSigma`); loops (`loops.find_loop`) and runaways;
2. the app's quality rows (`EngineQuality.SCORES`): the WER of the text the app shows (each Final through
   `Phantoms.cutLoops`, `loops.shown`), rounded as there, for Canary 1B v2 and, in the 21 languages the
   table has no row for yet, Ultra.
"""
import argparse
import json
import re
from pathlib import Path

from .loops import find_loop, shown
from .paired import compare
from .score import wer_stats

C1B = "canary-1b-v2"
ULTRA = "parakeet-ultra"
EN = ["ls-clean", "ls-other", "ami-ihm", "fleurs-en", "vox-en"]
ESDEFR = ["fleurs-es", "fleurs-de", "fleurs-fr", "vox-es", "vox-de", "vox-fr"]
OTHER = ["fleurs-it", "fleurs-pt", "vox-it", "fleurs-pl", "fleurs-nl", "fleurs-sv", "fleurs-cs", "fleurs-uk",
         "fleurs-ru", "fleurs-fi", "fleurs-ro", "fleurs-el", "fleurs-hu", "fleurs-bg", "fleurs-hr", "fleurs-da",
         "fleurs-et", "fleurs-lv", "fleurs-lt", "fleurs-mt", "fleurs-sk", "fleurs-sl"]
SETS = EN + ESDEFR + OTHER
# EngineQuality.SCORES: language -> the sets of its row, in order (FLEURS outside English).
QUALITY = {"en": ["ls-clean", "ls-other", "fleurs-en", "ami-ihm"],
           **{s[7:]: [s] for s in ["fleurs-es", "fleurs-de", "fleurs-fr"] + OTHER if s.startswith("fleurs-")}}
# The languages SCORES had rows for before #112: Ultra's numbers there stay as they are.
HAD_ROWS = {"en", "es", "de", "fr"}

# SttTextUtils.kt's WORD_FINAL_GREEK_UNK: <unk> after a lower-case Greek letter, not before a letter.
_GREEK_UNK = re.compile(r"(?<=[ά-ώἀ-῿])<unk>(?![^\W\d_])")


def sigma(text: str) -> str:
    return _GREEK_UNK.sub("ς", text)


def as_app(rows: list[dict]) -> list[dict]:
    """Canary 1B v2's raw text as its transcriber returns it: word-final Greek <unk> as ς."""
    return [{**r, "hyp": sigma(r["hyp"]), **({"finals": [sigma(f) for f in r["finals"]]} if r.get("finals") else {})}
            for r in rows]


def read(f: Path) -> list[dict] | None:
    return [json.loads(x) for x in f.read_text().splitlines() if x.strip()] if f.exists() else None


def cell(c: dict) -> str:
    bold = "**" if c["lo"] > 0 or c["hi"] < 0 else ""
    return f"{bold}{c['diff']:+.2f}{bold} ({c['lo']:+.2f} … {c['hi']:+.2f})"


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", type=Path, required=True)
    ap.add_argument("--results", default="results-112")
    ap.add_argument("--r109", default="results-109")
    ap.add_argument("--json", type=Path)
    args = ap.parse_args()
    mm = {s: as_app(r) for s in SETS if (r := read(args.work / args.results / C1B / f"{s}@encmm.jsonl"))}
    k2 = {s: as_app(r) for s in SETS if (r := read(args.work / args.r109 / C1B / f"{s}@nemopos.jsonl"))}
    ultra = {s: r for s in SETS if (r := read(args.work / args.r109 / ULTRA / f"{s}.jsonl"))}
    out: dict = {"sets": {}, "quality": {}}

    print("| Set | n | shipped (MatMul-only) | k2-fsa recipe | Ultra | shipped − k2-fsa | shipped − Ultra | "
          "Loops | Runaways | `<unk>` clips |")
    print("|---|---|---|---|---|---|---|---|---|---|")
    for s in SETS:
        a = mm.get(s)
        if not a:
            continue
        st = wer_stats(a, True)
        row = {"shipped": st, "loops": sum(find_loop(r["hyp"])[0] for r in a),
               "unk_clips": sum("<unk>" in r["hyp"] for r in a)}
        cells = []
        for name, other in (("k2", k2), ("ultra", ultra)):
            if s in other:
                row[name] = wer_stats(other[s], True)
                row[f"vs_{name}"] = compare(other[s], a)
                cells.append(cell(row[f"vs_{name}"]))
            else:
                cells.append("–")
        out["sets"][s] = row
        k2w = f"{row['k2']['wer']:.2f}" if "k2" in row else "–"
        uw = f"{row['ultra']['wer']:.2f}" if "ultra" in row else "–"
        print(f"| {s} | {st['n']} | {st['wer']:.2f} ±{st['ci95']:.2f} | {k2w} | {uw} | "
              f"{cells[0]} | {cells[1]} | {row['loops']} | {st['runaway']} | {row['unk_clips']} |")

    print("\n## EngineQuality.SCORES rows (WER of the shown text, cutLoops applied; Greek with ς)\n")
    print("| Language | Sets | Canary 1B v2 | Ultra (new rows only) |")
    print("|---|---|---|---|")
    for lang, sets in QUALITY.items():
        def row(runs):
            vals = [wer_stats([{**r, "hyp": shown(r)} for r in runs[s]], True)["wer"] for s in sets if s in runs]
            return [round(v, 1) for v in vals] if len(vals) == len(sets) else None
        q = {"canary": row(mm), "ultra": None if lang in HAD_ROWS else row(ultra)}
        out["quality"][lang] = q
        fmt = lambda v: ", ".join(f"{x:.1f}" for x in v) + (f" (mean {sum(v) / len(v):.2f})" if len(v) > 1 else "") \
            if v else "–"
        print(f"| {lang} | {', '.join(sets)} | {fmt(q['canary'])} | {fmt(q['ultra'])} |")

    if args.json:
        args.json.write_text(json.dumps(out, indent=1, ensure_ascii=False) + "\n")


if __name__ == "__main__":
    main()
