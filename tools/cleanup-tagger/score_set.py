"""Score cleanup outputs on the gold or dev set with home-quant-lab's #10 scorer, plus exact match per category.

The dev set has no list items, which the scorer's own table can't print; this prints "–" there.

    python score_set.py --cleanup-tools <home-quant-lab>/scripts/cleanup SET.jsonl OUT.jsonl [...] [--by-category]
"""

import argparse
import json
import math
import sys
from collections import defaultdict
from pathlib import Path


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--cleanup-tools", type=Path, required=True)
    ap.add_argument("set", type=Path)
    ap.add_argument("outputs", type=Path, nargs="+")
    ap.add_argument("--by-category", action="store_true")
    args = ap.parse_args()
    sys.path.insert(0, str(args.cleanup_tools))
    import score

    items = [json.loads(line) for line in args.set.read_text().splitlines() if line.strip()]
    print(score.HEADER)
    print("|" + "---|" * (score.HEADER.count("|") - 1))
    cats = {}
    for path in args.outputs:
        outs = score.load(path)
        m = score.aggregate(items, outs)
        row = score.md_row(path.stem, {**m, "list_em": 0.0 if math.isnan(m["list_em"]) else m["list_em"]})
        if m["n_list"] == 0:
            row = row.replace("| 0/0 |", "| – |")
        print(row)
        exact = defaultdict(lambda: [0, 0])
        for it in items:
            r = score.score_item(it, outs.get(it["id"], ""))
            exact[it["category"]][0] += bool(r.get("exact"))
            exact[it["category"]][1] += 1
        cats[path.stem] = exact
    if args.by_category:
        names = sorted({c for e in cats.values() for c in e})
        print("\n| exact by category | " + " | ".join(f"{c} ({cats[next(iter(cats))][c][1]})" for c in names) + " |")
        print("|" + "---|" * (len(names) + 1))
        for run, e in cats.items():
            print(f"| {run} | " + " | ".join(str(e[c][0]) for c in names) + " |")


if __name__ == "__main__":
    main()
