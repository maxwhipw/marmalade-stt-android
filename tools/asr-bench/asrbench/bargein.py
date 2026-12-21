"""#194: the owner check for barge-in. How fast can CAM++ tell "the owner is talking over the assistant" from
"someone else is", and what do the assistant's echo and x7 with a stored print do to that?

    python bargein/synth.py --out $C --voices-dir D            # the assistant track (its own venv)
    python -m asrbench.bargein trials --work $WORK --out $C --noise-root $NOISE
    python -m asrbench.bargein calibrate --out $C              # raw-echo levels from the voice lab's echo meter
    python -m asrbench.bargein score --out $C --campplus F --x7 DIR [--workers 6]
    python -m asrbench.bargein report --out $C > tables.md

**Speakers.** Every LibriSpeech test-clean reader (40) and every speaker with enough long segments among the AMI
IHM test segments the harness has prepared (`raw/ami/ihm-test`, a sample of the test meetings). Per speaker, seeded: one utterance of at least 4 s is the setup recording (the stored voice: its
loudest 3 s after the high-pass and SoftAgc, as #187's `partner_sample`; CAM++'s embedding and x7's print come
from the same 3 s, as the app's `EnrolledVoice`), and up to PER_SPEAKER others with SPEECH s after their onset
are trials.

**A trial's stream** (STREAM s): the assistant talks from the start; the speaker starts at PRE s (their clip from
its onset, the first 10 ms frame within 30 dB of its loudest) and talks over it. Conditions as #187's cells:
`clean` (the speaker and the mic floor), `talker-near` (LibriSpeech test-other readers back to back through a
room, 6 dB under the speaker) and `road-5` (FSD50K road noise 5 dB under). Levels are relative to the speaker's
RMS over their SPEECH s. The stream goes through the app's high-pass and SoftAgc; the check sees the first L s
after the speaker's onset (LENGTHS), the impostor scores compare that window with every other speaker's stored
voice from the same corpus, so the false accepts are "someone else talking on the owner's phone".

**The echo** is the assistant track (Kokoro `ff_siwis`) from a seeded point, through a seeded test room (the
loudspeaker across the room), at an echo-to-speech ratio (ESR, dB, the echo's RMS over the stream against the
speaker's): `none`; `raw-lo` / `raw-hi`, the ESRs at which the voice lab's own echo meter (`echo_r`, a port of its
`echo.ts`) reads r 0.6 and 0.88 on road-5 streams (its threshold and the top of the range its phone sessions
logged), found by `calibrate`, then used in every condition (`calibrate` also logs what the meter reads in the
other conditions at those levels: in quieter ones the same echo stands out more); `aec-lo` / `aec-hi`, each raw level minus AEC_ERLE dB, the
residual a decent echo canceller leaves (20-30 dB of echo return loss enhancement).

**x7** (`voxlock.Stream`, x7-longcall int8) locked from the first hop to a stored print: the owner's own print
for the owner's trials, and for each trial the seeded impostor's print (someone else talking on that owner's
phone). Its output windows go to CAM++ as the raw ones do. `supp`: the output's level against its input over the
echo-only lead (0.3 s to PRE), the assistant (and noise) with nobody else talking; `sisdr`: SI-SDR of the raw
and x7 windows (PRE to PRE + 3 s) against the speaker's own high-passed clip.

Rows: $C/trials.jsonl, $C/speakers.jsonl, $C/echo_levels.json, $C/scores.jsonl (one row per trial, condition and
echo level; the score step resumes per trial).
"""
from __future__ import annotations

import argparse
import json
import os
import random
from pathlib import Path

import numpy as np

SR, HOP, FRAME = 16_000, 1_600, 160
PRE = 1.5  # the assistant alone before the speaker starts
SPEECH = 3.5  # the speaker's clip from its onset
STREAM = PRE + SPEECH
LENGTHS = (0.5, 1.0, 1.5, 2.0, 3.0)
CONDS = ("clean", "talker-near", "road-5")
ECHOES = ("none", "aec-lo", "aec-hi", "raw-lo", "raw-hi")
PER_SPEAKER = 8
ENROL_MIN = 4.0
TALKER_NEAR_DB, ROAD_DB = 6.0, 5.0
AEC_ERLE = 25.0
R_LO, R_HI = 0.6, 0.88  # the voice lab's ECHO_CORRELATION and the top of its logged range
THRESHOLD = 0.29  # SpeakerCheck.THRESHOLD
SEED = 194

# the voice lab's echo.ts
METER_FRAME = 320  # 20 ms
METER_WINDOW, METER_MAX_LAG = 250, 125
REF_ON_DB, MIN_REF_FRAMES = 30.0, 50


# ─── signals ─────────────────────────────────────────────────────────────────

def rms(x: np.ndarray) -> float:
    return float(np.sqrt(np.mean(np.square(x, dtype=np.float64)) + 1e-20))


def onset_of(x: np.ndarray, below: float = 30.0) -> int:
    """The first 10 ms frame within `below` dB of the clip's loudest frame."""
    n = len(x) // FRAME
    e = 10 * np.log10(np.mean(np.square(x[: n * FRAME].reshape(n, FRAME), dtype=np.float64), 1) + 1e-12)
    return int(np.argmax(e >= e.max() - below)) * FRAME


def envelope_db(x: np.ndarray) -> np.ndarray:
    """echo.ts's loudness track: dB re 1 LSB² of int16 samples, per 20 ms frame."""
    n = len(x) // METER_FRAME
    s = np.asarray(x[: n * METER_FRAME], np.float64).reshape(n, METER_FRAME) * 32768
    return 10 * np.log10(np.mean(s * s, 1) + 1)


def echo_r(mic: np.ndarray, ref: np.ndarray) -> float | None:
    """echo.ts EchoMeter.estimate on two loudness tracks of METER_WINDOW + METER_MAX_LAG frames on one clock (`ref`
    NaN where the reply isn't playing): the best correlation of the mic's last METER_WINDOW frames with the
    reply's at a lag of 0 to METER_MAX_LAG frames (the meter's threshold left out), or None without enough reply."""
    best = None
    y_all = mic[METER_MAX_LAG: METER_MAX_LAG + METER_WINDOW]
    for lag in range(METER_MAX_LAG + 1):
        x = ref[METER_MAX_LAG - lag: METER_MAX_LAG - lag + METER_WINDOW]
        ok = ~np.isnan(x)
        if np.sum(x[ok] > REF_ON_DB) < MIN_REF_FRAMES:
            continue
        xs, ys = x[ok], y_all[ok]
        vx, vy = np.var(xs), np.var(ys)
        if vx <= 0 or vy <= 0:
            continue
        r = float(np.mean((xs - xs.mean()) * (ys - ys.mean())) / np.sqrt(vx * vy))
        best = r if best is None else max(best, r)
    return best


def si_sdr(est: np.ndarray, ref: np.ndarray) -> float:
    est, ref = est.astype(np.float64), ref.astype(np.float64)
    a = float(est @ ref) / (float(ref @ ref) + 1e-20)
    t = a * ref
    return float(10 * np.log10((t @ t + 1e-20) / (np.sum((est - t) ** 2) + 1e-20)))


def eer(same: np.ndarray, diff: np.ndarray) -> tuple[float, float]:
    """speaker_check.eer (where the false-reject and false-accept rates cross), vectorised, and the threshold there."""
    s, d = np.sort(same), np.sort(diff)
    t = np.unique(np.r_[s, d])
    fr = np.searchsorted(s, t, "left") / len(s)
    fa = 1 - np.searchsorted(d, t, "left") / len(d)
    k = int(np.lexsort(((fr + fa) / 2, np.abs(fr - fa)))[0])
    return float((fr[k] + fa[k]) / 2), float(t[k])


# ─── trials ──────────────────────────────────────────────────────────────────

def speaker_groups(work: Path) -> dict[str, list[str]]:
    groups: dict[str, list[str]] = {}
    for f in sorted((work / "raw" / "librispeech" / "LibriSpeech" / "test-clean").glob("*/*/*.flac")):
        groups.setdefault("ls-" + f.parent.parent.name, []).append(str(f))
    for f in sorted((work / "raw" / "ami" / "ihm-test").glob("*.wav")):
        groups.setdefault("ami-" + f.stem.split("_")[3], []).append(str(f))
    return groups


def pick_speaker(spk: str, files: list[str], load) -> tuple[str | None, list[tuple[str, int]]]:
    """Seeded: the setup recording (the first file of at least ENROL_MIN s) and up to PER_SPEAKER trial clips
    (other files with SPEECH s after their onset), in a per-speaker shuffled order."""
    order = list(files)
    random.Random(f"{SEED}-{spk}").shuffle(order)
    enrol, picked = None, []
    for f in order:
        x = load(f)
        if enrol is None and len(x) >= ENROL_MIN * SR:
            enrol = f
            continue
        on = onset_of(x)
        if len(picked) < PER_SPEAKER and len(x) - on >= SPEECH * SR:
            picked.append((f, on))
        if enrol is not None and len(picked) == PER_SPEAKER:
            break
    return enrol, picked


def background_pools(work: Path, noise_root: Path) -> tuple[dict[str, list[str]], list[str], list[str]]:
    """The talker-near readers (LibriSpeech test-other, by reader), the road clips and the test rooms."""
    from .cleanup import noise_pools, rir_pool
    from .run import read_jsonl

    by_reader: dict[str, list[str]] = {}
    for r in read_jsonl(work / "data" / "ls-other" / "manifest.jsonl"):
        by_reader.setdefault(r["id"].split("-")[0], []).append(str((work / "data" / r["audio"]).resolve()))
    return by_reader, noise_pools(noise_root)["road"], rir_pool(noise_root)


def backgrounds(tid: str, by_reader: dict[str, list[str]], road: list[str], rirs: list[str], assistant_n: int,
                n: int = int(STREAM * SR)) -> dict:
    """A trial's seeded backgrounds: the talker's utterances back to back from a random start, its room, the
    road clip and offset, and the assistant's offset and room."""
    from .cleanup import audio

    prng = random.Random(f"{SEED}-{tid}")
    reader = prng.choice(sorted(by_reader))
    utts = list(by_reader[reader])
    prng.shuffle(utts)
    at, talk, k = int(prng.uniform(0.0, 0.3) * SR), [], 0
    while at < n:
        talk.append({"file": utts[k % len(utts)], "at": at})
        at += len(audio(utts[k % len(utts)])) + int(prng.uniform(0.3, 0.8) * SR)
        k += 1
    nf = prng.choice(road)
    bg_rir = prng.choice(rirs)
    road_at = prng.randrange(max(1, len(audio(nf)) - n))
    return {"talk": talk, "bg_rir": bg_rir, "road": {"file": nf, "start": road_at},
            "echo": {"start": prng.randrange(assistant_n - 2 * n), "rir": prng.choice(rirs)}}


def trials(args) -> None:
    from .cleanup import audio

    work, out = args.work, args.out
    assistant_n = len(audio(str(out / "assistant.wav")))
    by_reader, road, rirs = background_pools(work, args.noise_root)
    speakers, rows = [], []
    for spk, files in sorted(speaker_groups(work).items()):
        enrol, picked = pick_speaker(spk, files, lambda f: audio(f))
        if enrol is None or len(picked) < 2:
            continue
        speakers.append({"spk": spk, "corpus": spk.split("-")[0], "enrol": enrol})
        for f, on in picked:
            tid = f"{spk}/{Path(f).stem}"
            rows.append({"id": tid, "spk": spk, "corpus": spk.split("-")[0], "src": f, "onset": on,
                         **backgrounds(tid, by_reader, road, rirs, assistant_n)})
    by_corpus: dict[str, list[str]] = {}
    for s in speakers:
        by_corpus.setdefault(s["corpus"], []).append(s["spk"])
    for r in rows:  # the seeded impostor for x7's runs: another speaker of the same corpus
        pool = [s for s in by_corpus[r["corpus"]] if s != r["spk"]]
        r["imp"] = pool[random.Random(f"{SEED}-imp-{r['id']}").randrange(len(pool))]
    with (out / "speakers.jsonl").open("w") as f:
        f.writelines(json.dumps(s) + "\n" for s in speakers)
    with (out / "trials.jsonl").open("w") as f:
        f.writelines(json.dumps(r) + "\n" for r in rows)
    for c, ss in by_corpus.items():
        print(f"{c}: {len(ss)} speakers, {sum(r['corpus'] == c for r in rows)} trials")


def load_jsonl(p: Path) -> list[dict]:
    return [json.loads(l) for l in p.open()] if p.exists() else []


# ─── streams ─────────────────────────────────────────────────────────────────

class Assistant:
    """The assistant track and where it is talking (its sentence spans)."""

    def __init__(self, out: Path):
        from .cleanup import audio

        self.x = audio(str(out / "assistant.wav"))
        self.playing = np.zeros(len(self.x), bool)
        for a, b in json.loads((out / "assistant.json").read_text())["spans"]:
            self.playing[a:b] = True


def parts(t: dict, cond: str, assistant: Assistant, n: int = int(STREAM * SR), speaker: bool = True,
          lead: float = PRE) -> dict[str, np.ndarray]:
    """One trial's sources over n samples, before the high-pass, unscaled echo: "target" (the speaker from `lead` s,
    their clip from its onset), "other" (the talker or road noise at its level for `cond`), "echo" (the assistant
    through the room at the speaker's RMS, ESR 0 dB) and "floor". The levels are against the RMS of the clip's
    SPEECH s, or against `t["level"]` when the trial gives one (#195's backchannels: the speaker's usual level,
    their short clip as it is)."""
    from .cleanup import audio, excerpt, reverb
    from .session import mic_floor

    clip = audio(t["src"])[t["onset"]: t["onset"] + int(SPEECH * SR)]
    level = t.get("level") or rms(clip)
    at = int(lead * SR)
    target = np.zeros(n, np.float32)
    k = min(len(clip), n - at)
    if speaker:
        target[at: at + k] = clip[:k]
    other = np.zeros(n, np.float32)
    if cond == "talker-near":
        for p in t["talk"]:
            u = audio(p["file"])[: max(0, n - p["at"])]
            other[p["at"]: p["at"] + len(u)] += u
        other = reverb(other, audio(t["bg_rir"]))
        span = min(int(SPEECH * SR), n - at)  # the clip's span for a #194 trial; the same span for a short clip
        other *= np.float32(level / (rms(other[at: at + span]) * 10 ** (TALKER_NEAR_DB / 20)))
    elif cond == "road-5":
        nz = excerpt(audio(t["road"]["file"]), t["road"]["start"], n)
        other = nz * np.float32(level / (rms(nz) * 10 ** (ROAD_DB / 20)))
    e = reverb(assistant.x[t["echo"]["start"]: t["echo"]["start"] + n].copy(), audio(t["echo"]["rir"]))
    return {"target": target, "other": other, "echo": e * np.float32(level / rms(e)), "floor": mic_floor(n, seed=15),
            "playing": assistant.playing[t["echo"]["start"]: t["echo"]["start"] + n]}


def mix(p: dict[str, np.ndarray], esr: float | None, speaker: bool = True) -> tuple[np.ndarray, float]:
    """The mic: the parts with the echo at `esr` dB (None: no echo); scaled down, all alike, if it would clip
    (the audio-prep study's headroom). Returns the mix and that gain."""
    y = (p["target"] if speaker else 0) + p["other"] + p["floor"]
    if esr is not None:
        y = y + p["echo"] * np.float32(10 ** (esr / 20))
    peak = float(np.abs(y).max())
    g = 0.95 / peak if peak > 0.95 else 1.0
    return (y * np.float32(g)).astype(np.float32), g


def front(x: np.ndarray) -> np.ndarray:
    """The app's high-pass and SoftAgc, per 100 ms hop."""
    from .cleanup import hop_apply
    from .session import HighPass, SoftAgc

    return hop_apply(hop_apply(x, HighPass()), SoftAgc())


def esr_of(levels: dict, echo: str) -> float | None:
    if echo == "none":
        return None
    raw = levels[echo.replace("aec", "raw")]
    return raw - AEC_ERLE if echo.startswith("aec") else raw


# ─── calibration ─────────────────────────────────────────────────────────────

def meter_rs(rows: list[dict], assistant: Assistant, cond: str, esr: float) -> list[float]:
    """What the voice lab's echo meter reads (`echo_r`) on each trial's stream with only the assistant at `esr` and
    `cond`'s noise or talker: the reply playing, nobody talking over it. The meter sees the raw mic (before the
    high-pass) and the assistant's clean audio as its reference; NaN where it makes no estimate."""
    n = (METER_WINDOW + METER_MAX_LAG) * METER_FRAME
    rs = []
    for t in rows:
        p = parts(t, cond, assistant, n=n, speaker=False, lead=0.0)
        y, _ = mix(p, esr, speaker=False)
        s = t["echo"]["start"]
        ref = envelope_db(assistant.x[s: s + n])
        on = p["playing"][: len(ref) * METER_FRAME].reshape(len(ref), METER_FRAME).any(1)
        ref[~on] = np.nan
        r = echo_r(envelope_db(y), ref)
        rs.append(np.nan if r is None else r)
    return rs


def calibrate(args) -> None:
    """The ESRs at which the meter's median over `--n` road-5 streams reaches r R_LO and R_HI, and what it reads
    at those two levels in the other conditions."""
    rows = load_jsonl(args.out / "trials.jsonl")
    rows = [rows[i] for i in random.Random(SEED).sample(range(len(rows)), min(args.n, len(rows)))]
    assistant = Assistant(args.out)
    grid = np.arange(-20.0, 15.5, 1.0)
    med = []
    for esr in grid:
        rs = meter_rs(rows, assistant, "road-5", float(esr))
        med.append(float(np.nanmedian(rs)))
        print(f"ESR {esr:+5.1f} dB: median r {med[-1]:.3f} (IQR {np.nanpercentile(rs, 25):.2f}-{np.nanpercentile(rs, 75):.2f})")
    med = np.array(med)

    def at_r(r: float) -> float:  # the first grid ESR whose median reaches r
        hit = np.nonzero(med >= r)[0]
        if not len(hit):
            raise SystemExit(f"no ESR in the grid reaches r {r}")
        return float(grid[hit[0]])

    levels = {"raw-lo": at_r(R_LO), "raw-hi": at_r(R_HI), "aec_erle": AEC_ERLE, "grid": grid.tolist(),
              "median_r": med.tolist(), "n": len(rows)}
    levels["r_by_cond"] = {c: {k: float(np.nanmedian(meter_rs(rows, assistant, c, levels[k]))) for k in ("raw-lo", "raw-hi")}
                           for c in CONDS}
    (args.out / "echo_levels.json").write_text(json.dumps(levels))
    print(f"raw-lo ESR {levels['raw-lo']:+.1f} dB (r {R_LO}), raw-hi {levels['raw-hi']:+.1f} dB (r {R_HI}), "
          f"aec-lo {levels['raw-lo'] - AEC_ERLE:+.1f} dB, aec-hi {levels['raw-hi'] - AEC_ERLE:+.1f} dB")
    for c, v in levels["r_by_cond"].items():
        print(f"  {c}: median r {v['raw-lo']:.2f} at raw-lo, {v['raw-hi']:.2f} at raw-hi")


# ─── score ───────────────────────────────────────────────────────────────────

_job: dict = {}


def enrol_sample(path: str) -> np.ndarray:
    """The stored voice's 3 s: the loudest 3 s of the setup recording after the high-pass and SoftAgc."""
    from .cleanup import audio
    from .voxlock import loud_sample

    return loud_sample(front(audio(path)))[: 3 * SR]


def _init(args) -> None:
    from .speaker_check import Embedder
    from .voxlock import Model

    os.environ["OMP_NUM_THREADS"] = "1"
    _job["emb"] = Embedder(args.campplus, "sherpa")
    _job["x7"] = Model(args.x7, "int8", threads=1)
    _job["assistant"] = Assistant(args.out)
    _job["levels"] = json.loads((args.out / "echo_levels.json").read_text())
    _job["speakers"] = {s["spk"]: s for s in load_jsonl(args.out / "speakers.jsonl")}
    _job["sample"] = {k: enrol_sample(s["enrol"]) for k, s in _job["speakers"].items()}
    _job["print"] = {k: _job["emb"](v) for k, v in _job["sample"].items()}


def windows(x: np.ndarray) -> list[np.ndarray]:
    at = int(PRE * SR)
    return [_job["emb"](x[at: at + int(L * SR)]) for L in LENGTHS]


def _score_one(t: dict) -> list[dict]:
    from .voxlock import run_sample

    emb_print, sample = _job["print"], _job["sample"]
    rivals = sorted(k for k, s in _job["speakers"].items() if s["corpus"] == t["corpus"] and k != t["spk"])
    rival_m = np.stack([emb_print[k] for k in rivals])
    at, lead0 = int(PRE * SR), int(0.3 * SR)
    out = []
    for cond in CONDS:
        p = parts(t, cond, _job["assistant"])
        for echo in ECHOES:
            esr = esr_of(_job["levels"], echo)
            y, g = mix(p, esr)
            gained = front(y)
            raw = windows(gained)
            x7o = run_sample(_job["x7"], gained, sample[t["spk"]])
            x7i = run_sample(_job["x7"], gained, sample[t["imp"]])
            ref = front_hp(p["target"] * np.float32(g))[at: at + 3 * SR]
            row = {"id": t["id"], "spk": t["spk"], "corpus": t["corpus"], "cond": cond, "echo": echo, "esr": esr,
                   "own": [round(float(e @ emb_print[t["spk"]]), 4) for e in raw],
                   "imp": [[round(float(v), 4) for v in rival_m @ e] for e in raw],
                   "imp1": [round(float(e @ emb_print[t["imp"]]), 4) for e in raw],
                   "x7_own": [round(float(e @ emb_print[t["spk"]]), 4) for e in windows(x7o)],
                   "x7_imp": [round(float(e @ emb_print[t["imp"]]), 4) for e in windows(x7i)],
                   "supp": round(10 * np.log10(np.mean(np.square(x7o[lead0:at], dtype=np.float64)) /
                                               np.mean(np.square(gained[lead0:at], dtype=np.float64))), 2),
                   "sisdr_raw": round(si_sdr(gained[at: at + 3 * SR], ref), 2),
                   "sisdr_x7": round(si_sdr(x7o[at: at + 3 * SR], ref), 2)}
            if esr is not None:  # the assistant alone (nobody talks over it): does it pass as the owner?
                ye, _ = mix(p, esr, speaker=False)
                row["echo_own"] = [round(float(e @ emb_print[t["spk"]]), 4) for e in windows(front(ye))]
            out.append(row)
    return out


def front_hp(x: np.ndarray) -> np.ndarray:
    from .cleanup import hop_apply
    from .session import HighPass

    return hop_apply(x, HighPass())


def score(args) -> None:
    from multiprocessing import Pool

    rows = load_jsonl(args.out / "trials.jsonl")
    dst = args.out / "scores.jsonl"
    done = {r["id"] for r in load_jsonl(dst)}
    todo = [r for r in rows if r["id"] not in done]
    if args.limit:
        todo = todo[: args.limit]
    print(f"{len(todo)} trials to score ({len(done)} done)", flush=True)
    with Pool(args.workers, _init, (args,)) as pool, dst.open("a") as f:
        for i, res in enumerate(pool.imap_unordered(_score_one, todo), 1):
            f.writelines(json.dumps(r) + "\n" for r in res)  # a trial's rows together: resume skips whole trials
            f.flush()
            if i % 20 == 0:
                print(f"{i}/{len(todo)}", flush=True)


# ─── report ──────────────────────────────────────────────────────────────────

def cell_stats(rows: list[dict], li: int, own: str = "own", imp: str = "imp", boot: int = 0) -> dict:
    """EER (with its threshold), FR and FA at THRESHOLD for length index `li`; with `boot`, a 95 % interval of
    the EER from resampling the talking speakers (their trials and impostor scores move together)."""
    def flat(rs):
        same = np.array([r[own][li] for r in rs])
        diff = np.array([v for r in rs for v in (r[imp][li] if isinstance(r[imp][li], list) else [r[imp][li]])])
        return same, diff

    same, diff = flat(rows)
    e, t = eer(same, diff)
    out = {"n": len(same), "n_imp": len(diff), "eer": e, "thr": t,
           "fr": float(np.mean(same < THRESHOLD)), "fa": float(np.mean(diff >= THRESHOLD))}
    if boot:
        by: dict[str, list[dict]] = {}
        for r in rows:
            by.setdefault(r["spk"], []).append(r)
        spks = sorted(by)
        rng = np.random.default_rng(14)
        vals = [eer(*flat([r for k in rng.choice(len(spks), len(spks)) for r in by[spks[k]]]))[0] for _ in range(boot)]
        out["lo"], out["hi"] = (float(v) for v in np.percentile(vals, [2.5, 97.5]))
    return out


def paired_flips(a: list[bool], b: list[bool]) -> tuple[int, int, float]:
    """Paired trials where only `a` holds, only `b` holds, and the exact two-sided McNemar p of that split."""
    from math import comb

    x = sum(u and not v for u, v in zip(a, b))
    y = sum(v and not u for u, v in zip(a, b))
    n, k = x + y, min(x, y)
    return x, y, min(1.0, 2 * sum(comb(n, i) for i in range(k + 1)) / 2 ** n) if n else 1.0


def usable(s: dict) -> bool:
    """#187's bar for the owner check: under 5 % of other people let through, under 10 % of the owner missed."""
    return s["fa"] < 0.05 and s["fr"] < 0.10


def pct(v: float) -> str:
    return f"{100 * v:.1f}"


def report(args) -> None:
    rows = load_jsonl(args.out / "scores.jsonl")
    levels = json.loads((args.out / "echo_levels.json").read_text())
    pick = lambda cond, echo: [r for r in rows if cond in ("all", r["cond"]) and r["echo"] == echo]
    spk = {r["spk"] for r in rows}
    print(f"# #194 barge-in tables\n\n{len({r['id'] for r in rows})} trials, {len(spk)} speakers "
          f"({sum(s.startswith('ls-') for s in spk)} LibriSpeech, {sum(s.startswith('ami-') for s in spk)} AMI). "
          f"Echo ESR: raw-lo {levels['raw-lo']:+.0f} dB (meter r {R_LO}), raw-hi {levels['raw-hi']:+.0f} dB "
          f"(r {R_HI}), aec-lo / aec-hi {AEC_ERLE:.0f} dB under each. Threshold {THRESHOLD}. ✓ = #187's bar "
          f"(FA < 5 %, FR < 10 %).\n")
    print("## 1. CAM++ on the raw audio: EER [95 %] (its threshold) · FR / FA at 0.29, %\n")
    for echo in ECHOES:
        print(f"### echo: {echo}" + ("" if echo == "none" else f" (ESR {esr_of(levels, echo):+.0f} dB)") + "\n")
        print("| length | " + " | ".join(CONDS + ("all",)) + " |\n|---|" + "---|" * (len(CONDS) + 1))
        for li, L in enumerate(LENGTHS):
            cells = []
            for cond in CONDS + ("all",):
                s = cell_stats(pick(cond, echo), li, boot=args.boot)
                cells.append(f"{pct(s['eer'])} [{pct(s['lo'])}–{pct(s['hi'])}] ({s['thr']:.2f}) · "
                             f"{pct(s['fr'])} / {pct(s['fa'])}{' ✓' if usable(s) else ''}")
            print(f"| {L:g} s | " + " | ".join(cells) + " |")
        print()
    print("### by corpus, no echo, all conditions: EER (its threshold) · FR / FA at 0.29, %\n")
    print("| length | LibriSpeech | AMI |\n|---|---|---|")
    for li, L in enumerate(LENGTHS):
        cells = []
        for c in ("ls", "ami"):
            s = cell_stats([r for r in pick("all", "none") if r["corpus"] == c], li)
            cells.append(f"{pct(s['eer'])} ({s['thr']:.2f}) · {pct(s['fr'])} / {pct(s['fa'])}")
        print(f"| {L:g} s | " + " | ".join(cells) + " |")
    print()
    print("## 2. The assistant alone, nobody talking over it: share of windows accepted as the owner at 0.29, %\n")
    print("| echo | " + " | ".join(f"{L:g} s" for L in LENGTHS) + " |\n|---|" + "---|" * len(LENGTHS))
    for echo in ECHOES[1:]:
        rs = pick("all", echo)
        print(f"| {echo} | " + " | ".join(pct(np.mean([r["echo_own"][li] >= THRESHOLD for r in rs]))
                                         for li in range(len(LENGTHS))) + " |")
    print("\n## 3. x7 with a stored print: suppression and the check on its output\n")
    print("Suppression: x7's output level against its input over the lead with only the assistant (and the noise),"
          " median dB (with no echo: of the floor and the noise or talker alone). SI-SDR: the speaker's own clip in the 3 s window, median dB, raw → x7. EER and FR / FA at 0.29"
          " against the one seeded impostor per trial, raw → x7 (x7 locked to the owner's print for the owner,"
          " to the impostor's print for the impostor), per condition and pooled (all).\n")
    print("| echo | cond | suppression | SI-SDR raw → x7 | " + " | ".join(f"{L:g} s" for L in LENGTHS) +
          " |\n|---|---|---|---|" + "---|" * len(LENGTHS))
    for echo in ECHOES:
        for cond in CONDS + ("all",):
            rs = pick(cond, echo)
            cells = []
            for li in range(len(LENGTHS)):
                a, b = cell_stats(rs, li, "own", "imp1"), cell_stats(rs, li, "x7_own", "x7_imp")
                cells.append(f"{pct(a['eer'])} → {pct(b['eer'])} · {pct(a['fr'])}/{pct(a['fa'])} → "
                             f"{pct(b['fr'])}/{pct(b['fa'])}")
            print(f"| {echo} | {cond} | {np.median([r['supp'] for r in rs]):+.1f} | "
                  f"{np.median([r['sisdr_raw'] for r in rs]):+.1f} → {np.median([r['sisdr_x7'] for r in rs]):+.1f} | "
                  + " | ".join(cells) + " |")
    print("\nPaired over the same trials (pooled conditions), at 2 s and 3 s: strangers accepted at 0.29 only on the raw"
          " audio vs only on x7's, and owner turns rescued by x7 vs lost; exact McNemar p (trials of one speaker"
          " aren't independent, so p is optimistic).\n")
    print("| echo | length | strangers raw-only / x7-only | p | owners rescued / lost | p |\n|---|---|---|---|---|---|")
    for echo in ECHOES:
        rs = pick("all", echo)
        for li in (3, 4):
            fa = paired_flips([r["imp1"][li] >= THRESHOLD for r in rs], [r["x7_imp"][li] >= THRESHOLD for r in rs])
            ok = paired_flips([r["own"][li] < THRESHOLD for r in rs], [r["x7_own"][li] < THRESHOLD for r in rs])
            print(f"| {echo} | {LENGTHS[li]:g} s | {fa[0]} / {fa[1]} | {fa[2]:.3g} | {ok[0]} / {ok[1]} | {ok[2]:.3g} |")
    print("\n## Echo calibration (voice lab meter, road-5, assistant alone)\n")
    print("| ESR dB | " + " | ".join(f"{g:+.0f}" for g in levels["grid"][::2]) + " |\n|---|" +
          "---|" * len(levels["grid"][::2]))
    print("| median r | " + " | ".join(f"{m:.2f}" for m in levels["median_r"][::2]) + " |")
    print("\nThe meter's median r at the two raw levels in each condition (assistant alone):\n")
    print("| cond | raw-lo | raw-hi |\n|---|---|---|")
    for c, v in levels.get("r_by_cond", {}).items():
        print(f"| {c} | {v['raw-lo']:.2f} | {v['raw-hi']:.2f} |")


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    sub = ap.add_subparsers(dest="cmd", required=True)
    for c in ("trials", "calibrate", "score", "report"):
        p = sub.add_parser(c)
        p.add_argument("--out", type=Path, required=True)
    sub.choices["trials"].add_argument("--work", type=Path, required=True)
    sub.choices["trials"].add_argument("--noise-root", type=Path, required=True)
    sub.choices["calibrate"].add_argument("--n", type=int, default=60)
    sub.choices["score"].add_argument("--campplus", type=Path, required=True)
    sub.choices["score"].add_argument("--x7", type=Path, required=True)
    sub.choices["score"].add_argument("--workers", type=int, default=6)
    sub.choices["score"].add_argument("--limit", type=int, default=0)
    sub.choices["report"].add_argument("--boot", type=int, default=200)
    args = ap.parse_args()
    {"trials": trials, "calibrate": calibrate, "score": score, "report": report}[args.cmd](args)


if __name__ == "__main__":
    main()
