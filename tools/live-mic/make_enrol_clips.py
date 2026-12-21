"""#189 owner-check clips for the phone: LibriSpeech test-clean readers as phone owners and as someone else.

For each of OWNERS owners (seed 189): one setup reading (`enrol_<spk>.wav`: their utterances joined with
0.4 s gaps until it passes 11 s, so the app's 10 s recording is all reading), then dictations from other
utterances of theirs, clean (`own_<id>.wav`) and with another reader 6 dB under them, dry, from 0.3 s
(`talker_<id>.wav`), and dictations by readers who aren't owners (`other_<id>.wav`). Every dictation has a
1.5 s lead; speech sits at -24 dBFS RMS, white noise at -60 dBFS runs under everything (the lock rule's
floor ignores digital silence). The setup reading and the dictations never share an utterance.

    PYTHONPATH=tools/asr-bench python tools/live-mic/make_enrol_clips.py <LibriSpeech/test-clean> clips/

Writes clips/clips.json in driver.py's format plus `owner` (whose phone) and `speaker` (who talks), and
clips/plan.json: per owner, the reading and the dictations to run with it.
"""
import json, os, random, sys, wave
from pathlib import Path

import numpy as np
from asrbench.run import load_audio

SR = 16000
OWNERS = int(os.environ.get("OWNERS", "4"))
OWN, TALKER, OTHER = 3, 2, 3  # dictations per owner
LEAD, LEVEL, FLOOR = 1.5, -24.0, -60.0

root, out = Path(sys.argv[1]), Path(sys.argv[2])
out.mkdir(parents=True, exist_ok=True)
rng = random.Random(189)
noise_rng = np.random.default_rng(189)

utts = {}  # speaker -> [(id, path, text)]
for trans in sorted(root.glob("*/*/*.trans.txt")):
    for line in open(trans):
        uid, text = line.strip().split(" ", 1)
        utts.setdefault(uid.split("-")[0], []).append((uid, trans.parent / f"{uid}.flac", text))
speakers = sorted(utts)
rng.shuffle(speakers)


def rms(x):
    return float(np.sqrt(np.mean(np.square(x, dtype=np.float64)) + 1e-12))


def at_level(x, db=LEVEL):
    return x * np.float32(10 ** (db / 20) / rms(x))


def floor(n):
    return (noise_rng.standard_normal(n) * 10 ** (FLOOR / 20)).astype(np.float32)


def write(name, y):
    y = np.clip(y, -1, 1)
    with wave.open(str(out / name), "wb") as w:
        w.setnchannels(1); w.setsampwidth(2); w.setframerate(SR)
        w.writeframes((y * 32767).astype("<i2").tobytes())
    return len(y) / SR


def fits(u, lo=6.0, hi=16.0):
    return lo * SR <= len(load_audio(str(u[1]))) <= hi * SR and len(u[2].split()) >= 8


owners, others = speakers[:OWNERS], speakers[OWNERS:]
meta, plan = [], []
for spk in owners:
    pool = list(utts[spk]); rng.shuffle(pool)
    dict_utts = [u for u in pool if fits(u)][: OWN + TALKER]
    assert len(dict_utts) == OWN + TALKER, spk
    reading, parts = [], 0
    for u in pool:
        if u in dict_utts:
            continue
        reading += [at_level(load_audio(str(u[1]))), np.zeros(int(0.4 * SR), np.float32)]
        parts += 1
        if sum(len(p) for p in reading) > 11 * SR:
            break
    r = np.concatenate(reading)
    enrol = f"enrol_{spk}.wav"
    write(enrol, r + floor(len(r)))
    files = []
    for i, u in enumerate(dict_utts):
        x = at_level(load_audio(str(u[1])))
        lead = int(LEAD * SR)
        y = np.concatenate([np.zeros(lead, np.float32), x, np.zeros(SR, np.float32)])
        cell = "clean" if i < OWN else "talker-6"
        if cell == "talker-6":  # another reader across the table, 6 dB under, from 0.3 s on
            o = others[rng.randrange(len(others))]
            t = at_level(load_audio(str(rng.choice(utts[o])[1])), LEVEL - 6)
            at = int(0.3 * SR)
            n = min(len(t), len(y) - at)
            y[at:at + n] += t[:n]
        name = f"{'own' if cell == 'clean' else 'talker'}_{u[0]}.wav"
        length = write(name, y + floor(len(y)))
        meta.append({"file": name, "cell": cell, "key": u[0], "set": "ls-clean", "text": u[2], "lead_s": LEAD,
                     "clip_s": len(x) / SR, "len_s": length, "owner": spk, "speaker": spk})
        files.append(name)
    for o in rng.sample(others, OTHER):
        u = next(v for v in sorted(utts[o]) if fits(v))
        x = at_level(load_audio(str(u[1])))
        y = np.concatenate([np.zeros(int(LEAD * SR), np.float32), x, np.zeros(SR, np.float32)])
        name = f"other_{u[0]}_for_{spk}.wav"
        length = write(name, y + floor(len(y)))
        meta.append({"file": name, "cell": "clean", "key": u[0], "set": "ls-clean", "text": u[2], "lead_s": LEAD,
                     "clip_s": len(x) / SR, "len_s": length, "owner": spk, "speaker": o})
        files.append(name)
    plan.append({"owner": spk, "enrol": enrol, "enrol_s": round(len(r) / SR, 2), "enrol_utts": parts, "clips": files})
    print(spk, enrol, round(len(r) / SR, 1), "s,", len(files), "dictations")
json.dump(meta, open(out / "clips.json", "w"), indent=1)
json.dump(plan, open(out / "plan.json", "w"), indent=1)
