"""Summarise long-dictation runs (#152, README.md): per window of the session, the end of speech ->
Final latency, CPU and memory; the memory before, at the end of and after the session; the frame
stats of minutes 1-2 against 8-9.5.

    python3 analyze.py [--series] <run dir>...
"""
import os
import re
import statistics as st
import sys

WINDOWS = [(0, 120), (120, 300), (300, 630)]  # seconds of the session: minutes 0-2, 2-5, 5-10


def finals(path):
    """(seconds since the clip mic opened, audio ms, decode ms, end of speech -> Final ms) per Final."""
    rows, t0 = [], None
    for line in open(path, errors="replace"):
        m = re.match(r"\s*(\d+\.\d+)\s.*SttTiming: (.*)", line)
        if not m:
            continue
        t, msg = float(m.group(1)), m.group(2)
        if msg.startswith("clip mic open") and t0 is None:
            t0 = t
        f = re.match(r"final decode (\d+) ms for (\d+) ms of audio.*the mic (-?\d+) ms", msg)
        if f and t0 is not None:
            decode, audio, mic = map(int, f.groups())
            # The mic was this far past the speech's end when the decode started (0 ms when speculative).
            rows.append((t - t0, audio, decode, mic + decode))
    return rows


def mem(path):
    """The samples: t, label, PSS, native PSS and heap allocated, Java heap PSS (MB), CPU ticks."""
    rows, cur = [], None
    for line in open(path):
        m = re.match(r"=== t=(\d+) label=(\w+)", line)
        if m:
            cur = {"t": int(m.group(1)), "label": m.group(2)}
            rows.append(cur)
        elif cur is None:
            continue
        elif line.startswith("  Native Heap"):
            v = line.split()
            cur["npss"], cur["nalloc"] = int(v[2]) // 1024, int(v[8]) // 1024
        elif line.startswith("  Dalvik Heap"):
            cur["jpss"] = int(line.split()[2]) // 1024
        elif "TOTAL PSS:" in line:
            cur["pss"] = int(line.split()[2]) // 1024
        elif line.startswith("cpu "):
            v = line.split()
            cur["cpu"], cur["main"] = int(v[1]), int(v[3])
    return [r for r in rows if "pss" in r and "cpu" in r]


def window(fin, samples, lo, hi):
    lat = [r[3] for r in fin if lo <= r[0] < hi]
    # Sample times count from the script's start, about 12 s before the clip mic opened.
    run = [r for r in samples if r["label"] == "run" and lo <= r["t"] - 12 < hi]
    out = {}
    if lat:
        out.update(finals=len(lat), latency_median_ms=int(st.median(lat)), latency_max_ms=max(lat))
    if len(run) >= 2:
        minutes = (run[-1]["t"] - run[0]["t"]) / 60
        out.update(
            cpu_s_per_min=round((run[-1]["cpu"] - run[0]["cpu"]) / 100 / minutes, 1),
            main_thread_s_per_min=round((run[-1]["main"] - run[0]["main"]) / 100 / minutes, 1),
            pss_max_mb=max(r["pss"] for r in run),
            native_alloc_max_mb=max(r["nalloc"] for r in run),
        )
    return out


def gfx(path):
    if not os.path.exists(path):
        return None
    text = open(path).read()

    def num(pattern):
        m = re.search(pattern, text)
        return int(m.group(1)) if m else None

    return {
        "frames": num(r"Total frames rendered: (\d+)"),
        "janky": num(r"Janky frames: (\d+)"),
        "slow_ui": num(r"Number Slow UI thread: (\d+)"),
        "p90_ms": num(r"\n90th percentile: (\d+)ms"),
        "p95_ms": num(r"\n95th percentile: (\d+)ms"),
        "p99_ms": num(r"\n99th percentile: (\d+)ms"),
    }


def main(args):
    series = "--series" in args
    for d in (a for a in args if not a.startswith("--")):
        fin, samples = finals(f"{d}/log.txt"), mem(f"{d}/mem.txt")
        print(f"## {os.path.basename(d.rstrip('/'))}: {len(fin)} Finals")
        for lo, hi in WINDOWS:
            if any(lo <= r[0] < hi for r in fin):
                print(f"  minutes {lo // 60}-{hi // 60}: {window(fin, samples, lo, hi)}")

        def pick(label, last=False):
            rs = [r for r in samples if r["label"] == label]
            return (rs[-1] if last else rs[0]) if rs else None

        before, end, after = pick("idle1"), pick("end"), pick("after", last=True)
        for name, r in (("before", before), ("session end", end), ("60 s after", after)):
            if r:
                print(f"  {name:12}: PSS {r['pss']} MB, native PSS {r['npss']} MB / allocated {r['nalloc']} MB, Java PSS {r['jpss']} MB")
        if before and after:
            print(f"  after - before: PSS {after['pss'] - before['pss']:+d} MB, native allocated {after['nalloc'] - before['nalloc']:+d} MB")
        for who, prefix in (("app", "gfx"), ("editor", "gfx-editor")):
            early, late = gfx(f"{d}/{prefix}-early.txt"), gfx(f"{d}/{prefix}-late.txt")
            if not (early and late):
                continue
            # The windows are 60 s (minutes 1-2) and 90 s (minutes 8-9.5) long.
            for name, g, seconds in (("minutes 1-2  ", early, 60), ("minutes 8-9.5", late, 90)):
                print(f"  {who} frames, {name}: {g['frames'] / seconds:.0f}/s, janky {g['janky'] / seconds:.1f}/s, "
                      f"slow UI thread {g['slow_ui'] / seconds:.1f}/s, p90 {g['p90_ms']} ms, p95 {g['p95_ms']} ms, p99 {g['p99_ms']} ms")
        if series:
            for r in samples:
                print(f"   t={r['t']} {r['label']} PSS {r['pss']} native {r['nalloc']} cpu {r['cpu']} main {r['main']}")
            for r in fin:
                print("   Final t=%.0f audio=%d ms decode=%d ms latency=%d ms" % r)


if __name__ == "__main__":
    main(sys.argv[1:])
