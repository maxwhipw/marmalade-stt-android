# Underdog Bark 3.0 Pro and Fluid Speech Mini vs Parakeet Ultra and Parakeet 110M, English, October 2026 (#107)

Two new English models are built from Parakeet Ultra, both CC-BY-4.0. **Underdog Bark 3.0 Pro** (Conway Research)
claims the best open score on the Open ASR Leaderboard's English sets. **Fluid Speech Mini** (FluidVoice) claims Ultra's
accuracy in about 300 MB, and was trained to keep transcribing the main speaker when another voice is in the room.
Both ethics reviews pass with demerits (`docs/model-reviews/underdog-bark-3.0.md`,
`docs/model-reviews/fluid-speech-mini.md`). This run puts both on the host harness (`tools/asr-bench`: the app's
session pipeline, VAD and sherpa-onnx build) against the two English engines the app offers. Every table's numbers come
from `python -m asrbench.report_107`, which also wrote `2026-10-bark-fluid.json` next to this file: per-engine,
per-set statistics, every paired difference, the pooled figures, the noise outputs, speed and memory.

## Recommendation

| Model | Recommendation | Why |
|---|---|---|
| **Fluid Speech Mini** | **Replace Ultra for English users**, as our re-packaged int8-compute build, **once a phone speed run confirms the host result** | As accurate as Ultra or better on every real English set, in both builds (int8-compute pooled 5.54, as published 5.50, Ultra 5.83; significantly better on LibriSpeech other and AMI, never significantly worse). With another voice in the room it makes a third fewer errors than Ultra (SVQ background speech 12.5 vs 18.5). 46 % of Ultra's download (310 vs 671 MB; 299 as published), 0.64× its lean memory, and 0.63–0.92× its decode time on the host, but only in the int8-compute build; FluidVoice's files as published run 1.3–2.5× slower than Ultra |
| **Underdog Bark 3.0 Pro** | **Don't offer** | In int8 it ties Ultra: better on meetings (AMI long turns −1.8), worse on FLEURS-en (+0.9), the same elsewhere, pooled 5.53 vs 5.83. Same size, speed and memory as Ultra, English only, and no gain with another voice in the room. Fluid beats it at less than half the size |
| Bark 3.0 Plus, Bark 3.0 | **Don't offer** | Convertible, but in int8 sherpa-onnx they are Ultra's size (their 163–180 MB is Conway's own format) and worse than both Pro and Ultra |

Fluid would be English-only, so it can't replace Ultra for anyone else; for English users it would be the default
instead of Ultra, and also the lighter English option on phones too small for Ultra. 110M stays the smallest and
fastest English engine (0.24–0.39× Ultra's time, 382 MB lean), but Fluid is far more accurate (pooled 5.50 vs 7.40,
and 12.5 vs 28.0 on SVQ background speech).

## What was measured

- **Engines.** `bark-3-0-pro`: our int8 conversion (`tools/bark/convert.py`: Ultra's recipe, encoder QUInt8 and
  decoder QInt8 per tensor, joiner QInt8 per channel as #102 found necessary). `fluid-speech-mini`: FluidVoice's
  2/4-bit ONNX build wrapped for sherpa-onnx (`tools/fluid/wrap.py`, weights unchanged; see "Fluid in sherpa-onnx"),
  plus its int8-compute variant. Against the app's int8 Parakeet Ultra and Parakeet TDT_CTC 110M. `bark-3-0-plus` and
  `bark-3-0` (Conway's `.bark` files decoded, then the same recipe) on five sets.
- **Sets.** Every English set the harness has: LibriSpeech test-clean / test-other, AMI headset (`ami-ihm`, and
  `ami-long`: turns of 8 s or more), FLEURS-en (200 each), VoxPopuli-en (100), the synthetic dictation set (40) and the
  noise clips. Then two kinds of background speech:
  - `bgspeech-10db` / `-5db` / `-0db` (`make_bgspeech.py`): the first 100 `ls-clean` utterances, each with a LibriSpeech
    test-other speaker talking from 0.5 s before to 0.5 s after it, 10, 5 or 0 dB below it. The same utterances as the
    clean run, so the cost of the other voice is a paired difference.
  - `svq-bgspeech` and `svq-clean` (300 each): Google's Simple Voice Questions (google/svq 2.0.0, CC-BY-4.0, open
    without an account), en_US, short questions recorded on phones with a podcast, radio or video playing nearby, and
    in quiet (different utterances). FluidVoice's headline number is on SVQ's background-speech condition. SVQ has no
    train split, so neither model should have seen it; nothing in either card says otherwise.
- **Training-data caveat.** Neither Conway nor FluidVoice names its training data. Both models' cards show a large
  VoxPopuli gain (1.70 % and 1.76 % against Ultra's ~3.1), which fits fine-tuning on VoxPopuli's train split.
  VoxPopuli-en here is the test split; on it neither beats Ultra. FLEURS, SVQ and the TTS dictation set are the sets
  least likely to have leaked into anyone's training.
- **Scoring.** Normalised WER as `score.py` (Whisper's normaliser: case, punctuation and number formats don't count);
  "±" is a 95 % bootstrap half-width. Differences are paired bootstraps over the same utterances (`paired.py`'s
  `compare`, 2000 resamples); **bold** where the interval excludes 0.
- **Host:** AMD Ryzen AI Max+ 395 (16 cores, 32 threads, AVX-512 VNNI, so ONNX Runtime's int8 kernels are exact, #104),
  CPU only, at nice 19, 4 jobs × 2 threads. The machine was shared: Max was playing a game and another benchmark ran
  during the speed probes, so absolute times are noisy; ratios come from variants decoding in turns piece by
  piece in one process. The harness was the branch's copy from before #104 merged; #104 changed Whisper decoding and
  non-VNNI x86 only, neither of which this run touches.

## English

| Set | n | Bark Pro | Fluid | Ultra | 110M |
|---|---|---|---|---|---|
| LibriSpeech clean | 200 | 1.51 ±0.44 | **1.24** ±0.38 | 1.43 ±0.41 | 1.82 ±0.59 |
| LibriSpeech other | 200 | 4.61 ±0.99 | **3.86** ±0.93 | 4.61 ±1.04 | 5.47 ±1.04 |
| AMI headset | 200 | 8.24 ±1.46 | **7.82** ±1.39 | 9.09 ±1.58 | 12.26 ±1.98 |
| AMI long turns | 200 | **5.62** ±0.89 | 6.96 ±1.03 | 7.40 ±1.03 | 10.04 ±1.17 |
| FLEURS-en | 200 | 7.80 ±1.42 | 7.17 ±1.44 | **6.88** ±1.27 | 8.56 ±1.43 |
| VoxPopuli-en | 100 | 6.14 ±1.37 | 6.09 ±1.31 | 5.76 ±1.44 | **5.67** ±1.26 |
| Dictation (TTS) | 40 | 16.57 ±4.88 | 16.30 ±4.66 | 16.30 ±4.82 | 16.85 ±6.59 |
| **Pooled, the six real sets** | 1100 | 5.53 | **5.50** | 5.83 | 7.40 |

| Set | Bark − Ultra | Fluid − Ultra | Fluid − Bark | Fluid − 110M |
|---|---|---|---|---|
| LibriSpeech clean | +0.07 (−0.22 … +0.40) | −0.19 (−0.47 … +0.08) | −0.27 (−0.64 … +0.10) | **−0.58** (−0.99 … −0.22) |
| LibriSpeech other | +0.00 (−0.54 … +0.50) | **−0.74** (−1.43 … −0.12) | **−0.74** (−1.46 … −0.12) | **−1.61** (−2.38 … −0.92) |
| AMI headset | −0.85 (−1.79 … +0.10) | **−1.27** (−2.17 … −0.45) | −0.42 (−1.49 … +0.54) | **−4.44** (−5.63 … −3.26) |
| AMI long turns | **−1.78** (−2.57 … −1.08) | −0.44 (−0.90 … +0.04) | **+1.34** (+0.66 … +2.08) | **−3.09** (−3.82 … −2.35) |
| FLEURS-en | **+0.92** (+0.37 … +1.57) | +0.29 (−0.41 … +1.18) | −0.63 (−1.38 … +0.26) | **−1.39** (−2.28 … −0.45) |
| VoxPopuli-en | +0.37 (−0.75 … +1.22) | +0.33 (−0.83 … +1.21) | −0.05 (−0.49 … +0.40) | +0.42 (−0.24 … +1.06) |
| Dictation (TTS) | +0.28 (−3.07 … +3.20) | +0.00 (−2.25 … +2.22) | −0.28 (−3.21 … +3.08) | −0.55 (−5.95 … +4.31) |

- **Fluid is never significantly worse than Ultra** on these sets, and better on LibriSpeech other and AMI headset.
  Its card's claim (Ultra's accuracy) holds, and a little better.
- **Bark Pro ties Ultra** in int8. Its one clear win is long meeting turns (−1.8), its one clear loss FLEURS-en
  (+0.9). The leaderboard lead on its card doesn't show here; part of the reason is that our int8 export costs it
  more than it costs Ultra on FLEURS (below).
- **Dictation** (names, numbers, dates, emails in TTS speech) is the same for all four within its wide intervals; it
  is a formatting check on 40 synthetic clips, not an accuracy truth.
- **Noise clips:** none of the four wrote anything for the six no-speech clips, through the VAD or fed straight to the
  model.

## Another voice in the room

| Set | n | Bark Pro | Fluid | Ultra | 110M | Fluid − Ultra | Bark − Ultra | Fluid − Bark |
|---|---|---|---|---|---|---|---|---|
| LibriSpeech + voice at −10 dB | 100 | 2.66 ±0.94 | **1.62** ±0.61 | 2.80 ±1.01 | 7.08 ±1.85 | **−1.19** (−2.32 … −0.39) | −0.14 (−1.14 … +0.73) | **−1.05** (−2.03 … −0.25) |
| LibriSpeech + voice at −5 dB | 100 | 10.64 ±3.35 | **4.94** ±1.70 | 10.88 ±3.07 | 25.18 ±5.16 | **−5.94** (−8.69 … −3.47) | −0.24 (−2.63 … +2.19) | **−5.70** (−8.98 … −2.74) |
| LibriSpeech + voice at 0 dB | 100 | 51.69 ±7.92 | 50.02 ±11.39 | 55.11 ±8.85 | 62.80 ±7.61 | −5.08 (−13.11 … +3.24) | −3.42 (−8.35 … +0.77) | −1.66 (−8.78 … +6.29) |
| SVQ, background speech | 300 | 16.42 ±2.42 | **12.47** ±2.08 | 18.54 ±3.44 | 27.97 ±4.02 | **−6.07** (−9.35 … −3.08) | −2.12 (−5.10 … +0.77) | **−3.96** (−5.76 … −2.22) |
| SVQ, clean | 300 | 7.04 ±1.34 | 7.31 ±1.34 | **6.56** ±1.29 | 9.57 ±1.67 | +0.75 (−0.09 … +1.69) | +0.49 (−0.31 … +1.27) | +0.27 (−0.78 … +1.31) |

What the other voice costs each engine, on the same 100 utterances (mixed − clean):

| Other voice | Bark Pro | Fluid | Ultra | 110M |
|---|---|---|---|---|
| 10 dB below | **+1.19** (+0.54 … +2.04) | **+0.52** (+0.04 … +1.02) | **+1.47** (+0.59 … +2.62) | **+5.61** (+3.94 … +7.55) |
| 5 dB below | **+9.17** (+6.09 … +13.01) | **+3.85** (+2.19 … +5.90) | **+9.55** (+6.46 … +13.04) | **+23.71** (+19.02 … +29.19) |
| as loud | **+50.21** (+41.97 … +58.59) | **+48.93** (+38.24 … +60.25) | **+53.78** (+44.91 … +62.80) | **+61.33** (+54.15 … +68.93) |

- **Fluid's training shows.** On real phone recordings with background talk (SVQ) it makes a third fewer errors than
  Ultra, and with a voice 5 dB down it loses less than half as much as Ultra and Bark. On SVQ's quiet recordings it is
  level with Ultra (+0.75, within noise).
- **How they fail differs.** Ultra writes the other voice down: 157 insertions on SVQ background speech against
  Fluid's 56 ("Doing something wrong. What are the origins of the word harmony? If you ever feel it right, just",
  where Fluid and Bark write only the question). Bark mostly drops target words instead (108 deletions at −5 dB
  against Fluid's 13, and two empty results). The substitution, deletion and insertion counts per set are in the
  JSON's `wer` entries.
- **At 0 dB everyone fails** (about 50 %): with two equally loud talkers there is no main speaker to follow.
- 110M is badly hurt by any second voice (+5.6 at −10 dB).

## Fluid in sherpa-onnx: feasibility

**sherpa-onnx can run it, after wrapping, and ONNX Runtime 1.28 (the app's) runs its 2/4-bit layers on x86 and arm64.
As published, though, every layer takes a slow path; our int8-compute build fixes that without changing the weights.**

- **The graphs.** FluidVoice ships `frontend.onnx` (the conv subsampling, not a feature extractor), `encoder.onnx` (24
  conformer layers, every linear layer a `com.microsoft` `MatMulNBits`: 118 at 2 bits, 146 at 4 bits, blocks of 256),
  `decoder.onnx` (Ultra's LSTM with the joint's decoder projection folded in) and `joint.onnx`, with their own
  interfaces. `wrap.py` merges front end and encoder behind sherpa's NeMo encoder interface (audio_signal [N, 128, T],
  length → outputs [N, 1024, T'], encoded_lengths) and adapts decoder and joiner to sherpa's (int32 targets, two state
  tensors, [N, D, 1] frames, a 4-D logit tensor). Weights unchanged: the wrapped encoder matches FluidVoice's two
  graphs to 8e-6 (relative, random features). Its vocabulary is byte-identical to v3's `tokens.txt`.
- **Features.** FluidVoice computes NeMo-style log-mel features in NumPy (transformers' ParakeetFeatureExtractor recipe);
  sherpa computes its own NeMo-style fbank, as for every Parakeet. Feeding sherpa's features works as well as theirs.
  Decoding without the VAD on the same clips, sherpa-onnx against FluidVoice's own `transcribe.py` (ONNX Runtime 1.28):

  | Set | FluidVoice's pipeline | sherpa-onnx | sherpa − theirs | identical text |
  |---|---|---|---|---|
  | LibriSpeech clean | 1.29 ±0.42 | 1.39 ±0.44 | +0.10 (−0.10 … +0.32) | 150 / 200 |
  | LibriSpeech other | 3.83 ±0.85 | 3.93 ±0.88 | +0.09 (−0.18 … +0.36) | 145 / 200 |
  | AMI headset | 7.50 ±1.43 | 7.64 ±1.41 | +0.14 (−0.30 … +0.58) | 130 / 200 |

  The differences are within noise (`fluid_identical_to_fluidvoice` in the JSON).
- **MatMulNBits in ONNX Runtime 1.28.** The contrib op is in the full Android AAR the app ships and runs at 2 and 4
  bits, but FluidVoice's nodes take **fp32 zero points** (one scale and one zero point per row, expanded per block at
  run time), and MLAS packs weights for its fast kernels only with uint8 or default zero points (and 2-bit only in
  blocks of 32/64/128; `GetQNBitGemmVariant`). So every layer runs `ComputeBUnpacked`: it dequantizes its whole
  weight matrix to fp32 on every call, then an fp32 GEMM. On the host that is 1.3–2.5× Ultra's decode time (2–2.5× at
  2 threads). The same
  code path applies on arm64.
- **The int8-compute build** (`out-int8compute/`) rewrites each node exactly: a symmetric MatMulNBits on the same
  packed weights (2-bit blocks of 256 split in two, constant per-block scales) plus the rank-1 rest of the product,
  (Σx)·(d − zp)·s; at accuracy_level 0 it matches the original to 4e-5. With accuracy_level 4 ONNX Runtime quantizes
  the activations to int8 per block and uses MLAS's packed int8 kernels (on arm64 its NEON dot-product kernels, e.g.
  `SQ2BitGemmKernel_BlkSum_CompInt8_NeonDotProd`; read in the 1.28.0 source, not run on a phone). That costs almost nothing in accuracy (a few hundredths of a point; on the 40 dictation clips +0.55, one
  interval touching 0):

  | Set | Fluid as published | int8-compute | int8-compute − published | int8-compute − Ultra |
  |---|---|---|---|---|
  | LibriSpeech clean | 1.24 ±0.38 | 1.19 ±0.39 | −0.05 (−0.15 … +0.00) | −0.24 (−0.53 … +0.03) |
  | LibriSpeech other | 3.86 ±0.93 | 3.89 ±0.94 | +0.03 (−0.13 … +0.22) | **−0.71** (−1.42 … −0.06) |
  | AMI headset | 7.82 ±1.39 | 7.82 ±1.39 | +0.00 (−0.22 … +0.21) | **−1.27** (−2.18 … −0.45) |
  | AMI long turns | 6.96 ±1.03 | 7.02 ±1.02 | +0.06 (−0.11 … +0.24) | −0.38 (−0.87 … +0.12) |
  | FLEURS-en | 7.17 ±1.44 | 7.26 ±1.45 | +0.09 (−0.02 … +0.22) | +0.38 (−0.34 … +1.25) |
  | VoxPopuli-en | 6.09 ±1.31 | 6.19 ±1.34 | +0.09 (+0.00 … +0.24) | +0.42 (−0.71 … +1.29) |
  | Dictation (TTS) | 16.30 ±4.66 | 16.85 ±5.13 | +0.55 (+0.00 … +1.38) | +0.55 (−1.49 … +2.84) |
  | voice at −10 dB | 1.62 ±0.61 | 1.71 ±0.63 | +0.10 (+0.00 … +0.30) | **−1.09** (−2.25 … −0.25) |
  | voice at −5 dB | 4.94 ±1.70 | 4.99 ±1.73 | +0.05 (−0.15 … +0.26) | **−5.89** (−8.68 … −3.38) |
  | voice at 0 dB | 50.02 ±11.39 | 49.98 ±11.32 | −0.05 (−0.82 … +0.67) | −5.13 (−13.07 … +3.20) |
  | SVQ, clean | 7.31 ±1.34 | 7.27 ±1.38 | −0.04 (−0.31 … +0.23) | +0.71 (−0.22 … +1.64) |
  | SVQ, background speech | 12.47 ±2.08 | 12.51 ±2.09 | +0.05 (−0.41 … +0.54) | **−6.03** (−9.29 … −2.94) |

  Pooled over the six real sets: int8-compute 5.54, as published 5.50.

  It is the build to ship, if any: 310 MB of files (274 MB encoder; the scales are stored per block instead of
  expanded at run time), against 299 MB as published.
- **Not measured: an Arm phone.** The packed 2-bit kernels on arm64 are newer than the 4-bit ones and the speed ratio
  against Ultra's int8 kernels may differ from the host's. One Pixel 6a speed and memory run of the int8-compute build
  would settle it (a follow-up: the app's speed bench can't load the files yet, since that needs a catalog entry).

## Bark Pro: conversion and int8

`convert.py` takes all 651 learned weights from Bark (its decoder and joiner differ from Ultra's too; Ultra's
`vad_head` isn't in Bark). Two conversions gave byte-identical files. The int8 export costs Bark as much as it costs
Ultra, and more on FLEURS:

| Set | Bark int8 | Bark fp32 | Ultra int8 | Ultra fp32 | Bark int8 − fp32 | Ultra int8 − fp32 | Bark fp32 − Ultra fp32 |
|---|---|---|---|---|---|---|---|
| LibriSpeech other | 4.61 ±0.99 | 3.77 ±0.96 | 4.61 ±1.04 | 3.74 ±0.93 | **+0.83** (+0.26 … +1.47) | **+0.87** (+0.25 … +1.46) | +0.03 (−0.37 … +0.45) |
| AMI headset | 8.24 ±1.46 | 7.22 ±1.33 | 9.09 ±1.58 | 8.28 ±1.53 | **+1.02** (+0.28 … +1.83) | **+0.81** (+0.10 … +1.53) | **−1.06** (−1.81 … −0.38) |
| FLEURS-en | 7.80 ±1.42 | 6.57 ±1.31 | 6.88 ±1.27 | 6.34 ±1.27 | **+1.23** (+0.68 … +1.80) | +0.54 (+0.00 … +1.04) | +0.22 (−0.18 … +0.62) |

So even at full precision Bark's lead over Ultra is meetings only. **A per-channel int8 encoder doesn't recover the
loss**: QInt8 per channel (`quantize_dynamic(..., weight_type=QInt8, per_channel=True)` on the fp32 encoders) is worse
than the shipped QUInt8 per-tensor recipe for both models, pooled over the six real sets 6.02 against 5.53 (Bark) and
6.35 against 5.83 (Ultra), and much worse with background speech (SVQ: Bark +4.3, Ultra +13.0). The full table is in
the JSON (`@pc` rows). A better int8 recipe for Ultra-family encoders remains open (#106 covers Ultra's joiner only).

**Plus and base** decode exactly from Conway's `.bark` format and convert the same way (they share one decoder and
joiner), but in sherpa-onnx int8 their encoders are as big as Pro's (652 MB). They are worse than Pro on every set
(Plus: LibriSpeech clean +0.44, other +1.11, FLEURS +1.52, VoxPopuli +0.56; base worse again) and worse than Ultra on
LibriSpeech and FLEURS-en (Plus +0.51 / +1.11 / +2.44).

## Speed and memory (Ryzen AI Max+ 395 host, shared)

Decode time per utterance, median of 5 pieces × 3 repeats of real LibriSpeech speech (`decode_speed.py`; features +
model, ms). Ultra, Bark and both Fluid builds took turns piece by piece in one process; 110M ran in its own.

| Engine | 2 threads: 5 / 10 / 20 s | × Ultra | 4 threads: 5 / 10 / 20 s | × Ultra |
|---|---|---|---|---|
| Parakeet Ultra | 343 / 647 / 1312 | 1.0 | 331 / 695 / 1472 | 1.0 |
| Bark Pro | 338 / 775 / 1522 | 0.99 / 1.20 / 1.16 | 351 / 584 / 1261 | 1.06 / 0.84 / 0.86 |
| Fluid, as published | 844 / 1309 / 2565 | 2.46 / 2.02 / 1.95 | 685 / 1014 / 1976 | 2.07 / 1.46 / 1.34 |
| **Fluid, int8-compute** | 268 / 573 / 1205 | **0.78 / 0.89 / 0.92** | 249 / 460 / 927 | **0.75 / 0.66 / 0.63** |
| Parakeet 110M | 82 / 198 / 381 | 0.24 / 0.31 / 0.29 | 128 / 168 / 415 | 0.39 / 0.24 / 0.28 |

Memory for one 27 s utterance (the longest the app decodes at once), 2 threads, in a fresh process (`memory.py`:
resident after load and peak, minus the process's baseline). "Lean" is ONNX Runtime's arena off (`--no-arena`), as the
app runs an engine on a phone it fits only that way (#47):

| Engine | Files | Load | Peak, arena on | Peak, lean |
|---|---|---|---|---|
| Parakeet Ultra | 671 MB | 1005 MB | 1570 MB | 1188 MB |
| Bark Pro | 671 MB | 950 MB | 1519 MB | 1246 MB |
| Fluid, as published | 299 MB | 410 MB | 778 MB | 687 MB |
| **Fluid, int8-compute** | 310 MB | 569 MB | 913 MB (0.58×) | 765 MB (0.64×) |
| Parakeet 110M | 137 MB | 219 MB | 560 MB | 382 MB |

The int8-compute build holds more after load than the published one (569 vs 410 MB): ONNX Runtime keeps the packed
weights in its own layout. Both Fluid builds still need under two thirds of Ultra's memory. Phones: speed ratios
have carried over from the host for int8-to-int8 comparisons before, but Fluid's 2/4-bit kernels are a different code
path from Ultra's int8 one, so the host ratio is an estimate until a phone run.

## Reproduce

```sh
VENV=$SCRATCH/venv-nemo tools/parakeet-ultra/setup.sh
for m in pro plus base; do $SCRATCH/venv-nemo/bin/python tools/bark/convert.py --work $SCRATCH/bark --model $m --pylib $SCRATCH/pylib; done
$SCRATCH/venv-fluid/bin/python tools/fluid/wrap.py --work $SCRATCH/fluid         # out/, out-int8compute/
# int8 files to $WORK/models/{bark-3-0-pro,bark-3-0-plus,bark-3-0,fluid-speech-mini}/; per-channel controls:
#   quantize_dynamic(<fp32>/encoder.onnx, <pc>/encoder.int8.onnx, weight_type=QInt8, per_channel=True), metadata copied
cd $WORK/harness-107
../venv/bin/python -m asrbench.make_bgspeech --work .. && ../venv/bin/python -m asrbench.make_bgspeech --work .. --svq
WORK=$WORK RESULTS=results-107 PARALLEL=4 THREADS=2 NICE=19 FLUID_INT8C=$SCRATCH/fluid/out-int8compute \
  BARK_FP32=<bark fp32 under int8 names> BARK_PC=<dir> ULTRA_PC=<dir> FLUID_REF=<FluidVoice's files + transcribe.py> \
  FLUID_PY=<python with onnxruntime 1.28, numpy, soundfile> ./run_107.sh
../venv/bin/python -m asrbench.report_107 --work .. --results results-107 --json 2026-10-bark-fluid.json
```

## Not verified, follow-ups

- **Fluid on an Arm phone** (speed and memory of the int8-compute build, Pixel 6a): the deciding measurement before
  any catalog change. It needs the build reachable by the app's speed bench, which means a (debug) catalog entry.
- If Fluid goes in: our re-packaged files would be hosted like Ultra's (new engines-repo release, NOTICE with
  FluidVoice's credit line, the review's draft NOTICE entry), with English-only routing.
- A better int8 recipe for Ultra-family encoders: both Ultra and Bark lose 0.5–1.2 points to int8; per-channel QInt8
  is worse, not better.
- Training data: neither model's is disclosed; VoxPopuli-train use is likely and legitimate, test leakage unproven.
