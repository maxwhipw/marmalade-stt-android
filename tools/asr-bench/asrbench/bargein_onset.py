"""#195: barge-in onset through x7 with a stored print. The design: x7 locked to the owner's stored print sits in
front of the barge-in watch; the watch's onset rule (300 ms of sustained speech in x7's output) pauses the reply at
once, with no owner check on the trigger. How fast does the owner trigger it, and how often do the echo, a stranger
or the owner's own backchannels?

    python -m asrbench.bargein_onset backchannels --work $WORK --out $C --noise-root $NOISE   # after bargein trials
    python -m asrbench.bargein_onset run --out $C --silero F --x7 DIR [--workers 6]
    python -m asrbench.bargein_onset report --out $C > tables.md
    python -m asrbench.bargein_onset run2 --out $C --silero F --x7 DIR --campplus F [--workers 6]   # phase 2
    python -m asrbench.bargein_onset report2 --out $C > tables2.md

It runs on #194's trials, assistant track and echo levels (`asrbench.bargein`).

**The onset rule** is the voice lab's talk-over watch (the hub ear's endpointer with `min_speech_ms` 300), ported:
Silero VAD v5 on 512-sample windows with v5's 64-sample context; 100 ms blocks, a block is voiced when the loudest
window it completes is >= 0.5; the onset needs 3 voiced blocks counted from the first voiced one, and more than
200 ms unvoiced drops the candidate. The trigger is the end of the 3rd voiced block. One rule run per stream from
its start (the reply starts with the stream); after a trigger the rule starts again, as if the owner check had
let the reply go on, so every trigger in a stream counts.

**Streams**, per #194 trial, condition and echo level, all after the app's high-pass and SoftAgc, each through x7
locked from the first hop to a stored print (`x7_*`) and as they are (`raw_*`, the echo-cancelled audio without x7):
- `own`: the owner talks over the reply from `lead` s (their clip from its onset), x7 on the owner's print.
  `lead` is PRE plus a seeded 0-100 ms per trial, so voice starts fall anywhere in a block, as they do live.
- `alone`: the reply and the condition's noise or talker, nobody talking over it, x7 on the owner's print.
- `s0` / `s6`: a stranger talks instead of the owner, at the owner's level / 6 dB under it (the noise, talker
  and echo stay at the owner's level), x7 on the owner's print: the trial's speaker on the phone of its seeded
  other speaker (`imp`), whose print x7 holds.
- `bc` (backchannel trials, `backchannels`): the owner's own short "yeah" / "mm-hmm" from AMI at `lead` s, at its
  natural level against their usual speech, x7 on the owner's print.

**Phase 2** (`run2`) replaces #194's echo levels with residuals shaped from a Pixel 6a loudspeaker run (the voice
lab's: the platform canceller on the media path and on the call path; ARMS), and sweeps the owner's voice down by
NEAR_END_DB during the reply, standing in for an unmeasured double-talk suppressor: owner onset (x7 and raw), and
CAM++ on the raw audio as #194 (the owner's window against their print and every other speaker's of the corpus).
At 0 dB it also runs the echo-alone and stranger streams, and all four again with the onset rule BEFORE SoftAgc
(`pre_*`: the high-pass, then x7 or nothing, then the rule), to tell the gain's part in false onsets from the
residual's. Without SoftAgc the rule sees the corpora's own levels (`owner_dbfs`: the owner's clip, high-passed).

Rows: $C/onset.jsonl (phase 2: $C/onset2.jsonl) (one row per trial, condition and echo level: the triggers of every stream as [first voiced
block, trigger block] pairs), $C/bc_trials.jsonl, $C/bc/*.wav.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import random
from pathlib import Path

import numpy as np

from . import bargein as B

SR = B.SR
BLOCK = 1_600  # 100 ms, the endpointer's block
WINDOW, CONTEXT = 512, 64  # Silero v5
VAD_THRESHOLD = 0.5
MIN_SPEECH_BLOCKS = 3  # min_speech_ms 300, in whole blocks
ONSET_GAP = 3_200  # ONSET_GAP_MS 200: more unvoiced than this drops the candidate
SILERO_V5_SHA256 = "2623a2953f6ff3d2c1e61740c6cdb7168133479b267dfef114a4a3cc5bdd788f"  # the ear's pin
X7_DELAY_MS = 24  # x7's output is time-aligned and its frames finish 24 ms after their input (voxlock.py)
STRANGER_DB = (0.0, -6.0)
BC_WORDS = ("YEAH", "MM-HMM", "MM", "HMM", "UH-HUH", "YEP", "OKAY", "RIGHT")
BC_MIN, BC_MAX = 0.3, 0.6  # s of voiced span
BC_PER_SPEAKER = 10
BC_WINDOW = 1.2  # s after a backchannel's onset in which a trigger counts as its own
JITTER_SEED = 195
STREAMS = ("own", "alone", "s0", "s6")
# Phase 2's residuals, against the owner's level. media: the media path's canceller (VOICE_COMMUNICATION + AEC)
# held the mic at the capture floor from the first second, ERLE 33-48 dB (floor-limited): a flat residual. call: on
# an episode's first reply the call path cancelled nothing below 500 Hz in its first second (ERLE ~18 dB overall),
# then reached the floor: the reply starts at REPLY_AT s, the owner barges in 0.5 s into it, and for the reply's
# first second a low band (< LOW_HZ) residual is added.
FLOOR_DB = -40.0
LOW_HZ, LOW_DB = 500.0, -18.0
REPLY_AT = B.PRE - 0.5
ARMS = ("media", "call-s1")
NEAR_END_DB = (0.0, 6.0, 12.0, 20.0)


# ─── the rule ────────────────────────────────────────────────────────────────

class SileroV5:
    """silero.ts SileroVad, v5 graph: one probability per 512-sample window, the previous window's last 64 samples
    prepended, recurrent state carried."""

    def __init__(self, path: Path):
        import onnxruntime as ort

        digest = hashlib.sha256(Path(path).read_bytes()).hexdigest()
        if digest != SILERO_V5_SHA256:
            raise SystemExit(f"{path}: sha256 {digest}, not the voice lab's Silero v5 ({SILERO_V5_SHA256})")
        so = ort.SessionOptions()
        so.intra_op_num_threads = so.inter_op_num_threads = 1
        self.s = ort.InferenceSession(str(path), so, providers=["CPUExecutionProvider"])
        self.sr = np.array(SR, np.int64)
        self.reset()

    def reset(self) -> None:
        self.state = np.zeros((2, 1, 128), np.float32)
        self.ctx = np.zeros(CONTEXT, np.float32)

    def prob(self, w: np.ndarray) -> float:
        x = np.concatenate([self.ctx, w]).astype(np.float32)[None]
        p, self.state = self.s.run(None, {"input": x, "state": self.state, "sr": self.sr})
        self.ctx = w[-CONTEXT:].astype(np.float32)
        return float(p.reshape(-1)[0])


def block_flags(vad, x: np.ndarray) -> list[bool]:
    """endpointer.ts isSpeech per whole 100 ms block of `x`, from a fresh VAD state: the loudest window the block
    completes (windows run on across blocks) against VAD_THRESHOLD."""
    vad.reset()
    carry = np.zeros(0, np.float32)
    flags = []
    for i in range(len(x) // BLOCK):
        buf = np.concatenate([carry, x[i * BLOCK: (i + 1) * BLOCK]])
        best, off = 0.0, 0
        while len(buf) - off >= WINDOW:
            best = max(best, vad.prob(buf[off: off + WINDOW]))
            off += WINDOW
        carry = buf[off:]
        flags.append(best >= VAD_THRESHOLD)
    return flags


def triggers(flags: list[bool]) -> list[tuple[int, int]]:
    """endpointer.ts sustain with min_speech_ms 300, started again after each trigger: (first voiced block,
    trigger block) per trigger. A candidate starts at a voiced block, counts voiced blocks, and is dropped once
    more than ONSET_GAP of unvoiced audio follows its last voiced block."""
    out, start, voiced, gap = [], None, 0, 0
    for i, loud in enumerate(flags):
        if start is None:
            if not loud:
                continue
            start, voiced, gap = i, 0, 0
        if loud:
            voiced, gap = voiced + 1, 0
        else:
            gap += BLOCK
        if gap > ONSET_GAP:
            start = None
            continue
        if voiced >= MIN_SPEECH_BLOCKS:
            out.append((start, i))
            start = None
    return out


def t_end(trig: tuple[int, int]) -> float:
    """A trigger's time in the stream, s: the end of its trigger block."""
    return (trig[1] + 1) * BLOCK / SR


# ─── backchannels ────────────────────────────────────────────────────────────

def voiced_span(x: np.ndarray, below: float = 30.0) -> tuple[int, int]:
    """First and last+1 sample of the 10 ms frames within `below` dB of the loudest one."""
    n = len(x) // B.FRAME
    e = 10 * np.log10(np.mean(np.square(x[: n * B.FRAME].reshape(n, B.FRAME), dtype=np.float64), 1) + 1e-12)
    on = np.nonzero(e >= e.max() - below)[0]
    return int(on[0]) * B.FRAME, (int(on[-1]) + 1) * B.FRAME


def backchannels(args) -> None:
    """The AMI owners' backchannels: segments of a #194 AMI speaker whose whole transcript is one of BC_WORDS and
    whose voiced span is BC_MIN-BC_MAX s, up to BC_PER_SPEAKER per speaker (seeded). Each gets the speaker's usual
    level: the median RMS of SPEECH s from the onset of their other segments in the same meeting that long (any
    meeting if fewer than 3), and seeded backgrounds as a #194 trial."""
    import miniaudio
    import pyarrow.parquet as pq

    from .cleanup import audio

    out, work = args.out, args.work
    owners = {s["spk"][len("ami-"):]: s for s in B.load_jsonl(out / "speakers.jsonl") if s["corpus"] == "ami"}
    segs: list[dict] = []
    for f in sorted((work / "raw" / "ami").glob("test-*.parquet")):
        for r in pq.read_table(f).to_pylist():
            if r["speaker_id"] in owners:
                segs.append(r)

    def decode(r) -> np.ndarray:
        d = miniaudio.decode(r["audio"]["bytes"], output_format=miniaudio.SampleFormat.FLOAT32, nchannels=1,
                             sample_rate=SR)
        return np.asarray(d.samples, np.float32)

    level: dict[tuple[str, str], list[float]] = {}
    cands: dict[str, list[tuple[dict, np.ndarray, int, int]]] = {}
    for r in segs:
        words = r["text"].split()
        if len(words) >= 4:
            x = decode(r)
            on = B.onset_of(x)
            if len(x) - on >= B.SPEECH * SR:
                level.setdefault((r["speaker_id"], r["meeting_id"]), []).append(B.rms(x[on: on + int(B.SPEECH * SR)]))
        elif len(words) == 1 and words[0] in BC_WORDS:
            x = decode(r)
            a, b = voiced_span(x)
            if BC_MIN * SR <= b - a <= BC_MAX * SR:
                cands.setdefault(r["speaker_id"], []).append((r, x, a, b))
    assistant_n = len(audio(str(out / "assistant.wav")))
    by_reader, road, rirs = B.background_pools(work, args.noise_root)
    (out / "bc").mkdir(exist_ok=True)
    rows = []
    for spk, cs in sorted(cands.items()):
        cs = sorted(cs, key=lambda c: c[0]["audio_id"])
        random.Random(f"{B.SEED}-bc-{spk}").shuffle(cs)
        for r, x, a, b in cs[:BC_PER_SPEAKER]:
            ref = level.get((spk, r["meeting_id"]), [])
            if len(ref) < 3:
                ref = [v for (s, _), vs in level.items() if s == spk for v in vs]
            dst = out / "bc" / f"{r['audio_id']}.wav"
            dst.write_bytes(r["audio"]["bytes"])  # the segment's own wav, as prepare_data writes AMI's
            tid = f"bc/ami-{spk}/{r['audio_id']}"
            lvl = float(np.median(ref))
            rows.append({"id": tid, "spk": f"ami-{spk}", "corpus": "ami", "src": str(dst), "onset": a,
                         "span": (b - a) / SR, "word": r["text"], "level": lvl,
                         "rel_db": round(20 * np.log10(B.rms(x[a:b]) / lvl), 2),
                         **B.backgrounds(tid, by_reader, road, rirs, assistant_n)})
    with (out / "bc_trials.jsonl").open("w") as f:
        f.writelines(json.dumps(r) + "\n" for r in rows)
    words: dict[str, int] = {}
    for r in rows:
        words[r["word"]] = words.get(r["word"], 0) + 1
    print(f"{len(rows)} backchannels from {len({r['spk'] for r in rows})} speakers: {words}; "
          f"level vs usual speech, median {np.median([r['rel_db'] for r in rows]):+.1f} dB")


# ─── run ─────────────────────────────────────────────────────────────────────

_job: dict = {}


def _init(args) -> None:
    from .voxlock import Model

    os.environ["OMP_NUM_THREADS"] = "1"
    _job["vad"] = SileroV5(args.silero)
    _job["x7"] = Model(args.x7, "int8", threads=1)
    _job["assistant"] = B.Assistant(args.out)
    _job["levels"] = json.loads((args.out / "echo_levels.json").read_text())
    _job["sample"] = {s["spk"]: B.enrol_sample(s["enrol"]) for s in B.load_jsonl(args.out / "speakers.jsonl")}


def lead_of(tid: str) -> float:
    """Where the speaker starts in the trial's stream, s: PRE plus a seeded part of a block, in whole samples."""
    return B.PRE + int(random.Random(f"{JITTER_SEED}-lead-{tid}").uniform(0, BLOCK)) / SR


def _trig(x: np.ndarray) -> list[list[int]]:
    return [list(t) for t in triggers(block_flags(_job["vad"], x))]


def _run_one(t: dict) -> list[dict]:
    from .voxlock import run_sample

    owner = _job["sample"][t["spk"]]
    lead = lead_of(t["id"])
    out = []
    for cond in B.CONDS:
        p = B.parts(t, cond, _job["assistant"], lead=lead)
        for echo in B.ECHOES:
            esr = B.esr_of(_job["levels"], echo)
            row = {"id": t["id"], "spk": t["spk"], "corpus": t["corpus"], "cond": cond, "echo": echo, "lead": lead}
            own = B.front(B.mix(p, esr)[0])
            if t["id"].startswith("bc/"):
                row.update(raw_bc=_trig(own), x7_bc=_trig(run_sample(_job["x7"], own, owner)))
                out.append(row)
                continue
            stranger = _job["sample"][t["imp"]]  # the trial's speaker talks on the phone of `imp`
            s6 = B.front(B.mix({**p, "target": p["target"] * np.float32(10 ** (STRANGER_DB[1] / 20))}, esr)[0])
            alone = B.front(B.mix(p, esr, speaker=False)[0])
            raw_own = _trig(own)
            row.update(raw_own=raw_own, x7_own=_trig(run_sample(_job["x7"], own, owner)),
                       raw_alone=_trig(alone), x7_alone=_trig(run_sample(_job["x7"], alone, owner)),
                       raw_s0=raw_own,  # the same audio as the owner's turn: the rule doesn't know whose voice it is
                       x7_s0=_trig(run_sample(_job["x7"], own, stranger)),
                       raw_s6=_trig(s6), x7_s6=_trig(run_sample(_job["x7"], s6, stranger)))
            out.append(row)
    return out


def run(args) -> None:
    from multiprocessing import Pool

    rows = B.load_jsonl(args.out / "trials.jsonl") + B.load_jsonl(args.out / "bc_trials.jsonl")
    dst = args.out / "onset.jsonl"
    done = {r["id"] for r in B.load_jsonl(dst)}
    todo = [r for r in rows if r["id"] not in done]
    if args.limit:
        todo = todo[: args.limit]
    print(f"{len(todo)} trials to run ({len(done)} done)", flush=True)
    with Pool(args.workers, _init, (args,)) as pool, dst.open("a") as f:
        for i, res in enumerate(pool.imap_unordered(_run_one, todo), 1):
            f.writelines(json.dumps(r) + "\n" for r in res)  # a trial's rows together: resume skips whole trials
            f.flush()
            if i % 20 == 0:
                print(f"{i}/{len(todo)}", flush=True)


# ─── phase 2 ─────────────────────────────────────────────────────────────────

def arm_echo(echo: np.ndarray, arm: str) -> np.ndarray:
    """The residual for `arm` from the room echo at ESR 0 dB (parts()'s "echo"): FLOOR_DB flat; for call-s1 the
    reply starts at REPLY_AT (nothing before) and its first second adds the echo's low band at LOW_DB (its RMS over
    the stream against the owner's level, as the full band's ESR)."""
    from scipy.signal import butter, sosfilt

    if arm == "media":
        return (echo * np.float32(10 ** (FLOOR_DB / 20))).astype(np.float32)
    at = int(REPLY_AT * SR)
    e = np.r_[np.zeros(at, np.float32), echo[: len(echo) - at]]
    low = sosfilt(butter(4, LOW_HZ, fs=SR, output="sos"), echo)
    low *= B.rms(echo) / B.rms(low) * 10 ** (LOW_DB / 20)
    lowed = np.zeros_like(e)
    lowed[at: at + SR] = low[:SR]
    return (e * np.float32(10 ** (FLOOR_DB / 20)) + lowed).astype(np.float32)


def _init2(args) -> None:
    from .speaker_check import Embedder

    _init(args)
    _job["emb"] = Embedder(args.campplus, "sherpa")
    _job["speakers"] = {s["spk"]: s for s in B.load_jsonl(args.out / "speakers.jsonl")}
    _job["print"] = {k: _job["emb"](v) for k, v in _job["sample"].items()}


def _run2_one(t: dict) -> list[dict]:
    from .voxlock import run_sample

    owner, stranger = _job["sample"][t["spk"]], _job["sample"][t["imp"]]
    pr = _job["print"]
    rivals = sorted(k for k, s in _job["speakers"].items() if s["corpus"] == t["corpus"] and k != t["spk"])
    rival_m = np.stack([pr[k] for k in rivals])
    lead = lead_of(t["id"])
    at = int(lead * SR)

    def embs(x):
        return [_job["emb"](x[at: at + int(L * SR)]) for L in B.LENGTHS]

    out = []
    for cond in B.CONDS:
        p = B.parts(t, cond, _job["assistant"], lead=lead)
        for arm in ARMS:
            q = {**p, "echo": arm_echo(p["echo"], arm)}
            for db in NEAR_END_DB:
                g = np.float32(10 ** (-db / 20))
                own = B.front(B.mix({**q, "target": q["target"] * g}, 0.0)[0])
                e = embs(own)
                row = {"id": t["id"], "spk": t["spk"], "corpus": t["corpus"], "cond": cond, "arm": arm,
                       "near_db": db, "lead": lead, "raw_own": _trig(own),
                       "x7_own": _trig(run_sample(_job["x7"], own, owner)),
                       "own": [round(float(v @ pr[t["spk"]]), 4) for v in e],
                       "imp": [[round(float(v), 4) for v in rival_m @ v] for v in e]}
                if db == 0:
                    mic6 = B.mix({**q, "target": q["target"] * np.float32(10 ** (STRANGER_DB[1] / 20))}, 0.0)[0]
                    mic_alone = B.mix(q, 0.0, speaker=False)[0]
                    s6, alone = B.front(mic6), B.front(mic_alone)
                    hp_own, hp6, hp_alone = (B.front_hp(m) for m in (B.mix(q, 0.0)[0], mic6, mic_alone))
                    row.update(pre_raw_own=_trig(hp_own), pre_x7_own=_trig(run_sample(_job["x7"], hp_own, owner)),
                               pre_raw_alone=_trig(hp_alone),
                               pre_x7_alone=_trig(run_sample(_job["x7"], hp_alone, owner)),
                               pre_x7_s0=_trig(run_sample(_job["x7"], hp_own, stranger)),
                               pre_raw_s6=_trig(hp6), pre_x7_s6=_trig(run_sample(_job["x7"], hp6, stranger)),
                               owner_dbfs=round(20 * np.log10(B.rms(B.front_hp(q["target"])[at: at + int(B.SPEECH * SR)])), 1))
                    row["pre_raw_s0"] = row["pre_raw_own"]
                    row.update(raw_alone=_trig(alone), x7_alone=_trig(run_sample(_job["x7"], alone, owner)),
                               x7_s0=_trig(run_sample(_job["x7"], own, stranger)),
                               raw_s6=_trig(s6), x7_s6=_trig(run_sample(_job["x7"], s6, stranger)),
                               echo_own=[round(float(v @ pr[t["spk"]]), 4) for v in embs(alone)])
                    row["raw_s0"] = row["raw_own"]
                out.append(row)
    return out


def run2(args) -> None:
    from multiprocessing import Pool

    rows = B.load_jsonl(args.out / "trials.jsonl")
    dst = args.out / "onset2.jsonl"
    done = {r["id"] for r in B.load_jsonl(dst)}
    todo = [r for r in rows if r["id"] not in done]
    if args.limit:
        todo = todo[: args.limit]
    print(f"{len(todo)} trials to run ({len(done)} done)", flush=True)
    with Pool(args.workers, _init2, (args,)) as pool, dst.open("a") as f:
        for i, res in enumerate(pool.imap_unordered(_run2_one, todo), 1):
            f.writelines(json.dumps(r) + "\n" for r in res)
            f.flush()
            if i % 20 == 0:
                print(f"{i}/{len(todo)}", flush=True)


# ─── report ──────────────────────────────────────────────────────────────────

def speech_outcome(trigs: list[list[int]], start: float = B.PRE, until: float = B.STREAM) -> tuple[float | None, bool]:
    """The speaker's latency: from `start` to the first trigger whose voiced run began in the block where they
    started or later, ending by `until` (None if none); and whether something else started a trigger first (a run
    that began before their block: the echo or a talker)."""
    voice = int(round(start * SR)) // BLOCK
    own = [t_end(t) for t in trigs if t[0] >= voice and t_end(t) <= until]
    return (own[0] - start if own else None), any(t[0] < voice for t in trigs)


def latency_cell(rows: list[dict], key: str, window: float | None = None) -> dict:
    """Over trials: the share the speaker triggered (within `window` s of their start, else by the stream's end),
    median and p90 latency of those, and the share where something else started a trigger first. On an `*_alone`
    key (the same stream with nobody talking over the reply) `trig` is the chance the background alone triggers in
    that window."""
    lat, early = [], 0
    for r in rows:
        start = r.get("lead", B.PRE)
        v, e = speech_outcome(r[key], start, start + window if window else B.STREAM)
        lat.append(v)
        early += e
    hit = np.array([v for v in lat if v is not None])
    return {"n": len(rows), "trig": len(hit) / max(1, len(rows)), "never": 1 - len(hit) / max(1, len(rows)),
            "med": float(np.median(hit)) if len(hit) else None, "p90": float(np.percentile(hit, 90)) if len(hit) else None,
            "early": early / max(1, len(rows))}


def per_minute(rows: list[dict], key: str) -> float:
    return sum(len(r[key]) for r in rows) / (len(rows) * B.STREAM / 60) if rows else float("nan")


def ms(v: float | None) -> str:
    return "–" if v is None else f"{1000 * v:.0f}"


def pct(v: float) -> str:
    return f"{100 * v:.1f}"


def report(args) -> None:
    rows = B.load_jsonl(args.out / "onset.jsonl")
    main = [r for r in rows if not r["id"].startswith("bc/")]
    bc = [r for r in rows if r["id"].startswith("bc/")]
    levels = json.loads((args.out / "echo_levels.json").read_text())
    bct = {r["id"]: r for r in B.load_jsonl(args.out / "bc_trials.jsonl")}
    pick = lambda rs, cond, echo: [r for r in rs if cond in ("all", r["cond"]) and r["echo"] == echo]
    conds = B.CONDS + ("all",)
    echo_name = {"none": "none", "aec-lo": f"residual {B.esr_of(levels, 'aec-lo'):+.0f} dB",
                 "aec-hi": f"residual {B.esr_of(levels, 'aec-hi'):+.0f} dB", "raw-lo": f"raw r 0.6 ({levels['raw-lo']:+.0f} dB)",
                 "raw-hi": f"raw r 0.88 ({levels['raw-hi']:+.0f} dB)"}
    spk = {r["spk"] for r in main}
    print(f"# #195 barge-in onset tables\n\n{len({r['id'] for r in main})} trials, {len(spk)} speakers; "
          f"{len({r['id'] for r in bc})} backchannels. Onset rule: Silero v5, 100 ms blocks voiced at >= "
          f"{VAD_THRESHOLD}, 3 voiced blocks, dropped after > 200 ms unvoiced. Latency: voice start to the end of the "
          f"trigger block, audio time (x7 adds its {X7_DELAY_MS} ms frame delay and compute on top). Echo: ESR against "
          "the owner's voice.\n")

    def latency_table(key: str, title: str) -> None:
        print(f"## {title}\n\nmedian / p90 latency ms · never triggered % · something else (echo or talker) started "
              "a trigger first %\n")
        print("| echo | " + " | ".join(conds) + " |\n|---|" + "---|" * len(conds))
        for echo in B.ECHOES:
            cells = []
            for cond in conds:
                c = latency_cell(pick(main, cond, echo), key)
                cells.append(f"{ms(c['med'])} / {ms(c['p90'])} · {pct(c['never'])} · {pct(c['early'])}")
            print(f"| {echo_name[echo]} | " + " | ".join(cells) + " |")
        print()

    latency_table("x7_own", "1. Owner onset through x7 with the owner's stored print")
    latency_table("raw_own", "5a. Owner onset on the raw (echo-cancelled) audio, no x7")
    print("## 2. Echo alone (reply playing, nobody talking): triggers per minute of reply, x7 · raw\n")
    print("| echo | " + " | ".join(conds) + " |\n|---|" + "---|" * len(conds))
    for echo in B.ECHOES:
        print(f"| {echo_name[echo]} | " + " | ".join(
            f"{per_minute(pick(main, c, echo), 'x7_alone'):.2f} · {per_minute(pick(main, c, echo), 'raw_alone'):.2f}"
            for c in conds) + " |")
    print(f"\nMinutes per cell: {len(pick(main, 'clean', 'none')) * B.STREAM / 60:.0f} per condition.\n")
    for s, db in zip(("s0", "s6"), STRANGER_DB):
        print(f"## 3. A stranger alone at {db:+.0f} dB against the owner's level: share of stranger utterances that "
              "trigger within 3.5 s %, median / p90 latency ms when they do; x7 (owner's print) · raw; "
              "[the background alone in the same window, x7 · raw %]\n")
        print("| echo | " + " | ".join(conds) + " |\n|---|" + "---|" * len(conds))
        for echo in B.ECHOES:
            cells = []
            for cond in conds:
                rs = pick(main, cond, echo)
                a, b = latency_cell(rs, f"x7_{s}"), latency_cell(rs, f"raw_{s}")
                bx, br = latency_cell(rs, "x7_alone")["trig"], latency_cell(rs, "raw_alone")["trig"]
                cells.append(f"{pct(a['trig'])} ({ms(a['med'])} / {ms(a['p90'])}) · {pct(b['trig'])} ({ms(b['med'])})"
                             f" [{pct(bx)} · {pct(br)}]")
            print(f"| {echo_name[echo]} | " + " | ".join(cells) + " |")
        print()
    if bc:
        words: dict[str, int] = {}
        for t in bct.values():
            words[t["word"]] = words.get(t["word"], 0) + 1
        print("## 4. The owner's backchannels: share that trigger within "
              f"{BC_WINDOW:g} s of their onset %, median latency ms; x7 (owner's print) · raw; [the background "
              f"alone triggering in a {BC_WINDOW:g} s window, from the main trials' streams, x7 · raw %]\n")
        print(f"{len(bct)} AMI segments from {len({t['spk'] for t in bct.values()})} speakers ({', '.join(f'{k} {v}' for k, v in sorted(words.items(), key=lambda kv: -kv[1]))}); "
              f"voiced span median {np.median([t['span'] for t in bct.values()]):.2f} s; level against the speaker's "
              f"usual speech median {np.median([t['rel_db'] for t in bct.values()]):+.1f} dB.\n")
        print("| echo | " + " | ".join(conds) + " |\n|---|" + "---|" * len(conds))
        for echo in B.ECHOES:
            cells = []
            for cond in conds:
                rs = pick(bc, cond, echo)
                a, b = latency_cell(rs, "x7_bc", BC_WINDOW), latency_cell(rs, "raw_bc", BC_WINDOW)
                ms_ = pick(main, cond, echo)
                bx, br = (latency_cell(ms_, k, BC_WINDOW)["trig"] for k in ("x7_alone", "raw_alone"))
                cells.append(f"{pct(a['trig'])} ({ms(a['med'])}) · {pct(b['trig'])} ({ms(b['med'])}) [{pct(bx)} · {pct(br)}]")
            print(f"| {echo_name[echo]} | " + " | ".join(cells) + " |")
        print()


def in_window(trigs: list[list[int]], lo: float, hi: float) -> int:
    return sum(lo < t_end(t) <= hi for t in trigs)


def report2(args) -> None:
    rows = B.load_jsonl(args.out / "onset2.jsonl")
    conds = B.CONDS + ("all",)
    pick = lambda arm, cond, db=0.0: [r for r in rows if r["arm"] == arm and cond in ("all", r["cond"])
                                      and r["near_db"] == db]
    arm_name = {"media": f"media path (flat {FLOOR_DB:+.0f} dB)",
                "call-s1": f"call path, first reply (s1 < {LOW_HZ:.0f} Hz at {LOW_DB:+.0f} dB, then {FLOOR_DB:+.0f})"}
    print(f"# #195 phase 2 tables: residuals from the Pixel 6a run\n\n{len({r['id'] for r in rows})} trials. "
          f"Residuals against the owner's level. media: {FLOOR_DB:+.0f} dB flat from the start of the stream. "
          f"call-s1: the reply starts at {REPLY_AT:g} s (nothing before), its first second adds the echo's band "
          f"under {LOW_HZ:.0f} Hz at {LOW_DB:+.0f} dB, then {FLOOR_DB:+.0f} dB flat; the owner starts 0.5 s into "
          "the reply. Latency as phase 1 (audio time; x7 adds 24 ms and compute).\n")
    print("## P1. Owner onset, x7 with the owner's print ‖ raw: median / p90 ms · never % · something else started a "
          "trigger first %\n")
    print("| arm | " + " | ".join(conds) + " |\n|---|" + "---|" * len(conds))
    for arm in ARMS:
        cells = []
        for c in conds:
            a, b = latency_cell(pick(arm, c), "x7_own"), latency_cell(pick(arm, c), "raw_own")
            cells.append(f"{ms(a['med'])} / {ms(a['p90'])} · {pct(a['never'])} · {pct(a['early'])} ‖ "
                         f"{ms(b['med'])} / {ms(b['p90'])} · {pct(b['never'])} · {pct(b['early'])}")
        print(f"| {arm_name[arm]} | " + " | ".join(cells) + " |")
    print("\n## P2. Echo alone, nobody talking: x7 · raw\n")
    print("Triggers per minute of reply (media: the whole stream; call-s1: after the reply's first second), and for "
          "call-s1 the share of reply starts with a trigger in the first second, %.\n")
    print("| measure | " + " | ".join(conds) + " |\n|---|" + "---|" * len(conds))
    print("| media, per minute | " + " | ".join(
        f"{per_minute(pick('media', c), 'x7_alone'):.2f} · {per_minute(pick('media', c), 'raw_alone'):.2f}" for c in conds) + " |")
    s1 = (REPLY_AT, REPLY_AT + 1.0)
    rest_min = lambda rs: len(rs) * (B.STREAM - s1[1]) / 60
    print("| call-s1, per minute after s1 | " + " | ".join(
        f"{sum(in_window(r['x7_alone'], s1[1], B.STREAM) for r in pick('call-s1', c)) / rest_min(pick('call-s1', c)):.2f} · "
        f"{sum(in_window(r['raw_alone'], s1[1], B.STREAM) for r in pick('call-s1', c)) / rest_min(pick('call-s1', c)):.2f}"
        for c in conds) + " |")
    print("| call-s1, trigger in s1 % | " + " | ".join(
        f"{pct(np.mean([in_window(r['x7_alone'], *s1) > 0 for r in pick('call-s1', c)]))} · "
        f"{pct(np.mean([in_window(r['raw_alone'], *s1) > 0 for r in pick('call-s1', c)]))}" for c in conds) + " |")
    for key, db in zip(("s0", "s6"), STRANGER_DB):
        print(f"\n## P3. A stranger alone at {db:+.0f} dB: share that trigger %, median ms when they do; x7 (owner's "
              "print) · raw; [the background alone in the same window, x7 · raw %]\n")
        print("| arm | " + " | ".join(conds) + " |\n|---|" + "---|" * len(conds))
        for arm in ARMS:
            cells = []
            for c in conds:
                rs = pick(arm, c)
                a, b = latency_cell(rs, f"x7_{key}"), latency_cell(rs, f"raw_{key}")
                bx, br = latency_cell(rs, "x7_alone")["trig"], latency_cell(rs, "raw_alone")["trig"]
                cells.append(f"{pct(a['trig'])} ({ms(a['med'])}) · {pct(b['trig'])} ({ms(b['med'])}) [{pct(bx)} · {pct(br)}]")
            print(f"| {arm_name[arm]} | " + " | ".join(cells) + " |")
    print("\n## P4. CAM++ on the raw audio (#194's table 1): EER [95 %] (its threshold) · FR / FA at 0.29, %\n")
    for arm in ARMS:
        print(f"### {arm_name[arm]}\n")
        print("| length | " + " | ".join(conds) + " |\n|---|" + "---|" * len(conds))
        for li, L in enumerate(B.LENGTHS):
            cells = []
            for c in conds:
                st = B.cell_stats(pick(arm, c), li, boot=args.boot)
                cells.append(f"{pct(st['eer'])} [{pct(st['lo'])}–{pct(st['hi'])}] ({st['thr']:.2f}) · "
                             f"{pct(st['fr'])} / {pct(st['fa'])}{' ✓' if B.usable(st) else ''}")
            print(f"| {L:g} s | " + " | ".join(cells) + " |")
        rs = pick(arm, "all")
        print("| assistant alone accepted | " + " / ".join(
            pct(np.mean([r["echo_own"][li] >= B.THRESHOLD for r in rs])) for li in range(len(B.LENGTHS)))
              + f" ({' / '.join(f'{L:g} s' for L in B.LENGTHS)}) |" + " |" * (len(conds) - 1) + "\n")
    print("## P5. Near-end sweep: the owner's voice turned down during the reply\n")
    print("Owner onset through x7: median / p90 ms · never % ‖ CAM++ on the raw audio, FR / FA at 0.29 % (EER) at 2 s "
          "· 3 s.\n")
    for arm in ARMS:
        print(f"### {arm_name[arm]}\n")
        print("| owner down | " + " | ".join(conds) + " |\n|---|" + "---|" * len(conds))
        for db in NEAR_END_DB:
            cells = []
            for c in conds:
                rs = pick(arm, c, db)
                a = latency_cell(rs, "x7_own")
                c2, c3 = B.cell_stats(rs, 3), B.cell_stats(rs, 4)
                cells.append(f"{ms(a['med'])} / {ms(a['p90'])} · {pct(a['never'])} ‖ "
                             f"{pct(c2['fr'])} / {pct(c2['fa'])} ({pct(c2['eer'])}) · "
                             f"{pct(c3['fr'])} / {pct(c3['fa'])} ({pct(c3['eer'])})")
            print(f"| {db:.0f} dB | " + " | ".join(cells) + " |")
        print()
    print("## P6. The onset rule before SoftAgc against after it (SoftAgc's up to +20 dB, the tables above), owner at "
          "0 dB\n")
    print("Without SoftAgc the rule sees the corpora's own levels: the owner's speech at median "
          f"{np.median([r['owner_dbfs'] for r in rows if 'owner_dbfs' in r]):.1f} dBFS (high-passed, over their 3.5 s).\n")
    for arm in ARMS:
        print(f"### {arm_name[arm]}\n")
        print("| measure | path | " + " | ".join(conds) + " |\n|---|---|" + "---|" * len(conds))
        for pre, label in (("", "after SoftAgc"), ("pre_", "before SoftAgc")):
            for k, name in (("x7", "x7"), ("raw", "raw")):
                print(f"| owner: median / p90 ms · never % · something else first % | {name}, {label} | " + " | ".join(
                    (lambda a: f"{ms(a['med'])} / {ms(a['p90'])} · {pct(a['never'])} · {pct(a['early'])}")(
                        latency_cell(pick(arm, c), f"{pre}{k}_own")) for c in conds) + " |")
        for pre, label in (("", "after SoftAgc"), ("pre_", "before SoftAgc")):
            for k in ("x7", "raw"):
                if arm == "media":
                    vals = [f"{per_minute(pick(arm, c), f'{pre}{k}_alone'):.2f}" for c in conds]
                else:
                    vals = [f"{sum(in_window(r[f'{pre}{k}_alone'], s1[1], B.STREAM) for r in pick(arm, c)) / rest_min(pick(arm, c)):.2f}"
                            f" (s1 {pct(np.mean([in_window(r[f'{pre}{k}_alone'], *s1) > 0 for r in pick(arm, c)]))} %)"
                            for c in conds]
                print(f"| echo alone, per minute{'' if arm == 'media' else ' after s1 (reply starts triggered in s1)'} "
                      f"| {k}, {label} | " + " | ".join(vals) + " |")
        for key, db in zip(("s0", "s6"), STRANGER_DB):
            for pre, label in (("", "after SoftAgc"), ("pre_", "before SoftAgc")):
                for k in ("x7", "raw"):
                    print(f"| stranger {db:+.0f} dB: triggered % (median ms) | {k}, {label} | " + " | ".join(
                        (lambda a: f"{pct(a['trig'])} ({ms(a['med'])})")(latency_cell(pick(arm, c), f"{pre}{k}_{key}"))
                        for c in conds) + " |")
        print()
    print("Raw-audio onset (no x7) in the sweep: median / p90 ms · never %\n")
    print("| arm | owner down | " + " | ".join(conds) + " |\n|---|---|" + "---|" * len(conds))
    for arm in ARMS:
        for db in NEAR_END_DB:
            print(f"| {arm} | {db:.0f} dB | " + " | ".join(
                (lambda a: f"{ms(a['med'])} / {ms(a['p90'])} · {pct(a['never'])}")(latency_cell(pick(arm, c, db), "raw_own"))
                for c in conds) + " |")


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    sub = ap.add_subparsers(dest="cmd", required=True)
    for c in ("backchannels", "run", "report", "run2", "report2"):
        p = sub.add_parser(c)
        p.add_argument("--out", type=Path, required=True)
    sub.choices["backchannels"].add_argument("--work", type=Path, required=True)
    sub.choices["backchannels"].add_argument("--noise-root", type=Path, required=True)
    sub.choices["run"].add_argument("--silero", type=Path, required=True)
    sub.choices["run"].add_argument("--x7", type=Path, required=True)
    sub.choices["run"].add_argument("--workers", type=int, default=6)
    sub.choices["run"].add_argument("--limit", type=int, default=0)
    for k, v in (("--silero", Path), ("--x7", Path), ("--campplus", Path)):
        sub.choices["run2"].add_argument(k, type=v, required=True)
    sub.choices["run2"].add_argument("--workers", type=int, default=6)
    sub.choices["run2"].add_argument("--limit", type=int, default=0)
    sub.choices["report2"].add_argument("--boot", type=int, default=200)
    args = ap.parse_args()
    {"backchannels": backchannels, "run": run, "report": report, "run2": run2, "report2": report2}[args.cmd](args)


if __name__ == "__main__":
    main()
