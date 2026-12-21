"""#169 live-mic: WER per condition and cell, paired bootstrap between conditions, end timing, levels.
Run with the asr-bench harness on PYTHONPATH:

    PYTHONPATH=tools/asr-bench python tools/live-mic/analyze.py run-*.jsonl

#188: the x7 condition (voice isolation beside DF3) against DF3 alone, any cells the clips have, and the
voice isolation summary (lock, switch, load) per cell.
"""
import json, sys
import jiwer
import numpy as np
from asrbench.score import normalise

rows = [json.loads(l) for f in sys.argv[1:] for l in open(f)]
rows = [r for r in rows if "error" not in r and not r.get("warm")]
CONDS = [k for k in ("base", "df3", "nsoff", "df3nsoff", "x7", "x7stop") if any(r["cond"] == k for r in rows)]
NAMES = {"base": "NS on, DF3 off (today)", "df3": "NS on, DF3 on", "nsoff": "NS off, DF3 off", "df3nsoff": "NS off, DF3 on",
         "x7": "x7 + DF3", "x7stop": "x7 + DF3, stopped (#193)"}
CELLS = ["clean", "road-5", "road-0", "tv-5", "tv-0"]
CELLS += sorted({r["clip"].split("_", 1)[0] for r in rows} - set(CELLS))
TAIL = 5.0  # the clips' noise tail after the speech (cleanup.TAIL_TURN)


def errs(r):
    ref = normalise(r["ref"], "en")
    hyp = normalise((r["hyp"] or "").strip("[]"), "en")
    o = jiwer.process_words(ref, hyp) if hyp else None
    n = len(ref.split())
    return (o.substitutions + o.deletions + o.insertions if o else n), n


by = {(r["clip"], r["cond"]): r for r in rows}
clips = sorted({r["clip"] for r in rows})
E = {(c, k): errs(by[(c, k)]) for c in clips for k in CONDS if (c, k) in by}
full = [c for c in clips if all((c, k) in E for k in CONDS)]
print(f"{len(rows)} trials, {len(full)} clips with every condition ({', '.join(CONDS)})\n")


def wer(cl, k):
    e = sum(E[(c, k)][0] for c in cl); n = sum(E[(c, k)][1] for c in cl)
    return 100 * e / n if n else float("nan")


def boot(cl, a, b, reps=10000, seed=169):
    rng = np.random.default_rng(seed)
    ea = np.array([E[(c, a)][0] for c in cl]); eb = np.array([E[(c, b)][0] for c in cl])
    n = np.array([E[(c, a)][1] for c in cl])
    d = 100 * (eb.sum() - ea.sum()) / n.sum()
    idx = rng.integers(0, len(cl), (reps, len(cl)))
    ds = 100 * (eb[idx].sum(1) - ea[idx].sum(1)) / n[idx].sum(1)
    return d, np.percentile(ds, 2.5), np.percentile(ds, 97.5)


def cell_of(c):
    return c.split("_", 1)[0]


groups = [(cell, [c for c in full if cell_of(c) == cell]) for cell in CELLS]
groups.append(("all noisy", [c for c in full if cell_of(c) != "clean"]))
groups.append(("all", full))
print("| cell | clips | " + " | ".join(NAMES[k] for k in CONDS) + " |")
print("|---|---|" + "---|" * len(CONDS))
for name, cl in groups:
    if cl:
        print(f"| {name} | {len(cl)} | " + " | ".join(f"{wer(cl, k):.1f}" for k in CONDS) + " |")
print()
pairs = [("base", "df3", "DF3 on, NS on vs today"), ("df3", "df3nsoff", "DF3 on: NS off vs on"),
         ("base", "nsoff", "DF3 off: NS off vs on"), ("base", "df3nsoff", "DF3 alone vs today"),
         ("df3", "x7", "x7 + DF3 vs DF3 alone"), ("df3", "x7stop", "x7 stopped vs DF3 alone"),
         ("x7", "x7stop", "x7 stopped vs x7 throughout")]
print("| comparison | " + " | ".join(n for n, _ in groups) + " |")
print("|---|" + "---|" * len(groups))
for a, b, label in [p for p in pairs if p[0] in CONDS and p[1] in CONDS]:
    cells = []
    for _, cl in groups:
        if not cl:
            cells.append("")
            continue
        d, lo, hi = boot(cl, a, b)
        cells.append(f"{d:+.1f} [{lo:+.1f}, {hi:+.1f}]")
    print(f"| {label} | " + " | ".join(cells) + " |")

def boot2(cl, a, b, reps=10000, seed=169):
    """Pooled arms: a and b are tuples of conditions; each clip's errors summed over its arms."""
    rng = np.random.default_rng(seed)
    ea = np.array([sum(E[(c, k)][0] for k in a) for c in cl]); eb = np.array([sum(E[(c, k)][0] for k in b) for c in cl])
    n = np.array([sum(E[(c, k)][1] for k in a) for c in cl])
    d = 100 * (eb.sum() - ea.sum()) / n.sum()
    idx = rng.integers(0, len(cl), (reps, len(cl)))
    ds = 100 * (eb[idx].sum(1) - ea[idx].sum(1)) / n[idx].sum(1)
    return d, np.percentile(ds, 2.5), np.percentile(ds, 97.5)


print("\nPooled (each clip played in both arms of the other switch):")
print("| comparison | " + " | ".join(n for n, _ in groups) + " |")
print("|---|" + "---|" * len(groups))
for a, b, label in [(("base", "nsoff"), ("df3", "df3nsoff"), "DF3 on vs off"),
                    (("base", "df3"), ("nsoff", "df3nsoff"), "platform NS off vs on")]:
    if len(CONDS) < 4:
        break
    cells = []
    for _, cl in groups:
        if not cl:
            cells.append(""); continue
        d, lo, hi = boot2(cl, a, b)
        cells.append(f"{d:+.1f} [{lo:+.1f}, {hi:+.1f}]")
    print(f"| {label} | " + " | ".join(cells) + " |")

# End of speech: the session's results (or its end) after the clip's last speech sample left the player.
print("\nResult after the speech ended (s, median [IQR]); ended in noise = while the noise tail still played (< 5 s); early = before the speech ended; stopped = no end within 3 s of the playback's end (Stop tapped)")
print("| cell | " + " | ".join(NAMES[k] for k in CONDS) + " |")
print("|---|" + "---|" * len(CONDS))
for name, cl in groups:
    if not cl:
        continue
    out = []
    for k in CONDS:
        rs = [by[(c, k)] for c in cl]
        t = [r["result_after_speech_s"] for r in rs if not r["stopped"] and r["result_after_speech_s"] is not None]
        early = sum(1 for x in t if x < 0)
        stop = sum(1 for r in rs if r["stopped"])
        med = f"{np.median(t):.2f} [{np.percentile(t, 25):.2f}, {np.percentile(t, 75):.2f}]" if t else "-"
        in_noise = sum(1 for x in t if 0 <= x < TAIL)
        out.append(f"{med}; ended in noise {in_noise}, early {early}, stopped {stop}")
    print(f"| {name} | " + " | ".join(out) + " |")


def windows(r):
    """Mean dB (pre-SoftAgc, after SoftAgc, after DF3) in the noise lead and over the speech."""
    if not r.get("t_open") or not r.get("t_play"):
        return None
    lv = [(int(x[0]), float(x[1]), float(x[2]), float(x[3])) for x in r["levels"] if len(x) == 4]
    t0 = r["t_open"]
    lead = [v for v in lv if r["t_play"] + 0.4 <= t0 + (v[0] + 1) * 0.1 <= r["t_play"] + 1.3]
    sp = [v for v in lv if r["t_play"] + 1.7 <= t0 + (v[0] + 1) * 0.1 <= r["t_speech_end"]]
    if not lead or not sp:
        return None
    m = lambda vs, i: 10 * np.log10(np.mean([10 ** (v[i] / 10) for v in vs]))
    return [m(lead, i) for i in (1, 2, 3)] + [m(sp, i) for i in (1, 2, 3)]


print("\nLevels (dBFS, power means): noise lead | speech, raw → after SoftAgc → after DF3")
print("| cell | cond | lead raw | lead out | speech raw | speech out | out speech−lead |")
print("|---|---|---|---|---|---|---|")
for name, cl in groups[:-2]:
    for k in CONDS:
        w = [windows(by[(c, k)]) for c in cl]
        w = np.array([x for x in w if x])
        if len(w):
            a = w.mean(0)
            print(f"| {name} | {k} | {a[0]:.1f} | {a[2]:.1f} | {a[3]:.1f} | {a[5]:.1f} | {a[5] - a[2]:.1f} |")

print("\nPlatform NS on − off, noise-lead raw level per clip (dB, mean [min, max]), DF3 off and on:")
for name, cl in groups[:-2]:
    for on, off in (("base", "nsoff"), ("df3", "df3nsoff")):
        if off not in CONDS:
            continue
        d = []
        for c in cl:
            a, b = windows(by[(c, on)]), windows(by[(c, off)])
            if a and b:
                d.append(a[0] - b[0])
        if d:
            print(f"  {name} {on}-{off}: {np.mean(d):+.2f} [{min(d):+.2f}, {max(d):+.2f}] n={len(d)}")

print("\nTranscripts that differ between conditions:")
for c in full:
    hs = {k: (by[(c, k)]["hyp"] or "") for k in CONDS}
    if len(set(normalise(h.strip("[]"), "en") for h in hs.values())) > 1:
        print(f"- {c}: REF {by[(c, CONDS[0])]['ref']}")
        for k in CONDS:
            print(f"    {k:9s} {E[(c, k)][0]:2d} {hs[k]}")

print("\nClipped words: the reference's first / last word missing from the hypothesis' first / last 3 words (trials of 10)")
print("| cell | " + " | ".join(NAMES[k] for k in CONDS) + " |")
print("|---|" + "---|" * len(CONDS))
for name, cl in groups:
    if not cl:
        continue
    out = []
    for k in CONDS:
        first = last = 0
        for c in cl:
            ref = normalise(by[(c, k)]["ref"], "en").split()
            hyp = normalise((by[(c, k)]["hyp"] or "").strip("[]"), "en").split()
            first += ref[0] not in hyp[:3]
            if not name.startswith("tv"):
                last += ref[-1] not in hyp[-3:]
        out.append(f"{first} / {last}" if not name.startswith("tv") else f"{first} / –")
    print(f"| {name} | " + " | ".join(out) + " |")


if "x7" in CONDS:
    import re
    print("\nVoice isolation (x7 trials): locked = trials that locked; lock = input seconds heard at the lock; "
          "switch = ms from the lock to isolated audio; load = the stream's time over the audio's (median [max])")
    print("| cell | trials | locked | lock s | switch ms | load |")
    print("|---|---|---|---|---|---|")
    for name, cl in groups:
        iso = [by[(c, "x7")].get("isolation") for c in cl if (c, "x7") in by]
        iso = [s for s in iso if s]
        if not iso:
            continue
        f = lambda key: [m[1] for m in (re.search(key + r"=([^ ]+)", s) for s in iso) if m]
        locked = [float(x.rstrip("s")) for x in f("locked") if x != "no"]
        sw = [int(x) for x in f("switchMs") if x != "-"]
        load = [float(x) for x in f("load") if float(x) > 0]
        med = lambda v, fmt: f"{fmt.format(np.median(v))} [{fmt.format(max(v))}]" if v else "-"
        stopped = sum(1 for x in f("stopped") if x != "no")
        print(f"| {name} | {len(iso)} | {len(locked)}{f', stopped {stopped}' if stopped else ''} | "
              f"{med(locked, '{:.1f}')} | {med(sw, '{:.0f}')} | {med(load, '{:.3f}')} |")
