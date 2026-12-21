"""#189: the owner check on the phone, from driver.py --plan runs (make_enrol_clips.py clips).

Per trial kind (the owner's own clean dictation, the owner with a talker 6 dB under, someone else): the check's
verdicts and scores (x7e), its time on the phone, and WER for live learning (x7) vs with the check (x7e).

    PYTHONPATH=tools/asr-bench python tools/live-mic/owner_summary.py run-189.jsonl
"""
import json, re, sys
from statistics import median

import jiwer
from asrbench.score import normalise

rows = [json.loads(l) for l in open(sys.argv[1])]
enrols = [r for r in rows if "enrol" in r]
trials = [r for r in rows if "cond" in r]


def kind(r):
    if r["speaker"] != r["owner"]:
        return "other"
    return "own" if r["cell"] == "clean" else "own+talker"


def iso(r):
    s = r.get("isolation") or ""
    m = re.search(r"owner=(match|other|failed)(?: (-?[\d.]+) (\d+)ms)?", s)
    lock = re.search(r"locked=([\d.]+)s", s)
    sw = re.search(r"switchMs=(\d+)", s)
    return {"verdict": m and m.group(1), "score": m and m.group(2) and float(m.group(2)),
            "ms": m and m.group(3) and int(m.group(3)), "lock": lock and float(lock.group(1)),
            "switch": sw and int(sw.group(1)), "stopped": "stopped=no" not in s}


def wer(rs):
    refs = [normalise(r["ref"], "en") for r in rs]
    hyps = [normalise((r["hyp"] or "").strip("[]"), "en") for r in rs]
    return 100 * jiwer.wer(refs, hyps)


print(f"enrolments: {len(enrols)}, results {sorted({e['result'] for e in enrols})}")
print(f"trials: {len(trials)}, errors {sum(1 for r in trials if r.get('error'))}, "
      f"stopped {sum(1 for r in trials if iso(r)['stopped'])}, unlocked {sum(1 for r in trials if iso(r)['lock'] is None)}")
print()
print("| kind | n | verdicts (x7e) | scores min–max | WER x7 live | WER x7e check |")
print("|---|---|---|---|---|---|")
for k in ("own", "own+talker", "other"):
    e = [r for r in trials if r["cond"] == "x7e" and kind(r) == k]
    l = [r for r in trials if r["cond"] == "x7" and kind(r) == k]
    v = [iso(r) for r in e]
    verdicts = ", ".join(f"{n} {sum(1 for x in v if x['verdict'] == n)}" for n in ("match", "other", "failed")
                         if any(x["verdict"] == n for x in v))
    sc = [x["score"] for x in v if x["score"] is not None]
    print(f"| {k} | {len(e)} | {verdicts} | {min(sc):.2f}–{max(sc):.2f} | {wer(l):.1f} | {wer(e):.1f} |")
print()
e = [iso(r) for r in trials if r["cond"] == "x7e"]
l = [iso(r) for r in trials if r["cond"] == "x7"]
print(f"check time on the phone: median {median(x['ms'] for x in e)} ms, max {max(x['ms'] for x in e)} ms "
      f"(audio up to the lock: median {median(x['lock'] for x in e):.1f} s, max {max(x['lock'] for x in e):.1f} s)")
print(f"lock to isolated audio: x7 median {median(x['switch'] for x in l)} ms, max {max(x['switch'] for x in l)}; "
      f"x7e median {median(x['switch'] for x in e)} ms, max {max(x['switch'] for x in e)}")
