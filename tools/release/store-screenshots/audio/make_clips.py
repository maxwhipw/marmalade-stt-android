"""Read demo.json's sentences aloud into audio/*.wav (16 kHz mono), the speech the app hears in 01 and 03.

    python audio/make_clips.py --voices-dir <dir>   # in the venv of tools/asr-bench/bargein/requirements.txt

Kokoro-82M's `ff_siwis` voice without espeak-ng (GPL-3.0) or num2words (LGPL): the model, G2P and their
checks are tools/asr-bench/bargein/synth.py's. Only needed when a sentence in demo.json changes.
"""
import argparse
import json
import sys
from pathlib import Path

import numpy as np

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parents[2] / "asr-bench" / "bargein"))
import synth  # noqa: E402


LEAD_S, TAIL_S = 2, 6


def soft_noise(n: int) -> np.ndarray:
    """Dull seeded noise at -34 dBFS, like a quiet room."""
    white = np.random.default_rng(318).standard_normal(n + 39)
    noise = np.convolve(white, np.ones(40) / 40, "valid")
    return noise * 10 ** (-34 / 20) / noise.std()


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("--voices-dir", type=Path, required=True, help="where voices/ff_siwis.pt is downloaded to")
    args = ap.parse_args()
    import torch
    from huggingface_hub import hf_hub_download
    from scipy.io import wavfile
    from scipy.signal import resample_poly

    torch.set_num_threads(4)
    g2p = synth.english_g2p()
    model = synth.kmodel()(
        repo_id=synth.REPO, config=hf_hub_download(synth.REPO, "config.json", revision=synth.REVISION),
        model=hf_hub_download(synth.REPO, "kokoro-v1_0.pth", revision=synth.REVISION)).eval()
    pack = torch.load(hf_hub_download(synth.REPO, f"voices/{synth.VOICE}.pt", revision=synth.REVISION,
                                      local_dir=args.voices_dir), weights_only=True)
    clips = json.loads((HERE.parent / "demo.json").read_text(encoding="utf-8"))["clips"]
    # The engine loads during the quiet lead; the soft noise after the words keeps the app hearing
    # something ("Hearing you…") with the whole sentence on screen, so there is time for the picture.
    lead = np.zeros(LEAD_S * synth.OUT_SR)
    for name, sentences in clips.items():
        parts = []
        for s in sentences:
            ps, _ = g2p(s)
            if "❓" in ps or not ps.strip():
                sys.exit(f"unknown word without espeak in: {s!r} -> {ps!r}")
            with torch.no_grad():
                y = model(ps, pack[len(ps) - 1], 1.0).numpy()
            parts += [resample_poly(y, 2, 3), np.zeros(synth.OUT_SR // 5)]
        track = np.concatenate(parts[:-1])
        track *= 0.5 / np.abs(track).max()
        track = np.concatenate([lead, track, soft_noise(TAIL_S * synth.OUT_SR)])
        wavfile.write(HERE / f"{name}.wav", synth.OUT_SR, (track * 32767).astype(np.int16))
        print(f"{name}: {len(track) / synth.OUT_SR:.2f} s")


if __name__ == "__main__":
    main()
