"""#169 live-mic clips: #166's English mixes (asrbench.cleanup.build) with a 1.5 s noise lead, one gain
per speech clip so its speech sits at -24 dBFS RMS in every cell (lowered for all of a clip's cells
if a mix would peak above 0.98). Ten speech clips (5 LibriSpeech test-clean, 2 AMI IHM, 3 dictation,
4-11 s, >= 8 words, seed 169) x clean, road 5/0 dB, TV 5/0 dB.

    PYTHONPATH=tools/asr-bench python tools/live-mic/make_clips.py $C/corpus/manifest.jsonl clips/

$C is a `python -m asrbench.cleanup corpus` output (the corpus step only reads lengths).

#188's voice-isolation pass picks other cells and clips through the environment, e.g.
CELLS=clean,talker-near,talker-5,talker-0,tv-5,road-5 SETS=ls-clean:10 LEN=8,20 SEED=188.
"""
import json, os, random, sys, wave
from pathlib import Path
import numpy as np
from asrbench import cleanup

cleanup.LEAD = 1.5
out = Path(sys.argv[2]); out.mkdir(parents=True, exist_ok=True)
rows = [json.loads(l) for l in open(sys.argv[1])]
cells = os.environ.get("CELLS", "clean,road-5,road-0,tv-5,tv-0").split(",")
by = {}
for r in rows:
    if r["cell"] in cells:
        by.setdefault(r["id"].split("/", 1)[1], {})[r["cell"]] = r
def ok(r, lo, hi):
    return lo * 16000 <= r["clip"] <= hi * 16000 and len(r["text"].split()) >= 8
want = {k: int(n) for k, n in (p.split(":") for p in os.environ.get("SETS", "ls-clean:5,ami-ihm:2,dictation:3").split(","))}
lo, hi = (float(x) for x in os.environ.get("LEN", "4,11").split(","))
rng = random.Random(int(os.environ.get("SEED", "169")))
keys = sorted(by); rng.shuffle(keys)
picked = []
for k in keys:
    r = by[k]["clean"]
    if want.get(r["set"], 0) > 0 and len(by[k]) == len(cells) and ok(r, lo, hi):
        want[r["set"]] -= 1; picked.append(k)
assert not any(want.values()), want
meta = []
for k in picked:
    built = {c: cleanup.build(by[k][c]) for c in cells}
    lead = int(cleanup.LEAD * 16000); clip = by[k]["clean"]["clip"]
    gains = {c: 10 ** (-24 / 20) / cleanup.rms(b["target"][lead:lead + clip]) for c, b in built.items()}
    peak = max(gains[c] * float(np.abs(b["mix"]).max()) for c, b in built.items())
    scale = min(1.0, 0.98 / peak)
    for c, b in built.items():
        y = np.clip(b["mix"] * gains[c] * scale, -1, 1)
        name = f"{c}_{k}.wav".replace("/", "_")
        with wave.open(str(out / name), "wb") as w:
            w.setnchannels(1); w.setsampwidth(2); w.setframerate(16000)
            w.writeframes((y * 32767).astype("<i2").tobytes())
        meta.append({"file": name, "cell": c, "key": k, "set": by[k][c]["set"], "text": by[k][c]["text"],
                     "lead_s": cleanup.LEAD, "clip_s": clip / 16000, "len_s": len(y) / 16000,
                     "speech_dbfs": round(-24 + 20 * np.log10(scale), 1)})
json.dump(meta, open(out / "clips.json", "w"), indent=1)
for k in picked:
    m = next(x for x in meta if x["key"] == k)
    print(k, m["set"], round(m["clip_s"], 1), m["speech_dbfs"], m["text"][:70])
