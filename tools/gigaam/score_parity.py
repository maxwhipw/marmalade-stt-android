"""Score parity.py's outputs: per way, WER (or CER) with the harness's normalise_world, and how many clips'
texts equal the PyTorch e2e head's (#207).

    cd tools/asr-bench && $WORK/venv/bin/python ../gigaam/score_parity.py RESULTS_DIR [--chars ka,...]
"""
import argparse
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path.cwd()))
from asrbench.report_108 import _errors  # noqa: E402


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("results", type=Path)
    ap.add_argument("--chars", default="ka")
    args = ap.parse_args()
    chars = set(args.chars.split(","))
    files = sorted(args.results.glob("*.jsonl"))
    groups: dict[str, dict[str, list[dict]]] = {}
    for f in files:
        prefix, way = f.name.removesuffix(".jsonl").rsplit(".", 1)
        groups.setdefault(prefix, {})[way] = [json.loads(x) for x in f.read_text().splitlines() if x.strip()]
    print("| Set | Way | n | Error % | Same text as torch-e2e |")
    print("|---|---|---:|---:|---:|")
    for prefix, ways in groups.items():
        ref = {r["id"]: r["hyp"] for r in ways.get("torch-e2e", [])}
        for way, rows in ways.items():
            lang = rows[0]["lang"]
            e, n = _errors(rows, lang, lang in chars)
            same = sum(ref.get(r["id"]) == r["hyp"] for r in rows) if ref else 0
            metric = "CER" if lang in chars else "WER"
            print(f"| {prefix} ({metric}) | {way} | {len(rows)} | {100 * e.sum() / n.sum():.2f} | {same} |")


if __name__ == "__main__":
    main()
