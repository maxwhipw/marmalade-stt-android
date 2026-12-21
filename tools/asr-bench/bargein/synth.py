"""Synthesise #194's assistant: one long reply track the barge-in bench plays back as echo.

    python bargein/synth.py --out $C --voices-dir <dir>   # in the venv of bargein/requirements.txt

Every sentence of ASSISTANT is read by Kokoro-82M's `ff_siwis` voice, the only Kokoro voice the TTS app's voice
consent audit found consented: a professional speaker recorded the SIWIS French database (CC BY 4.0) for speech
synthesis (tier B consent). It reads English here, through misaki's US
English G2P, so it speaks with a French accent. The sentences are joined with seeded 0.3-0.7 s pauses into
$C/assistant.wav (16 kHz float); `asrbench.bargein` takes a seeded stretch of it per trial.

GPL-free: Kokoro's package __init__ imports its English pipeline with espeak-ng (GPL-3.0) as the fallback for
words outside misaki's dictionaries. `kokoro.model` is imported without that __init__, misaki's G2P runs with
`fallback=None`, and the script stops if any word comes out unknown. misaki.en imports num2words (LGPL) for
digits; it must not be installed (the script checks) and is stubbed, since the text has none.
"""

import argparse
import importlib.util
import json
import random
import sys
import types
from pathlib import Path

import numpy as np

REPO, REVISION = "hexgrad/Kokoro-82M", "f3ff3571791e39611d31c381e3a41a3af07b4987"  # Apache-2.0
VOICE = "ff_siwis"
SR, OUT_SR = 24_000, 16_000
SEED = 194

# Written for this bench: the kind of thing a voice assistant says while someone talks over it.
ASSISTANT = [
    "Sure, I can help with that.",
    "Here is what I found about the weather for the rest of the week.",
    "Tomorrow looks cloudy in the morning, with a chance of rain in the afternoon.",
    "The wind should calm down by the evening, so it will be a good time for a walk.",
    "On Thursday the sun comes back, and it will feel much warmer than today.",
    "I have added the meeting to your calendar for nine in the morning.",
    "Would you like me to send a note to the others as well?",
    "Your next appointment is with the dentist, on the other side of town.",
    "The fastest way there takes about twenty minutes by car.",
    "There is some traffic near the bridge, so you may want to leave a little early.",
    "I can read the rest of the message if you like.",
    "It says the package will arrive later this week, and someone needs to be home to sign for it.",
    "Here is a simple recipe for dinner tonight.",
    "First, cut the onions and the carrots into small pieces.",
    "Then cook them slowly in a large pan with a little oil until they are soft.",
    "Add the rice and the stock, and let it simmer for about fifteen minutes.",
    "While that cooks, you can make a green salad to go with it.",
    "When the rice is ready, stir in the cheese and serve it warm.",
    "I set a timer for fifteen minutes, and I will tell you when it is done.",
    "The book you asked about is available at the library near your house.",
    "They are open until six in the evening on weekdays, and until noon on Saturday.",
    "Do you want me to reserve a copy for you?",
    "Let me tell you a little about the history of the old city.",
    "The first houses were built along the river, where the land was flat and easy to farm.",
    "Over the years the town grew, and the people built a wall around it to keep it safe.",
    "Today you can still walk along part of that wall and look out over the valley.",
    "The best view is from the tower on the north side, especially at sunset.",
    "I turned off the lights in the kitchen and the living room.",
    "The heating is set to come on again at seven tomorrow morning.",
    "Your phone battery is low, so you may want to plug it in soon.",
    "I found three songs that match what you asked for.",
    "The first one is a quiet piece for piano that many people like to study with.",
    "Shall I play it now, or would you rather hear the list first?",
    "I am sorry, I did not quite catch that.",
    "Could you say it again, a little more slowly?",
    "The train leaves at a quarter past eight from the main station.",
    "It stops at four towns on the way, and the whole trip takes just under two hours.",
    "If you buy the ticket today, it will cost a little less than at the station.",
    "That is everything for now, but just ask if you need anything else.",
    "I hope you have a lovely day.",
]


def kmodel():
    """kokoro.model.KModel, imported without kokoro/__init__ (which pulls in espeak-ng)."""
    pkg = types.ModuleType("kokoro")
    pkg.__path__ = list(importlib.util.find_spec("kokoro").submodule_search_locations)
    sys.modules["kokoro"] = pkg
    from kokoro.model import KModel
    return KModel


def english_g2p():
    """misaki's US English G2P without espeak-ng and without num2words (stubbed: no digits in the text)."""
    stub = types.ModuleType("num2words")

    def num2words(*_a, **_k):
        raise SystemExit("the assistant text must not contain digits (num2words is stubbed)")

    if importlib.util.find_spec("num2words") is not None:
        raise SystemExit("num2words (LGPL) is installed in this venv: remove it, the stub stands in for it")
    stub.num2words = num2words
    sys.modules["num2words"] = stub
    from misaki import en
    return en.G2P(trf=False, british=False, fallback=None, unk="❓")


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", type=Path, required=True)
    ap.add_argument("--voices-dir", type=Path, required=True, help="where voices/ff_siwis.pt is downloaded to")
    args = ap.parse_args()
    import torch
    from huggingface_hub import hf_hub_download
    from loguru import logger
    from scipy.io import wavfile
    from scipy.signal import resample_poly

    logger.remove()
    logger.add(sys.stderr, level="WARNING")
    torch.set_num_threads(4)
    g2p = english_g2p()
    phonemes = []
    for s in ASSISTANT:
        ps, _ = g2p(s)
        if "❓" in ps or not ps.strip():
            sys.exit(f"unknown word without espeak in: {s!r} -> {ps!r}")
        phonemes.append(ps)
    model = kmodel()(repo_id=REPO, config=hf_hub_download(REPO, "config.json", revision=REVISION),
                     model=hf_hub_download(REPO, "kokoro-v1_0.pth", revision=REVISION)).eval()
    pack = torch.load(hf_hub_download(REPO, f"voices/{VOICE}.pt", revision=REVISION, local_dir=args.voices_dir),
                      weights_only=True)
    rng = random.Random(SEED)
    parts, spans, at = [], [], 0
    for s, ps in zip(ASSISTANT, phonemes):
        with torch.no_grad():
            y = model(ps, pack[len(ps) - 1], 1.0).numpy().astype(np.float32)
        y = resample_poly(y, 2, 3).astype(np.float32)
        gap = np.zeros(int(rng.uniform(0.3, 0.7) * OUT_SR), np.float32)
        spans.append([at, at + len(y)])
        parts += [y, gap]
        at += len(y) + len(gap)
    track = np.concatenate(parts)
    args.out.mkdir(parents=True, exist_ok=True)
    wavfile.write(args.out / "assistant.wav", OUT_SR, track)
    (args.out / "assistant.json").write_text(json.dumps({"voice": VOICE, "revision": REVISION, "spans": spans}))
    print(f"assistant: {len(ASSISTANT)} sentences, {len(track) / OUT_SR:.1f} s -> {args.out / 'assistant.wav'}")


if __name__ == "__main__":
    main()
