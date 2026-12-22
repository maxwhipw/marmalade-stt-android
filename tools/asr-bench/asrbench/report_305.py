"""#305: Qwen3-ASR's SCORES cells measured again with the app's output cap (run_261.sh's phase `qwen3`).

    python -m asrbench.report_181 --work .. --results results-305 --probe $PROBE --engines qwen3-asr-0-6b fleurs-tr-400
    python -m asrbench.report_305 --work .. --results results-305 --ratings <repo>/app/src/main/java/app/marmalade/stt/install/EngineRatings.kt [--json OUT]

#261 decoded Qwen3-ASR with sherpa-onnx's fixed 128 tokens; the app allows 16 a second + 30. Decoding is greedy, so a
decode of at most 128 tokens is the same in both, and one of more is a decode #261 cut. Per cell: the clips cut then,
the decodes that reach the app's own cap now, the most tokens a second, the clips where Qwen3 went on past
`<|endoftext|>` (the app cuts that text and #261 scored it: "uncut"), the error as SCORES (EngineRatings.kt) holds
it and as measured now, scored as report_261 scores it. Then every star, of any engine, that the new cells change,
and Qwen3 against Whisper turbo, paired, in report_261's NEW_ROWS. Turkish is scored once report_181 wrote its `@itn`
file.
"""
import argparse
import copy
import json
from pathlib import Path

from . import report_261 as r
from .partials import END_TOKEN
from .backends import QWEN3_SHERPA_MAX_NEW_TOKENS

UNCUT = "qwen3-uncut"  # no engine: report_261.shown leaves the special tokens in, as it did for #261


def cap_counts(rows: list[dict]) -> dict:
    """Clips with a decode past sherpa's 128 tokens (cut before #305), decodes at the app's cap, tokens a second."""
    decodes = [d for row in rows for d in row.get("decodes", [])]
    return {"clips": len(rows), "decodes": len(decodes),
            "clips_cut": sum(any(t > QWEN3_SHERPA_MAX_NEW_TOKENS for _, _, t, _ in row.get("decodes", [])) for row in rows),
            "past_end": sum(any(END_TOKEN.search(f) for f in row.get("finals") or [row.get("hyp", "")]) for row in rows),
            "at_app_cap": sum(t >= limit for _, limit, t, _ in decodes),
            "most_tokens": max((t for _, _, t, _ in decodes), default=0),
            "max_rate": max((t / s for s, _, t, _ in decodes if s >= 2), default=0.0)}


def star_changes(old: dict, new: dict) -> list[dict]:
    return [{"lang": lang, "engine": e, "old": a, "new": b} for lang, t in old.items() for e in t["scores"]
            if (a := r.stars(old, lang, e)) != (b := r.stars(new, lang, e))]


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", type=Path, required=True)
    ap.add_argument("--results", default="results-305")
    ap.add_argument("--ratings", type=Path, required=True, help="EngineRatings.kt")
    ap.add_argument("--json", type=Path)
    args = ap.parse_args()
    results = args.work / args.results
    old = r.parse_scores(args.ratings.read_text())
    new, cells = copy.deepcopy(old), []
    print("| Language | Set | Clips cut at 128 | At the app's cap | Past the end token | Most tokens (max a second) | SCORES "
          "| Now, uncut | Now | ± (95 %) |")
    print("|---|---|---:|---:|---:|---|---:|---:|---:|---:|")
    for lang, t in old.items():
        if r.QWEN not in t["scores"]:
            continue
        for i, name in enumerate(t["sets"]):
            s = r.set_id(lang, name)
            raw = r.read_rows(results / r.QWEN / f"{s}.jsonl")
            if raw is None or len(raw) != r.manifest_size(args.work, s):
                print(f"| {lang} | {s} | missing or incomplete | | | | | | | |")
                continue
            cell = {"lang": lang, "set": s, "old": t["scores"][r.QWEN][i], **cap_counts(raw)}
            f = r.run_file(results, r.QWEN, s)
            rows = r.read_rows(f, "@itn" if f.stem.endswith("@itn") else "")
            if rows is not None:
                cell |= r.score_set(rows, r.QWEN, lang, t["characters"])
                if not f.stem.endswith("@itn"):  # the app's whole cleanup already cut those
                    cell["error_uncut"] = r.score_set(rows, UNCUT, lang, t["characters"])["error"]
                new[lang]["scores"][r.QWEN][i] = round(float(cell["error"]), 1)
            cells.append(cell)
            uncut = f"{cell['error_uncut']:.1f}" if "error_uncut" in cell else "–"
            now, ci = (f"{cell['error']:.1f}", f"{cell['ci95']:.1f}") if "error" in cell else ("not scored", "")
            print(f"| {lang} | {s} | {cell['clips_cut']} of {cell['clips']} | {cell['at_app_cap']} | {cell['past_end']} | "
                  f"{cell['most_tokens']} ({cell['max_rate']:.1f}) | {cell['old']:.1f} | {uncut} | {now} | {ci} |")
    stars = star_changes(old, new)
    print("\n## Stars that change\n")
    for c in stars:
        print(f"- {c['lang']} {r.SHORT[c['engine']]}: {c['old']} → {c['new']}")
    verdicts = r.qwen3_verdicts(results, new)
    print("\n## Qwen3-ASR minus Whisper turbo, paired\n")
    for v in verdicts:
        print(f"- {v['lang']} ({v['metric']}): {v['qwen3']:.1f} against {v['turbo']:.1f}; {v['diff']:+.1f} "
              f"({v['lo']:+.1f} … {v['hi']:+.1f}): {v['verdict']}")
    if args.json:
        args.json.write_text(json.dumps({"cells": cells, "stars": stars, "qwen3_verdicts": verdicts}, indent=1,
                                        ensure_ascii=False, default=lambda o: o.item()) + "\n")  # numpy scalars


if __name__ == "__main__":
    main()
