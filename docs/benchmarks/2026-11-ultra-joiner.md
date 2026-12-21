# Parakeet Ultra: a per-channel int8 joiner, November 2026 (#106)

#102 found that Parakeet v3's int8 recipe breaks TranscribePsy at the joiner: with one int8 scale per weight
matrix it dropped runs of words (39.9 % WER against 2.2 % on 30 LibriSpeech clips), and one scale per output
column matched fp32. Parakeet Ultra's joiner was made with the same recipe (`tools/parakeet-ultra/convert.py`,
release `v1`), and since #119 Ultra ships it beside the calibrated 4-bit encoder (release `v15`). This run asks
whether a per-channel joiner makes Ultra more accurate. `2026-11-ultra-joiner.json` next to this file holds every
statistic behind the tables.

## Recommendation

**Yes, but low priority: replace the joiner when Ultra's files next change, not as an update of its own.** The
per-channel joiner is as good as the fp32 joiner (paired against each other, every pooled group within 0.04 of
zero, or 0.28 on SVQ background speech, none significant), so it removes everything int8 costs at the joiner.
That turns out to be little: FLEURS in the other 24 languages pooled **−0.17** (13.43 → 13.26), Greek **−1.27**, Ukrainian **−0.51**, VoxPopuli German **−0.51**; English, VoxPopuli
and SVQ clean unchanged. SVQ with background speech goes **+0.78**, all of it from transcribing more of the
other voice (insertions 258 → 281, substitutions and deletions down), the same direction as fp32 Ultra in #114.
The file is 47 KB larger (6.40 MB against 6.36) and decodes in the same time. Ultra's per-tensor joiner is not
broken the way TranscribePsy's was: of the 0.71 points FLEURS still loses against fp32 Ultra (#114), the joiner
holds about 0.16; the 4-bit encoder (and possibly the int8 decoder) holds the rest.

## What the shipped joiner is

Inspected from the file: release `v1`'s `parakeet-ultra-joiner.int8.onnx` (sha256 `8ba94c69…`, 6 355 277 bytes) is
ONNX Runtime's dynamic quantization, `MatMulInteger` with **one QInt8 scale and zero point per weight matrix**
for all three: the encoder projection (1024 × 640, scale 0.0175), the prediction-network projection (640 × 640,
0.174) and the output layer (640 × 8198: 8192 tokens, blank, then TDT's 5 durations, 0.172). Re-quantizing the
fp32 export's `joiner.onnx` with `convert.py`'s recipe and the versions in `setup.sh` gives the same bytes, so the
per-channel file below comes from exactly the weights `v1` was quantized from.

Where one scale hurts (relative error of each output column's weights after the round trip):

| Matrix | Largest weight, median column / all | Per-tensor error, median column / worst |
|---|---|---|
| Encoder projection 1024 × 640 | 0.82 / 2.22 | 2.2 % / 3.0 % |
| Prediction projection 640 × 640 | 0.48 / 22.2 | **48 %** / 98 % |
| Output layer 640 × 8198 | 6.80 / 21.8 | 2.9 % / 16 % (the 2nd duration column) |

One column of the prediction projection reaches 22, so the median column gets only a few int8 levels. The output
layer's duration columns get 16–48 levels each. Per channel, every column gets its own scale.

## Files

| Joiner | How | Bytes | sha256 |
|---|---|---|---|
| Per tensor (shipped, `v1`) | `quantize_dynamic`, QInt8 | 6 355 277 | `8ba94c6919c17a6bd27368fb89533628a72ffc81d4acedebf3cdcb2cae331dbb` |
| **Per channel** | the same, `per_channel=True` | 6 402 684 | `afddfc3822e0555b08c7993fa584854ddbb19776cc3c1fd7bf0ba7160ca29880` |
| fp32 | `convert.py`'s `out/fp32/joiner.onnx` | 25 286 331 | `bc3008fe589aa8667e38080b52b7e661eda76ded4644ef79273446d2f0079123` |

`tools/parakeet-ultra/joiner.py` makes the per-channel file from the fp32 export (and, with `--per-tensor`, `v1`'s
file byte for byte). Encoder, decoder and tokens stay as shipped.

## Accuracy with the shipped 4-bit encoder

Every set #114 ran, decoded through the app's pipeline (`tools/asr-bench`: `run_114.sh` with each joiner as a
variant directory, `asrbench.report_114` with the shipped joiner as the base). WER normalised as `score.py`;
differences are paired bootstraps over utterances (2000 resamples), **bold** where the 95 % interval excludes 0;
Greek `<unk>` read as ς, as the app does. The base run reproduces #114's numbers for the calibrated b32 build
exactly.

Pooled (errors over words summed across a group's sets; each set resampled within itself):

| Pooled | Words | Shipped joiner | Per channel | fp32 joiner | Per channel − shipped | fp32 − shipped |
|---|---|---|---|---|---|---|
| English (5 sets) | 16783 | 4.82 | 4.77 | 4.78 | −0.05 (−0.17 … +0.08) | −0.04 (−0.15 … +0.08) |
| SVQ background speech | 2174 | 21.21 | 21.99 | 21.71 | **+0.78** (+0.05 … +1.56) | +0.51 (−0.41 … +1.43) |
| FLEURS, 24 other languages | 45717 | 13.43 | 13.26 | 13.27 | **−0.17** (−0.29 … −0.05) | **−0.16** (−0.28 … −0.03) |
| VoxPopuli de/es/fr/it | 10126 | 10.13 | 10.07 | 10.03 | −0.06 (−0.23 … +0.11) | −0.10 (−0.27 … +0.08) |

Per set (utterances whose text changed in brackets):

| Set | n | Shipped | Per channel | fp32 joiner | Per channel − shipped | fp32 − shipped |
|---|---|---|---|---|---|---|
| ls-clean | 200 | 1.26 | 1.14 | 1.17 | −0.12 (−0.25 … +0.00) (28) | −0.10 (−0.22 … +0.00) (25) |
| ls-other | 200 | 3.59 | 3.52 | 3.49 | −0.06 (−0.40 … +0.26) (32) | −0.09 (−0.43 … +0.22) (31) |
| ami-ihm | 200 | 8.91 | 8.74 | 8.74 | −0.18 (−0.58 … +0.22) (46) | −0.18 (−0.54 … +0.19) (44) |
| fleurs-en | 200 | 6.16 | 6.28 | 6.30 | +0.11 (−0.07 … +0.29) (43) | +0.13 (−0.06 … +0.33) (41) |
| vox-en | 100 | 5.30 | 5.25 | 5.30 | −0.05 (−0.30 … +0.25) (10) | +0.00 (−0.23 … +0.23) (9) |
| svq-bgspeech | 300 | 21.21 | 21.99 | 21.71 | **+0.78** (+0.05 … +1.56) (57) | +0.51 (−0.42 … +1.41) (58) |
| svq-clean | 300 | 6.16 | 6.07 | 6.11 | −0.09 (−0.43 … +0.22) (25) | −0.04 (−0.36 … +0.27) (24) |
| fleurs-es | 50 | 3.51 | 3.35 | 3.26 | −0.17 (−0.40 … +0.00) (8) | −0.25 (−0.64 … +0.00) (9) |
| fleurs-de | 50 | 5.46 | 5.37 | 5.37 | −0.08 (−0.39 … +0.17) (8) | −0.08 (−0.39 … +0.17) (8) |
| fleurs-fr | 50 | 7.40 | 6.86 | 6.78 | −0.54 (−1.25 … +0.07) (17) | **−0.62** (−1.30 … −0.07) (18) |
| vox-es | 100 | 6.09 | 6.13 | 6.06 | +0.04 (−0.21 … +0.32) (21) | −0.04 (−0.33 … +0.26) (22) |
| vox-de | 100 | 9.68 | 9.18 | 9.18 | **−0.51** (−1.01 … −0.11) (17) | **−0.51** (−1.01 … −0.11) (20) |
| vox-fr | 100 | 8.00 | 7.96 | 7.96 | −0.04 (−0.36 … +0.32) (21) | −0.04 (−0.36 … +0.32) (15) |
| fleurs-it | 100 | 3.76 | 3.88 | 3.84 | +0.12 (−0.24 … +0.51) (18) | +0.08 (−0.29 … +0.49) (20) |
| fleurs-pt | 100 | 5.87 | 5.79 | 5.83 | −0.09 (−0.22 … +0.00) (10) | −0.04 (−0.21 … +0.09) (9) |
| vox-it | 100 | 15.69 | 15.78 | 15.72 | +0.10 (−0.20 … +0.42) (25) | +0.03 (−0.24 … +0.34) (24) |
| fleurs-pl | 100 | 8.59 | 8.53 | 8.32 | −0.05 (−0.56 … +0.48) (24) | −0.27 (−0.81 … +0.28) (20) |
| fleurs-nl | 100 | 9.76 | 9.71 | 9.67 | −0.04 (−0.32 … +0.24) (21) | −0.09 (−0.34 … +0.14) (21) |
| fleurs-sv | 100 | 16.56 | 16.10 | 16.51 | −0.46 (−1.20 … +0.31) (40) | −0.05 (−0.89 … +0.81) (41) |
| fleurs-cs | 100 | 14.15 | 13.99 | 13.99 | −0.16 (−0.71 … +0.38) (32) | −0.16 (−0.74 … +0.39) (31) |
| fleurs-uk | 100 | 7.77 | 7.27 | 7.37 | **−0.51** (−0.91 … −0.19) (19) | **−0.41** (−0.80 … −0.10) (19) |
| fleurs-ru | 100 | 8.68 | 8.63 | 8.63 | −0.05 (−0.30 … +0.21) (17) | −0.05 (−0.31 … +0.20) (16) |
| fleurs-fi | 100 | 13.19 | 12.94 | 13.26 | −0.25 (−0.93 … +0.39) (23) | +0.06 (−0.54 … +0.67) (27) |
| fleurs-ro | 100 | 13.21 | 13.00 | 13.04 | −0.21 (−0.73 … +0.30) (37) | −0.17 (−0.67 … +0.34) (38) |
| fleurs-el | 100 | 23.96 | 22.69 | 22.64 | **−1.27** (−2.22 … −0.23) (81) | **−1.31** (−2.24 … −0.35) (80) |
| fleurs-hu | 100 | 16.25 | 15.94 | 15.94 | −0.31 (−0.90 … +0.28) (40) | −0.31 (−0.92 … +0.32) (40) |
| fleurs-bg | 100 | 10.45 | 10.75 | 10.65 | +0.29 (−0.24 … +0.78) (29) | +0.19 (−0.28 … +0.62) (28) |
| fleurs-hr | 100 | 13.15 | 13.09 | 13.20 | −0.05 (−0.50 … +0.38) (35) | +0.05 (−0.37 … +0.49) (33) |
| fleurs-da | 100 | 20.98 | 21.08 | 21.08 | +0.10 (−0.59 … +0.83) (52) | +0.10 (−0.63 … +0.87) (53) |
| fleurs-et | 100 | 17.69 | 17.56 | 17.44 | −0.12 (−0.94 … +0.62) (32) | −0.24 (−0.96 … +0.44) (28) |
| fleurs-lv | 100 | 24.33 | 24.33 | 24.51 | +0.00 (−1.06 … +1.02) (66) | +0.17 (−0.85 … +1.18) (69) |
| fleurs-lt | 100 | 19.27 | 19.39 | 19.44 | +0.11 (−0.51 … +0.74) (45) | +0.17 (−0.59 … +0.93) (45) |
| fleurs-mt | 100 | 19.49 | 19.44 | 19.71 | −0.04 (−0.64 … +0.50) (67) | +0.22 (−0.34 … +0.83) (65) |
| fleurs-sk | 100 | 10.76 | 10.86 | 10.81 | +0.10 (−0.39 … +0.65) (27) | +0.05 (−0.48 … +0.64) (28) |
| fleurs-sl | 100 | 23.28 | 22.84 | 22.30 | −0.44 (−1.27 … +0.30) (54) | −0.98 (−2.21 … +0.00) (54) |

- Significantly better on 3 sets (Greek, Ukrainian, VoxPopuli German) and in the FLEURS pool, worse only on SVQ
  background speech.
- **Per channel against fp32**, paired directly: pooled English +0.01, FLEURS +0.01, VoxPopuli −0.04, SVQ
  background speech −0.28 (fp32 better), none significant; 3 single sets of 35 differ significantly, both ways
  (Polish −0.22, Swedish +0.41, Maltese +0.27 for fp32), about what chance gives at this many sets.
- **SVQ background speech**, counted with jiwer over the normalised text: substitutions / deletions / insertions
  176 / 27 / 258 with the shipped joiner, 172 / 25 / 281 per channel, 172 / 25 / 275 with fp32. The more faithful
  joiner writes down a little more of the radio or TV in the background and gets the speaker's own words slightly
  more often right; #114 found the same of fp32 Ultra against int8.

## Accuracy with the int8 encoder (`v1`, what phones that skipped #119's update run)

The same three joiners beside `v1`'s int8 encoder (harness engine `parakeet-ultra-int8`), against `v1` as shipped:

| Pooled | Words | `v1` | Per channel | fp32 joiner | Per channel − `v1` | fp32 − `v1` |
|---|---|---|---|---|---|---|
| English (5 sets) | 16783 | 5.34 | 5.32 | 5.33 | −0.02 (−0.15 … +0.11) | −0.01 (−0.13 … +0.11) |
| SVQ background speech | 2174 | 18.54 | 19.00 | 19.00 | +0.46 (−0.46 … +1.52) | +0.46 (−1.20 … +2.16) |
| FLEURS, 24 other languages | 45717 | 16.79 | 16.57 | 16.58 | **−0.21** (−0.35 … −0.07) | **−0.21** (−0.36 … −0.07) |
| VoxPopuli de/es/fr/it | 10126 | 10.51 | 10.37 | 10.41 | −0.14 (−0.32 … +0.03) | −0.10 (−0.30 … +0.09) |

Per set, significantly better: Romanian **−1.19**, Greek **−1.90**, Croatian **−0.79**; nothing significantly worse
(all sets in the JSON). The same small gain as with the 4-bit encoder; it changes nothing about #119's choice.

## Decode time

`asrbench.decode_speed` on a 16-core Ryzen AI Max+ 395 (4 threads, `fleurs-en` speech cut to 5 / 10 / 20 s, 5
pieces × 3 decodes, variants in turns), with the shipped 4-bit encoder; median ms per decode (features + model):

| Joiner | 5 s | 10 s | 20 s |
|---|---|---|---|
| Shipped (per tensor) | 3 + 130 | 5 + 237 | 11 + 483 |
| Per channel | 3 + 128 (0.98×) | 5 + 235 (0.99×) | 10 + 488 (1.01×) |
| fp32 | 3 + 131 (1.01×) | 6 + 244 (1.03×) | 11 + 503 (1.05×) |
| Shipped, encoder + one decoder step only | 3 + 127 (0.97×) | 5 + 234 (0.99×) | 11 + 488 (1.01×) |

The encoder with a single decoder step takes as long as the whole decode, so the decoder and joiner loop is lost
in the noise here: which joiner runs doesn't change the decode time. No phone run: on the phone the encoder's share
is just as dominant, and the per-channel file runs the same `MatMulInteger` operators with per-column zero points.

## Not done

- No phone run (see above) and no live-session timing: the joiner's cost is too small to show.
- The int8 decoder (`v1`, per-tensor too) was not swapped. Its weights quantize with 1–4.5 % error per matrix,
  without the joiner's outlier column, so a per-channel decoder is unlikely to move much; an fp32-decoder run
  would show it for the cost of another `run_114.sh` variant.
