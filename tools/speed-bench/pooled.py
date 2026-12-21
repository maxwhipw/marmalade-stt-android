#!/usr/bin/env python3
"""Medians per engine pooled over several runs (#110).

summarize.py keeps one turn per engine; this pools every undisturbed turn of
one tuning: load time, RTF per clip length over every timed decode, first
partial and end of speech -> Final per length over every session clip, and the
engine's own memory (peak - baseline RSS). "n" is the number of values behind
each median: runs for load and memory, decodes or session clips per length.
Compare engines clip by clip with paired.py; this gives the absolute figures.

Usage: pooled.py results/*.json [--tuning cpu] [--groups tr05,tr10,tr20,tr27]
(--groups: clip-name prefixes for another clip set, #245's FLEURS Turkish clips; default ls05 … ls28)
"""
import argparse
import json
import statistics

from summarize import GROUPS


def med(xs, spec):
    return f"{format(statistics.median(xs), spec)} (n={len(xs)})" if xs else "–"


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("files", nargs="+")
    ap.add_argument("--tuning", default="cpu")
    ap.add_argument("--groups", help="comma-separated clip-name prefixes (default: the ls groups but ls02)")
    args = ap.parse_args()

    turns = {}
    for path in args.files:
        results = json.load(open(path))["results"]
        # A clip with a non-positive time in any engine's sessions can't be timed (#245: a quiet tail within 35 dB of
        # the loudest frame moves the measured end of speech late), so it leaves every engine's sessions in that run.
        untimed = {s["clip"] for r in results for s in (r.get("sessions") or {}).get("runs", [])
                   if s.get("endToFinalMs") is not None and s["endToFinalMs"] <= 0}
        for r in results:
            if r.get("tuning", "cpu") == args.tuning and not r.get("disturbed"):
                r["untimed"] = untimed
                turns.setdefault(r["engine"], []).append(r)
    groups = args.groups.split(",") if args.groups else [g for g in GROUPS if g != "ls02"]
    labels = " / ".join(g.lstrip("abcdefghijklmnopqrstuvwxyz").lstrip("0") for g in groups)
    print(f"| Engine | Turns | Load s | Own MB | RTF ({labels} s) | First partial s ({labels}) | End of speech → Final s ({labels}) |")
    print("|---|---|---|---|---|---|---|")
    for engine, rs in sorted(turns.items()):
        load = [r["loadMs"] / 1000 for r in rs]
        own = [r["peakRssMb"] - r["baselineRssMb"] for r in rs]
        sessions = [s for r in rs for s in (r.get("sessions") or {}).get("runs", []) if s["clip"] not in r["untimed"]]

        def per_group(rows, key, scale, spec):
            return " / ".join(
                med([x[key] * scale for x in rows if x["clip"].startswith(g) and x.get(key)], spec) for g in groups
            )

        decodes = [d for r in rs for d in r["decodes"]]
        print(
            f"| {engine} | {len(rs)} | {med(load, '.1f')} | {med(own, '.0f')} | {per_group(decodes, 'rtf', 1, '.3f')} | "
            f"{per_group(sessions, 'firstPartialMs', 1e-3, '.2f')} | {per_group(sessions, 'endToFinalMs', 1e-3, '.2f')} |"
        )


if __name__ == "__main__":
    main()
