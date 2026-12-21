#!/usr/bin/env python3
"""#193: the service-path tables. Run with the asr-bench harness on PYTHONPATH (for its text normaliser).

    service_path_summary.py ab   clips/clips.json ab.jsonl [...]   # cpuset_pass.py --alt-knobs svc-app runs
    service_path_summary.py stop clips/clips.json stop.jsonl [...] # driver.py --conds df3,x7,x7stop --clipmic runs

ab: one row per knob set (arm): sessions, the thread priority the test patch read back, locked, switch (ms from
the lock to isolated audio), load (the stream's busy time over the audio it took, warm-up included), stops and
where they fell against the user's speech, the result's time after the end of the speech and the WER of the
caller's result against the reference; then the paired comparison by clip (stops, load, WER).

stop: when each forced stop fell against the speech (seconds of speech still to come), per arm; then each cell's
WER before and after the stop's point in the reference (the x7stop trial's stop, applied to all three conditions of
that clip; the reference split at the same fraction of the speech, so a steady speech rate is assumed; an inserted
run counts where it lands). The whole-utterance WER tables come from analyze.py on the same files.

Speech timing: ClipMic's 300 ms of zeros, then the clip: its noise lead (`lead_s`), the speech (`clip_s`), the tail.
A stop line's hop is 0.1 s of audio from the mic opening.
"""
import json, re, statistics, sys
from collections import defaultdict

import jiwer
import numpy as np
from asrbench.score import normalise

CLIPMIC_LEAD = 0.3


def errs(ref, hyp):
    r = normalise(ref, "en")
    h = normalise((hyp or "").strip("[]"), "en")
    n = len(r.split())
    if not h:
        return n, n
    o = jiwer.process_words(r, h)
    return o.substitutions + o.deletions + o.insertions, n


def med_max(xs, fmt="{:.0f}"):
    return f"{fmt.format(statistics.median(xs))} [{fmt.format(max(xs))}]" if xs else "-"


def speech_left(meta, hop):
    """Seconds of the user's speech still to come at a stop at [hop] (negative: after the speech ended)."""
    end = CLIPMIC_LEAD + meta["lead_s"] + meta["clip_s"]
    return round(end - hop * 0.1, 1)


def after_speech(meta, r):
    """Seconds from the end of the user's speech to the result: `final=` less the mic's opening (`mic=`, both ms
    from the request) and the speech's end in the clip mic's stream."""
    m = re.search(r"mic=(\d+).* final=(\d+)", r.get("listen", ""))
    return None if not m else (int(m[2]) - int(m[1])) / 1000 - (CLIPMIC_LEAD + meta["lead_s"] + meta["clip_s"])


def stop_hop(line):
    m = re.search(r"at hop (\d+)", line or "")
    return int(m[1]) if m else None


def boot(pairs, reps=10000, seed=193):
    """Paired bootstrap of the WER difference (b − a, points): pairs of ((ea, n), (eb, n))."""
    rng = np.random.default_rng(seed)
    ea = np.array([p[0][0] for p in pairs]); eb = np.array([p[1][0] for p in pairs]); n = np.array([p[0][1] for p in pairs])
    d = 100 * (eb.sum() - ea.sum()) / n.sum()
    idx = rng.integers(0, len(pairs), (reps, len(pairs)))
    ds = 100 * (eb[idx].sum(1) - ea[idx].sum(1)) / n[idx].sum(1)
    return d, np.percentile(ds, 2.5), np.percentile(ds, 97.5)


def label(knobs, arms):
    """An arm's knobs less those every arm has: `isolationPriority=-19`, or `default`."""
    common = set.intersection(*(set(a.split(",")) for a in arms))
    return ",".join(k for k in knobs.split(",") if k not in common) or "default"


def ab(meta, rows):
    arms = list(dict.fromkeys(r["knobs"] for r in rows))
    common = set.intersection(*(set(a.split(",")) for a in arms))
    print("Knobs in every arm: `" + ",".join(k for k in arms[0].split(",") if k in common) + "`\n")
    print("| arm | sessions | priority read back | locked | switch, ms | load | stopped | of which mid-speech | "
          "result after the speech, s | WER % |")
    print("|---|---|---|---|---|---|---|---|---|---|")
    by = defaultdict(list)
    for r in rows:
        by[r["knobs"]].append(r)
    for k in arms:
        rs = by[k]
        ok = [r for r in rs if "load" in r]
        locked = [r for r in ok if r["locked"] != "no"]
        sw = [int(r["switchMs"]) for r in locked if r["switchMs"] != "-"]
        loads = [r["load"] for r in locked]
        stops = [r for r in ok if r["stopped"].startswith("too slow")]
        mid = [r for r in stops if (left := speech_left(meta[r["clip"]], stop_hop(r.get("stopLine")) or 0)) > 0]
        finals = [after_speech(meta[r["clip"]], r) for r in rs]
        finals = [x for x in finals if x is not None]
        prio = sorted({p for r in rs for p in r.get("priority", [])}) or ["(unchanged)"]
        e = [errs(meta[r["clip"]]["text"], r.get("hyp")) for r in rs if "hyp" in r]
        w = 100 * sum(x for x, _ in e) / max(1, sum(n for _, n in e))
        print(f"| `{label(k, arms)}` | {len(rs)} | {'; '.join(prio)} | {len(locked)}/{len(ok)} | {med_max(sw)} | "
              f"{med_max(loads, '{:.2f}')} | {len(stops)}/{len(ok)} | {len(mid)} | {med_max(finals, '{:.2f}')} | {w:.1f} |")
        errors = [r["error"] for r in rs if r.get("error")]
        if errors:
            print(f"|  | errors: {errors} |")
    print()
    for k in arms:
        for r in by[k]:
            h = stop_hop(r.get("stopLine"))
            if h is not None:
                print(f"- `{label(k, arms)}` {r['clip']}: stop at {h / 10:.1f} s, speech still to come {speech_left(meta[r['clip']], h)} s")
    if len(arms) == 2:
        a, b = arms
        la, lb = label(a, arms), label(b, arms)
        # Paired by clip, in order: the i-th play of a clip in arm a with its i-th play in arm b.
        seq_a, seq_b = defaultdict(list), defaultdict(list)
        for r in by[a]:
            seq_a[r["clip"]].append(r)
        for r in by[b]:
            seq_b[r["clip"]].append(r)
        pairs = [(x, y) for c in seq_a for x, y in zip(seq_a[c], seq_b.get(c, [])) if "load" in x and "load" in y]
        s = lambda r: r["stopped"].startswith("too slow")
        only_a = sum(1 for x, y in pairs if s(x) and not s(y)); only_b = sum(1 for x, y in pairs if s(y) and not s(x))
        both = sum(1 for x, y in pairs if s(x) and s(y))
        dl = [y["load"] - x["load"] for x, y in pairs]
        print(f"\nPaired by clip ({len(pairs)} pairs), `{lb}` against `{la}`: stopped in both {both}, only in `{la}` "
              f"{only_a}, only in `{lb}` {only_b} (exact sign test p = {sign_p(only_a, only_b):.3f}); "
              f"load {statistics.median(dl):+.3f} median per pair "
              f"({sum(1 for d in dl if d < 0)} lower, {sum(1 for d in dl if d > 0)} higher)")
        wp = [(errs(meta[x["clip"]]["text"], x.get("hyp")), errs(meta[y["clip"]]["text"], y.get("hyp"))) for x, y in pairs
              if "hyp" in x and "hyp" in y]
        if wp:
            d, lo, hi = boot(wp)
            print(f"WER `{lb}` − `{la}`: {d:+.1f} points [{lo:+.1f}, {hi:+.1f}] (95 % paired bootstrap)")


def sign_p(x, y):
    """Two-sided exact binomial (sign) test on the discordant pairs."""
    from math import comb
    n = x + y
    if n == 0:
        return 1.0
    k = min(x, y)
    return min(1.0, 2 * sum(comb(n, i) for i in range(k + 1)) / 2 ** n)


def stop(meta, rows):
    rows = [r for r in rows if "error" not in r and not r.get("warm") and r.get("cond")]
    print("| cond | trials | locked | switch, ms | stopped | stop after the switch, s | speech still to come at the stop, s |")
    print("|---|---|---|---|---|---|---|")
    for k in ("df3", "x7", "x7stop"):
        rs = [r for r in rows if r["cond"] == k]
        if not rs:
            continue
        iso = [r["isolation"] for r in rs if r.get("isolation")]
        f = lambda key: [m[1] for m in (re.search(key + r"=([^ ]+)", s) for s in iso) if m]
        locked = [x for x in f("locked") if x != "no"]
        sw = [int(x) for x in f("switchMs") if x != "-"]
        stopped = [r for r in rs if r.get("stop")]
        left = [speech_left(meta[r["clip"]], stop_hop(r["stop"])) for r in stopped]
        lock_s = {r["clip"]: float(m[1]) for r in stopped if (m := re.search(r"locked=([\d.]+)s", r.get("isolation") or ""))}
        sw_s = {r["clip"]: int(m[1]) / 1000 for r in stopped if (m := re.search(r"switchMs=(\d+)", r.get("isolation") or ""))}
        after = [round(stop_hop(r["stop"]) / 10 - lock_s[r["clip"]] - sw_s[r["clip"]], 1)
                 for r in stopped if r["clip"] in lock_s and r["clip"] in sw_s]
        print(f"| {k} | {len(rs)} | {len(locked)}/{len(iso)} | {med_max(sw) if sw else '-'} | {len(stopped)} | "
              f"{med_max(after, '{:.1f}') if after else '-'} | "
              f"{(med_max(left, '{:.1f}') + f', min {min(left):.1f}') if left else '-'} |")
    split(meta, rows)


def split(meta, rows):
    by = {(r["clip"], r["cond"]): r for r in rows}
    tot = {}
    for (clip, cond), r in by.items():
        h = stop_hop((by.get((clip, "x7stop")) or {}).get("stop"))
        if h is None:
            continue
        m = meta[clip]
        frac = (h / 10 - CLIPMIC_LEAD - m["lead_s"]) / m["clip_s"]
        ref = normalise(r["ref"], "en").split()
        hyp = normalise((r["hyp"] or "").strip("[]"), "en")
        cut = max(0, min(len(ref), round(frac * len(ref))))
        e = [0, 0]
        for a in jiwer.process_words(" ".join(ref), hyp or "x").alignments[0]:
            if a.type != "equal":
                n = a.hyp_end_idx - a.hyp_start_idx if a.type == "insert" else a.ref_end_idx - a.ref_start_idx
                e[0 if a.ref_start_idx < cut else 1] += n
        t = tot.setdefault((clip.split("_", 1)[0], cond), [0, 0, 0, 0, 0])
        t[0] += e[0]; t[1] += cut; t[2] += e[1]; t[3] += len(ref) - cut; t[4] += 1
    print("\n| cell | cond | clips | WER % before the stop's point | after it |")
    print("|---|---|---|---|---|")
    for (cell, cond), t in sorted(tot.items()):
        print(f"| {cell} | {cond} | {t[4]} | {100 * t[0] / max(1, t[1]):.1f} ({t[1]} words) | "
              f"{100 * t[2] / max(1, t[3]):.1f} ({t[3]} words) |")


def main():
    mode, clips = sys.argv[1], sys.argv[2]
    meta = {m["file"]: m for m in json.load(open(clips))}
    rows = [json.loads(l) for f in sys.argv[3:] for l in open(f)]
    {"ab": ab, "stop": stop}[mode](meta, rows)


if __name__ == "__main__":
    main()
