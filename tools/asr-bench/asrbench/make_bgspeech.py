"""Build the background-speech sets (#107): dictation with another voice in the room.

    python -m asrbench.make_bgspeech --work .. [--levels 10,5,0] [--n 100]
    python -m asrbench.make_bgspeech --work .. --svq [--n 300]

Each target is one of the first `--n` utterances of `ls-clean` (LibriSpeech test-clean), so a set pairs
utterance by utterance with the clean run. The other voice is a LibriSpeech test-other speaker
(test-clean and test-other share no speakers): that speaker's utterances, joined end to end, start
0.5 s before the target and run to 0.5 s after it, so the target speech sits inside continuous
background talk, as with a TV or a conversation nearby. It is mixed `level` dB below the target
(RMS over each signal; 0 dB is as loud as the target), and the mix is scaled to a −1 dBFS peak if it
would clip (the harness's AGC stand-in levels it anyway). The reference is the target's transcript
only, so words from the other voice count as insertions.

Writes `data/bgspeech-<level>db/manifest.jsonl` and the mixes under `raw/bgspeech/<level>db/`.
Seeded (random.Random(107)): a rerun builds the same mixes. LibriSpeech is CC-BY-4.0.

`--svq` builds `svq-bgspeech` and `svq-clean` instead: `--n` seeded utterances of Google's Simple Voice
Questions (google/svq, CC-BY-4.0, no account; dataset version 2.0.0 at a pinned commit), en_US, recorded
on phones while a podcast, talk radio or video played on another device nearby ("background_speech", the
condition FluidVoice reports) and in quiet ("clean"; other utterances, not the same ones re-recorded).
Short spoken questions with many names in them.
"""

import argparse
import hashlib
import json
import random
import shutil
import urllib.request
from collections import defaultdict
from pathlib import Path

import numpy as np

from .make_synthetic import write_wav
from .prepare_data import write_manifest
from .run import load_audio, read_jsonl

SR = 16_000
SEED = 107
MARGIN_S = 0.5
SVQ = "https://huggingface.co/datasets/google/svq/resolve/74f17ec92f0654860c160029d3542199626f63ef/2.0.0"
SVQ_FILES = {
    "svq-bgspeech": ("utts_en_us_background_speech.parquet",
                     "6578589a62099557a216b608d0b0bf187a4d83ebbf216adcc2e2e3cfc822bb36"),
    "svq-clean": ("utts_en_us_clean.parquet", "38d7eeafebdc3407f5ec6de8654dcf66f185290e18f705c79c1ca2ec11b5f9a7"),
}
USER_AGENT = "marmalade-research-bot"


def rms(x: np.ndarray) -> float:
    return float(np.sqrt(np.mean(x.astype(np.float64) ** 2)))


def interferer_pool(work: Path) -> dict[str, list[Path]]:
    """test-other utterance files by speaker."""
    root = work / "raw" / "librispeech" / "LibriSpeech" / "test-other"
    pool = defaultdict(list)
    for flac in sorted(root.glob("*/*/*.flac")):
        pool[flac.parent.parent.name].append(flac)
    if not pool:
        raise SystemExit(f"no LibriSpeech test-other under {root}: run prepare_data ls-other first")
    return pool


def background(rng: random.Random, files: list[Path], seconds: float) -> np.ndarray:
    """One speaker's utterances end to end from a random start, at least `seconds` long."""
    start = rng.randrange(len(files))
    parts, total = [], 0
    for i in range(len(files)):
        x = load_audio(str(files[(start + i) % len(files)]))
        parts.append(x)
        total += len(x)
        if total >= seconds * SR:
            break
    if total < seconds * SR:  # a speaker with too little audio: loop it
        reps = int(np.ceil(seconds * SR / total))
        parts = parts * reps
    return np.concatenate(parts)[: int(seconds * SR)]


def svq(work: Path, n: int) -> None:
    import pyarrow.parquet as pq

    raw = work / "raw" / "svq"
    raw.mkdir(parents=True, exist_ok=True)
    for name, (file, digest) in SVQ_FILES.items():
        src = raw / file
        if not src.exists() or hashlib.sha256(src.read_bytes()).hexdigest() != digest:
            print(f"download {SVQ}/{file}", flush=True)
            req = urllib.request.Request(f"{SVQ}/{file}", headers={"User-Agent": USER_AGENT})
            with urllib.request.urlopen(req) as r, (raw / (file + ".part")).open("wb") as w:
                shutil.copyfileobj(r, w, 1 << 20)
            if hashlib.sha256((raw / (file + ".part")).read_bytes()).hexdigest() != digest:
                raise SystemExit(f"sha256 mismatch for {file}")
            (raw / (file + ".part")).rename(src)
        table = pq.read_table(src, columns=["utt_id", "waveform", "text"]).to_pylist()
        picked = random.Random(SEED).sample(sorted(table, key=lambda r: r["utt_id"]), n)
        out = raw / name
        out.mkdir(exist_ok=True)
        rows = []
        for r in picked:
            wav = out / f"{r['utt_id']}.wav"
            wav.write_bytes(r["waveform"]["bytes"])  # already 16-bit WAV
            rows.append({"id": r["utt_id"], "audio": str(wav), "text": r["text"], "lang": "en"})
        write_manifest(work / "data" / name, rows)


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", type=Path, required=True)
    ap.add_argument("--levels", default="10,5,0", help="dB the other voice sits below the target")
    ap.add_argument("--n", type=int, help="utterances per set (default 100, --svq 300)")
    ap.add_argument("--svq", action="store_true", help="the SVQ sets instead of the LibriSpeech mixes")
    args = ap.parse_args()
    if args.svq:
        svq(args.work, args.n or 300)
        return
    args.n = args.n or 100
    targets = read_jsonl(args.work / "data" / "ls-clean" / "manifest.jsonl")[: args.n]
    if len(targets) < args.n:
        raise SystemExit("needs the ls-clean manifest (prepare_data ls-clean)")
    pool = interferer_pool(args.work)
    speakers = sorted(pool)
    rng = random.Random(SEED)
    # one other voice per target, the same at every level
    plan = []
    for t in targets:
        x = load_audio(t["audio"])
        spk = rng.choice(speakers)
        bg = background(rng, pool[spk], len(x) / SR + 2 * MARGIN_S)
        plan.append((t, x, spk, bg))
    for level in (float(v) for v in args.levels.split(",")):
        tag = f"{level:g}db"
        out = args.work / "raw" / "bgspeech" / tag
        out.mkdir(parents=True, exist_ok=True)
        rows = []
        for t, x, spk, bg in plan:
            m = int(MARGIN_S * SR)
            target = np.concatenate([np.zeros(m, np.float32), x, np.zeros(len(bg) - len(x) - m, np.float32)])
            gain = rms(x) / rms(bg) * 10 ** (-level / 20)
            mix = target + gain * bg
            peak = float(np.abs(mix).max())
            if peak > 10 ** (-1 / 20):
                mix *= 10 ** (-1 / 20) / peak
            wav = out / f"{t['id']}.wav"
            write_wav(wav, mix)
            rows.append({"id": t["id"], "audio": str(wav), "text": t["text"], "lang": "en",
                         "other_speaker": spk, "level_db": level})
        write_manifest(args.work / "data" / f"bgspeech-{tag}", rows)


if __name__ == "__main__":
    main()
