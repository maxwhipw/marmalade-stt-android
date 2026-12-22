"""Audio cleanup before the VAD and the model: DeepFilterNet3, GTCRN and VoxLock (#165, #166); VoxLock's
distilled students and Alkove Focus (#186); Inworld's voice isolator (#196, made by `asrbench.inworld`).

    python -m asrbench.cleanup corpus --work $WORK --out $C --noise-root $NOISE [--krisp $KRISP]
    python -m asrbench.cleanup prep   --work $WORK --out $C --cands none,softagc,df3-al6,... [--cells REGEX]
    python -m asrbench.cleanup decode --work $WORK --out $C --engine parakeet-ultra --cands ... [--cells REGEX]
    python -m asrbench.cleanup turn   --work $WORK --out $C --cands ... [--cells REGEX]
    python -m asrbench.cleanup score  --work $WORK --out $C [--engines ...] > report.md

Does cleaning the audio help the app transcribe? The cleanup sits where the app would put it: after
the 100 Hz high-pass and SoftAgc, before Silero, Smart Turn and the model, so it changes where
utterances start and end as well as what the model hears. Everything else is the app's offline loop
(`session.offline_session`) and its end-of-dictation gate (`turn.turn_session`).

**The stream.** Each clip becomes a mic stream: 0.5 s before the speech, the clip, 5 s after it (the
turn runs need the tail; WER runs stop after 1 s, as `run.py`). The harness's -70 dBFS floor fills
the lead and tail. Noise, a room or a second talker are added over the WHOLE stream, lead and tail
included, as a room would: a cleanup step gets the noise before the first word, and the gate sees
noise, not a clean floor, after the last. SNR is the clip's RMS over the noise's RMS (as the voice lab's
audio-prep study).

**Candidates** (`CANDIDATES`), each on the high-passed stream:
- `none`: the clip at its recorded level, no gain (a phone with neither AGC);
- `softagc`: the app on a Pixel today (no platform AGC, so SoftAgc runs);
- `df3`, `df3-al6`, `df3-al12`, `df3-al18` (#187): SoftAgc, then DeepFilterNet3 (the `deep-filter` 0.5.6 binary:
  tract, streaming, its 40 ms delay compensated), uncapped or its attenuation capped at 6 / 12 / 18 dB;
- `gtcrn`: SoftAgc, then GTCRN through sherpa-onnx's OnlineSpeechDenoiser (bench only);
- `vl-live`: SoftAgc, then VoxLock's live mode (`voxlock.LiveStream`, int8): audio passes through
  until 3 s of speech have been heard, then it isolates that voice;
- `vl-sample`: SoftAgc, then VoxLock locked from the first hop to a 3 s sample of the same speaker
  from another clip, clean (a voice sample held in memory for the session: nothing stored);
- `vl-live+df3-al6`: VoxLock live, then DF3 at 6 dB;
- `x7-live`, `x7q-live`, `x5-live` (#186): VoxLock's live mode with a distilled student (`STUDENTS`:
  voxlock-distill's x7-longcall int8 / q8-mlp at a 256-sample hop, x5 int8 at 128); `x7-sample` as `vl-sample`
  with x7-longcall int8;
- `alk-none`, `alk-learn`, `alk-print` (#186): Alkove Focus (`alkove_focus`) with no print (the closest
  voice), learning a print live from the user (the web SDK's `learn`), or a print from up to 8 s of the
  vl-sample partner clip; all held in memory for the stream;
- `x7-srm`, `x7-snz`, `x7-sother` (#187): `x7-sample` with a setup-like sample (`enrol_sample`): through a room,
  with road noise 20 dB under it, or another reader's (someone else's print); `x7-sample-fb`, `x7-sother-fb`: the
  sample-mode output until x7-live locks, x7-live's after it (a guard that falls back to live lock-on);
  `x7-lsample`, `x7-lsother`: x7-live's pass-through, then locked at the same moment to that stored print
  instead of the live sample (a guard that decides at lock time; `voxlock.LiveStream(print_sample=)`);
- `inw-off`, `inw-rt` (#196): Inworld Voice Isolator v1, offline and realtime, on the `softagc` stream. PyTorch,
  so `asrbench.inworld prep` makes them in its own venv; here they are only read (`inw-off+df3-al6` etc.);
- `agc-*` (`AGC_VARIANTS`, #170): SoftAgc variants in place of today's (`session.SoftAgc`'s keyword
  arguments), for a gain that doesn't lift a quieter background talker; `agc-b6+df3-al6` etc. chain DF3
  after one. A `<candidate>+<candidate>` chain runs the second on the first's output (a gain step
  only first). Since #176 `softagc` is #170's `agc-r03m20`; `agc-r3m30` is the gain before it.

**Cells** (`corpus`): the base set (100 LibriSpeech test-clean + 60 AMI IHM test + 40 synthetic
dictation, seed 165) clean, at -45 dBFS (`quiet`), with road/car, TV/babble, kitchen and fan noise,
a second talker (LibriSpeech test-other, transcripts kept for the leak count), a reverberant room,
a room with road noise and (#187) `talker-near`: the second talker through a room, 6 dB under the user; FLEURS-en as recorded (`fleurs`, real quiet speech); FLEURS de/es/fr/it
clean and with road noise at 5 dB; SVQ's phone recordings with and without a podcast/TV playing
(real); the Krisp Voice Isolation Benchmark (real, local only, never committed); noise without
speech for phantoms (`phantom-*` at -40 dBFS, plus the harness's `noise` and `noise-short`); and
(`--ami`, #170) `meet-10` / `meet-20`, an office proxy from AMI's test meetings: one participant's own
headset segments over up to 30 s, the others' segments at their real times through a room, 10 or 20 dB
under them (`meeting_rows`).

Noise sources (licence-filtered, test splits, per-file credits in their `attributions/`): FSD50K eval
clips (CC0 / CC-BY) labelled traffic/roadway noise, car, idling, car passing by or road vehicle,
without speech or music (road); labelled dishes, cutlery, frying, tap, sink, microwave, boiling
(kitchen); mechanical fan (fan); TV-room streams of People's Speech (CC-BY) over a bed with a second
talker (tv); BUT ReverbDB / ADREAM / OK5 test RIRs (CC-BY 4.0) for the rooms. `--noise-root` is the
directory that holds `backgrounds_test/`, `eval/tv_room/`, `rirs/` and `raw/fsd50k/`.

Outputs under `$C` (`--out`): `corpus/manifest.jsonl`; `prep/<cand>/<id>.npy` (the stream after
cleanup, float32) and `prep/_pre/<id>.npy` (after the high-pass only: NearSilence judges the level
before any gain); `prep/<cand>/stats.jsonl` (VoxLock's lock time and whose voice its sample held);
`results/<engine>/<cand>/<cell>.jsonl` (run.py's fields plus `final_spans`); `turn/<cand>/<cell>.jsonl`.
"""

import argparse
import csv
import io
import json
import os
import random
import re
import subprocess
import sys
import tempfile
import time
import zipfile
from pathlib import Path

import numpy as np

SR = 16_000
HOP = 1_600
LEAD = 0.5
TAIL_TURN = 5.0  # turn runs: enough for the gate's ceiling to end every turn
TAIL_WER = 1.0  # WER runs stop here, as run.py's --tail-silence
SEED = 165
QUIET_DBFS = -45.0
PHANTOM_DBFS = -40.0
PHANTOM_SECONDS = 6.0
CANDIDATES = ["none", "softagc", "df3", "df3-al4", "df3-al5", "df3-al6", "df3-al7", "df3-al8", "df3-al12", "df3-al18",
              "gtcrn", "vl-live", "vl-sample", "vl-live+df3-al6",
              "x7-live", "x7q-live", "x5-live", "x7-sample", "alk-none", "alk-learn", "alk-print",
              "x7-srm", "x7-snz", "x7-sother", "x7-sample-fb", "x7-sother-fb", "x7-lsample", "x7-lsother",
              "inw-off", "inw-rt"]
EXTERNAL = {"inw-off", "inw-rt"}  # #196: made by `asrbench.inworld prep` (torch venv), read here from prep/
# #186: VoxLock-family candidates -> (model folder under --students, or "" for --voxlock; precision)
STUDENTS = {"vl-live": ("", "int8"), "vl-sample": ("", "int8"), "x7-live": ("x7-longcall-fd64x4-h256", "int8"),
            "x7q-live": ("x7-longcall-fd64x4-h256", "q8-mlp"), "x5-live": ("x5-fd64x4-h128", "int8"),
            "x7-sample": ("x7-longcall-fd64x4-h256", "int8"),
            # #187: setup-like voice samples (`enrol_sample`) and another speaker's sample
            "x7-srm": ("x7-longcall-fd64x4-h256", "int8"), "x7-snz": ("x7-longcall-fd64x4-h256", "int8"),
            "x7-sother": ("x7-longcall-fd64x4-h256", "int8"),
            "x7-lsample": ("x7-longcall-fd64x4-h256", "int8"), "x7-lsother": ("x7-longcall-fd64x4-h256", "int8")}
LOCK_PRINT = {"x7-lsample": "x7-sample", "x7-lsother": "x7-sother"}  # #187: live's pass-through, then lock to a print
# #187: a sample-mode output until x7-live's lock, x7-live's after it (a guard that falls back to live lock-on)
FALLBACK = {"x7-sample-fb": "x7-sample", "x7-sother-fb": "x7-sother"}
ENROL_SNR = 20.0  # x7-snz: road noise under the setup recording
ALKOVE = {"alk-none": "none", "alk-learn": "learn", "alk-print": "print"}
ALK_PRINT_SECONDS = 8.0
DF3_LIMITS = {"df3": None, "df3-al4": 4, "df3-al5": 5, "df3-al6": 6, "df3-al7": 7, "df3-al8": 8, "df3-al12": 12,
              "df3-al18": 18}  # #187 added 4, 5, 7, 8 and 18
# #170: session.SoftAgc keyword arguments. r: release dB/s; m: max gain dB; t: target dBFS; b: at most
# D dB of extra gain in pauses over the gain the loudest recent speech got (that memory falls 0.5 dB/s).
# The second round (m15 on) followed the first's results. #176 shipped agc-r03m20 as SoftAgc's
# defaults, so `softagc` is now that and agc-r3m30 is the gain #170 compared against.
AGC_VARIANTS = {
    "agc-r1": {"release": 1.0},
    "agc-r03": {"release": 0.3},
    "agc-m20": {"max_gain": 20.0},
    "agc-b12": {"below_speech": 12.0},
    "agc-b6": {"below_speech": 6.0},
    "agc-b0": {"below_speech": 0.0},
    "agc-m15": {"max_gain": 15.0},
    "agc-m12": {"max_gain": 12.0},
    "agc-t26": {"target": -26.0},
    "agc-r03m20": {"release": 0.3, "max_gain": 20.0},
    "agc-b0m20": {"below_speech": 0.0, "max_gain": 20.0},
    "agc-r1m15": {"release": 1.0, "max_gain": 15.0},
    "agc-r3m30": {"release": 3.0, "max_gain": 30.0},  # SoftAgc before #176 (#170's `softagc`)
}
# FSD50K labels per noise kind; clips with any EXCLUDE label are left out (no words or music in the bed).
ROAD = ("Traffic_noise_and_roadway_noise", "Car", "Car_passing_by", "Idling", "Motor_vehicle_(road)")
KITCHEN = ("Dishes", "Cutlery", "Frying", "Water_tap", "Sink", "Microwave", "Boiling")  # substrings, as the audio-prep study
FAN = ("Mechanical_fan",)
EXCLUDE = ("Speech", "Human_voice", "Music", "Singing", "Musical_instrument", "Conversation", "Chatter")
TURN_MODES = ["pause-1.2", "smart-p1.2-t0.7-c2.5", "smart-p0.5-t0.7-c1.5"]  # Pause (default), Normal, Quick
TURN_NAMES = {"pause-1.2": "Pause 1.2 s", "smart-p1.2-t0.7-c2.5": "Smart Normal", "smart-p0.5-t0.7-c1.5": "Smart Quick"}
MEET_SECONDS = 30.0  # #170's AMI meeting windows
MEET_SNRS = (10, 20)
MEET_PER_SPEAKER = 2
LATE_S = 1.0  # a turn end this much later than the same clip's clean softagc end counts as late


# ─── signals ─────────────────────────────────────────────────────────────────

def rms(x: np.ndarray) -> float:
    return float(np.sqrt(np.mean(np.square(x, dtype=np.float64)) + 1e-20))


def stream_len(clip: int, tail: float = TAIL_TURN) -> int:
    """session.mic_hops' length for a clip: lead + clip + tail, the tail padded to whole hops."""
    lead, t = int(LEAD * SR), int(tail * SR)
    return lead + clip + t + (-(lead + clip + t)) % HOP


def wer_len(clip: int) -> int:
    return stream_len(clip, TAIL_WER)


def floor(clip: int, n: int) -> np.ndarray:
    """The harness's mic floor around the clip: session.mic_floor in the lead (seed 15) and the tail (seed 14)."""
    from .session import mic_floor

    lead = int(LEAD * SR)
    return np.concatenate([mic_floor(lead, seed=15), np.zeros(clip, np.float32), mic_floor(n - lead - clip)])


def excerpt(x: np.ndarray, start: int, n: int) -> np.ndarray:
    if len(x) < n + start:
        x = np.tile(x, (n + start) // max(len(x), 1) + 1)
    return x[start:start + n].astype(np.float32)


def reverb(x: np.ndarray, rir: np.ndarray) -> np.ndarray:
    """The audio-prep study's room: the RIR from its direct path (no added delay), the level kept."""
    from scipy.signal import fftconvolve

    k = int(np.argmax(np.abs(rir)))
    y = fftconvolve(x, rir[max(0, k - SR // 1000):])[:len(x)]
    return (y * (rms(x) / rms(y))).astype(np.float32)


def hop_apply(x: np.ndarray, proc) -> np.ndarray:
    return np.concatenate([proc.process(x[i:i + HOP]) for i in range(0, len(x), HOP)])


# ─── corpus ──────────────────────────────────────────────────────────────────

def speaker(set_name: str, uid: str) -> str | None:
    """Who speaks a clip, for vl-sample's partner clip: LibriSpeech's reader, AMI's participant,
    the dictation set's Kitten voice (VOICES rotate by line)."""
    if set_name.startswith("ls-"):
        return uid.split("-")[0]
    if set_name.startswith("ami-"):
        return uid.split("_")[3]
    if set_name == "dictation":
        return f"kitten{(int(uid[1:]) - 1) % 4}"
    return None


def noise_pools(root: Path) -> dict[str, list[str]]:
    gt = zipfile.ZipFile(root / "raw" / "fsd50k" / "FSD50K.ground_truth.zip")
    labels = {r["fname"]: r["labels"].split(",") for r in csv.DictReader(
        io.TextIOWrapper(gt.open("FSD50K.ground_truth/eval.csv")))}
    present = {p.stem[len("fsd50k_"):]: p for p in (root / "backgrounds_test" / "noise").glob("fsd50k_*.wav")}

    def fsd(keys, substring=False):
        def hit(f):
            labs = labels.get(f, [])
            return any((k in lab) if substring else (k == lab) for k in keys for lab in labs)
        return sorted(str(p) for f, p in present.items() if hit(f) and not any(k in labels.get(f, []) for k in EXCLUDE))

    return {"road": fsd(ROAD), "kitchen": fsd(KITCHEN, substring=True), "fan": fsd(FAN),
            "tv": sorted(str(p) for p in (root / "eval" / "tv_room").glob("*.wav"))}


def rir_pool(root: Path) -> list[str]:
    return sorted(str(p) for d in ("but", "apartment", "ok5") for p in (root / "rirs" / d / "test").glob("*.wav"))


class Lengths:
    """Clip lengths at 16 kHz, cached (the corpus picks noise offsets that need them)."""

    def __init__(self):
        self.cache: dict[str, int] = {}

    def __call__(self, path: str) -> int:
        if path not in self.cache:
            from .run import load_audio
            self.cache[path] = len(load_audio(path))
        return self.cache[path]


def corpus(args) -> None:
    from .run import read_jsonl

    work, out = args.work, args.out
    rng = random.Random(SEED)
    data = work / "data"

    def rows_of(set_name: str) -> list[dict]:
        rs = read_jsonl(data / set_name / "manifest.jsonl")
        for r in rs:
            r["src"] = str((data / r["audio"]).resolve()) if not os.path.isabs(r["audio"]) else r["audio"]
            r["set"] = set_name
        return rs

    sets = {s: rows_of(s) for s in ("ls-clean", "ami-ihm", "dictation", "ls-other", "fleurs-en")}
    ls = list(sets["ls-clean"])
    ami = [r for r in sets["ami-ihm"] if len(r["text"].split()) >= 3]
    rng.shuffle(ls)
    rng.shuffle(ami)
    scale = getattr(args, "scale", 1)  # #203's reruns: this many times the clips, the first ones unchanged
    base = ls[:100 * scale] + ami[:60 * scale] + sets["dictation"]
    length = Lengths()
    pools = noise_pools(args.noise_root)
    rirs = rir_pool(args.noise_root)
    for k, v in pools.items():
        print(f"noise pool {k}: {len(v)} files", file=sys.stderr)
        assert v, k
    noise_len = Lengths()
    out_rows: list[dict] = []

    # vl-sample's partner: another clip of the same speaker, from the whole set (not only the base).
    by_speaker: dict[str, list[dict]] = {}
    for s in ("ls-clean", "ami-ihm", "dictation"):
        for r in sets[s]:
            sp = speaker(s, r["id"])
            if sp:
                by_speaker.setdefault(sp, []).append(r)

    def partner(r: dict, prng: random.Random) -> str | None:
        others = [o for o in by_speaker.get(speaker(r["set"], r["id"]) or "", [])
                  if o["id"] != r["id"] and length(o["src"]) >= 3 * SR]
        return prng.choice(others)["src"] if others else None

    def noise_spec(kind: str, n: int, prng: random.Random) -> dict:
        f = prng.choice(pools[kind])
        return {"file": f, "start": prng.randrange(0, max(1, noise_len(f) - n))}

    # The second talker: LibriSpeech test-other utterances of one reader, back to back with short
    # gaps, from just after mic open to past the end of the stream.
    other_by_speaker: dict[str, list[dict]] = {}
    for r in sets["ls-other"]:
        other_by_speaker.setdefault(r["id"].split("-")[0], []).append(r)

    def talker_spec(n: int, prng: random.Random) -> list[dict]:
        sp = prng.choice(sorted(other_by_speaker))
        utts = list(other_by_speaker[sp])
        prng.shuffle(utts)
        at, spec, k = int(prng.uniform(0.0, 0.3) * SR), [], 0
        while at < n:
            u = utts[k % len(utts)]
            spec.append({"file": u["src"], "at": at, "text": u["text"]})
            at += length(u["src"]) + int(prng.uniform(0.3, 0.8) * SR)
            k += 1
        return spec

    def add(cell: str, r: dict, cond: dict, lang: str = "en", partner_src: str | None = None) -> None:
        out_rows.append({"id": f"{cell}/{r['set']}-{r['id']}", "cell": cell, "set": r["set"], "lang": lang,
                         "src": r["src"], "text": r["text"], "clip": length(r["src"]), "cond": cond,
                         **({"partner": partner_src} if partner_src else {})})

    for r in base:
        prng = random.Random(f"{SEED}-{r['set']}-{r['id']}")
        n = stream_len(length(r["src"]))
        p = partner(r, prng)
        add("clean", r, {"kind": "clean"}, partner_src=p)
        add("quiet", r, {"kind": "level", "dbfs": QUIET_DBFS}, partner_src=p)
        for kind, snrs in (("road", (20, 10, 5, 0)), ("tv", (20, 10, 5, 0)), ("kitchen", (10, 0)), ("fan", (10, 0))):
            for snr in snrs:
                add(f"{kind}-{snr}", r, {"kind": "noise", "snr": snr, **noise_spec(kind, n, prng)}, partner_src=p)
        for snr in (10, 5, 0):
            add(f"talker-{snr}", r, {"kind": "talker", "snr": snr, "talk": talker_spec(n, prng)}, partner_src=p)
        rir = prng.choice(rirs)
        add("room", r, {"kind": "room", "rir": rir}, partner_src=p)
        add("room-road10", r, {"kind": "noise", "snr": 10, "rir": rir, **noise_spec("road", n, prng)}, partner_src=p)
        # #187: the user near the phone (dry), the other talker across the room, 6 dB under. Drawn last, so
        # the row's earlier cells keep their seeded draws.
        add("talker-near", r, {"kind": "talker", "snr": 6, "talk": talker_spec(n, prng), "bg_rir": prng.choice(rirs)},
            partner_src=p)

    for r in sets["fleurs-en"][:100]:
        add("fleurs", r, {"kind": "clean"})
    for lang in ("de", "es", "fr", "it"):
        for r in rows_of(f"fleurs-{lang}")[:50]:
            prng = random.Random(f"{SEED}-{r['set']}-{r['id']}")
            add(f"{lang}-clean", r, {"kind": "clean"}, lang)
            add(f"{lang}-road5", r, {"kind": "noise", "snr": 5, **noise_spec("road", stream_len(length(r["src"])), prng)},
                lang)
    for s, cell in (("svq-bgspeech", "svq-bg"), ("svq-clean", "svq-clean")):
        for r in rows_of(s)[:150 * scale]:
            add(cell, r, {"kind": "clean", "real": True})
    for s in ("noise", "noise-short"):
        for r in rows_of(s):
            add(f"phantom-{s}", r, {"kind": "clean", "real": True})
    silent = {"src": "", "text": ""}
    for kind in ("road", "tv", "kitchen", "fan"):
        for k in range(30):
            prng = random.Random(f"{SEED}-phantom-{kind}-{k}")
            r = {**silent, "set": "silence", "id": f"{kind}{k:02d}"}
            n = stream_len(int(PHANTOM_SECONDS * SR))
            out_rows.append({"id": f"phantom-{kind}/{r['id']}", "cell": f"phantom-{kind}", "set": "silence",
                             "lang": "en", "src": "", "text": "", "clip": int(PHANTOM_SECONDS * SR),
                             "cond": {"kind": "silence", "dbfs": PHANTOM_DBFS, **noise_spec(kind, n, prng)}})
    if args.krisp:
        for scen in ("work", "call_center", "phone_calls"):
            if not (args.krisp / scen).is_dir():  # #170 fetched only work and call_center
                print(f"krisp: no {scen}/, skipped", file=sys.stderr)
                continue
            for line in (args.krisp / scen / "metadata.jsonl").read_text().splitlines():
                m = json.loads(line)
                src = str(args.krisp / scen / m["file_name"])
                out_rows.append({"id": f"krisp/{scen}-{m['id']}", "cell": f"krisp-{scen}", "set": "krisp", "lang": "en",
                                 "src": src, "text": m["full_transcript"], "clip": length(src),
                                 "cond": {"kind": "clean", "real": True},
                                 "segments": [[g["start"], g["end"], g["label"]] for g in m["segments"]]})
    if args.ami:
        out_rows += meeting_rows(args.ami, out, rirs)
    path = out / "corpus" / "manifest.jsonl"
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w") as f:
        for r in out_rows:
            f.write(json.dumps(r, ensure_ascii=False) + "\n")
    cells: dict[str, int] = {}
    for r in out_rows:
        cells[r["cell"]] = cells.get(r["cell"], 0) + 1
    print(f"{len(out_rows)} clips in {len(cells)} cells -> {path}", file=sys.stderr)
    for c, k in cells.items():
        print(f"  {c}: {k}", file=sys.stderr)


def meeting_windows(segs: list[dict], seconds: float = MEET_SECONDS, per_speaker: int = MEET_PER_SPEAKER,
                    min_alone: float = 5.0) -> list[dict]:
    """#170's office proxy from one AMI meeting's segments ({id, spk, begin, end, text}, seconds): per
    participant, up to `per_speaker` non-overlapping windows of at most `seconds` that start at one of
    their segments and end before the first of their segments that would cross the end, with at least
    `min_alone` s of them talking alone and as much of the others talking without them."""
    out = []
    for spk in sorted({g["spk"] for g in segs}):
        mine = sorted((g for g in segs if g["spk"] == spk), key=lambda g: g["begin"])
        t_next, k = -1.0, 0
        for g in mine:
            if k >= per_speaker:
                break
            if g["begin"] < t_next:
                continue
            start = g["begin"]
            end = start + seconds
            for h in mine:
                if h["begin"] < end < h["end"]:
                    end = h["begin"]
            own = [h for h in mine if h["begin"] >= start and h["end"] <= end]
            others = [h for h in segs if h["spk"] != spk and h["end"] > start and h["begin"] < end]
            grid = np.zeros((2, int(round((end - start) * 100))), bool)
            for row, hs in ((0, own), (1, others)):
                for h in hs:
                    grid[row, max(0, int((h["begin"] - start) * 100)):int((min(h["end"], end) - start) * 100)] = True
            if (grid[0] & ~grid[1]).sum() < min_alone * 100 or (grid[1] & ~grid[0]).sum() < min_alone * 100:
                continue
            secondary, i = [], 0
            alone = grid[1] & ~grid[0]
            while i < len(alone):
                if alone[i]:
                    j = i
                    while j < len(alone) and alone[j]:
                        j += 1
                    secondary.append([round(i / 100, 2), round(j / 100, 2), "secondary"])
                    i = j
                i += 1
            out.append({"spk": spk, "start": start, "end": end, "own": own, "others": others,
                        "secondary": secondary})
            t_next, k = end, k + 1
    return out


def meeting_rows(ami: Path, out: Path, rirs: list[str]) -> list[dict]:
    """`meet-<snr>` cells (#170): a participant's own AMI headset segments where they fall in the
    window (the user, near the phone), and every other participant's headset segments through a
    room (`bg_rir`, the colleagues across the office) at `snr` dB under the user. Real turn-taking,
    real voices, nothing synthetic but the room and the level. AMI's IHM test split (the
    edinburghcstr/ami parquet files, CC BY 4.0); the segments used are written to `out/ami-meet/`."""
    import pyarrow.parquet as pq
    from scipy.io import wavfile

    files = sorted(ami.glob("test-*.parquet"))
    by_meeting: dict[str, list[dict]] = {}
    for f in files:
        t = pq.read_table(f, columns=["meeting_id", "audio_id", "text", "begin_time", "end_time", "speaker_id"])
        for m, a, x, b, e, sp in zip(*(t.column(c).to_pylist() for c in t.column_names)):
            by_meeting.setdefault(m, []).append({"id": a, "spk": sp, "begin": round(b, 2), "end": round(e, 2), "text": x})
    windows = [(m, w) for m in sorted(by_meeting) for w in meeting_windows(by_meeting[m])]
    need = {g["id"] for _, w in windows for g in w["own"] + w["others"]}
    seg_dir = out / "ami-meet"
    seg_dir.mkdir(parents=True, exist_ok=True)
    for f in files:
        t = pq.read_table(f, columns=["audio_id", "audio"])
        for a, au in zip(t.column("audio_id").to_pylist(), t.column("audio").to_pylist()):
            dst = seg_dir / f"{a}.wav"
            if a in need and not dst.exists():
                dst.write_bytes(au["bytes"])
    rows = []
    for m, w in windows:
        prng = random.Random(f"{SEED}-meet-{m}-{w['spk']}-{w['start']}")
        rir = prng.choice(rirs)
        clip = int(round((w["end"] - w["start"]) * SR))
        own = [{"file": str(seg_dir / f"{g['id']}.wav"), "at": int(round((g["begin"] - w["start"]) * SR))} for g in w["own"]]
        talk = [{"file": str(seg_dir / f"{g['id']}.wav"), "at": int(round((g["begin"] - w["start"]) * SR)),
                 "text": g["text"]} for g in sorted(w["others"], key=lambda g: g["begin"])]
        text = " ".join(g["text"] for g in w["own"])
        for snr in MEET_SNRS:
            rows.append({"id": f"meet-{snr}/{m}-{w['spk']}-{int(w['start'] * 100)}", "cell": f"meet-{snr}",
                         "set": "ami-meet", "lang": "en", "src": "", "text": text, "clip": clip,
                         "cond": {"kind": "meeting", "snr": snr, "own": own, "talk": talk, "bg_rir": rir},
                         "segments": w["secondary"]})
    print(f"AMI meetings: {len(windows)} windows from {len(by_meeting)} meetings", file=sys.stderr)
    return rows


def place(n: int, parts: list[dict]) -> tuple[np.ndarray, np.ndarray]:
    """Segments at their offsets in n samples (a part starting before 0 or running past n is cut):
    the sum, and where any part is."""
    y, mask = np.zeros(n, np.float32), np.zeros(n, bool)
    for t in parts:
        u = audio(t["file"])
        a = t["at"]
        lo, hi = max(0, a), min(n, a + len(u))
        if hi > lo:
            y[lo:hi] += u[lo - a:hi - a]
            mask[lo:hi] = True
    return y, mask


_audio_cache: dict[str, np.ndarray] = {}


def audio(path: str) -> np.ndarray:
    from .run import load_audio

    if path not in _audio_cache:
        if len(_audio_cache) > 64:
            _audio_cache.clear()
        _audio_cache[path] = load_audio(path)
    return _audio_cache[path]


def build(row: dict) -> dict[str, np.ndarray]:
    """The mic stream of one corpus row, before the high-pass: {"mix", "target", "bg", "noise"}, each
    stream_len(clip) long. "target" is the speaker's part (after the room, at its level), "bg" the
    second talker's, "noise" the noise's; the floor is only in "mix"."""
    c = row["cond"]
    clip = row["clip"]
    n = stream_len(clip)
    lead = int(LEAD * SR)
    if c["kind"] == "meeting":
        x, own_mask = place(clip, c["own"])
    else:
        x = np.zeros(clip, np.float32) if c["kind"] == "silence" else audio(row["src"])[:clip]
    if c["kind"] == "level":
        x = x * np.float32(10 ** (c["dbfs"] / 20) / rms(x))
    if "rir" in c:
        x = reverb(x, audio(c["rir"]))
    target = np.zeros(n, np.float32)
    target[lead:lead + clip] = x
    bg = np.zeros(n, np.float32)
    noise = np.zeros(n, np.float32)
    if c["kind"] in ("noise", "silence"):
        nz = excerpt(audio(c["file"]), c["start"], n)
        level = (rms(x) / 10 ** (c["snr"] / 20)) if c["kind"] == "noise" else 10 ** (c["dbfs"] / 20)
        noise = nz * np.float32(level / rms(nz))
    if c["kind"] == "tv":
        noise = tv_bed(c, n)
        noise *= np.float32(rms(x) / (rms(noise) * 10 ** (c["snr"] / 20)))
    if c["kind"] == "talker":
        for t in c["talk"]:
            u = audio(t["file"])[: n - t["at"]]
            bg[t["at"]:t["at"] + len(u)] += u
        if "bg_rir" in c:  # #187 talker-near: the other talker through a room
            bg = reverb(bg, audio(c["bg_rir"]))
        bg *= np.float32(rms(x) / (rms(bg[lead:lead + clip]) * 10 ** (c["snr"] / 20)))
    if c["kind"] == "meeting":  # levels while each side talks, not over the window's silences
        b, bg_mask = place(clip, c["talk"])
        b = reverb(b, audio(c["bg_rir"]))
        b *= np.float32(rms(x[own_mask]) / (rms(b[bg_mask]) * 10 ** (c["snr"] / 20)))
        bg[lead:lead + clip] = b
    mix = target + bg + noise + floor(clip, n)
    peak = float(np.abs(mix).max())
    if peak > 0.95:  # the audio-prep study's headroom: the mic would have been turned down, all of it alike
        g = np.float32(0.95 / peak)
        mix, target, bg, noise = mix * g, target * g, bg * g, noise * g
    return {"mix": mix, "target": target, "bg": bg, "noise": noise}


def tv_bed(c: dict, n: int) -> np.ndarray:
    """#172's TV in the speaker's language: other speakers' clips back to back (`talk`), a music bed
    `music_db` under them, both through a room (`tv_rir`: the TV is across the room, the speaker at
    the phone). Unscaled; build() sets the SNR over the whole stream."""
    speech = np.zeros(n, np.float32)
    for t in c["talk"]:
        u = audio(t["file"])[: n - t["at"]]
        speech[t["at"]:t["at"] + len(u)] += u
    music = excerpt(audio(c["music"]["file"]), c["music"]["start"], n)
    tv = speech + music * np.float32(rms(speech) * 10 ** (c["music_db"] / 20) / rms(music))
    return reverb(tv, audio(c["tv_rir"]))


def bg_words(row: dict) -> str:
    """The second talker's words heard before a WER run's stop (lead + clip + 1 s)."""
    end = wer_len(row["clip"])
    return " ".join(t["text"] for t in row["cond"].get("talk", []) if t["at"] < end)


# ─── candidates ──────────────────────────────────────────────────────────────

class Tools:
    """What the candidates need, loaded once per worker."""

    def __init__(self, args):
        self.deep_filter = args.deep_filter
        self.voxlock_dir = args.voxlock
        self.students_dir = args.students
        self.alkove_dir = args.alkove
        self.gtcrn_model = args.gtcrn
        # deep-filter's scratch WAVs under --out, not /tmp: a job killed for a game leaves its dir behind (#172)
        self.tmp = args.out / "tmp"
        self.tmp.mkdir(parents=True, exist_ok=True)
        self._vl: dict = {}
        self._gtcrn = None
        self._alk = None
        self.noise_root = args.noise_root
        self.out = args.out
        self._pools = self._rirs = self._speakers = None
        self.live_lock: dict[str, int | None] = {}  # #187: x7-live's lock sample per row, for FALLBACK

    def pools(self) -> tuple[dict[str, list[str]], list[str]]:
        if self._pools is None:
            if self.noise_root is None:
                raise SystemExit("x7-srm / x7-snz need --noise-root")
            self._pools, self._rirs = noise_pools(self.noise_root), rir_pool(self.noise_root)
        return self._pools, self._rirs

    def speakers(self) -> dict[str, str]:
        """#187 x7-sother: LibriSpeech reader -> one partner clip of theirs, from the manifest."""
        if self._speakers is None:
            self._speakers = {}
            for r in load_manifest(self.out):
                sp = speaker(r["set"], r["id"].split("/", 1)[1][len(r["set"]) + 1:]) if r["set"].startswith("ls-") else None
                if sp and r.get("partner"):
                    self._speakers.setdefault(sp, r["partner"])
        return self._speakers

    def vl(self, cand: str = "vl-live"):
        """The VoxLock-family model a candidate runs (`STUDENTS`)."""
        sub, precision = STUDENTS[cand]
        if (sub, precision) not in self._vl:
            from .voxlock import Model
            self._vl[(sub, precision)] = Model(self.students_dir / sub if sub else self.voxlock_dir, precision, threads=1)
        return self._vl[(sub, precision)]

    def alk(self):
        if self._alk is None:
            from .alkove_focus import Models
            self._alk = Models(self.alkove_dir)
        return self._alk

    def gtcrn(self, x: np.ndarray) -> np.ndarray:
        from .backends import native

        if self._gtcrn is None:
            s = native()
            mc = s.OfflineSpeechDenoiserModelConfig()
            mc.gtcrn.model = str(self.gtcrn_model)
            mc.num_threads = 1
            cfg = s.OnlineSpeechDenoiserConfig()
            cfg.model = mc
            self._gtcrn = s.OnlineSpeechDenoiser(cfg)
        d = self._gtcrn
        d.reset()
        y = [np.asarray(d.run(x[i:i + HOP], SR).samples, np.float32) for i in range(0, len(x), HOP)]
        y.append(np.asarray(d.flush().samples, np.float32))
        y = np.concatenate(y)
        return np.pad(y, (0, max(0, len(x) - len(y))))[:len(x)]

    def df3(self, x: np.ndarray, limit: int | None) -> np.ndarray:
        """deep-filter -D (delay compensated) on a float WAV; same length back, 16 kHz."""
        from scipy.io import wavfile

        from .run import load_audio

        with tempfile.TemporaryDirectory(prefix="c165df-", dir=self.tmp) as d:
            src = Path(d) / "in.wav"
            wavfile.write(src, SR, x.astype(np.float32))
            cmd = [str(self.deep_filter), "-D", *(["-a", str(limit)] if limit else []), "-o", str(Path(d) / "o"), str(src)]
            subprocess.run(cmd, check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                           env={**os.environ, "RUST_LOG": "error"})
            y = load_audio(str(Path(d) / "o" / "in.wav"))
        return np.pad(y, (0, max(0, len(x) - len(y))))[:len(x)].astype(np.float32)


def sample_share(frames: list[int], parts: dict[str, np.ndarray]) -> dict:
    """Whose energy the live voice sample held: target / second talker / noise, over its 10 ms frames."""
    from .voxlock import FRAME

    e = {k: sum(float(np.sum(np.square(parts[k][f:f + FRAME], dtype=np.float64))) for f in frames)
         for k in ("target", "bg", "noise")}
    tot = sum(e.values()) or 1.0
    return {k: round(v / tot, 4) for k, v in e.items()}


def partner_sample(row: dict, sec: float = 3.0) -> np.ndarray | None:
    """vl-sample's voice sample: the loudest 3 s of the partner clip, clean, high-passed and through
    SoftAgc as the session would have heard it. `sec` > 3 (alk-print's 8 s): up to that much, at least 3 s."""
    from .session import HighPass, SoftAgc
    from .voxlock import loud_sample

    if not row.get("partner"):
        return None
    x = audio(row["partner"])
    if row["cond"]["kind"] == "level":
        x = x * np.float32(10 ** (row["cond"]["dbfs"] / 20) / rms(x))
    x = hop_apply(hop_apply(x, HighPass()), SoftAgc())
    s = loud_sample(x, sec=sec, within=max(15.0, 2 * sec))
    return s if len(s) >= 3 * SR else None


def _pick(row: dict, salt: str, n: int) -> int:
    """A stable index in range(n) for this row (#187's setup-like samples)."""
    return random.Random(f"{SEED}-{salt}-{row['id']}").randrange(n)


def enrol_sample(cand: str, row: dict, tools: Tools) -> np.ndarray | None:
    """#187: the voice sample a sample-mode candidate locks to, like a setup recording: the partner clip
    clean (`x7-sample`, `partner_sample`), through a room (`x7-srm`, a seeded test RIR), with road noise
    ENROL_SNR dB under it (`x7-snz`), or another reader's partner clip (`x7-sother`: someone else's print).
    x7's enrol graph takes exactly 3 s, so a longer recording only changes which 3 s are picked."""
    from .session import HighPass, SoftAgc
    from .voxlock import loud_sample

    if cand == "x7-sample" or not row.get("partner"):
        return partner_sample(row)
    if cand == "x7-sother":
        own = speaker(row["set"], row["id"].split("/", 1)[1][len(row["set"]) + 1:]) if row["set"].startswith("ls-") else None
        others = sorted(k for k in tools.speakers() if k != own)
        x = audio(tools.speakers()[others[_pick(row, "other", len(others))]])
    else:
        pools, rirs = tools.pools()
        x = audio(row["partner"])
        if cand == "x7-srm":
            x = reverb(x, audio(rirs[_pick(row, "rir", len(rirs))]))
        else:
            road = pools["road"]
            nz = excerpt(audio(road[_pick(row, "noise", len(road))]), 0, len(x))
            x = x + nz * np.float32(rms(x) / (rms(nz) * 10 ** (ENROL_SNR / 20)))
    s = loud_sample(hop_apply(hop_apply(x, HighPass()), SoftAgc()))
    return s if len(s) >= 3 * SR else None


def process(cand: str, row: dict, parts: dict, hp: np.ndarray, gained: np.ndarray, tools: Tools,
            prior: dict[str, np.ndarray]) -> tuple[np.ndarray | None, dict]:
    """One candidate on one stream. `prior` holds outputs of candidates a chain builds on."""
    from . import voxlock

    if cand == "none":
        return hp, {}
    if cand in EXTERNAL:
        raise SystemExit(f"{cand} is made by `python -m asrbench.inworld prep` in its own venv; prep chains on it "
                         "only after that")
    if cand == "softagc":
        return gained, {}
    if cand in AGC_VARIANTS:
        from .session import SoftAgc

        return hop_apply(hp, SoftAgc(**AGC_VARIANTS[cand])), {}
    if cand in DF3_LIMITS:
        return tools.df3(gained, DF3_LIMITS[cand]), {}
    if cand == "gtcrn":
        return tools.gtcrn(gained), {}
    if cand in STUDENTS and cand.endswith("-live"):
        y, s = voxlock.run_live(tools.vl(cand), gained)
        stats = {"locked_s": None if s.locked_at is None else round(s.locked_at / SR, 3)}
        if s.locked_at is not None:
            stats["share"] = sample_share(s.sample_frames, parts)
            stats["frames"] = s.sample_frames  # #187: the live voice sample, for the guard's scores
        tools.live_lock[row["id"]] = s.locked_at
        return y, stats
    if cand in LOCK_PRINT:
        sample = enrol_sample(LOCK_PRINT[cand], row, tools)
        if sample is None:
            return None, {}
        y, s = voxlock.run_live(tools.vl(cand), gained, print_sample=sample)
        return y, {"locked_s": None if s.locked_at is None else round(s.locked_at / SR, 3)}
    if cand in FALLBACK:
        if FALLBACK[cand] not in prior or row["id"] not in tools.live_lock:
            raise SystemExit(f"{cand} needs x7-live and {FALLBACK[cand]} made earlier in the same prep run")
        y = prior[FALLBACK[cand]].copy()
        at = tools.live_lock.get(row["id"])
        if at is not None:
            y[at:] = prior["x7-live"][at:]
        return y, {"switched_s": None if at is None else round(at / SR, 3)}
    if cand in STUDENTS:
        sample = enrol_sample(cand, row, tools) if cand.startswith("x7-s") else partner_sample(row)
        if sample is None:
            return None, {}
        return voxlock.run_sample(tools.vl(cand), gained, sample), {}
    if cand in ALKOVE:
        from . import alkove_focus

        sample = None
        if ALKOVE[cand] == "print":
            sample = partner_sample(row, ALK_PRINT_SECONDS)
            if sample is None:
                return None, {}
        y, st = alkove_focus.run(tools.alk(), gained, ALKOVE[cand], sample)
        stats = {}
        if "print_s" in st:  # learn: when the print was first ready, and whose voice it learned
            stats["locked_s"] = st["print_s"]
            if st["print_s"] is not None:
                stats["share"] = sample_share([f for f in st["frames"] if f < len(gained)], parts)
        return y, stats
    if "+" in cand:
        first, last = cand.rsplit("+", 1)
        y, st = process(last, row, parts, hp, prior[first], tools, prior)
        return y, st
    raise SystemExit(f"unknown candidate {cand!r}")


# ─── prep ────────────────────────────────────────────────────────────────────

_tools: Tools | None = None


def _init(args) -> None:
    global _tools
    os.environ["OMP_NUM_THREADS"] = "1"
    _tools = Tools(args)


def save_npy(dst: Path, y: np.ndarray) -> None:
    """Write then rename: a job stopped mid-write leaves no truncated file that counts as done."""
    dst.parent.mkdir(parents=True, exist_ok=True)
    tmp = dst.with_name(dst.name + ".part")
    with tmp.open("wb") as f:
        np.save(f, y.astype(np.float32))
    tmp.replace(dst)


def cpu_seconds() -> float:
    """This process's CPU time plus its finished children's (the deep-filter runs)."""
    t = os.times()
    return t.user + t.system + t.children_user + t.children_system


def _prep_one(job) -> list[dict]:
    from .session import HighPass, SoftAgc

    row, cands, out = job
    todo = [c for c in cands if not (out / "prep" / c / f"{row['id']}.npy").exists()]
    pre_path = out / "prep" / "_pre" / f"{row['id']}.npy"
    if not todo and pre_path.exists():
        return []
    parts = build(row)
    hp = hop_apply(parts["mix"], HighPass())
    if not pre_path.exists():
        save_npy(pre_path, hp)
    gained = hop_apply(hp, SoftAgc())
    prior: dict[str, np.ndarray] = {}
    for c in cands:  # chains reuse an earlier candidate's output: load it when this run doesn't make it
        if "+" in c:
            first = c.rsplit("+", 1)[0]
            if first not in cands:
                prior[first] = np.load(out / "prep" / first / f"{row['id']}.npy")
    stats = []
    for c in cands:
        dst = out / "prep" / c / f"{row['id']}.npy"
        if dst.exists():
            if any(o.startswith(c + "+") for o in todo):
                prior[c] = np.load(dst)
            continue
        t0 = cpu_seconds()
        y, st = process(c, row, parts, hp, gained, _tools, prior)
        if y is None:
            continue
        prior[c] = y
        save_npy(dst, y)
        stats.append({"cand": c, "id": row["id"], "cpu_s": round(cpu_seconds() - t0, 3),
                      "audio_s": round(len(y) / SR, 3), **st})
    return stats


def known(cand: str) -> bool:
    """A candidate, or a chain of them (`a+b`: b on a's output). A gain step (`none`, `softagc`,
    `agc-*`) works on the high-passed stream, so it can only come first."""
    first, *rest = cand.split("+")
    gains = {"none", "softagc", *AGC_VARIANTS}
    return (first in CANDIDATES or first in AGC_VARIANTS) and all(c in CANDIDATES and c not in gains for c in rest)


def load_manifest(out: Path, cells: str = "") -> list[dict]:
    from .run import read_jsonl

    return [r for r in read_jsonl(out / "corpus" / "manifest.jsonl") if re.search(cells, r["cell"])]


def prep(args) -> None:
    from multiprocessing import Pool

    rows = load_manifest(args.out, args.cells)
    cands = args.cands.split(",")
    for c in cands:
        if not known(c):
            raise SystemExit(f"unknown candidate {c}")
    t0 = time.time()
    done = 0
    files = {c: (args.out / "prep" / c).mkdir(parents=True, exist_ok=True) or
             (args.out / "prep" / c / "stats.jsonl").open("a") for c in cands}
    with Pool(args.workers, initializer=_init, initargs=(args,)) as pool:
        for stats in pool.imap_unordered(_prep_one, [(r, cands, args.out) for r in rows], chunksize=2):
            for s in stats:
                files[s["cand"]].write(json.dumps(s) + "\n")
                files[s["cand"]].flush()
            done += 1
            if done % 200 == 0:
                print(f"prep {done}/{len(rows)} in {time.time() - t0:.0f} s", flush=True)
    print(f"prep {','.join(cands)}: {len(rows)} rows in {time.time() - t0:.0f} s", flush=True)


# ─── decode ──────────────────────────────────────────────────────────────────

def hops_of(y: np.ndarray, pre: np.ndarray, n: int) -> list[tuple[np.ndarray, np.ndarray]]:
    return [(y[i:i + HOP], pre[i:i + HOP]) for i in range(0, n, HOP)]


def decode(args) -> None:
    from . import cohere2
    from . import engines as E
    from .backends import OfflineTranscriber, StreamingRecognizer, silero_vad
    from .run import read_jsonl
    from .session import OFFLINE_PREROLL_SAMPLES, max_decode_samples, offline_session, online_session

    engine = E.BY_ID.get(args.engine) or cohere2.ENGINES[args.engine]
    vad = silero_vad(args.work / "silero_vad.onnx")
    rows = load_manifest(args.out, args.cells)
    loaded: dict[str, OfflineTranscriber | StreamingRecognizer] = {}
    for cand in args.cands.split(","):
        by_cell: dict[str, list[dict]] = {}
        for r in rows:
            by_cell.setdefault(r["cell"], []).append(r)
        for cell, rs in by_cell.items():
            rs = rs[:args.limit] if args.limit else rs
            lang = rs[0]["lang"]
            hint = engine_hint(engine, lang) if args.hint is None else "" if args.hint == "auto" else args.hint
            if hint is None:
                continue
            # #173: a forced hint gets its own results, beside the app's.
            name = engine.id if args.hint is None else f"{engine.id}@hint-{args.hint}"
            dst = args.out / "results" / name / cand / f"{cell}.jsonl"
            dst.parent.mkdir(parents=True, exist_ok=True)
            done = {r["id"] for r in read_jsonl(dst)}
            todo = [r for r in rs if r["id"] not in done and (args.out / "prep" / cand / f"{r['id']}.npy").exists()]
            if not todo:
                continue
            if hint not in loaded:
                loaded.clear()
                cls = StreamingRecognizer if engine.streaming else OfflineTranscriber
                extra = {}
                if engine.family == cohere2.COHERE2:  # #203: as the app runs it, sherpa-onnx in clean mode (#209)
                    cls, extra = cohere2.transcriber, {"native": True, "transcript_mode": "clean"}
                subdir = getattr(engine, "model_subdir", "") or engine.id
                loaded[hint] = cls(engine, args.model_dir or args.work / "models" / subdir, hint,
                                   num_threads=args.threads, **extra)
            rec = loaded[hint]
            max_decode = max_decode_samples(engine.family, hint, OFFLINE_PREROLL_SAMPLES)
            t0 = time.time()
            with dst.open("a") as f:
                for r in todo:
                    y = np.load(args.out / "prep" / cand / f"{r['id']}.npy")
                    pre = np.load(args.out / "prep" / "_pre" / f"{r['id']}.npy")
                    n = len(y) if r["cell"].startswith("krisp") else wer_len(r["clip"])
                    if hasattr(rec, "loops_stopped"):
                        rec.loops_stopped = 0
                    if getattr(rec, "bpe", None) is not None:
                        rec.decodes.clear()
                    if engine.streaming:
                        res = online_session(None, rec, vad, hops=hops_of(y, pre, n))
                    else:
                        res = offline_session(None, rec, vad, max_decode=max_decode, hops=hops_of(y, pre, n))
                    f.write(json.dumps({
                        "id": r["id"], "lang": lang, "ref": r["text"], "hyp": res.text, "finals": res.finals,
                        "final_spans": [[round(a / SR, 3), round(b / SR, 3)] for a, b in res.final_spans],
                        "near_silent": res.near_silent, "rms_db": res.rms_db, "segments": res.segments,
                        "audio_s": round(n / SR, 3), "decode_s": round(res.decode_seconds, 4),
                        **({"hint": hint} if hint != lang else {}),
                        **({"bg": bg_words(r)} if r["cond"].get("talk") else {}),
                        **({"loops_stopped": rec.loops_stopped} if getattr(rec, "loops_stopped", 0) else {}),
                        # Whisper: the language each decode that wrote text was decoded in (#173: Auto's flips).
                        **({"langs": [d[3] for d in rec.decodes if d[2]]} if getattr(rec, "bpe", None) is not None
                           else {}),
                    }, ensure_ascii=False) + "\n")
                    f.flush()
            print(f"decode {engine.id} {cand} {cell}: {len(todo)} in {time.time() - t0:.0f} s", flush=True)


def engine_hint(engine, lang: str) -> str | None:
    """The language hint a decode runs with, as the app would: the language itself where the engine
    takes it, "" (Auto: Whisper detects it) for a language Whisper turbo is offered without a hint
    (#172: Persian, Czech, ...; Indonesian until #173), None where the engine doesn't serve the language."""
    from . import engines as E

    if lang in engine.languages:
        return lang
    if engine.family == E.WHISPER and engine.takes_language_hint and len(engine.languages) > 1:
        return ""
    return None


# ─── turn ────────────────────────────────────────────────────────────────────

def turn(args) -> None:
    """Each mode's turns on the cleaned stream, and a reference from the clean speech: the clip
    with nothing added, high-passed and through SoftAgc, run through Pause 0.2 s (turn.py's
    reference pass), scored with turn_defaults.segment_reference (the end of the last segment is
    the end of speech; a turn ending before the last segment's onset cut the speaker off)."""
    import hashlib

    from .backends import silero_vad
    from .run import read_jsonl
    from .session import HighPass, SoftAgc
    from .turn import MODEL_FILE, MODEL_SHA256, REFERENCE_MODE, SmartTurnModel, mode_config, turn_session
    from .turn_defaults import segment_reference

    model_path = args.work / "models" / "smart-turn-v3.2" / MODEL_FILE
    if hashlib.sha256(model_path.read_bytes()).hexdigest() != MODEL_SHA256:
        raise SystemExit(f"{model_path}: unexpected sha256")
    model = SmartTurnModel(model_path, 1)
    modes = [REFERENCE_MODE, *TURN_MODES]
    vads = {m: silero_vad(args.work / "silero_vad.onnx", mode_config(m).min_silence) for m in modes}
    rows = [r for r in load_manifest(args.out, args.cells) if not r["cond"].get("real")]
    refs: dict[str, dict | None] = {}
    ref_path = args.out / "turn" / "_ref.jsonl"
    ref_path.parent.mkdir(parents=True, exist_ok=True)
    for line in read_jsonl(ref_path):
        refs[line["id"]] = line["ref"]

    with ref_path.open("a") as f:
        for r in rows:
            if r["id"] in refs or r["cond"]["kind"] == "silence":
                continue
            parts = build(r)
            clean = hop_apply(hop_apply(parts["target"] + floor(r["clip"], len(parts["target"])), HighPass()), SoftAgc())
            res = turn_session(None, vads[REFERENCE_MODE], mode_config(REFERENCE_MODE), stream=clean)
            refs[r["id"]] = segment_reference(res.segments, LEAD)
            f.write(json.dumps({"id": r["id"], "ref": refs[r["id"]]}) + "\n")

    for cand in args.cands.split(","):
        by_cell: dict[str, list[dict]] = {}
        for r in rows:
            by_cell.setdefault(r["cell"], []).append(r)
        for cell, rs in by_cell.items():
            dst = args.out / "turn" / cand / f"{cell}.jsonl"
            dst.parent.mkdir(parents=True, exist_ok=True)
            done = {x["id"] for x in read_jsonl(dst)}
            t0 = time.time()
            k = 0
            with dst.open("a") as f:
                for r in rs:
                    src = args.out / "prep" / cand / f"{r['id']}.npy"
                    if r["id"] in done or not src.exists():
                        continue
                    y = np.load(src)
                    probs: dict[tuple[int, int], tuple[float, float]] = {}

                    def detector(stream, start, end):
                        if (start, end) not in probs:
                            t = time.perf_counter()
                            probs[(start, end)] = (model.complete_prob(stream[start:end]), time.perf_counter() - t)
                        return probs[(start, end)]

                    row = {"id": r["id"], "ref": refs.get(r["id"]), "modes": {}}
                    for m in TURN_MODES:
                        res = turn_session(None, vads[m], mode_config(m), detector, stream=y)
                        row["modes"][m] = [{"start": t.start, "end": t.end, "at": round(t.at, 3), "reason": t.reason,
                                            "checks": t.checks} for t in res.turns]
                    f.write(json.dumps(row) + "\n")
                    k += 1
            if k:
                print(f"turn {cand} {cell}: {k} in {time.time() - t0:.0f} s", flush=True)


# ─── score ───────────────────────────────────────────────────────────────────

def alignment(ref: str, hyp: str, lang: str, tok=None):
    """(ref words, hyp words, jiwer alignment chunks) after score.py's normaliser, or after `tok`
    (text, lang -> the tokens as one space-joined string; #172: characters for CER languages)."""
    import jiwer

    from .score import normalise

    tok = tok or normalise
    r, h = tok(ref, lang), tok(hyp, lang)
    if not r.strip():
        return [], h.split(), []
    out = jiwer.process_words(r, h if h.strip() else "")
    return out.references[0], out.hypotheses[0], out.alignments[0]


def utt_stats(row: dict, tok=None) -> dict:
    """Per utterance: errors, reference words, substitutions / deletions / insertions, whether the
    first and the last reference word were deleted, and inserted words that the second talker said.
    `tok`: as alignment's."""
    from .score import normalise

    ref, hyp, al = alignment(row["ref"], row["hyp"], row["lang"], tok)
    s = d = i = 0
    first_del = last_del = False
    inserted: list[str] = []
    for c in al:
        if c.type == "substitute":
            s += c.ref_end_idx - c.ref_start_idx
        elif c.type == "delete":
            d += c.ref_end_idx - c.ref_start_idx
            first_del |= c.ref_start_idx == 0
            last_del |= c.ref_end_idx == len(ref)
        elif c.type == "insert":
            i += c.hyp_end_idx - c.hyp_start_idx
            inserted += hyp[c.hyp_start_idx:c.hyp_end_idx]
    if not ref:
        i = len(hyp)
    leaked = 0
    if row.get("bg"):
        bag = set(normalise(row["bg"], row["lang"]).split()) - set(ref)
        leaked = sum(w in bag for w in inserted)
    return {"err": s + d + i, "n": len(ref), "sub": s, "del": d, "ins": i, "first_del": first_del,
            "last_del": last_del, "leaked": leaked, "words": len(hyp)}


def paired(base: list[dict], var: list[dict], boot: int = 2000) -> dict | None:
    """Corpus WER of both, and var - base with a 95 % paired bootstrap interval (seed 14, as paired.py)."""
    a = {r["id"]: r for r in base}
    b = {r["id"]: r for r in var}
    ids = [i for i in a if i in b]
    if not ids:
        return None
    sa = [utt_stats(a[i]) for i in ids]
    sb = [utt_stats(b[i]) for i in ids]
    ea, eb = np.array([x["err"] for x in sa], float), np.array([x["err"] for x in sb], float)
    n = np.array([x["n"] for x in sa], float)
    if n.sum() == 0:
        return None
    rng = np.random.default_rng(14)
    idx = rng.integers(0, len(ids), (boot, len(ids)))
    diffs = (eb[idx].sum(1) - ea[idx].sum(1)) / np.maximum(n[idx].sum(1), 1) * 100
    lo, hi = np.percentile(diffs, [2.5, 97.5])
    return {"n": len(ids), "base": 100 * ea.sum() / n.sum(), "var": 100 * eb.sum() / n.sum(),
            "diff": 100 * (eb.sum() - ea.sum()) / n.sum(), "lo": float(lo), "hi": float(hi), "a": sa, "b": sb}


def mark(c: dict) -> str:
    sig = "▲" if c["lo"] > 0 else "▼" if c["hi"] < 0 else ""
    return f"{c['diff']:+.2f}{(' ' + sig) if sig else ''}"


def score(args) -> None:
    from .run import read_jsonl

    out = args.out
    engines = args.engines.split(",")
    cands = args.cands.split(",")
    base_cand = args.base
    rows = load_manifest(out)
    cells = list(dict.fromkeys(r["cell"] for r in rows))
    speech_cells = [c for c in cells if not c.startswith("phantom-")]
    print(f"# Audio cleanup bench (#165, #166)\n\nΔ WER points vs `{base_cand}`, ▲/▼ = the 95 % paired bootstrap "
          f"interval excludes 0 (▲ worse). The `{base_cand}` row is its WER (%).\n")

    def res(engine, cand, cell):
        return read_jsonl(out / "results" / engine / cand / f"{cell}.jsonl")

    for engine in engines:
        present = [c for c in cands if (out / "results" / engine / c).exists()]
        if base_cand not in present:
            continue
        ecells = [c for c in speech_cells if (out / "results" / engine / base_cand / f"{c}.jsonl").exists()]
        print(f"## {engine}\n")
        print("| candidate | " + " | ".join(ecells) + " |")
        print("|---|" + "---|" * len(ecells))
        base_rows = {c: res(engine, base_cand, c) for c in ecells}
        line = [f"{100 * sum(utt_stats(r)['err'] for r in base_rows[c]) / max(1, sum(utt_stats(r)['n'] for r in base_rows[c])):.2f}"
                for c in ecells]
        print(f"| {base_cand} (WER %) | " + " | ".join(line) + " |")
        detail: dict[str, dict[str, dict]] = {}
        for cand in present:
            if cand == base_cand:
                continue
            cs = []
            for c in ecells:
                p = paired(base_rows[c], res(engine, cand, c))
                detail.setdefault(cand, {})[c] = p
                cs.append(mark(p) if p else "–")
            print(f"| {cand} | " + " | ".join(cs) + " |")
        print()
        # Deletions: all, and the first / last reference word of an utterance.
        print(f"### {engine}: deletions (% of reference words) and clipped ends (% of utterances whose last / first "
              "reference word was deleted)\n")
        print("| candidate | " + " | ".join(ecells) + " |")
        print("|---|" + "---|" * len(ecells))
        for cand in present:
            cs = []
            for c in ecells:
                st = [utt_stats(r) for r in res(engine, cand, c)]
                if not st:
                    cs.append("–")
                    continue
                n = max(1, sum(x["n"] for x in st))
                cs.append(f"{100 * sum(x['del'] for x in st) / n:.1f} / {100 * sum(x['last_del'] for x in st) / len(st):.0f} / "
                          f"{100 * sum(x['first_del'] for x in st) / len(st):.0f}")
            print(f"| {cand} | " + " | ".join(cs) + " |")
        print("\nEach cell: deletions % / last word deleted % / first word deleted %.\n")
        talk = [c for c in ecells if c.startswith(("talker-", "krisp-", "meet-"))]
        if talk:
            print(f"### {engine}: background words leaked\n")
            print("| candidate | " + " | ".join(talk) + " |")
            print("|---|" + "---|" * len(talk))
            for cand in present:
                cs = []
                for c in talk:
                    rs = res(engine, cand, c)
                    if c.startswith(("krisp-", "meet-")):
                        cs.append(krisp_leak(rs, rows) if rs else "–")
                    else:
                        cs.append(f"{sum(utt_stats(r)['leaked'] for r in rs) / max(1, len(rs)):.2f}" if rs else "–")
                print(f"| {cand} | " + " | ".join(cs) + " |")
            print("\ntalker cells: inserted words the second talker said, per utterance. Krisp and meet: words of "
                  "Finals whose segment lies in a secondary-only stretch, per minute of that audio.\n")
        ph = [c for c in cells if c.startswith("phantom-") and (out / "results" / engine / base_cand / f"{c}.jsonl").exists()]
        if ph:
            print(f"### {engine}: phantoms on audio without speech (% of clips with any text; words in total)\n")
            print("| candidate | " + " | ".join(ph) + " |")
            print("|---|" + "---|" * len(ph))
            for cand in present:
                cs = []
                for c in ph:
                    rs = res(engine, cand, c)
                    cs.append(f"{100 * sum(bool(r['hyp'].strip()) for r in rs) / max(1, len(rs)):.0f} % / "
                              f"{sum(len(r['hyp'].split()) for r in rs)}" if rs else "–")
                print(f"| {cand} | " + " | ".join(cs) + " |")
            print()
    turn_tables(out, cands, base_cand, rows)
    lock_table(out, rows)
    cost_table(out, cands)


def krisp_leak(rs: list[dict], rows: list[dict]) -> str:
    segs = {r["id"]: r.get("segments", []) for r in rows if r["cell"].startswith(("krisp-", "meet-"))}
    words, minutes = 0, 0.0
    for r in rs:
        sec = [(a + 0.25, b - 0.25) for a, b, lab in segs.get(r["id"], []) if lab == "secondary" and b - a > 0.5]
        minutes += sum(b - a for a, b in sec) / 60
        for (s0, s1), text in zip(r.get("final_spans", []), r.get("finals", [])):
            mid = (s0 + s1) / 2 - LEAD
            if any(a <= mid <= b for a, b in sec):
                words += len(text.split())
    return f"{words / max(minutes, 1e-6):.1f}"


def turn_score(ref: dict, turns: list[dict]) -> dict:
    """Early: a turn ended before the last segment's onset (turn.score_clip's cut-off). Missed: no turn
    ended after the speech by the end of the 5 s tail (the gate never closed; only `flush` ended it).
    Latency: from the end of speech to the turn end after it."""
    from .turn import score_clip

    s = score_clip(ref, [{"checks": [], **t} for t in turns])
    missed = s["final_reason"] in (None, "flush")
    return {"early": s["cuts"] > 0, "missed": missed, "latency": None if missed else s["latency"]}


def turn_tables(out: Path, cands: list[str], base_cand: str, rows: list[dict]) -> None:
    from .run import read_jsonl

    if not (out / "turn").exists():
        return
    cells = [c for c in dict.fromkeys(r["cell"] for r in rows) if (out / "turn" / base_cand / f"{c}.jsonl").exists()]
    speech = [c for c in cells if not c.startswith("phantom-")]
    base = {c: {x["id"]: x for x in read_jsonl(out / "turn" / base_cand / f"{c}.jsonl")} for c in cells}
    for mode in TURN_MODES:
        print(f"## End of dictation: {TURN_NAMES[mode]} (`{mode}`)\n")
        print("Each cell: early ends % / missed ends % / late ends % / median latency s. Early: the turn ended before "
              "the last segment's onset. Missed: no end within 5 s of silence after the speech. Late: ended "
              f"more than {LATE_S:g} s after the same clip's clean `{base_cand}` run.\n")
        print("| candidate | " + " | ".join(speech) + " |")
        print("|---|" + "---|" * len(speech))
        clean = {x["id"].split("/", 1)[1]: x for c in cells if c == "clean" or c.endswith("-clean")
                 for x in read_jsonl(out / "turn" / base_cand / f"{c}.jsonl")}
        for cand in cands:
            cs = []
            for c in speech:
                xs = read_jsonl(out / "turn" / cand / f"{c}.jsonl")
                xs = [x for x in xs if x["ref"]]
                if not xs:
                    cs.append("–")
                    continue
                sc = [turn_score(x["ref"], x["modes"][mode]) for x in xs]
                late = 0
                for x, s in zip(xs, sc):
                    cx = clean.get(x["id"].split("/", 1)[1])
                    if s["latency"] is not None and cx and cx["ref"]:
                        cl = turn_score(cx["ref"], cx["modes"][mode])["latency"]
                        late += cl is not None and s["latency"] > cl + LATE_S
                lat = sorted(s["latency"] for s in sc if s["latency"] is not None)
                med = f"{lat[len(lat) // 2]:.2f}" if lat else "–"
                cs.append(f"{100 * sum(s['early'] for s in sc) / len(sc):.0f} / {100 * sum(s['missed'] for s in sc) / len(sc):.0f}"
                          f" / {100 * late / len(sc):.0f} / {med}")
            print(f"| {cand} | " + " | ".join(cs) + " |")
        print()
        ph = [c for c in cells if c.startswith("phantom-")]
        if ph:
            print(f"Turns started on noise without speech ({TURN_NAMES[mode]}): % of clips with a turn / turns in total\n")
            print("| candidate | " + " | ".join(ph) + " |")
            print("|---|" + "---|" * len(ph))
            for cand in cands:
                cs = []
                for c in ph:
                    xs = read_jsonl(out / "turn" / cand / f"{c}.jsonl")
                    k = [len([t for t in x["modes"][mode] if t["end"] > t["start"]]) for x in xs]
                    cs.append(f"{100 * sum(v > 0 for v in k) / max(1, len(k)):.0f} % / {sum(k)}" if xs else "–")
                print(f"| {cand} | " + " | ".join(cs) + " |")
            print()


def lock_table(out: Path, rows: list[dict]) -> None:
    """VoxLock live: when it locked, and whose voice the sample held (target, second talker, noise); its
    students lock identically (the rule looks at the input only). Alkove learn: when its print was ready and
    whose voice its windows held."""
    for cand in ("vl-live", "alk-learn"):
        lock_table_of(out, rows, cand)


def lock_table_of(out: Path, rows: list[dict], cand: str) -> None:
    from .run import read_jsonl

    path = out / "prep" / cand / "stats.jsonl"
    if not path.exists():
        return
    cell_of = {r["id"]: r["cell"] for r in rows}
    by: dict[str, list[dict]] = {}
    for s in read_jsonl(path):
        by.setdefault(cell_of.get(s["id"], "?"), []).append(s)
    print(f"## {cand}: locking\n")
    print("| cell | clips | never locked | median lock s | sample mostly not the speaker | of which mostly the second talker |")
    print("|---|---|---|---|---|---|")
    for cell, ss in by.items():
        locked = [s for s in ss if s.get("locked_s") is not None]
        wrong = [s for s in locked if s["share"]["target"] < 0.5]
        talker = [s for s in wrong if s["share"]["bg"] > s["share"]["noise"]]
        med = sorted(s["locked_s"] for s in locked)
        print(f"| {cell} | {len(ss)} | {len(ss) - len(locked)} | {med[len(med) // 2] if med else '–'} | "
              f"{len(wrong)} ({100 * len(wrong) / max(1, len(locked)):.0f} %) | {len(talker)} |")
    print()


def cost_table(out: Path, cands: list[str]) -> None:
    from .run import read_jsonl

    print("## Host cost (one thread, bench CPU)\n\n| candidate | CPU RTF |\n|---|---|")
    for c in cands:
        st = read_jsonl(out / "prep" / c / "stats.jsonl")
        if st:
            print(f"| {c} | {sum(s['cpu_s'] for s in st) / max(1e-9, sum(s['audio_s'] for s in st)):.4f} |")
    print()


# ─── VoxLock port check ──────────────────────────────────────────────────────

def voxlock_parity(args) -> None:
    """Our port vs the voxlock package (1.3.0, installed --no-deps in a throwaway venv) on a few
    corpus streams: live mode, same ONNX files. Prints the max abs difference. #186: `--voxlock` may be a
    student's folder (with its HOP file) and `--precision` q8-mlp, against the package with the students'
    voxlock_core_hop256.patch applied."""
    import voxlock as vlpkg

    from . import voxlock as port

    rows = load_manifest(args.out, args.cells)[: args.limit or 5]
    m = port.Model(args.voxlock, args.precision, threads=1)
    pkg = vlpkg.VoxLock(model_dir=args.voxlock, precision=args.precision, threads=1)
    print(f"{m.name}: hop {m.hop} (package {getattr(pkg, 'hop', 128)})", flush=True)
    worst = 0.0
    for r in rows:
        x = build(r)["mix"]
        y, s = port.run_live(m, x)
        st = pkg.live()
        ref = np.concatenate([st.push(x[i:i + HOP]) for i in range(0, len(x), HOP)] + [st.flush()])[:len(x)]
        d = float(np.abs(y[:len(ref)] - ref).max()) if len(ref) else 0.0
        worst = max(worst, d)
        print(f"{r['id']}: live max |diff| {d:.2e}, locked at {s.locked_at}", flush=True)
    print(f"worst {worst:.2e}")
    if worst > 1e-4:
        raise SystemExit(1)


def main() -> None:
    os.environ.setdefault("ORT_DISABLE_TELEMETRY", "1")
    ap = argparse.ArgumentParser()
    ap.add_argument("cmd", choices=["corpus", "prep", "decode", "turn", "score", "voxlock-parity"])
    ap.add_argument("--work", type=Path, required=True)
    ap.add_argument("--out", type=Path, required=True)
    ap.add_argument("--noise-root", type=Path)
    ap.add_argument("--krisp", type=Path, help="the Krisp benchmark's directory (local only)")
    ap.add_argument("--ami", type=Path, help="corpus: the edinburghcstr/ami IHM test-*.parquet files' dir, for the "
                    "meet-* cells (#170)")
    ap.add_argument("--cands", default=",".join(CANDIDATES))
    ap.add_argument("--base", default="softagc", help="score: the candidate the others are compared with")
    ap.add_argument("--cells", default="", help="regex on the cell name")
    ap.add_argument("--engine")
    ap.add_argument("--hint", help="decode: this language hint instead of the app's (`auto`: detection); results "
                    "go to results/<engine>@hint-<hint> (#173)")
    ap.add_argument("--model-dir", type=Path, help="decode: the engine's files (default $WORK/models/<engine>)")
    ap.add_argument("--engines", default="parakeet-ultra,parakeet-tdt-110m-en,canary-180m-flash-v4,whisper-turbo")
    ap.add_argument("--threads", type=int, default=1)
    ap.add_argument("--workers", type=int, default=8)
    ap.add_argument("--limit", type=int, help="voxlock-parity: streams to check (default 5); decode: the first N "
                    "clips of each cell")
    ap.add_argument("--deep-filter", type=Path, help="the deep-filter 0.5.6 binary")
    ap.add_argument("--voxlock", type=Path, help="dir with VoxLock's enroll.onnx and chunk_int8.onnx (HF 1df3074a)")
    ap.add_argument("--students", type=Path, help="#186: dir with voxlock-distill's x7-longcall-fd64x4-h256/ and "
                    "x5-fd64x4-h128/ (each: its onnx/ folder's enroll.onnx and chunk files; HF 5fe7d0f2)")
    ap.add_argument("--precision", default="int8", help="voxlock-parity: int8, fp32 or q8-mlp")
    ap.add_argument("--alkove", type=Path, help="#186: dir with the Alkove focus, timbre and cue .alk files")
    ap.add_argument("--gtcrn", type=Path, help="gtcrn_simple.onnx (sherpa-onnx speech-enhancement-models)")
    args = ap.parse_args()
    {"corpus": corpus, "prep": prep, "decode": decode, "turn": turn, "score": score,
     "voxlock-parity": voxlock_parity}[args.cmd](args)


if __name__ == "__main__":
    main()
