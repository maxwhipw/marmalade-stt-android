# Cohere Transcribe 2 Nano: a smaller quantisation without losing accuracy? (#230, 2026-12-19)

**Question.** The Nano ships as weight-only 8-bit MatMulNBits (engines repo v19, 568 MB), which #199 measured as
lossless against fp32. Can a 4-bit encoder make it smaller, leaner or faster on a phone with **no measurable
quality loss** on our own WER sets? If so, it ships instead (a new tag; v19 isn't published yet).

## Answer

**Yes, with a mixed 4/8-bit encoder (`q4c`).** A plain 4-bit encoder isn't quite lossless, but storing the 58
most exposed of its 298 layers in 8 bits is:

- **Accuracy:** on 1,850 clips in all 14 languages plus LibriSpeech, against the shipped 8-bit files, no set is
  clearly worse; pooled, WER −0.01 points (−0.11 … +0.08) and CER +0.02 (−0.09 … +0.13). Every per-set change
  (−0.36 … +0.27) has an interval that reaches 0. (For scale: #199's 8-bit files against fp32 moved each set by
  −0.27 … +0.08.)
- **Size:** encoder 268 MB instead of 415; download **420 MB instead of 568** (−26 %).
- **Pixel 6a** (`2026-12-nano-quant-6a/`): decode **0.91–0.93×** the shipped Nano's time, load 3.7 s instead of
  4.1, own memory **770–792 MB instead of 985–1024** (×0.77) with ONNX Runtime's arena, 627 without it.
- **What the memory buys.** Scaled the way `SpeedBudget.REFERENCE` is built (the Nano's row without the 180 MB
  process baseline, 1550 MB, times the ratio of own peaks in the same run, 792/1024 and 627/1024, plus the
  baseline again): about **1380 MB** with the arena, 1130 lean,
  cost about 1.02 (the Nano's 1.11 × 0.92). Under the recommender's rule (peak within 40 % of the RAM the phone
  reports) that is 3.4 GiB of RAM: **4 GB phones (about 3.6 GiB reported) would get the Nano**, which today needs
  a 6 GB phone. There they get Parakeet Ultra, Parakeet Japanese, Canary 1B v2 lean, Nemotron 3.5 or a turbo that
  doesn't fit (Korean) today. Lean it needs 2.8 GiB, at the edge of 3 GB phones. (The shipped files without the
  arena, about 1570 MB, don't reach 4 GB phones.)

The plain calibrated 4-bit encoder (`q4imx`, 232 MB) is a little smaller and faster still (decode 0.85–0.95×,
own memory 700–728 MB), but its three CJK sets pooled are +0.14 CER (+0.00 … +0.29), right at the edge of
measurable, so it doesn't meet the bar.

## Method

- **Files.** `tools/cohere2/export_onnx.py` re-made the fp32 export from the same snapshot (5c711e69); its
  `quantize.py` 8-bit output is byte for byte v19's files, so the variants start from exactly what ships.
  Variants change only the encoder (415 MB of v19's 568) and keep v19's 8-bit decoder and tokens:
  - `q4imx`: `tools/quant4/quant4.py --block 32 --imatrix`: symmetric 4-bit, least-squares scales rounded to
    bf16 (as Arm's KleidiAI kernels hold them), each block's error weighted by how strongly its input channels
    are driven on calibration audio (`tools/cohere2/calib.py`: 112 FLEURS test clips, 8 per language, none
    sharing a sentence with any test set, `calib_list.py`). 232 MB. The recipe Parakeet Ultra ships (#119).
  - `q4mse`: the same without calibration. 232 MB.
  - `q4b`: `q4imx` with `--eight` on the 10 layers where the encoder meets the rest: the subsampling projection
    (`/subsampler/linear`), the output projection (`/proj/linear`) and the cross-attention key and value
    projections of the decoder's 4 layers (`k_proj_24`–`27`, `v_proj_24`–`27`). 239 MB.
  - `q4c`: `q4b` plus the first and last two of the 24 conformer blocks (feed-forward, attention and pointwise
    convolution layers) in 8 bits: 58 of 298 layers. 268 MB. The regex is in "Reproduce".
  - (#199's `int4` was ONNX Runtime's own 4-bit quantiser on encoder and decoder: +0.18 mean, Greek and
    Vietnamese clearly worse. A 4-bit decoder saves only 30 MB, since the 67 MB embedding stays fp32.)
- **Scoring.** `tools/asr-bench`, the app's session (Silero VAD, pre-roll, gain), language set, verbatim, #199's
  16 sets (FLEURS in all 14 languages, 50–200 clips, plus LibriSpeech test-clean and test-other, 200 each: 1,850
  clips), CER for ja ko zh. Each variant against the shipped 8-bit files on the same clips, 95 % paired bootstrap
  (`asrbench.report_230`). Benchmark CPU: Ryzen AI Max+ 395 (AVX-512 VNNI), so no x86 int8 saturation; MatMulNBits
  at accuracy_level 4 quantises activations per block of 32 there as on Arm.
- **"No measurable loss"**: no set clearly worse (interval clear of 0 on the worse side) and the pooled WER and
  CER differences' intervals reaching 0. **The noise band**: the 8-bit files against fp32 in #199 moved every set
  by −0.27 to +0.08 points with no interval clear of 0; that's what "lossless" looked like there.

## Results

Each cell: the variant's error minus the shipped 8-bit files' in points (95 % paired bootstrap; `*` = clear of
0), and how many of the set's texts changed at all. `python -m asrbench.report_230 --work $WORK
--variants q4imx,q4b,q4c,q4mse` prints it.

| Set | n | shipped 8-bit | q4imx | q4b | q4c | q4mse |
|---|---|---|---|---|---|---|
| fleurs-en | 200 | 6.01 | -0.02 (-0.25 … +0.18), 26 changed | -0.04 (-0.28 … +0.17), 22 changed | -0.04 (-0.29 … +0.18), 20 changed | +0.02 (-0.22 … +0.27), 30 changed |
| ls-clean | 200 | 1.41 | -0.05 (-0.17 … +0.05), 15 changed | +0.00 (-0.15 … +0.16), 15 changed | -0.05 (-0.17 … +0.05), 16 changed | -0.05 (-0.15 … +0.00), 14 changed |
| ls-other | 200 | 4.11 | +0.00 (-0.30 … +0.37), 35 changed | +0.06 (-0.23 … +0.43), 30 changed | +0.03 (-0.24 … +0.39), 27 changed | -0.06 (-0.43 … +0.35), 32 changed |
| fleurs-es | 50 | 2.85 | -0.08 (-0.51 … +0.32), 6 changed | -0.08 (-0.51 … +0.32), 6 changed | -0.08 (-0.51 … +0.32), 6 changed | +0.25 (-0.44 … +1.18), 10 changed |
| fleurs-fr | 50 | 6.01 | +0.31 (-0.26 … +0.87), 10 changed | +0.39 (-0.16 … +0.92), 11 changed | +0.08 (-0.55 … +0.62), 10 changed | +0.08 (-0.68 … +0.68), 11 changed |
| fleurs-de | 50 | 4.70 | +0.00 (-0.25 … +0.25), 6 changed | +0.00 (-0.25 … +0.25), 6 changed | -0.17 (-0.67 … +0.27), 8 changed | +0.25 (+0.00 … +0.69), 8 changed |
| fleurs-it | 100 | 3.27 | +0.04 (-0.24 … +0.38), 8 changed | +0.08 (-0.24 … +0.51), 6 changed | -0.36 (-1.18 … +0.12), 9 changed | -0.08 (-0.34 … +0.12), 8 changed |
| fleurs-pt | 100 | 5.83 | +0.13 (-0.09 … +0.36), 16 changed | +0.04 (-0.09 … +0.18), 15 changed | +0.09 (-0.13 … +0.34), 16 changed | +0.13 (-0.09 … +0.38), 21 changed |
| fleurs-nl | 100 | 6.87 | +0.18 (-0.18 … +0.51), 18 changed | +0.27 (-0.05 … +0.62), 17 changed | -0.04 (-0.42 … +0.30), 12 changed | +0.35 (-0.14 … +0.97), 18 changed |
| fleurs-pl | 100 | 8.15 | -0.27 (-0.79 … +0.22), 28 changed | -0.05 (-0.55 … +0.44), 31 changed | +0.27 (-0.16 … +0.72), 27 changed | -0.05 (-0.52 … +0.38), 23 changed |
| fleurs-el | 100 | 8.70 | +0.18 (-0.05 … +0.46), 16 changed | +0.18 (-0.09 … +0.48), 20 changed | +0.18 (-0.04 … +0.47), 15 changed | +0.32* (+0.04 … +0.67), 20 changed |
| fleurs-ar | 100 | 5.14 | +0.06 (-0.17 … +0.29), 13 changed | +0.06 (-0.17 … +0.29), 11 changed | -0.17 (-0.45 … +0.06), 11 changed | -0.11 (-0.51 … +0.26), 13 changed |
| fleurs-vi | 100 | 6.54 | +0.13 (-0.06 … +0.33), 27 changed | +0.13 (-0.03 … +0.30), 25 changed | +0.09 (-0.06 … +0.26), 20 changed | +0.25* (+0.03 … +0.50), 23 changed |
| fleurs-ja (CER) | 200 | 3.74 | +0.22 (-0.01 … +0.45), 44 changed | +0.15 (-0.05 … +0.35), 40 changed | +0.07 (-0.11 … +0.24), 34 changed | +0.18 (-0.02 … +0.39), 43 changed |
| fleurs-ko (CER) | 100 | 4.68 | -0.06 (-0.20 … +0.04), 9 changed | -0.08 (-0.21 … +0.00), 6 changed | -0.10 (-0.23 … +0.00), 8 changed | -0.04 (-0.19 … +0.08), 10 changed |
| fleurs-zh (CER) | 100 | 10.22 | +0.21 (-0.11 … +0.58), 35 changed | +0.05 (-0.18 … +0.28), 37 changed | +0.05 (-0.19 … +0.28), 33 changed | +0.08 (-0.43 … +0.57), 46 changed |

| Variant | Pooled WER sets | Pooled CER sets | Sets clearly worse | Sets clearly better |
|---|---|---|---|---|
| q4imx | 5.20 → 5.24: +0.04 (-0.04 … +0.12), 13 sets | 5.29 → 5.43: +0.14* (+0.00 … +0.29), 3 sets | – | – |
| q4b | 5.20 → 5.26: +0.07 (-0.01 … +0.15), 13 sets | 5.29 → 5.36: +0.07 (-0.05 … +0.19), 3 sets | – | – |
| q4c | 5.20 → 5.18: -0.01 (-0.11 … +0.08), 13 sets | 5.29 → 5.31: +0.02 (-0.09 … +0.13), 3 sets | – | – |
| q4mse | 5.20 → 5.28: +0.08 (-0.01 … +0.18), 13 sets | 5.29 → 5.39: +0.10 (-0.05 … +0.25), 3 sets | fleurs-el, fleurs-vi | – |

Means of the 16 per-set differences: q4c −0.01 (range −0.36 … +0.27), q4imx +0.06, q4b +0.07, q4mse +0.10. For
scale, #199's 8-bit files against fp32 ranged −0.27 … +0.08 per set, none clear of 0.

- **Calibration matters**: without it (`q4mse`) Greek and Vietnamese are clearly worse, the pattern #199's
  4-bit build showed. With it (`q4imx`) no single set is, but the three CJK sets pooled are +0.14 CER, just at
  the edge (+0.00 … +0.29).
- **8 bits where the encoder meets the rest closes that.** `q4b` stores the subsampling projection, the output
  projection and the eight cross-attention key/value projections the decoder reads (10 of 298 layers) in 8 bits:
  CJK pooled +0.07, not significant, for 7 MB. `q4c` also keeps the first and last two of the 24 conformer
  blocks in 8 bits (58 layers): every pooled and per-set interval reaches 0 and the mean change is −0.01; its
  per-set changes (−0.36 … +0.27) are about as wide as the 8-bit-vs-fp32 ones, on both sides. 268 MB.

## Recommendation

**Ship `q4c` as the Nano's files instead of v19's.** v19 isn't published, so nobody has the old files: no
migration, no `previousFiles`. The steps, after Max's yes to the upload:

1. Engines repo: a new tag (v24 is free; v21 is set aside for the 2B 4-bit) with `encoder.onnx` = `q4c`
   (267,999,222 B, sha256 `03ab1664…9893`) and v19's `decoder.onnx` (152,201,422 B, `037de299…a7f6`) and
   `tokens.txt` (207,432 B, `21ab6cd6…0899`), uploaded under the catalog's `cohere-transcribe-2-nano-*` names.
   The file sits on the bench machine (`models/cohere-transcribe-2-0-nano-q4c/`); `quant4.py` with the
   "Reproduce" arguments makes it again.
2. Catalog: `cohere2Nano`'s tag and encoder line; `SpeedBudget.REFERENCE`'s Nano row (cost about 1.02, memory
   about 1380, lean 1130 × 1.23, from these runs, or a fresh pair of runs against Ultra with
   `summarize.py --kotlin`); a `RULES_VERSION` bump, since 4 GB phones then get the Nano; NOTICE and the licence
   screen are unchanged (same model, same licence); `tools/release/engine-urls.txt`; the harness's `APP_ENGINES`
   entry.
3. Drop v19 from the upload list.

The 4 GB change is a recommendation change, so it's worth Max knowing that it comes with the smaller file: a
4 GB phone in one of the languages the Nano is recommended for would switch from today's pick to the Nano.

## Not measured

- Live-session latency (sessions were off on the phone; decode time and memory decide it, and both went down).
- Text parity on the phone: on the bench's 4 LibriSpeech clips (about 145 words) both smaller files made 3 word
  errors against the shipped files' 2; no full Arm-against-x86 parity check like #199's was run.
- A real 4 GB phone: the fit follows from the recommender's memory rule and the 6a's own peaks.
- Phones other than the 6a, and the 8a. The memory scaling assumes the arena grows the same way on them.
- Clean mode (the app's default since #209): the comparison ran verbatim, as #199's; the encoder is the same in
  both modes, only the prompt differs.

## Reproduce

```sh
# the benchmark CPU, $WORK = the bench dir; the export venv as tools/cohere2/README.md
python tools/cohere2/export_onnx.py export --src $WORK/models/cohere-transcribe-2-0-nano-src --out fp32
python tools/cohere2/calib_list.py $WORK --per-language 8 > wavs.txt
python tools/cohere2/calib.py fp32/encoder.onnx wavs.txt imatrix.npz --threads 8
python tools/quant4/quant4.py fp32/encoder.onnx q4imx/encoder.onnx --block 32 --imatrix imatrix.npz
python tools/quant4/quant4.py fp32/encoder.onnx q4mse/encoder.onnx --block 32
B='subsampler/linear|proj/linear|[kv]_proj_2[4-7]'
python tools/quant4/quant4.py fp32/encoder.onnx q4c/encoder.onnx --block 32 --imatrix imatrix.npz --eight \
  "^/($B|(gate|up|down)_proj(_[1-3]|_4[4-7])?|[qkvo]_proj(_1|_2[23])?|pw[12](_1|_2[23])?)/MatMul\$"
# + v19's decoder.onnx and tokens.txt in each; then per variant and set group:
python -m asrbench.run --work $WORK --results results-230 --engine cohere-transcribe-2-nano --threads 8 \
  [--model-dir q4imx --variant q4imx] fleurs-en ls-clean ls-other ...
python -m asrbench.report_230 --work $WORK
# Phone: 2026-12-nano-quant-6a/README.md
```
