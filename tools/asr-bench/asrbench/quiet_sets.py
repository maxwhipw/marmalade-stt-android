"""Quiet-speech copies of a test set (#204: GitHub #36/#37, quiet Polish on Parakeet Ultra).

Each clip is first brought to a phone's normal level with `session.agc` (the platform-AGC stand-in: RMS
-25 dBFS), then turned down by L dB and mixed with room noise: pink noise at a fixed `--noise-db` (RMS
dBFS), the same for every level, as a quiet bedroom gives. Run the copies with `run.py --no-agc --soft-agc`,
so only the app's own SoftAgc lifts them, as on a phone without a platform AGC.

  python -m asrbench.quiet_sets --work $WORK fleurs-pl --levels 0 20 30 40

writes $WORK/data/<set>-q<L>/manifest.jsonl and the audio under $WORK/raw/quiet-204/<set>-q<L>/.
Turned-down speech is not whispered speech: a whisper has no voicing and a different spectrum. `--whisper`
writes <set>-w<L> sets of pseudo-whispered speech instead (`whisperise`), a proxy for it.
"""

from __future__ import annotations

import argparse
import json
from pathlib import Path

import numpy as np
from scipy.io import wavfile
from scipy.linalg import solve_toeplitz
from scipy.signal import lfilter

from .run import load_audio
from .session import SAMPLE_RATE, agc


def pink_noise(n: int, db: float, seed: int) -> np.ndarray:
    """Pink (1/f power) noise with RMS `db` dBFS: white noise shaped in the frequency domain."""
    rng = np.random.default_rng(seed)
    spec = np.fft.rfft(rng.standard_normal(n))
    f = np.fft.rfftfreq(n, 1 / SAMPLE_RATE)
    spec[1:] /= np.sqrt(f[1:])
    spec[0] = 0
    x = np.fft.irfft(spec, n)
    x *= 10 ** (db / 20) / np.sqrt(np.mean(x ** 2))
    return x.astype(np.float32)


def whisperise(x: np.ndarray, seed: int, order: int = 18, frame: int = 512) -> np.ndarray:
    """Pseudo-whispered speech: each 32 ms frame's spectral envelope (LPC of `order`) excited by white noise
    instead of the voice, at the frame's level, overlap-added with a periodic Hann window (50 % overlap sums
    to one). Keeps the formants (what is said), drops the pitch and voicing, as a whisper does. A proxy:
    real whispers also shift formants up and lose low frequencies."""
    rng = np.random.default_rng(seed)
    hop = frame // 2
    win = np.hanning(frame + 1)[:-1]
    n = len(x)
    padded = np.concatenate([x.astype(np.float64), np.zeros(frame)])
    y = np.zeros(n + frame)
    for i in range(0, n, hop):
        seg = padded[i:i + frame] * win
        r = np.correlate(seg, seg, "full")[frame - 1:frame + order]
        if r[0] < 1e-10:
            continue
        r[0] *= 1 + 1e-6  # white-noise correction keeps the Toeplitz solve stable
        a = solve_toeplitz(r[:order], r[1:order + 1])
        syn = lfilter([1.0], np.concatenate([[1.0], -a]), rng.standard_normal(frame)) * win
        y[i:i + frame] += syn * np.sqrt(np.sum(seg ** 2) / max(np.sum(syn ** 2), 1e-20))
    return y[:n].astype(np.float32)


def short_chunks(x: np.ndarray, min_pause: float = 0.1, min_len: float = 0.6, max_len: float = 3.0
                 ) -> list[tuple[int, int]]:
    """Short phrases cut out of a read sentence at its pauses, as a user dictating a few words at a time says
    them: (start, end) samples of the pieces between pauses of `min_pause` s or more (20 ms frames 30 dB under
    the clip's loudest), cut in the pauses' middles, a piece under `min_len` s merged into the next (the last
    piece is kept however short). Pieces longer than `max_len` s are left out."""
    frame = SAMPLE_RATE // 50
    n = len(x) // frame
    db = 10 * np.log10(np.mean(x[:n * frame].reshape(n, frame).astype(np.float64) ** 2, axis=1) + 1e-12)
    quiet = db < db.max() - 30
    cuts, i = [0], 0
    while i < n:
        if quiet[i]:
            j = i
            while j < n and quiet[j]:
                j += 1
            if j - i >= min_pause * 50 and i > 0 and j < n:
                cuts.append((i + j) // 2 * frame)
            i = j
        else:
            i += 1
    cuts.append(len(x))
    pieces, start = [], cuts[0]
    for c in cuts[1:]:
        if c - start >= min_len * SAMPLE_RATE or c == len(x):
            pieces.append((start, c))
            start = c
    return [(a, b) for a, b in pieces if b - a <= max_len * SAMPLE_RATE]


def quiet_copy(audio: np.ndarray, down_db: float, noise_db: float | None, seed: int,
               whisper: bool = False) -> np.ndarray:
    x = agc(audio)
    if whisper:
        x = agc(whisperise(x, seed))
    x = x * np.float32(10 ** (-down_db / 20))
    if noise_db is not None:
        x = x + pink_noise(len(x), noise_db, seed)
    return x.astype(np.float32)


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--work", type=Path, required=True)
    ap.add_argument("--levels", type=float, nargs="+", default=[0, 20, 30, 40], help="dB below normal level")
    ap.add_argument("--noise-db", type=float, default=-70.0, help="room noise RMS in dBFS")
    ap.add_argument("--limit", type=int)
    ap.add_argument("--whisper", action="store_true", help="pseudo-whispered copies (whisperise), sets <set>-w<L>")
    ap.add_argument("--chunks", action="store_true",
                    help="short_chunks pieces instead of whole clips, sets <set>-c<L> (-v<L> with --whisper); "
                         "their reference text is empty (not known per piece)")
    ap.add_argument("set")
    args = ap.parse_args()

    src = [json.loads(x) for x in (args.work / "data" / args.set / "manifest.jsonl").read_text().splitlines()
           if x.strip()][:args.limit]
    for level in args.levels:
        kind = ("v" if args.whisper else "c") if args.chunks else ("w" if args.whisper else "q")
        name = f"{args.set}-{kind}{level:g}"
        raw = args.work / "raw" / "quiet-204" / name
        raw.mkdir(parents=True, exist_ok=True)
        out = []
        for i, utt in enumerate(src):
            # Manifest audio paths are relative to a harness dir one level under $WORK.
            audio = load_audio(str(args.work / "harness" / utt["audio"]))
            if not args.chunks:
                wavfile.write(raw / f"{utt['id']}.wav", SAMPLE_RATE,
                              quiet_copy(audio, level, args.noise_db, seed=i, whisper=args.whisper))
                out.append({**utt, "audio": f"../raw/quiet-204/{name}/{utt['id']}.wav"})
                continue
            for k, (a, b) in enumerate(short_chunks(agc(audio))):
                cid = f"{utt['id']}-{k}"
                wavfile.write(raw / f"{cid}.wav", SAMPLE_RATE,
                              quiet_copy(audio[a:b], level, args.noise_db, seed=i * 100 + k, whisper=args.whisper))
                out.append({**utt, "id": cid, "text": "", "audio": f"../raw/quiet-204/{name}/{cid}.wav"})
        d = args.work / "data" / name
        d.mkdir(parents=True, exist_ok=True)
        (d / "manifest.jsonl").write_text("".join(json.dumps(u, ensure_ascii=False) + "\n" for u in out))
        print(name, len(out), flush=True)


if __name__ == "__main__":
    main()
