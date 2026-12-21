#!/usr/bin/env python3
"""#206: one table from SpeedBenchmarkService runs on Chinese clips (zh05-*, zh16-*, zh27-*).

    python3 tools/speed-bench/zh_summary.py --refs <audio dir with zhNN-N.txt> <run>.json...

Per engine, medians over the runs: load time, RTF of the timed decodes by clip length, end of speech → Final and
first partial of the real-time sessions by clip length, own memory (peak − baseline RSS, the bench-memory rule),
and the CER of the session Finals against the clips' references (NFKC, punctuation, symbols and spaces dropped;
Traditional characters are not folded, so read it as a sanity check, the host bench is the accuracy measure).
Turns the service flagged as disturbed (thermal status moderate or worse, the screen used) are left out unless
`--keep-disturbed`; the `left out` column counts them. Standard library only.
"""
import argparse
import json
import statistics
import unicodedata
from collections import defaultdict
from pathlib import Path


def norm(text: str) -> str:
    text = unicodedata.normalize("NFKC", text).lower()
    return "".join(c for c in text if unicodedata.category(c)[0] in "LN")


def edits(a: str, b: str) -> int:
    prev = list(range(len(b) + 1))
    for i, ca in enumerate(a, 1):
        cur = [i]
        for j, cb in enumerate(b, 1):
            cur.append(min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + (ca != cb)))
        prev = cur
    return prev[-1]


def med(xs):
    xs = [x for x in xs if x is not None]
    return statistics.median(xs) if xs else None


def fmt(x, f="{:.2f}"):
    return "–" if x is None else f.format(x)


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--refs", type=Path, required=True)
    ap.add_argument("--keep-disturbed", action="store_true")
    ap.add_argument("runs", nargs="+", type=Path)
    args = ap.parse_args()
    refs = {p.stem: norm(p.read_text()) for p in args.refs.glob("zh*.txt")}
    per = defaultdict(lambda: defaultdict(list))
    for run in args.runs:
        for r in json.loads(run.read_text())["results"]:
            e = per[r["engine"]]
            if r["disturbed"] and not args.keep_disturbed:
                e["skipped"].append(r["disturbed"])
                continue
            e["load"].append(r["loadMs"] / 1000)
            e["mem"].append(r["peakRssMb"] - r["baselineRssMb"])
            for d in r["decodes"]:
                e["rtf" + d["clip"][:4]].append(d["rtf"])
            for s in r["sessions"]["runs"]:
                n = s["clip"][:4]
                e["eos" + n].append(s["endToFinalMs"] / 1000 if s["endToFinalMs"] is not None else None)
                e["first" + n].append(s["firstPartialMs"] / 1000 if s["firstPartialMs"] is not None else None)
                ref = refs[s["clip"]]
                e["err"].append(edits(ref, norm(s["text"] or "")))
                e["chars"].append(len(ref))
    lengths = ("zh05", "zh16", "zh27")
    print("| engine | runs | load s | RTF " + " / ".join(lengths) + " | end of speech → Final s " + " / ".join(lengths)
          + " | first partial s " + " / ".join(lengths) + " | own memory MB | session CER % | left out |")
    print("|---|---|---|---|---|---|---|---|---|")
    for name, e in per.items():
        rtf = " / ".join(fmt(med(e["rtf" + n])) for n in lengths)
        eos = " / ".join(fmt(med(e["eos" + n]), "{:.1f}") for n in lengths)
        first = " / ".join(fmt(med(e["first" + n]), "{:.1f}") for n in lengths)
        cer = 100 * sum(e["err"]) / sum(e["chars"]) if e["chars"] else None
        print(f"| {name} | {len(e['load'])} | {fmt(med(e['load']), '{:.1f}')} | {rtf} | {eos} | {first} | "
              f"{fmt(med(e['mem']), '{:.0f}')} | {fmt(cer, '{:.1f}')} | {len(e['skipped'])} |")


if __name__ == "__main__":
    main()
