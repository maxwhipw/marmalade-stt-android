#!/usr/bin/env python3
"""#201: per-trial rows and per (engine, arm, clip length) medians from dictate_ab.py logs.

dictate_summary.py <dir>... [--tsv out.tsv]
eos_final: end of speech (ClipMic's last clip sample - 50 ms of trim margin) -> the first Final sent after it.
"""
import glob, os, re, statistics as st, sys

MARGIN = 50


def parse(path):
    t = open(path, errors="replace").read()
    m = re.search(r"clip mic open t=(\d+) lead=(\d+)ms clip=(\d+)ms", t)
    e = re.search(r"clip speech end t=(\d+)", t)
    if not m or not e:
        return None
    clip_ms = int(m.group(3))
    eos = int(e.group(1)) - MARGIN
    sent = [int(x) for x in re.findall(r"final sent t=(\d+)", t)]
    after = [s for s in sent if s >= eos - 200]
    r = dict(trial=os.path.basename(path)[:-4], clip_ms=clip_ms)
    name = r["trial"]
    r["engine"] = re.match(r"dictate-(.*)-a\w+-\d+", name).group(1)
    r["arm"] = re.search(r"-a(\w+)-\d+$", name).group(1)
    r["len"] = "5s" if clip_ms < 10_000 else "27s"
    r["eos_final"] = after[0] - eos if after else None
    r["finals"] = len(sent)
    fp = re.search(r"first partial (\d+) ms after onset", t)
    r["first_partial"] = int(fp.group(1)) if fp else None
    s = re.search(r"session vad=\S+ max=\S+ partials=(\d+) total=(\d+)ms median=(\d+)ms max=(\d+)ms each=(\S*) audio=(\S*)", t)
    if s:
        n, tot, med, mx = map(int, s.groups()[:4])
        r.update(partials=n, partial_total=tot, partial_median=med, partial_max=mx)
        # Partials per second of speech, and the mean gap between their starts.
        r["partial_per_s"] = round(n / (clip_ms / 1000), 2)
        r["partial_gap_ms"] = round(clip_ms / n) if n else None
        audio = [int(a.rstrip("e")) for a in s.group(6).split(",") if a]
        r["partial_audio_max"] = max(audio) if audio else None
    pace = re.search(r"partial pace (\d+) ms per s, window (\d+) ms", t)
    if pace:
        r["pace_ms_per_s"], r["window_ms"] = int(pace.group(1)), int(pace.group(2))
    r["paused"] = len(re.findall(r"partials paused", t))
    r["resumed"] = len(re.findall(r"partials resumed", t))
    fd = re.findall(r"final decode (\d+) ms for (\d+) ms of audio( \(speculative, decoded (\d+) ms (-?\d+) ms after)?.*?the VAD was (-?\d+) ms past", t)
    if fd:
        d, a, spec, sd, sa, v = fd[-1]
        r["final_decode"] = int(sd) if spec else int(d)
        r["spec"] = 1 if spec else 0
        r["spec_done_after_end"] = int(sa) if spec else None
        r["vad_past_end"] = int(v)
    r["lmk"] = len(re.findall(r"lowmemorykiller.*marmalade\.stt", t))
    # CPU and memory from the .proc samples.
    try:
        rows = [ln.split() for ln in open(path + ".proc") if ln[0].isdigit()]
        rows = [x for x in rows if len(x) >= 4]
        if len(rows) >= 2:
            pid0 = rows[0][1]
            rows = [x for x in rows if x[1] == pid0]
            dt = float(rows[-1][0]) - float(rows[0][0])
            r["cpu_cores"] = round((int(rows[-1][2]) - int(rows[0][2])) / 100 / dt, 2) if dt > 0 else None
            r["rss_peak_mb"] = max(int(x[3]) for x in rows if x[3]) // 1024
            r["rss_start_mb"] = int(rows[0][3]) // 1024
    except FileNotFoundError:
        pass
    return r


COLS = ["trial", "engine", "arm", "len", "clip_ms", "eos_final", "finals", "spec", "spec_done_after_end", "vad_past_end",
        "final_decode", "first_partial", "partials", "partial_per_s", "partial_gap_ms", "partial_median", "partial_max",
        "partial_audio_max", "pace_ms_per_s", "window_ms", "paused", "resumed", "cpu_cores", "rss_start_mb", "rss_peak_mb", "lmk"]


def main():
    args = sys.argv[1:]
    tsv = None
    if "--tsv" in args:
        i = args.index("--tsv")
        tsv = args[i + 1]
        del args[i:i + 2]
    rows = [r for d in args for f in sorted(glob.glob(os.path.join(d, "*.log"))) if (r := parse(f))]
    if tsv:
        with open(tsv, "w") as f:
            f.write("\t".join(COLS) + "\n")
            for r in rows:
                f.write("\t".join("" if r.get(c) is None else str(r.get(c)) for c in COLS) + "\n")
    groups = {}
    for r in rows:
        groups.setdefault((r["engine"], r["arm"], r["len"]), []).append(r)
    for key, rs in sorted(groups.items()):
        print(f"\n## {' / '.join(key)}  (n={len(rs)})")
        for c in COLS[5:]:
            vals = [r[c] for r in rs if isinstance(r.get(c), (int, float))]
            if vals:
                print(f"  {c:20s} median {st.median(vals):8.2f}   range {min(vals):8.2f} – {max(vals):8.2f}  (n={len(vals)})")


if __name__ == "__main__":
    main()
