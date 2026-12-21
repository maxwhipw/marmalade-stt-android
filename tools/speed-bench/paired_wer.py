#!/usr/bin/env python3
"""Pooled WER per engine and set from one bench run's decodes, with paired differences (#110).

For accuracy checks on the phone itself: push a few hundred clips with their
`.txt` references, run the bench with `--ez sessions false`, then score the
texts here. Clips are grouped into sets by name prefix (`lo001` → `lo`).
Words as the app's `Wer.kt` (lower case, punctuation dropped; number formats
count). Differences are paired bootstraps over utterances (2000 resamples).

Usage: paired_wer.py <run.json> <dir with the .txt references> [--pairs a:b,c:d]
"""
import argparse
import json
import random
import re
from pathlib import Path


def words(text: str) -> list[str]:
    text = re.sub(r"[^\w' ]+", " ", text.lower().replace("’", "'"))
    return [w.strip("'") for w in text.split() if w.strip("'")]


def edits(a: list[str], b: list[str]) -> int:
    prev = list(range(len(b) + 1))
    for i, x in enumerate(a, 1):
        cur = [i]
        for j, y in enumerate(b, 1):
            cur.append(min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + (x != y)))
        prev = cur
    return prev[-1]


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("run")
    ap.add_argument("refs", type=Path)
    ap.add_argument("--pairs", default="", help="a:b differences to bootstrap (engine ids)")
    args = ap.parse_args()

    texts = {r["engine"]: {d["clip"]: d["text"] for d in r["decodes"]} for r in json.load(open(args.run))["results"]}
    engines = sorted(texts)
    refs = {p.stem: words(p.read_text()) for p in args.refs.glob("*.txt")}
    pairs = [p.split(":") for p in args.pairs.split(",") if p]
    sets = sorted({re.sub(r"\d+$", "", c) for c in refs})
    print("| Set | n | words | " + " | ".join(engines) + " | " + " | ".join(f"{a} − {b}" for a, b in pairs) + " |")
    print("|---" * (3 + len(engines) + len(pairs)) + "|")
    rnd = random.Random(0)
    for s in sets:
        clips = sorted(c for c in refs if re.sub(r"\d+$", "", c) == s and all(c in texts[e] for e in engines))
        if not clips:  # a set this run didn't decode
            continue
        errs = {e: {c: edits(refs[c], words(texts[e][c])) for c in clips} for e in engines}
        n_words = sum(len(refs[c]) for c in clips)
        cells = [f"{100 * sum(errs[e].values()) / n_words:.2f}" for e in engines]
        for a, b in pairs:
            diffs = []
            for _ in range(2000):
                pick = [rnd.choice(clips) for _ in clips]
                diffs.append(100 * sum(errs[a][c] - errs[b][c] for c in pick) / sum(len(refs[c]) for c in pick))
            diffs.sort()
            same = sum(texts[a][c] == texts[b][c] for c in clips)
            cells.append(f"{100 * sum(errs[a][c] - errs[b][c] for c in clips) / n_words:+.2f} "
                         f"({diffs[50]:+.2f} … {diffs[1949]:+.2f}), {same} identical")
        print(f"| {s} | {len(clips)} | {n_words} | " + " | ".join(cells) + " |")


if __name__ == "__main__":
    main()
