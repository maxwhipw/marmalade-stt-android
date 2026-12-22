"""How much Cohere Transcribe 2.0 Nano leans to each language when it hears nothing (#247).

    PYTHONPATH=tools/asr-bench $WORK/venv/bin/python tools/cohere2/language_prior.py \\
        --model-dir $WORK/models/cohere-transcribe-2-0-nano-q4c

The app lets the Nano choose among the user's languages by the scores its decoder gives the language tokens
(sherpa patch 0018). The less speech there is in the audio, the more those scores are a constant of the model, and
the constant favours English: quiet Polish then wins too rarely. This measures the constant on audio with no speech
at all, 40 clips of synthetic noise (white and low-passed, 1 to 4 s, -60 to -25 dBFS, a fixed seed), and prints per
language what puts it level with English: English's mean score minus the language's. No speech, no text and no
language is involved, so nothing here is fitted to a test set.

The numbers belong to the very files measured. After changing the Nano's encoder or decoder, run this and update:
- SttEngineCatalog.kt: COHERE_NANO_LANGUAGE_BONUS and COHERE_NANO_LANGUAGE_BONUS_FILES (LanguageSetTest fails until
  the hashes are the catalog's);
- tools/asr-bench/asrbench/cohere2.py: NANO_LANGUAGE_BONUS (tests/test_engines.py compares it with the Kotlin).
`--check` compares with that copy and exits 1 where a number moved by more than 0.15.
"""

import argparse
import sys
from pathlib import Path

import numpy as np

from asrbench import cohere2
from asrbench.fetch_models import sha256

SEED, CLIPS = 247, 40


def noises():
    rng = np.random.default_rng(SEED)
    for i in range(CLIPS):
        x = rng.standard_normal(int(rng.uniform(1, 4) * cohere2.SAMPLE_RATE))
        if i % 2:
            x = np.convolve(x, np.ones(32) / 32, "same")
        yield (x * 10 ** (rng.uniform(-60, -25) / 20) / np.sqrt(np.mean(x ** 2))).astype(np.float32)


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--model-dir", type=Path, required=True)
    ap.add_argument("--threads", type=int, default=2)
    ap.add_argument("--check", action="store_true", help="compare with asrbench/cohere2.py's NANO_LANGUAGE_BONUS")
    args = ap.parse_args()
    engine = cohere2.ENGINES["cohere-transcribe-2-nano"]
    rec = cohere2.Cohere2Transcriber(engine, args.model_dir, "", args.threads, "clean")
    scores = np.array([rec.language_scores(*rec.encode(cohere2.features(x, rec.frontend))) for x in noises()])
    lead = scores[:, [cohere2.LANGUAGES.index("en")]] - scores
    bonus = {x: round(float(m), 1) for x, m in zip(cohere2.LANGUAGES, lead.mean(0))}
    for name in (engine.encoder, engine.decoder):
        print(f"{name} sha256 {sha256(args.model_dir / name)}")
    print("standard error up to", round(float((lead.std(0, ddof=1) / CLIPS ** 0.5).max()), 2))
    print({x: bonus[x] for x in sorted(bonus)})
    if args.check:
        moved = {x: (cohere2.NANO_LANGUAGE_BONUS[x], b) for x, b in bonus.items() if abs(cohere2.NANO_LANGUAGE_BONUS[x] - b) > 0.15}
        if moved:
            sys.exit(f"moved (now in cohere2.py, measured): {moved}")


if __name__ == "__main__":
    main()
