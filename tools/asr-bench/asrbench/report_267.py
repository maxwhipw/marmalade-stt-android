"""#267: a smaller build of an engine against its shipped files, paired per set, with the audit's fixed "lossless" rule.

    python -m asrbench.report_267 --work .. --results results-267 --engine nemotron-3-5-streaming-1120ms \\
        --variants A[,B] --offered hi,ar,vi [--json OUT] fleurs-hi+fleurs-hi-x267 svq-hi ls-clean ...

A set written `a+b` is one cell over both files' clips. Texts are what the app shows and errors are counted the way
the language's EngineQuality.SCORES row is (report_261: as_shown, clip_errors). Turkish reads report_181's `@itn`
files, so run that first. Differences are variant minus shipped, in points, with 95 % paired bootstraps over clips
(2000, resampled within each set for the pooled rows).

The rule (posted on #267 before any result), checked per variant:
1. no set's interval lies wholly above 0;
2. the pooled WER sets' and the pooled CER sets' intervals reach 0 or below;
3. for each `--offered` language, the interval over all its FLEURS clips ends at +1.0 or lower;
4. no more failures than the shipped files: empty texts, runaways, texts mostly in another script (summed over sets).
"""
import argparse
import json
import unicodedata
from pathlib import Path

import numpy as np

from .paired import CJK, cut_repeats
from .report_261 import as_shown, clip_errors, read_rows

MARGIN = 1.0
SCRIPTS = {"hi": "DEVANAGARI", "ar": "ARABIC", "ja": ("CJK", "HIRAGANA", "KATAKANA"), "zh": "CJK", "ko": "HANGUL"}

# Omnilingual ASR's languages (stage 2). Swahili is in Latin letters.
SCRIPTS |= dict.fromkeys(("mr", "ne"), "DEVANAGARI") | dict.fromkeys(("as", "bn"), "BENGALI") | {
    "ta": "TAMIL", "te": "TELUGU", "kn": "KANNADA", "gu": "GUJARATI", "ml": "MALAYALAM", "pa": "GURMUKHI", "sd": "ARABIC",
    "am": "ETHIOPIC", "ka": "GEORGIAN", "my": "MYANMAR", "km": "KHMER"}


def rows_for(results: Path, engine: str, cell: str, variant: str) -> list[dict]:
    """The cell's clips as the app shows them; [] if a file is missing."""
    out = []
    for s in cell.split("+"):
        itn = "@itn" if s.startswith("fleurs-tr") else ""
        rows = read_rows(results / engine / f"{s}{'@' + variant if variant else ''}{itn}.jsonl", itn)
        if rows is None:
            return []
        out += rows
    return as_shown(out, engine, out[0]["lang"])


def other_script(text: str, lang: str) -> bool:
    want = SCRIPTS.get(lang, "LATIN")
    letters = [unicodedata.name(c, "") for c in text if c.isalpha()]
    return bool(letters) and sum(n.startswith(want) for n in letters) < len(letters) / 2


def failures(rows: list[dict]) -> dict[str, int]:
    lang = rows[0]["lang"]
    size = (lambda t: len(t.replace(" ", ""))) if lang in CJK else (lambda t: len(t.split()))
    return {"empty": sum(not r["hyp"].strip() for r in rows),
            "runaway": sum(cut_repeats(r["hyp"], lang) != r["hyp"] or size(r["hyp"]) > 2 * size(r["ref"]) + 5 for r in rows),
            "script": sum(other_script(r["hyp"], lang) for r in rows)}


def difference(groups: list[tuple[np.ndarray, np.ndarray, np.ndarray]]) -> dict:
    """Errors (shipped, variant) and reference lengths per clip, one triple per set -> the pooled difference."""
    rng = np.random.default_rng(267)
    a, b, n = (sum(g[i].sum() for g in groups) for i in range(3))
    boot = np.zeros((2000, 2))
    for ea, eb, m in groups:
        for k in range(len(boot)):
            s = rng.integers(0, len(m), len(m))
            boot[k] += eb[s].sum() - ea[s].sum(), m[s].sum()
    lo, hi = np.percentile(100 * boot[:, 0] / boot[:, 1], [2.5, 97.5])
    return {"base": 100 * a / n, "var": 100 * b / n, "diff": 100 * (b - a) / n, "lo": float(lo), "hi": float(hi)}


def compare(base: list[dict], var: list[dict], characters: bool = False) -> tuple[dict, tuple]:
    """[characters]: the language's bar counts character errors though it isn't Chinese, Japanese or Korean."""
    by_id = {r["id"]: r for r in var}
    if {r["id"] for r in base} != set(by_id) or len(base) != len(by_id):
        raise SystemExit(f"the runs hold different clips ({len(base)} and {len(by_id)}): not finished?")
    var, lang = [by_id[r["id"]] for r in base], base[0]["lang"]
    (ea, n), (eb, _) = clip_errors(base, lang, characters), clip_errors(var, lang, characters)
    cell = {"n": len(base), "lang": lang, **difference([(ea, eb, n)]),
            "changed": sum(a["hyp"] != b["hyp"] for a, b in zip(base, var)),
            "failures": [failures(base), failures(var)]}
    return cell, (ea, eb, n)


def verdict(cells: dict[str, dict], pooled: dict[str, dict], offered: list[str]) -> list[str]:
    """Why the variant isn't lossless by the rule; [] when it is."""
    why = [f"{s} clearly worse" for s, c in cells.items() if c["lo"] > 0]
    why += [f"pooled {k} clearly worse" for k, c in pooled.items() if c["lo"] > 0]
    for lang in offered:
        mine = [c for s, c in cells.items() if c["lang"] == lang and s.startswith("fleurs-")]
        if not mine:
            why.append(f"{lang}: no FLEURS cell")
        why += [f"{lang}: could be {c['hi']:+.2f} worse" for c in mine if c["hi"] > MARGIN]
    for kind in ("empty", "runaway", "script"):
        a, b = (sum(c["failures"][i][kind] for c in cells.values()) for i in (0, 1))
        if b > a:
            why.append(f"{kind} texts {a} -> {b}")
    return why


def fmt(c: dict) -> str:
    return f"{c['diff']:+.2f}{'*' if c['lo'] > 0 or c['hi'] < 0 else ''} ({c['lo']:+.2f} … {c['hi']:+.2f})"


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--work", type=Path, required=True)
    ap.add_argument("--results", required=True)
    ap.add_argument("--engine", required=True)
    ap.add_argument("--variants", required=True)
    ap.add_argument("--offered", default="", help="languages the app offers the engine for (rule 3)")
    ap.add_argument("--characters", default="",
                    help="languages scored by character errors besides ja zh ko: those EngineQuality.SCORES marks `characters`")
    ap.add_argument("--json", type=Path)
    ap.add_argument("sets", nargs="+")
    args = ap.parse_args()
    results, out = args.work / args.results, {}
    for v in args.variants.split(","):
        cells, groups = {}, {"WER": [], "CER": []}
        print(f"\n### {v}\n\n| Set | n | Shipped | {v} | Difference (95 %) | Changed | Empty / runaway / other script |\n|---|---|---|---|---|---|---|")
        for s in args.sets:
            base, var = (rows_for(results, args.engine, s, x) for x in ("", v))
            if not base or not var:
                print(f"| {s} | not run | | | | | |")
                continue
            by_character = base[0]["lang"] in args.characters.split(",")
            c, g = compare(base, var, by_character)
            cells[s] = c
            unit = "CER" if by_character or c["lang"] in CJK else "WER"
            groups[unit].append(g)
            f = " / ".join(f"{a}→{b}" for a, b in zip(*(x.values() for x in c["failures"])))
            print(f"| {s} ({unit}) | {c['n']} | {c['base']:.2f} | {c['var']:.2f} | {fmt(c)} | {c['changed']} | {f} |")
        pooled = {k: difference(g) for k, g in groups.items() if g}
        for k, c in pooled.items():
            print(f"| **pooled {k}** | {len(groups[k])} sets | {c['base']:.2f} | {c['var']:.2f} | {fmt(c)} | | |")
        why = verdict(cells, pooled, [x for x in args.offered.split(",") if x])
        print(f"\n{v}: " + ("LOSSLESS by the rule" if not why else "not lossless: " + "; ".join(why)))
        out[v] = {"cells": cells, "pooled": pooled, "not_lossless": why}
    if args.json:
        args.json.write_text(json.dumps(out, indent=1, ensure_ascii=False) + "\n")


if __name__ == "__main__":
    main()
