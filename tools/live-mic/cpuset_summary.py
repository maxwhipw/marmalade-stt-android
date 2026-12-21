#!/usr/bin/env python3
"""#191: one table row per entry point from cpuset_pass.py's JSON lines.

    cpuset_summary.py run.jsonl [more.jsonl ...]

cpusets, scheduling groups and process states are counted over every sample of every trial; locked, switch
(ms from the lock to isolated audio), load (the stream's busy time over the audio it took, warm-up included) and
stopped come from each session's `Voice isolation:` line; the warm-up thread's cpuset from --watch-warmup runs; result
is the `final=` of the surface's `SttTiming: listen` line (ms from the request), when it was caught. Median [max].
"""
import json, re, statistics, sys
from collections import Counter, defaultdict

ORDER = ["dictate", "ime-own", "ime-app", "futo-key", "svc-app"]


def med_max(xs):
    return f"{statistics.median(xs):.0f} [{max(xs):.0f}]" if xs else "-"


def main():
    rows = defaultdict(list)
    for path in sys.argv[1:]:
        for line in open(path):
            r = json.loads(line)
            rows[r["entry"]].append(r)
    print("| entry | trials | cpuset (samples) | sched group | proc state | screen | warm-up thread | locked | "
          "switch, ms | load | stopped (too slow) | result, ms |")
    print("|---|---|---|---|---|---|---|---|---|---|---|---|")
    for entry in sorted(rows, key=lambda e: ORDER.index(e) if e in ORDER else 99):
        rs = rows[entry]
        samples = [s for r in rs for s in r["samples"]]
        cs = Counter(s.get("cpuset") for s in samples)
        sg = Counter(s.get("schedGroup") for s in samples)
        ps = Counter(s.get("procState") for s in samples)
        sc = Counter(s.get("screen") for s in samples)
        wu = Counter((r["warmupThread"] or "missed").split("|", 1)[1].replace("|", " ") if r["warmupThread"] else "missed"
                     for r in rs if "warmupThread" in r)
        threads = Counter(k.split()[0] for s in samples for k in s["tasks"] if k.split())  # a thread that exited mid-read reads empty
        ok = [r for r in rs if "load" in r]
        locked = [r for r in ok if r["locked"] != "no"]
        switch = [int(r["switchMs"]) for r in locked if r["switchMs"] != "-"]
        loads = [r["load"] * 1000 for r in locked]
        stopped = sum(1 for r in ok if r["stopped"].startswith("too slow"))
        fmt = lambda c: ", ".join(f"{k} {v}" for k, v in c.most_common())
        load = f"{statistics.median(loads) / 1000:.2f} [{max(loads) / 1000:.2f}]" if loads else "-"
        finals = [int(m[1]) for r in rs if (m := re.search(r"final=(\d+)", r.get("listen", "")))]
        print(f"| {entry} | {len(rs)} | {fmt(cs)} | {fmt(sg)} | {fmt(ps)} | {fmt(sc)} | {fmt(wu) or '-'} | "
              f"{len(locked)}/{len(ok)} | {med_max(switch)} | {load} | {stopped}/{len(ok)} | {med_max(finals)} |")
        if set(threads) - set(cs):
            print(f"|  | threads in other cpusets: {fmt(threads)} |")
        errs = [r.get("error") for r in rs if r.get("error")]
        if errs:
            print(f"|  | errors: {Counter(errs)} |")
    print()
    for entry in sorted(rows, key=lambda e: ORDER.index(e) if e in ORDER else 99):
        stops = [r.get("stopLine", "") for r in rows[entry] if r.get("stopLine")]
        if stops:
            print(f"{entry}: " + "; ".join(s.split(" at ")[0] + " at " + s.split(" at ")[1].split(";")[0] for s in stops))


if __name__ == "__main__":
    main()
