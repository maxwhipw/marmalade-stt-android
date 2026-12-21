# Partial retraining for faster, lighter STT engines: where the time goes on a Pixel 6a, and what to retrain (#115), October 2026

marmalade-tts-android retrained a small part of a TTS model (a 3.4M-parameter student in place of Kitten's ALBERT
text encoder, the rest frozen) and got a faster, smaller engine with unchanged WER. This spike asks whether a
partial retrain could do the same for Parakeet Ultra and Canary 1B v2, starting from a profile on the phone.

## Answers

1. **What dominates on the phone.** For **Parakeet Ultra** the encoder is 90–93 % of every decode at every length
   (2.5–27 s); decoder plus joiner are 5–8 %, features and search ≤ 2 %. Inside the encoder, each of the 24 layers is
   3.8 % and the subsampling front end 8 %. For **Canary 1B v2** the *decoder* is 63–71 % at every length: it
   recomputes the cross-attention keys and values over every encoder frame at every token (42 % of
   decoder time) and dequantizes its 16,384 × 1,024 output table at every token (21 %).
2. **Candidates:**
   - (a) **Joiner / vocabulary: no.** Ultra's whole joiner is 2–4 % of a decode, its 8k-token projection 2 %.
     Restricting the vocabulary per language could save at most that.
   - (b) **Encoder layer drop + distillation of the layers above: possible, not lossless yet.** Without any
     retraining, one layer from 1–18 costs English at most ~1 point (LibriSpeech other +0.7–1.1 for layers 6–9, less
     elsewhere), but Polish pays a significant 1–3.5 points for 13 of them, and drops compound: the best 4-layer set costs English +0.5–1.8 and Polish +3.5. A first
     label-free heal (only the four layers after the gaps, 3.6 h of English audio, on the CPU while the GPU was
     taken) recovers about half of the English loss (LibriSpeech other +1.77 → +0.98) and some Polish (+3.5 → +2.6),
     but not Italian or Russian. Each layer dropped saves about 3.5 % of Ultra's decode time and 25 MB of download and memory.
   - (c) **Subsampling front end: no as a partial retrain.** The front end is 8 % of Ultra's encoder (4.5 % of
     Canary's), so retraining only it can't win more than that. A lower frame rate for the layers above it (NeMo's
     mid-encoder `reduction`) changes what the joiner and decoder see, so it needs transcribed data, a TDT-loss
     fine-tune of everything above the cut, and the decoder and joiner: a full fine-tune in all but name.
   - (d) **Canary's decoder export, no retraining at all: yes.** The output projection rewritten to int8 on the same
     weights (`tools/canary-1b-v2/logits_rewrite.py`) decodes **about 0.8× the time on the 6a** (0.76–0.87
     depending on how its two runs are paired with the shipped file's) with identical text on the phone's clips, and on the host 333 of 340 FLEURS/LibriSpeech
     transcripts identical, WER within ±0.08 points. Computing the cross-attention keys and values once per
     utterance instead of per token is exact math and, from the measured node times, would take the decoder from
     12.2 to 6.6 s on a 27 s utterance. Both together: about **0.6–0.7× Canary's decode time** (17.4 → ~10.3 s at
     27 s, 6.0 → ~4.0 s at 11 s, 2.7 → ~1.9 s at 5 s). Canary 180M Flash's decoder has the same structure.
3. **Training needs** (only for (b); (d) needs none): see "What a real retrain would need".
4. **Recommendation: the Canary decoder export first, as a child of its own** (no training, lossless by
   construction for the K/V part, ~0.6–0.7× Canary's decode time, both Canary engines). **For Ultra, a layer-drop child only
   with a multilingual distillation budget**: four layers are worth ~14 % of Ultra's decode time and 100 MB, and
   reaching "no measurable loss" in all 25 languages needs multilingual audio and an estimated 15–35 GPU-hours
   (above this spike's budget: a decision to make before a child starts). The next cheap step is one ~1 GPU-hour heal of all the
   layers above the cut, ready to run (`heal.py`, "Reproduce"), to see whether more data closes the English gap.

## Where the time goes (Pixel 6a)

The app's own build and decode path: the debug speed bench (`tools/speed-bench`) with the new `cpu-profile` tuning,
which turns on ONNX Runtime's profiler and writes one trace per graph (sherpa patch 0010), summarised by
`tools/speed-bench/ort_profile.py`. 4 threads, LibriSpeech clips of 2.5, 5.0, 11.0, 19.6 and 27.2 s, a warm-up
decode and 3 timed decodes each, no listening sessions. Medians; ms. "Outside ORT" is the bench's decode time minus
the three graphs' run times: features, search and glue.

**Parakeet Ultra** (int8, the shipped files):

| Clip | Encoder | Decoder (runs) | Joiner (runs) | Decode | Outside ORT | Encoder share |
|---|---|---|---|---|---|---|
| 2.5 s | 465 | 27 (17) | 13 (18) | 514 | 6 | 90 % |
| 5.0 s | 900 | 24 (26) | 25 (30) | 966 | 11 | 93 % |
| 11.0 s | 1742 | 60 (60) | 55 (63) | 1879 | 23 | 93 % |
| 19.6 s | 2732 | 131 (100) | 106 (105) | 2970 | 40 | 92 % |
| 27.2 s | 4023 | 131 (102) | 124 (111) | 4344 | 55 | 93 % |

- Encoder by part: subsampling front end (`pre_encode`) 8.0 %, the 24 layers 91.9 % (3.8–3.9 % each). By operator:
  int8 MatMuls 48 % (`DynamicQuantizeMatMul` + `MatMulIntegerToFloat`), int8 convolutions 25 % (the front end and
  the conformer conv modules), fp32 attention products 8 %.
- The encoder's cost is close to linear in length (≈150 ms per second of audio): attention's quadratic part is
  small up to the 28 s cap.
- Joiner: 1 ms per call, 70 % of it the 640 → 8,198 output projection. Decoder (the LSTM prediction net): 1.0–1.3 ms
  per emitted token, 0.8 ms of it the two LSTM layers.

**Canary 1B v2** (int8, the shipped MatMul-only files):

| Clip | Encoder | Decoder (steps) | Decode | Outside ORT | Encoder share |
|---|---|---|---|---|---|
| 2.5 s | 537 | 1181 (26) | 1726 | 6 | 31 % |
| 5.0 s | 1002 | 1701 (33) | 2708 | 9 | 37 % |
| 11.0 s | 1974 | 3989 (60) | 6005 | 20 | 33 % |
| 19.6 s | 3691 | 9001 (100) | 12758 | 35 | 29 % |
| 27.2 s | 5259 | 12157 (107) | 17446 | 51 | 30 % |

The encoder: front end 4.5 %, 32 layers of 3.0 % each; fp32 convolutions 30 % (the MatMul-only export keeps them
fp32 for accuracy, #109). The decoder, by role (`tools/partial-retrain/canary_decoder_split.py`), per step:

| Role | ms per step | Share | What it is |
|---|---|---|---|
| Cross-attention K/V | 34.8 | 42 % | 16 int8 projections of the encoder states, `(1, T, 1024)`, recomputed at every step although they depend only on the audio |
| Logits | 17.9 | 21 % | a `DequantizeLinear` of the whole 16,384 × 1,024 uint8 output table at every step (6.9 ms), then an fp32 MatMul (11.1 ms) |
| Other | 13.6 | 16 % | attention products, softmax, layer norms, reshapes |
| One-token projections | 10.2 | 12 % | the decoder's real per-token work |
| Self-attention K/V | 7.3 | 9 % | K/V over all tokens so far, recomputed each step from the cached hidden states |

The cross-attention part grows with the audio (T) *and* the number of tokens, so Canary's cost rises faster than
linearly with length: 5.6 s of the 12.2 s decoder time at 27 s. The profiler costs time of its own (Canary +2–8 %,
Ultra up to +20 % on 5–11 s clips, against unprofiled turns of the same run); the shares are what these tables are
for.

## (d) Canary's decoder, without retraining

**The logits rewrite, measured.** `logits_rewrite.py --mode int8` feeds the same uint8 table to `MatMulInteger`
with a per-step activation quantization, as every other projection of the file already does; it computes
(W · xᵀ)ᵀ against the stored orientation, so no transposed copy is stored. For the phone it was padded to the
catalog size (`--pad-to-source`: the installer checks sizes) and swapped in place of the installed decoder, then
the original restored (sha256 checked).

Run order: shipped, shipped, int8, shipped, int8, shipped (then one profiled int8 run).

| 6a, 4 threads | 5.0 s | 11.0 s | 19.6 s | 27.2 s | Geometric mean |
|---|---|---|---|---|---|
| shipped decoder (4 runs) | 2519 | 5759 | 13011 | 18979 | |
| int8 logits (2 runs) | 2136 | 4649 | 11246 | 17570 | |
| 1st int8 run ÷ the shipped runs before and after it | 0.82 | 0.79 | 0.76 | 0.75 | **0.78** |
| 2nd int8 run ÷ the shipped runs before and after it | 0.83 | 0.83 | 0.90 | 0.86 | **0.85** |

The phone warmed during the runs (battery 34 → 38 °C, thermal status 1), which is why the later turns are slower
for both files; dividing by the neighbours on both sides takes that drift out. Against only the next shipped run
the ratios are 0.76 and 0.84. Text: identical on all 4 clips. In its profile the logits path fell
from 17.9 to 4.0 ms per step.

Host accuracy (asr-bench, the app's VAD pipeline, Ryzen AI Max+ 395, exact int8; paired against the shipped decoder
on the same run): LibriSpeech test-other 60 clips 4.59 → 4.59, FLEURS de 5.88 → 5.96, fr 7.16 → 7.24, pl 8.03 →
8.03, ru 10.37 → 10.45, it 6.05 → 6.05; every 95 % interval includes 0 (three sets are identical, the other
three's upper bounds are +0.26 to +0.35); 333 of 340 transcripts identical. On random encoder states the largest
logit difference over four steps was 0.59. The fp32 variant (`--mode fp32`) differs by 6e-5, but it is 67 MB larger
and, from the profile, would save only the 6.9 ms per step of the dequantization (not measured).

**The cross-attention K/V, projected.** In the export (`tools/canary-1b-v2/export.py`, NeMo's TransformerDecoder)
the decoder takes the encoder states at every step and projects them to each layer's keys and values again.
Projecting them once per utterance, in the encoder graph or a third small graph, and passing them to the decoder
(sherpa-onnx's Whisper path already works this way: `n_layer_cross_k/v`) gives the same numbers in a different
order. From the measured node times, with one step's cross K/V paid once:

| 6a, decoder ms | 2.5 s | 5.0 s | 11.0 s | 19.6 s | 27.2 s |
|---|---|---|---|---|---|
| shipped | 1181 | 1701 | 3989 | 9001 | 12157 |
| cross K/V once (projected) | 1035 | 1371 | 2747 | 5269 | 6594 |
| + int8 logits (4.0 ms per step, projected) | 692 | 933 | 1959 | 3953 | 5031 |
| whole decode, both (projected) | 1.24 s (0.72×) | 1.94 s (0.72×) | 3.95 s (0.66×) | 7.68 s (0.60×) | 10.34 s (0.59×) |

The last row adds the encoder and the "outside ORT" time of the profiled turn, against its decode time. It needs a sherpa-onnx patch to the
Canary model (new decoder inputs, one more graph run per utterance) and a re-export; no weights change. A real
key/value cache for the self-attention would take most of the remaining 7.3 ms per step too. Canary 180M Flash's
k2-fsa decoder has the same per-step projections of the encoder states (16 nodes fed by `enc_states`) and the
same `DequantizeLinear` in front of its logits; its share was not measured on the phone, but its host decode time
already grows faster than linearly (#102: 715 / 1843 / 5699 ms at 5 / 10 / 20 s on 2 threads).

## (b) Ultra: dropping encoder layers

`tools/partial-retrain/ultra_layers.py` loads Ultra in NeMo (the v3 graph with Moondream's weights, as
`tools/parakeet-ultra/convert.py`), removes layers with no retraining, and decodes the same clips with NeMo's greedy
TDT on features computed once. That is not the app's pipeline (no VAD, fp32, batched), so read it as a paired map
against the full model on the same decoder, not as app WER. Sets: LibriSpeech test-other, AMI headset and FLEURS-en
(100 each), FLEURS de/es (50, the whole set) and it/pl/ru (60), a seeded random subset. Full-model WER on them:
2.69, 7.76, 5.38, 5.71, 3.60, 3.59, 7.30, 9.18. Differences in points; **bold** where the 95 % paired bootstrap
interval excludes 0.

| Layer dropped | ls-other | ami-ihm | fleurs-en | fleurs-de | fleurs-es | fleurs-it | fleurs-pl | fleurs-ru | Mean |
|---|---|---|---|---|---|---|---|---|---|
| 0 | **+1.28** | +1.00 | **+0.86** | -0.17 | +0.08 | **+0.51** | **+1.93** | +0.41 | +0.74 |
| 1 | +0.37 | +0.07 | +0.09 | +0.00 | +0.17 | +0.13 | +0.53 | +0.49 | +0.23 |
| 2 | +0.31 | -0.14 | -0.18 | **-0.34** | +0.08 | +0.00 | +0.53 | +0.33 | +0.07 |
| 3 | +0.12 | -0.50 | -0.14 | **-0.50** | -0.08 | +0.06 | +0.79 | +0.41 | +0.02 |
| 4 | +0.31 | -0.36 | +0.05 | +0.17 | +0.00 | +0.19 | +0.70 | **+0.66** | +0.21 |
| 5 | +0.49 | +0.21 | +0.00 | -0.17 | -0.08 | +0.00 | +1.23 | +0.33 | +0.25 |
| 6 | **+0.73** | +0.00 | +0.14 | +0.08 | +0.08 | -0.13 | **+2.11** | +0.41 | +0.43 |
| 7 | **+1.10** | -0.07 | +0.41 | +0.17 | -0.17 | +0.19 | **+1.93** | +0.25 | +0.48 |
| 8 | **+1.04** | -0.71 | +0.27 | -0.59 | -0.25 | +0.32 | **+1.41** | +1.72 | +0.40 |
| 9 | **+0.98** | +0.00 | +0.50 | -0.08 | +0.00 | **+0.70** | **+3.52** | +0.49 | +0.76 |
| 10 | +0.18 | -0.14 | **+0.63** | -0.42 | -0.25 | +0.00 | **+2.55** | **+1.64** | +0.52 |
| 11 | **+0.67** | -0.43 | +0.36 | -0.84 | +0.42 | +0.19 | **+2.20** | +0.66 | +0.40 |
| 12 | +0.61 | -0.14 | +0.36 | -0.25 | +0.33 | +0.06 | **+2.02** | +0.33 | +0.42 |
| 13 | +0.79 | +0.43 | **+0.45** | -0.59 | +0.00 | -0.06 | **+1.06** | +0.41 | +0.31 |
| 14 | +0.61 | -0.36 | +0.32 | +0.25 | +0.00 | +0.00 | **+1.93** | **+0.74** | +0.44 |
| 15 | +0.31 | -0.43 | **+0.77** | -0.67 | +0.08 | +0.26 | **+1.41** | **+0.74** | +0.31 |
| 16 | -0.06 | -0.57 | +0.23 | +0.00 | -0.17 | +0.32 | **+2.29** | **+0.57** | +0.33 |
| 17 | +0.06 | -0.36 | +0.00 | +0.00 | -0.08 | +0.32 | **+0.97** | +0.08 | +0.12 |
| 18 | +0.37 | +0.14 | +0.09 | -0.08 | -0.25 | **+0.64** | **+2.81** | +0.57 | +0.54 |
| 19 | +0.55 | +1.07 | **+0.81** | +1.43 | -0.17 | **+1.22** | **+8.62** | **+3.93** | +2.18 |
| 20 | +0.18 | -0.14 | **+0.81** | **+1.68** | +0.42 | **+2.43** | **+8.44** | **+3.11** | +2.12 |
| 21 | +0.55 | +0.43 | **+1.08** | **+3.11** | +0.59 | **+2.62** | **+9.32** | **+4.26** | +2.75 |
| 22 | **+1.83** | +1.21 | **+4.79** | **+5.88** | **+3.01** | **+6.59** | **+11.35** | **+7.62** | +5.29 |
| 23 | **+94.75** | **+90.60** | **+92.50** | **+90.93** | **+94.06** | **+95.26** | **+92.44** | **+89.26** | +92.48 |

- **English is robust, Polish and Russian are not.** For English, any single layer from 1 to 18 moves WER by at most
  ~1 point (significant on LibriSpeech other for layers 6–9 and 11); for Polish, 13 of those 18 cost a significant
  1–3.5 points. The multilingual knowledge is spread thinner: losslessness is harder across languages than in
  English.
- **The top five layers carry the multilingual output** (19–22: Polish +8 to +11); the last one writes the joiner's
  input space (dropping it is total failure).
- **Drops compound.** Several of the cheapest layers at once, with no retraining:

| Layers dropped | ls-other | ami-ihm | fleurs-en | fleurs-de | fleurs-es | fleurs-it | fleurs-pl | fleurs-ru |
|---|---|---|---|---|---|---|---|---|
| 2, 4, 15, 17 | +1.77 | +0.50 | +0.95 | +0.76 | +0.33 | +1.28 | +3.52 | +0.82 |
| 1, 3, 16, 17 | +1.71 | +1.85 | +0.95 | +2.02 | −0.25 | +1.34 | +11.35 | +3.03 |
| 15, 16, 17 | +2.08 | +1.35 | +2.49 | +2.69 | +1.84 | +3.20 | +12.75 | +5.08 |
| 1, 2, 3, 4 | +9.47 | +8.19 | +4.11 | +2.18 | +1.00 | +1.34 | +11.70 | +3.61 |
| 14, 15, 16, 17 | +6.29 | +7.12 | +10.85 | +4.03 | +21.76 | +44.30 | +24.10 | +15.98 |
| 1, 2, 3, 4, 16, 17 | +13.07 | +13.45 | +6.46 | +5.29 | +2.76 | +4.74 | +29.38 | +6.80 |

So a smaller Ultra needs the healing step.

**Healing, a first try.** `tools/partial-retrain/heal.py` drops layers 2, 4, 15 and 17 and trains only the layer
right after each gap (3, 5, 16 and 18: 100.8M parameters; everything else frozen, decoder and joiner included) to
reproduce the full model's encoder output, MSE over the valid frames, no labels. LibriSpeech train-clean-100
(CC-BY-4.0, openslr SLR12, MD5 checked), 16 s random crops, 60 s of audio a batch, AdamW at 1e-4 with warm-up and
cosine decay over the run. The warm-up was a fixed 100 steps, half the run, so the learning rate peaked near
5e-5 (since fixed: warm-up is now 5 % of the time budget). It ran on 4 CPU threads at low priority because the GPU
was in use, so it saw only 3.6 h of audio in 40 min (195 steps, none skipped); the relative error fell from 0.174 to
0.139. That run also computed (unused) gradients for the 14 frozen layers above the cut (since fixed), so its
throughput is a lower bound. Paired differences against the full
model on the same clips, points (95 % interval):

| Set | No healing | Healed |
|---|---|---|
| LibriSpeech other | **+1.77** (+1.05 … +2.60) | **+0.98** (+0.29 … +1.81) |
| AMI headset | +0.50 (−1.19 … +2.14) | +0.36 (−1.26 … +2.04) |
| FLEURS en | **+0.95** (+0.31 … +1.64) | **+0.81** (+0.13 … +1.61) |
| FLEURS de | +0.76 (−0.33 … +1.90) | +0.42 (−0.66 … +1.49) |
| FLEURS es | **+0.33** (+0.08 … +0.72) | +0.25 (+0.00 … +0.60) |
| FLEURS it | **+1.28** (+0.56 … +2.17) | **+1.34** (+0.53 … +2.30) |
| FLEURS pl | **+3.52** (+1.90 … +5.53) | **+2.64** (+1.23 … +4.14) |
| FLEURS ru | +0.82 (−0.16 … +1.92) | **+1.07** (+0.08 … +2.20) |

The CPU run's "no healing" column is identical to the GPU map's for the same four layers, so the two pipelines
agree. Healing on English moves English the most; it doesn't fix Italian or Russian and may cost Russian a little.
So the student is not lossless, and the multilingual part needs multilingual audio. Whether 10–20× more data (one
GPU-hour) closes the English gap is the open question.

**What dropping layers buys.** Each layer is 3.83 % of the encoder's time on the 6a and the encoder 92 % of a
decode, so 3.5 % of Ultra's decode time per layer: 4 layers ≈ 14 %, 6 ≈ 21 %, 8 ≈ 28 %. Each layer holds about
25M parameters, 25 MB of the int8 encoder's 652 MB, in both download and memory.

## (c) The subsampling front end

Ultra's front end (three depthwise-separable stride-2 convolutions, 8×) is 8.0 % of its encoder time on the 6a,
Canary's 4.5 %. Retraining only that block, for example to a cheaper convolution, can't save more than that. The
bigger lever is the frame rate of the layers above it: NeMo's ConformerEncoder has a mid-encoder `reduction`
(pooling or striding after layer k), which with k = 8 would halve the cost of the upper 16 layers, about −31 % of
encoder time. But the joiner and decoder then see 160 ms frames and TDT durations in those frames: they must be
retrained with labels (TDT loss), and the layers above the cut can't be distilled frame by frame from an 80 ms
teacher. That is a supervised fine-tune of most of the model on transcribed multilingual speech, not a partial
retrain.

## What a real retrain would need (b)

- **Data, label-free.** The healing step trains on the teacher's own encoder output, so any openly licensed speech
  works, transcribed or not. Named, account-free sources: LibriSpeech (CC-BY-4.0, English, 960 h), AMI (CC-BY-4.0,
  English meetings), VoxPopuli (CC0: transcribed subsets for 16 of Ultra's languages on `facebook/voxpopuli`, and
  400k h of untranscribed parliament speech in 23 EU languages), Multilingual LibriSpeech (CC-BY-4.0: en, de, nl,
  fr, es, it, pt, pl), FLEURS train (CC-BY-4.0, all 25 of Ultra's languages, ~10 h each). Not usable: Common Voice
  (account-gated since the Mozilla Data Collective move, see `tools/asr-bench/README.md`), YODAS and Granary
  (YouTube provenance, mixed terms). Gaps: Bulgarian, Danish, Greek, Latvian, Maltese, Portuguese, Swedish, Russian
  and Ukrainian have no VoxPopuli transcribed subset; MLS adds only Portuguese; the rest would rely on FLEURS train,
  which is also the test set's domain (different sentences), so they'd need another gate set.
- **GPU time** (estimates; no GPU training ran). On the Radeon 8060S the layer map decoded 1.54 h of test audio
  in 55 s (fp32, ~100× real time); the CPU heal processed 5.5 h of audio per hour on 4 threads, where the CPU
  evaluation was 7.6× slower than the GPU's, so a GPU heal should see roughly 30–40 h of audio per GPU-hour
  (fewer when all 18 layers above the cut train). A multilingual heal at ~10–20 h per language over Ultra's 25
  languages, two passes, is 500–1000 h of audio: about **15–35 GPU-hours**, plus ~1 GPU-hour of evaluation per
  candidate. A rough estimate: no GPU heal has run. Storing the
  teacher's outputs (as the TTS precedent did) isn't needed: the frozen bottom and the teacher's top run in the
  same forward pass.
- **"Lossless", checked.** Paired bootstrap WER against the shipped Ultra in the app pipeline (asr-bench), on
  LibriSpeech clean/other, AMI, VoxPopuli and FLEURS for **every language the engine claims**, with a bar per
  language (the paired interval's upper bound below +0.5 points, say), plus the app's regression set
  (`python -m asrbench.regress`) and a phone pass for speed and text. One English-only score proves nothing for the
  other 24.

## What was measured

- **Phone:** Pixel 6a on its charger, battery 78 %, 32–38 °C, thermal status 0–1, screen off, the 6a's shared-use
  lock held per run. A debug build of this branch (`-PdebugIdSuffix=.p115`, its own package), the shipped Ultra and
  Canary 1B v2 files pushed from the host and verified by the app's installer.
  - Profile run (`prof1`): both engines, `cpu` and `cpu-profile` tunings, 5 clips × 3 repeats.
  - Logits A/B: Canary only, `cpu`, 4 clips × 3 repeats, shipped / int8-logits decoder alternating (6 runs) plus one
    profiled run of the int8 logits.
- **Host:** AMD Ryzen AI Max+ 395 (Zen 5, AVX-512 VNNI, so exact int8) with its Radeon 8060S GPU (gfx1151, ROCm 7.13,
  PyTorch 2.12 nightly, NeMo 2.7.3). CPU jobs at ≤ 8 threads, niced; GPU runs only while the GPU was otherwise idle.
  GPU use: the layer map and the combinations, ~0.6 GPU-hours in all; the heal ran on the CPU.

## Reproduce

```sh
# Phone: a profiled run (debug APK of this branch), then pull and summarise the traces
OUT=results tools/speed-bench/run.sh --es tag prof1 --es engines parakeet-ultra,canary-1b-v2 \
    --es tunings cpu,cpu-profile --es threads 4 --ez sessions false \
    --es clips ls02-1,ls05-1,ls10-1,ls20-1,ls28-1 --ei repeats 3 --ei cooldown 30
adb shell "run-as $PKG sh -c 'cd cache/ort && tar -cf - prof'" > prof1.tar   # $PKG: the debug build's package
python3 tools/speed-bench/ort_profile.py prof1/ --bench results/prof1-*.json
python3 tools/partial-retrain/canary_decoder_split.py <dir with the Canary turn's two traces>

# Canary logits rewrite (any Python with onnx + onnxruntime), and its phone-size variant
python tools/canary-1b-v2/logits_rewrite.py decoder.int8.onnx decoder.logits-int8.onnx --mode int8 [--pad-to-source]

# Ultra layer map and healing (NeMo venv with a GPU build of PyTorch; inputs as convert.py fetches them)
python tools/partial-retrain/ultra_layers.py --inputs $INPUTS --harness $WORK/harness --out single.json --drop single
python tools/partial-retrain/ultra_layers.py --inputs $INPUTS --harness $WORK/harness --out combos.json --drop "2,4,15,17;1,2,3,4"
python tools/partial-retrain/heal.py --inputs $INPUTS --harness $WORK/harness --audio $DATA/LibriSpeech/train-clean-100 \
    --drop 2,4,15,17 --train 3,5,16,18 --minutes 40 --batch-seconds 60 --device cpu --out heal-cpu-adjacent.json
# (that run predates the warm-up and frozen-gradient fixes in heal.py; a rerun is a little faster and peaks at --lr)
# the next step (GPU, every layer above the cut):
python tools/partial-retrain/heal.py ... --drop 2,4,15,17 --minutes 50 --out heal-gpu-all.json
```

Raw numbers: `2026-10-partial-retrain-spike/` (bench JSONs, the profile summaries, the layer-drop and healing
JSONs; the traces themselves are 0.5 GB and not kept).

## Not verified

- The cross-attention K/V fix is a projection from measured node times, not a build: it needs the sherpa patch.
- Canary 180M Flash was not profiled on the phone.
- The layer map uses NeMo's fp32 decoder on GPU, not the app's int8 sherpa-onnx pipeline; a healed student would
  need the full app-pipeline check above.
