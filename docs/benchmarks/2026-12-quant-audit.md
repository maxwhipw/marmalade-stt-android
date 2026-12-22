# Can the shipped engines be smaller or better quantized? Inventory, and Nemotron 3.5 end to end (#267, stage 1, 2026-12-22)

**Question.** Every engine should ship in the smallest and fastest form that keeps its accuracy. What do today's
files hold, where would a better quantization change something for users, and does it work for the first engine on
that list, Nemotron 3.5 (the pick for Hindi on every phone, and for Arabic and Vietnamese on small ones)?

## Answer in short

- **Nemotron 3.5 loses accuracy at 4 bits, but a better 8-bit build beats today's files.** The winner (`D`) stores
  every linear layer as 8-bit `MatMulNBits` with one scale per 128 weights. Today's int8 has one scale per weight tensor.
- **Accuracy, `D` minus shipped** (3,450 clips, 12 languages): pooled WER **−0.40** (95 % −0.54 … −0.26), pooled CER
  **−0.56** (−0.91 … −0.24). Hindi −0.44, Arabic −0.44 and Vietnamese −0.56, each clear of 0. Clearly better in 7 of 18
  sets, clearly worse in none.
- **Cost on a Pixel 6a:** decode time 0.96× (0.91–1.05 over six runs), end of speech to Final 0.88–0.97×, own peak
  memory 801–862 MB instead of 1,274–1,331, download 661 MB instead of 682. **It loads slower:** about 4.6 s instead of
  3.4 s in the bench service.
- **The memory drop is the file format, not the quantization.** Today's files are `.ort`, which peaks about 520 MB
  higher while loading (#78 measured that, and it was accepted for the faster load). The same int8 weights as `.onnx`
  need 768 MB, a little less than `D`.
- **No phone newly fits Nemotron.** This is an accuracy win at about the same size, not the smaller engine the ranking
  hoped for.
- **A 4-bit build with 8-bit edges (`B`) comes close:** 467 MB to download, pooled WER +0.16 (−0.00 … +0.32), CER +0.02.
  It fails the rule on two more empty texts, and it decodes 1.07–1.15× slower.

## What ships today

Stored weights by precision, in MB, read from the files (`tools/quant4/inventory.py`). "Per tensor" is
`quantize_dynamic` with QUInt8 and one scale per weight tensor, the recipe that cost Parakeet Ultra 4 points outside
English (#114).

| Engine | Download | Main weights | Left in fp32 | Already settled |
|---|---|---|---|---|
| Nemotron 3.5 | 682 | encoder int8 per tensor 613 | positional table 41 | this report |
| GigaAM Multilingual | 809 | encoder int8 per tensor 771 | 2 | int8 within 0.1 of fp32 on 50 clips each of ru kk uz (#207) |
| Omnilingual | 366 | int8 per tensor 313 | front-end Conv 50 | int8 loses nothing against fp32 ([stage 2](2026-12-quant-omnilingual.md)) |
| Qwen3-ASR | 987 | decoder int8 597 + embedding 156, encoder int8 175 | conv front-end 44 | an uncalibrated 4-bit decoder loses 0.5–6.7 CER (#50) |
| Whisper turbo | 1037 | encoder int8 642, decoder layers 92 | LM head 266, Conv 22 | 4-bit adds runaways; an 8-bit LM head saves 114 MB at the same accuracy, not shipped (#55) |
| Parakeet Japanese | 656 | int8 per tensor 610 | positional table 41 | – |
| Canary 1B v2 | 666 | encoder 4-bit 405 + scales 101, decoder int8 135 | small | done (#114, #117) |
| Parakeet Ultra | 402 | encoder 4-bit 304 + scales 76 | small | done (#119); a per-channel joiner is ready (#179) |
| Cohere Nano | 420 | encoder 4/8-bit 219 + scales 46, decoder 8-bit 76 | embedding 67 | done (#230) |
| GigaAM v4 | 242 | int8 per tensor 237 | 1 | – |
| Canary 180M | 207 | int8 183 | positional table 21 | #117 |
| X-ASR | 168 | int8 149 | embedding 10 | – |
| Parakeet 110M | 137 | int8 per tensor 110 | positional table 21 | – |
| kulak | 43 | int8 (from the catalog, file not opened) | – | too small to matter |

The ranking by what a win changes for users, and the decision rule, were posted on #267 before any result. The order:
Nemotron 3.5, GigaAM Multilingual, Omnilingual, Qwen3-ASR, Parakeet Japanese, turbo's LM head, Ultra's joiner, then the
stored positional tables of Canary 180M and Parakeet 110M.

## The rule

Baseline: the shipped int8 weights, decoded again on the same clips. "Lossless" needs all of:

1. no set's 95 % interval wholly above 0;
2. the pooled WER and pooled CER intervals reaching 0 or below;
3. for Hindi, Arabic and Vietnamese, over 400 clips each, an interval that ends at +1.0 or lower;
4. no more empty, runaway or wrong-script texts than the baseline;
5. the phone agreeing with the host.

Shipping also needs at most 1.05× the shipped decode time and a lower peak memory on the Pixel 6a.

## Candidates

All come from the fp32 export of the same model and chunk size. Requantized with the publisher's recipe, that export
reproduces our three shipped files byte for byte. The decoder, joiner and tokens stay as shipped.

| Build | Encoder | MB | Pooled WER | Pooled CER | Decode × shipped | Own memory, MB | Verdict |
|---|---|---|---|---|---|---|---|
| shipped | int8 per tensor, `.ort` | 658 | 12.64 | 12.93 | 1 | 1,274–1,331 | |
| the same weights, `.onnx` | int8 per tensor | 658 | – | – | 1.00, 1.01 | 766–770 | format control |
| `A` | calibrated 4-bit, blocks of 32 | 387 | +0.49 (+0.32 … +0.67) | +1.99 (+1.45 … +2.54) | 1.04, 1.04 | 596–599 | **loses accuracy** |
| `B` | `A` with 8-bit edges (47 of 267 layers) | 442 | +0.16 (−0.00 … +0.32) | +0.02 (−0.33 … +0.37) | 1.07, 1.15 | 655–688 | fails: empty texts 1 → 3, too slow |
| `C` | 4-bit only in the feed-forward layers of blocks 2–21 | 526 | not run | not run | 1.15, 1.23 | 798–817 | dropped: too slow |
| **`D`** | **8-bit everywhere, blocks of 128** | **636** | **−0.40 (−0.54 … −0.26)** | **−0.56 (−0.91 … −0.24)** | **0.96 (0.91–1.05)** | **801–862** | **passes, and is better** |

`C` and `D` were added after `A` failed and before `B` was scored. `D` was then dropped for saving no memory over
`.onnx`, and brought back once the fp32 reference showed how much the shipped files lose, before any accuracy result for
`D`. So `D` is not the first build tried. Its gains follow fp32's, though: the same languages, a little smaller.

## Results

Variant minus shipped, in points; `*` = the 95 % paired interval is clear of 0. Texts as the app shows them, scored as
`EngineQuality.SCORES` is. `2026-12-quant-audit.json` has every interval. The fp32 reference ran on some sets only; its
Hindi, Arabic and Vietnamese figures are for the 300 added clips of the 400.

| Set | n | Shipped | A | B | D | fp32 |
|---|---|---|---|---|---|---|
| FLEURS Hindi | 400 | 15.25 | +0.38 | +0.04 | **−0.44\*** | −0.81\* |
| FLEURS Arabic | 400 | 11.09 | +0.36 | −0.07 | **−0.44\*** | −0.53\* |
| FLEURS Vietnamese | 400 | 15.24 | +0.38 | +0.21 | **−0.56\*** | −0.66\* |
| SVQ Hindi | 100 | 17.62 | +0.22 | +0.00 | −0.45 | – |
| LibriSpeech clean | 200 | 2.82 | +0.19 | +0.19 | −0.05 | +0.02 |
| LibriSpeech other | 200 | 7.11 | +0.96\* | +0.40 | −0.34 | −0.25 |
| FLEURS English | 200 | 7.77 | +0.64 | +0.22 | +0.07 | −0.42 |
| AMI | 200 | 12.72 | +1.48\* | +0.92 | −0.32 | – |
| FLEURS Spanish | 50 | 7.03 | −0.33 | −0.58 | +0.08 | – |
| FLEURS German | 50 | 9.45 | +1.33 | +0.41 | +0.25 | – |
| FLEURS French | 50 | 10.96 | +0.90 | +0.30 | −0.23 | – |
| FLEURS Turkish | 400 | 15.30 | +0.14 | −0.11 | **−0.58\*** | – |
| FLEURS Norwegian | 100 | 23.69 | +1.28\* | +0.87 | **−1.33\*** | – |
| FLEURS Japanese (CER) | 200 | 14.42 | +1.71\* | +0.37 | −0.35 | −0.65\* |
| FLEURS Chinese (CER) | 100 | 21.27 | +4.20\* | −0.24 | **−0.95\*** | −1.29\* |
| AISHELL-1 (CER) | 200 | 15.25 | +5.75\* | −0.27 | −0.77 | −2.58\* |
| FLEURS Korean (CER) | 100 | 8.87 | +0.27 | −0.04 | **−0.67\*** | −0.74\* |
| Zeroth-Korean (CER) | 100 | 4.96 | +0.05 | −0.31 | −0.47 | – |

- **Unlike Parakeet Ultra, 4-bit is worse here than the coarse int8.** Keeping 8 bits at the subsampling output, the
  language prompt's projection and the first and last two blocks removes the loss in Chinese, and most of it elsewhere.
- **On the phone** (60 Hindi, 30 Arabic and 30 Vietnamese clips, the same WAVs on both), `D`'s WER differs from its own
  host texts by −0.10 (−0.83 … +0.56), the shipped files' by +0.14 (−0.59 … +0.88). `D` minus shipped on the phone is
  −0.38 (−1.00 … +0.24): too few clips to confirm the gain there, but no sign that Arm's kernels lose it.
- **8-bit layers in blocks of 32 look slow on Arm.** `B` and `C` mix them in and decode slower than both the all-4-bit
  build and `D`. A `B` with its 8-bit layers in blocks of 128 might close that gap; it wasn't built.

## What shipping `D` would take

1. A new engines-repo tag with the encoder (636,213,538 B, sha256
   `eff2050636d0fc583bdc6baf6c0b22bae9b48268a30a7d5d4034a59f840eec53`) and release `v5`'s decoder, joiner and tokens. The
   upload needs Max's yes.
2. A choice of format. As `.onnx`, `D` loads about 1.2 s slower than today's `.ort` in the bench service and peaks about
   470 MB lower. An `.ort` copy of `D` wasn't made or measured.
3. The catalog entry with today's files as `previousFiles`, new `SCORES` for Hindi, Arabic and Vietnamese, and a
   `SpeedBudget` row. The present row (960 MB) comes from the `.onnx` files; scaled from the same runs, `D` would be about
   1,040 MB. The recommender snapshot wasn't run.

## Not verified

- Any phone but the Pixel 6a. The bench service runs outside the foreground app's cores, so ratios hold and absolute
  times don't.
- `D` without ONNX Runtime's memory arena, and in long dictation.
- The other engines: what they hold is measured, whether a better quantization helps them is not.

## Reproduce

The fp32 export is `csukuangfj2/sherpa-onnx-nemotron-3.5-asr-streaming-0.6b-1120ms-2026-06-11` at commit
`1ecc0a04c7658b6be62b97051fd21f67421392e8`:

| File | sha256 |
|---|---|
| `encoder.data` | `7584f85df76bc9ae6fbdfa53aa8d97b07a842525d1c501d536d77fd9e4f57ac7` |
| `encoder.onnx` | `7f6b9d121818aff3746153719afdaaa0c1063dc2bf8e49b1039efdeb76df3b1b` |
| `decoder.onnx` | `f9c59ee6fa130bc2ba349dbcbba7c74a4a960a98d4196295ba4e8e5d6bde6b68` |
| `joiner.onnx` | `a6bd74c0a31cbde0da0368c1e29d171752108c7ad1231630e079a7d97ceee6f0` |

```sh
# D, the winner (onnx 1.22.0, onnxruntime 1.28.0; no calibration)
python tools/quant4/quant4.py fp32/encoder.onnx D/encoder.int8.onnx --block 128 --eight '.'
# A and B
python tools/quant4/calib_nemotron.py list $WORK > clips.tsv
python tools/quant4/calib_nemotron.py run fp32/encoder.onnx clips.tsv imatrix.npz
python tools/quant4/quant4.py fp32/encoder.onnx A/encoder.int8.onnx --block 32 --imatrix imatrix.npz
python tools/quant4/quant4.py fp32/encoder.onnx B/encoder.int8.onnx --block 32 --imatrix imatrix.npz --eight \
  '^/(pre_encode/out|prompt_kernel/prompt_kernel\.[02]|pre_encode/conv/conv\.[36]/Conv|layers\.(0|1|22|23)/.*)/MatMul$'
# the shipped decoder, joiner and tokens beside each encoder; then per build, on the benchmark CPU
E=nemotron-3-5-streaming-1120ms
python -m asrbench.run --work .. --results results-267 --engine $E <sets>
python -m asrbench.run --work .. --results results-267 --engine $E --model-dir D --variant D <sets>
python -m asrbench.report_181 --work .. --results results-267 --probe $PROBE --engines $E,$E/@D fleurs-tr-400
python -m asrbench.report_267 --work .. --results results-267 --engine $E --variants D --offered hi,ar,vi <sets>
```

The benchmark CPU is a Ryzen AI Max+ 395 (AVX-512 VNNI, so its int8 kernels don't saturate). The added clips
(`fleurs-<lang>-x267`) are 300 FLEURS test clips per language, drawn with seed 267 from those outside the harness's sets
and sharing no sentence with the calibration clips. Phone runs are in `2026-12-quant-audit-6a/`: `c267*` for speed and
memory (4 threads, first decodes, two seeds per comparison), `p267*` for the parity texts. The builds appear there as
`nemotron-q4-a` to `-d`, and as `-x` for the shipped weights in `.onnx`.
