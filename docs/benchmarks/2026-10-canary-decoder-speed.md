# Faster Canary decoders without retraining, October 2026 (#117)

#115's phone profile of Canary 1B v2 (`2026-10-partial-retrain-spike.md`) found its decoder at 63–71 % of every
decode. Per token it spent 42 % of its time projecting the encoder states to every layer's cross-attention keys and
values again, though those depend only on the audio, and 21 % dequantizing its whole 16,384 × 1,024 output table
before an fp32 product. Canary 180M Flash's decoder has the same structure. This change fixes both in both
engines, with the same weights and no retraining:

- **Cross-attention K/V once per utterance** (`tools/canary-1b-v2/cross_kv.py`): the decoder nodes that depend only
  on the encoder's outputs (the activation quantization of the encoder states, the 16 (180M: 8) int8 K and V
  projections, their head reshapes and K's scaling, the mask's attention bias) move unchanged from the decoder graph
  to the end of the encoder graph. The encoder then also outputs `cross_k_<layer>`, `cross_v_<layer>` and
  `cross_mask`, and the decoder takes those instead of `enc_states` and `enc_mask`. sherpa-onnx patch 0011 feeds
  every decoder input after the cached states from the encoder output of the same name, so old and new files both
  load. No re-export: it is graph surgery on the shipped int8 files.
- **int8 output projection** (`--logits int8`, #115's `logits_rewrite.py`): `MatMulInteger` on the same uint8
  table with a per-step activation quantization, as every other projection in the decoder already does.

## Result

**Ship both.** On a Pixel 6a the new files decode in **0.45× the time for Canary 180M Flash and 0.56× for Canary
1B v2** (first decodes, the SpeedBudget basis), and end of speech → Final at 28 s drops from 15.1 to 5.0 s (180M)
and from 25.8 to 16.3 s (1B v2). On the host the K/V move is exact: the same text on all 2,700 clips it ran. The
int8 output projection changes 76 of 1,350 (180M) and 116 of 3,550 (1B v2) transcripts, and no set's WER moves
beyond noise (every 95 % interval includes 0; the largest differences are +0.25 and +0.17 points). Both projections
run on the same weights, and the files shrink or grow by what moves: 180M's encoder +8.5 MB and decoder −8.5 MB,
1B v2's +16.9 / −16.9 MB.

| | Canary 180M Flash | Canary 1B v2 |
|---|---|---|
| Decode time, first decodes (6a, 2 runs) | **0.45×** (0.42, 0.48) | **0.56×** (0.54, 0.59) |
| Decode time, warm (6a, 2 runs) | 0.45× (0.45, 0.45) | 0.57× (0.60, 0.55) |
| RTF at 28 s, warm (6a) | 0.486 → 0.208 | 0.875 → 0.445 |
| End of speech → Final, 5 / 10 / 20 / 28 s (6a) | 3.0 / 3.9 / 7.6 / 15.1 → 1.9 / 2.2 / 3.2 / 5.0 s | 4.5 / 9.5 / 17.6 / 25.8 → 3.9 / 5.8 / 8.1 / 16.3 s |
| Own memory (peak − baseline, 6a) | 0.84–0.97× | 0.91–0.94× |
| Load (6a) | 2.4–2.6 → 2.6–3.0 s | 7.4–8.1 → 6.8–8.3 s |
| Text on the 6a's 11 clips | 10 identical, 1 differs by a comma | 11 identical |
| Host: cross K/V once (`@kv`) | 0 of 1,350 transcripts changed | 0 of 1,350 changed (11 sets) |
| Host: + int8 logits (`@kv8`; 180M ships it) | 76 of 1,350 changed, WER within noise on all 11 sets | 116 of 3,550 changed, within noise on all 33 |
| SpeedBudget cost (Ultra = 1) | 1.92 → **0.86** | 3.97 → 2.23; **1.92** with the 4-bit encoder |

**Canary 1B v2 ships with #114's 4-bit encoder** as well (Max's call, below): the same K/V move and int8 projection
on #114's calibrated 4-bit encoder. Against the kv8 files on the 6a it decodes in 0.86× the time with 0.71× the own
memory (1.9 GB peak instead of 2.5), and it is a 666 MB download instead of 1,313. Against the `v12` files on the
host it is within noise in English, FLEURS and VoxPopuli pooled; on SVQ with background speech it is 1.79 points
worse (+0.05 … +3.73: #114's +1.56 for its encoder alone plus the projection's noise), and AMI and Czech are worse
by #114's margins.

## Exactness on the host

`cross_kv.py` checks its output against the input pair: a greedy decode on random features, fed alike to both,
gave bit-identical logits at every ONNX Runtime optimization level (`DISABLE_ALL` to `ENABLE_ALL`) for both
engines. That needed one detail: the decoder keeps its shape annotations (`value_info`). Without them ONNX Runtime
skipped a Gemm and a SkipLayerNormalization fusion in the decoder, which rounds differently in the last bit, and
the int8 activation quantization downstream turned that into logit differences of up to 0.4 (same argmax). The moved
K/V tensors themselves were bit-identical either way. Canary 180M's encoder is opset 14, so the one moved `Shape`
node with opset 15's start/end attributes becomes `Shape` + `Slice`.

The harness (`tools/asr-bench`, the app's VAD pipeline and sherpa-onnx build with patches 0001–0011, on an AMD
Ryzen AI Max+ 395, exact int8) decoded each engine's sets with the old files (`@base`), `@kv` and `@kv8` in one
venv (`run_117.sh`, `report_117.py`, `2026-10-canary-decoder-speed.json`). The old files reproduced #111's and
#112's transcripts exactly (0 of 1,350 and 0 of 3,550 differ), so the changed transcripts below are the variant's,
not run-to-run noise. WER in %, differences in points with the 95 % paired bootstrap interval; bold would mean the
interval excludes 0 (none does).

**Canary 180M Flash** (#111's 11 sets):

| Set | n | Old files | Cross K/V once − old | + int8 logits − old |
|---|---|---|---|---|
| ls-clean | 200 | 1.73 | +0.00, 0 changed | −0.02 (−0.08 … +0.00), 8 changed |
| ls-other | 200 | 4.30 | +0.00, 0 changed | −0.03 (−0.16 … +0.10), 15 changed |
| ami-ihm | 200 | 11.24 | +0.00, 0 changed | +0.04 (−0.10 … +0.21), 11 changed |
| fleurs-en | 200 | 7.89 | +0.00, 0 changed | −0.04 (−0.16 … +0.05), 11 changed |
| vox-en | 100 | 5.06 | +0.00, 0 changed | +0.00 (−0.14 … +0.14), 5 changed |
| fleurs-es | 50 | 7.62 | +0.00, 0 changed | −0.17 (−0.53 … +0.00), 3 changed |
| fleurs-de | 50 | 8.65 | +0.00, 0 changed | +0.25 (+0.00 … +0.67), 7 changed |
| fleurs-fr | 50 | 11.56 | +0.00, 0 changed | −0.08 (−0.25 … +0.00), 5 changed |
| vox-es | 100 | 6.76 | +0.00, 0 changed | +0.04 (+0.00 … +0.12), 1 changed |
| vox-de | 100 | 12.56 | +0.00, 0 changed | +0.11 (+0.00 … +0.35), 7 changed |
| vox-fr | 100 | 8.47 | +0.00, 0 changed | +0.00 (−0.12 … +0.11), 3 changed |

**Canary 1B v2** (#112's 33 sets; `@kv` on the first 11, since it is exact):

| Set | n | Old files | Cross K/V once − old | + int8 logits − old |
|---|---|---|---|---|
| ls-clean | 200 | 1.51 | +0.00, 0 changed | +0.00, 4 changed |
| ls-other | 200 | 3.86 | +0.00, 0 changed | +0.00, 2 changed |
| ami-ihm | 200 | 12.33 | +0.00, 0 changed | +0.00, 2 changed |
| fleurs-en | 200 | 6.41 | +0.00, 0 changed | −0.02 (−0.09 … +0.05), 7 changed |
| vox-en | 100 | 5.44 | +0.00, 0 changed | +0.00, 1 changed |
| fleurs-es | 50 | 3.85 | +0.00, 0 changed | +0.00, 1 changed |
| fleurs-de | 50 | 5.88 | +0.00, 0 changed | +0.08 (+0.00 … +0.26), 1 changed |
| fleurs-fr | 50 | 7.16 | +0.00, 0 changed | +0.08 (−0.17 … +0.35), 5 changed |
| vox-es | 100 | 6.06 | +0.00, 0 changed | +0.00, 2 changed |
| vox-de | 100 | 9.97 | +0.00, 0 changed | +0.06 (+0.00 … +0.19), 1 changed |
| vox-fr | 100 | 8.47 | +0.00, 0 changed | +0.00, 0 changed |
| fleurs-it | 100 | 5.58 | – | +0.00, 1 changed |
| fleurs-pt | 100 | 6.23 | – | +0.00, 0 changed |
| vox-it | 100 | 14.62 | – | +0.03 (−0.07 … +0.16), 4 changed |
| fleurs-pl | 100 | 8.10 | – | +0.00, 2 changed |
| fleurs-nl | 100 | 8.29 | – | +0.00, 0 changed |
| fleurs-sv | 100 | 13.99 | – | −0.05 (−0.16 … +0.00), 2 changed |
| fleurs-cs | 100 | 12.29 | – | +0.00, 1 changed |
| fleurs-uk | 100 | 14.43 | – | +0.10 (−0.20 … +0.43), 7 changed |
| fleurs-ru | 100 | 10.88 | – | +0.05 (+0.00 … +0.15), 2 changed |
| fleurs-fi | 100 | 10.92 | – | −0.06 (−0.39 … +0.18), 3 changed |
| fleurs-ro | 100 | 8.98 | – | +0.00 (−0.13 … +0.13), 3 changed |
| fleurs-el | 100 | 28.26 | – | −0.05 (−0.27 … +0.13), 5 changed |
| fleurs-hu | 100 | 15.88 | – | +0.10 (+0.00 … +0.28), 6 changed |
| fleurs-bg | 100 | 10.50 | – | +0.05 (−0.25 … +0.36), 8 changed |
| fleurs-hr | 100 | 11.67 | – | +0.00 (−0.15 … +0.15), 3 changed |
| fleurs-da | 100 | 15.94 | – | −0.10 (−0.38 … +0.10), 3 changed |
| fleurs-et | 100 | 14.99 | – | +0.06 (−0.18 … +0.37), 4 changed |
| fleurs-lv | 100 | 17.03 | – | +0.00 (−0.17 … +0.17), 5 changed |
| fleurs-lt | 100 | 17.06 | – | +0.17 (−0.12 … +0.51), 10 changed |
| fleurs-mt | 100 | 30.69 | – | +0.00 (−0.32 … +0.37), 10 changed |
| fleurs-sk | 100 | 10.25 | – | −0.05 (−0.25 … +0.10), 5 changed |
| fleurs-sl | 100 | 13.85 | – | −0.05 (−0.23 … +0.10), 6 changed |

"+0.00" with no interval: the changed transcripts score the same.

## Speed on the Pixel 6a

The debug speed bench (`tools/speed-bench`) with both engines' old and new files installed side by side (the new
ones as temporary debug-only engine ids), so each run compares them in the same turns' conditions: 4 threads, the
LibriSpeech clips of 5, 10, 20 (3 each) and 27 s (2), a 30 s cool-down between turns, the turn order shuffled per
run. Runs 1 and 3: a warm-up and 3 timed decodes per clip, then the clips through real listening sessions (end of
speech → Final). Runs 2 and 4: each clip decoded once in a shuffled order, the first decode of its length, as
`SpeedBudget` measures. Ratios: new ÷ old per clip, geometric mean (`tools/speed-bench/paired.py`, ranges over the
runs).

| New ÷ old decode time | 5 s | 10 s | 20 s | 28 s |
|---|---|---|---|---|
| Canary 180M, warm (runs 1, 3) | 0.50 (0.47–0.53) | 0.45 (0.43–0.47) | 0.41 (0.40–0.42) | 0.42 (0.38–0.46) |
| Canary 180M, first decodes (runs 2, 4) | 0.50 (0.46–0.53) | 0.47 (0.40–0.54) | 0.42 (0.42–0.42) | 0.40 (0.39–0.41) |
| Canary 1B v2, warm | 0.58 (0.55–0.62) | 0.59 (0.55–0.64) | 0.52 (0.50–0.55) | 0.50 (0.49–0.50) |
| Canary 1B v2, first decodes | 0.62 (0.61–0.62) | 0.61 (0.60–0.63) | 0.52 (0.43–0.62) | 0.48 (0.48–0.49) |

The gain grows with length: the cross-attention projections cost the audio length times the number of tokens,
so they were the part of the decoder that grew fastest.

Absolute medians over runs 1 and 3 (`tools/speed-bench/pooled.py`):

| Engine | Load s | Own MB | RTF 5 / 10 / 20 / 28 s | End of speech → Final s, 5 / 10 / 20 / 28 |
|---|---|---|---|---|
| Canary 180M, old | 2.5 | 774 | 0.240 / 0.324 / 0.447 / 0.486 | 3.02 / 3.92 / 7.55 / 15.08 |
| Canary 180M, new | 2.6 | 710 | 0.123 / 0.130 / 0.184 / 0.208 | 1.85 / 2.19 / 3.24 / 5.00 |
| Canary 1B v2, old | 7.6 | 2041 | 0.540 / 0.679 / 0.842 / 0.875 | 4.46 / 9.50 / 17.60 / 25.81 |
| Canary 1B v2, new | 7.2 | 1881 | 0.350 / 0.399 / 0.456 / 0.445 | 3.88 / 5.78 / 8.14 / 16.34 |

The first partial comes sooner too (180M 0.39 → 0.26 s, 1B v2 1.2 → 0.7 s at 10 s): partials are decodes of the
audio so far.

Text: Canary 1B v2 wrote the same text with both file sets on all 11 clips in all 4 runs; Canary 180M on 10, and on
the 11th (ls20-2) a comma less ("the simple untutored pantomime").

Memory: the decoder no longer holds the projection's intermediate tensors per step, and the K/V of the whole
utterance stay alive instead (1B v2: 8 layers × 2 × T × 1024 floats, 23 MB at 28 s); the 6a's peak own memory fell
by 3–16 % (180M) and 6–9 % (1B v2). `SpeedBudget.REFERENCE` takes the smallest of those drops (×0.97, ×0.94).

Without ONNX Runtime's memory arena (one run, `cpu-noarena`, first decodes as runs 2 and 4), the new files took
0.38× (180M) and 0.44× (1B v2) the old files' time and 0.75× and 0.97× their own memory, with the same text as
with the arena (10 of 11 and 11 of 11 clips as the old files). The lean cost factor (lean ÷ arena time) is then the
old one times 0.38/0.45 and 0.44/0.56.

## Where the new decoder's time goes

One profiled turn of each new engine (`cpu-profile`, sherpa patch 0010, `ort_profile.py` and
`tools/partial-retrain/canary_decoder_split.py`), 4 clips, a warm-up and 3 decodes each. The profiler adds time of
its own, and the phone ran about a third slower in this session than in #115's (the old 1B v2 files' RTF at 28 s
was 0.875 here, #115 measured 0.64), so compare shares, not milliseconds, with #115's tables.

| Canary 1B v2, new files | 5 s | 11 s | 19 s | 27 s |
|---|---|---|---|---|
| Encoder ms (its share of the decode) | 1350 (53 %) | 3004 (54 %) | 5017 (47 %) | 6813 (53 %) |
| Decoder ms (steps) | 1075 (33) | 2512 (60) | 5425 (100) | 6017 (107) |

Per decoder step: attention products, softmax, norms and reshapes 18.3 ms (40 %), the one-token projections 11.9 ms
(26 %), the self-attention K/V 10.2 ms (22 %), the output projection 5.6 ms (12 %; it was 17.9 ms in #115, before
the faster session). The cross-attention K/V are gone from the decoder; in the encoder their nodes took 1.1 % of
its time (about 40 ms a decode). With the old files the decoder was 63–71 % of a decode; now it is about half.
Canary 180M Flash: decoder 66–73 % of the decode (its encoder is small), per step 8.3 ms other, 5.7 ms self-attention
K/V, 5.1 ms one-token projections and 1.2 ms output projection; the moved nodes 2.5 % of its encoder.

## Canary 1B v2 with #114's 4-bit encoder

Max approved shipping Canary 1B v2 with #114's calibrated 4-bit encoder (`docs/benchmarks/2026-10-4bit.md`: blocks of
32, `--imatrix`; noise-level against the int8 files, half the download). Since `v12` never shipped, `v14` carries it
from the start, arranged as above: `cross_kv.py --logits int8` on #114's `encoder.q4.onnx` (sha256 `e1c75846…`) and
`v12`'s decoder writes `encoder.kv.q4.onnx` (530 MB) and the same `decoder.kv.int8.onnx` as before (byte-identical:
the decoder's half of the surgery doesn't depend on the encoder). `quant4.py` needs fp32 MatMul weights, so the
4-bit step comes first and the K/V move second; the moved nodes are the decoder's int8 ones either way. Without
`--logits`, the pair gives the same logits as #114's pair bit for bit; with it, 0.1–0.8 apart per step on random
features (the int8 projection), as for the int8 encoder.

Host (as above: `run_117.sh`'s `@kvq4`, 35 sets with SVQ, paired against the `v12` files in the same venv;
`report_114.py`'s pooled groups; `host-kvq4-vs-v12.json`):

| Pooled | Words | `v12` files | kv + 4-bit | − `v12` | #114's 4-bit encoder alone − `v12` |
|---|---|---|---|---|---|
| English (5 sets) | 16783 | 5.59 | 5.69 | +0.10 (−0.10 … +0.28) | +0.08 (−0.11 … +0.26) |
| SVQ background speech | 2174 | 20.10 | 21.90 | **+1.79** (+0.05 … +3.73) | +1.56 (−0.23 … +3.50) |
| FLEURS, 24 other languages | 45717 | 12.49 | 12.64 | +0.15 (−0.04 … +0.34) | +0.15 (−0.04 … +0.33) |
| VoxPopuli de/es/fr/it | 10126 | 9.96 | 10.04 | +0.08 (−0.15 … +0.31) | +0.08 |

Single sets whose interval excludes 0: AMI +0.81 and FLEURS Czech +0.88 (#114 accepted +0.81 and +0.82 for its
encoder), SVQ with background speech +1.79, and VoxPopuli French −0.39 (better). SVQ clean +0.09.

Against #114's 4-bit encoder alone (its `results-114` transcripts, the same `v12` decoder; `host-kvq4-vs-q4b32i.json`)
the int8 output projection changed 154 of 4,150 transcripts and every pooled group by noise only: English +0.02
(−0.03 … +0.07), SVQ background speech +0.23 (−0.46 … +1.20), FLEURS −0.00 (−0.04 … +0.03), VoxPopuli +0.00 (−0.04
… +0.05). Single sets: Croatian −0.21 and Lithuanian +0.23 exclude 0; nothing else. The `v12` files decoded
#114's transcripts exactly in this venv (0 of 4,150 differ), so that is the variant, not run-to-run noise. So SVQ's
interval, which for #114's encoder alone just included 0, now just excludes it: #114's +1.56 plus the projection's
+0.23.

**Shipped as is (head, 2026-10-24): a known cost.** Max approved the 4-bit encoder knowing its SVQ result, and the
projection's share of it (+0.23) is noise, so `v14` keeps `--logits int8`. Speech with other people talking in the
background is where Canary 1B v2 now does worse than the `v12` files: about 1.8 points more words wrong (20.1 % →
21.9 %).

Pixel 6a, the v14 files against the kv8 files above (both with the K/V in the encoder and the int8 projection), one
debug APK, both staged, three short runs of 8 clips (`q4first`: first decodes; `q4sess`: live sessions; `q4lean`:
without the arena; `2026-10-canary-decoder-speed/q4*.json`). The phone ran faster than in the runs above (kv8's
RTF at 28 s 0.34 here, 0.45 there), so only the ratios within a run count:

| | kv8 | v14 (kv + 4-bit) | Ratio |
|---|---|---|---|
| Decode, first decodes: RTF at 28 s; ratio, geometric mean of 8 clips (range) | 0.343 | 0.321 | **0.86×** (0.75–0.95) |
| Decode in live sessions | 0.459 | 0.416 | 0.93× (0.89–1.07) |
| Decode without the arena | 0.485 | 0.439 | 0.89× (0.76–1.06) |
| End of speech → Final, 5 / 10 / 20 / 28 s (sessions) | 5.1 / 7.4 / 10.3 / 17.5 s | 2.8 / 3.8 / 7.6 / 11.3 s | 0.54 / 0.51 / 0.73 / 0.66 |
| Own memory (peak − baseline), first decodes / sessions | 1676 / 1848 MB | 1195 / 1290 MB | 0.71× / 0.70× |
| Own memory without the arena | 1487 MB | 986 MB | 0.66× |
| Load | 7.3 / 8.6 / 7.8 s | 7.0 / 7.2 / 7.7 s | about the same |

The decode times match #114's for its 4-bit encoder alone (0.83–0.97×), and memory falls by 480–560 MB as there.
Text: 5 of 8 clips the same; the other three differ by a word ending ("fruit"/"fruits", "theatre"/"theater", a
comma), the 4-bit encoder's, as on the host. The Final latencies (one session each) gain more than the decode
times because a session's partial decodes of the growing utterance get cheaper too.

`SpeedBudget.REFERENCE` scales the kv8 row as before: cost 2.23 × 0.861 = 1.92, memory 180 + 2360 × 0.713 = 1860 MB
(the larger of the two memory ratios), lean factor 1.15 × 0.887 / 0.861 = 1.18, lean memory 180 + 1700 × 0.663 =
1310 MB: `EngineSpeed(1.92, 1860, LeanMode(1310, 1.18))` (#114 suggested about 1900 and 1260).

## In the app

- `SttEngineCatalog`: Canary 180M Flash downloads release `v13` (`encoder.kv.int8.onnx`, `decoder.kv.int8.onnx`,
  the same `tokens.txt`); phones holding v4's files keep running them (`previousFiles`: 0011 loads both). New file
  names, because previous files may not share a name with different bytes (the installer trusts a staged file by
  name and size). Canary 1B v2 downloads `v14`: the never-shipped `v12` draft's files given the same treatment, with
  #114's 4-bit encoder (`encoder.kv.q4.onnx`, 530 MB; a 666 MB download instead of 1,313). `v12` is to be deleted.
- Both releases are **drafts**, so neither engine can be downloaded until they are published, as for `v12` before.
  GitHub's digests of all six assets match the catalog.
- `SpeedBudget.REFERENCE`: Canary 180M `EngineSpeed(1.92, 950, LeanMode(610, 1.87))` →
  `EngineSpeed(0.86, 930, LeanMode(500, 1.57))`, Canary 1B v2 `EngineSpeed(3.97, 2680, LeanMode(1940, 1.46))` →
  `EngineSpeed(2.23, 2540, LeanMode(1880, 1.15))` with the kv8 files → `EngineSpeed(1.92, 1860, LeanMode(1310,
  1.18))` with the v14 files: each old row scaled by the 6a's ratios above (cost: first decodes; memory: the 180 MB
  baseline plus the own memory times the larger of the ratios).
- So Canary 1B v2 now fits an 8 or 6 GB phone down to 0.43 of a Pixel 8a's speed (1.92 ≤ 3.57 × 0.43 × 1.25; 1860
  MB within 40 % of a 6 GB phone's 5.5 GB), a Pixel 6a included, and a 4 GB phone without the arena (1310 MB within
  40 % of 3.6 GB; 1.92 × 1.18 = 2.27) down to 0.51 of it; before, it needed an 8a's speed and 8 GB. **So a 4 GB
  phone as fast as a Pixel 6a gets Canary 1B v2, without the arena, in the languages it is recommended for**: the
  same memory and speed rules every engine passes, no floor of its own (head, 2026-10-24). Canary 180M Flash is now
  cheaper than Parakeet Ultra (0.86).
- `EngineRecommender.RULES_VERSION` 3+qwen3 → 4+qwen3, because of that: phones get a new recommendation at
  startup.

## The app's scores from these files (#251, December 2026)

Until #251, `EngineQuality.SCORES` still held the older files' rows: Canary 1B v2's never-shipped `v12` (#112) and
Canary 180M Flash's `v4` (#111). Both now come from this run's shipped files, rounded to 0.1. The old files in this
run reproduce the old rows to the digit, so the changes below are the new files' own:

- **Canary 1B v2, `v14` (`@kvq4`, `host-kvq4-vs-v12.json`):** English 1.5 / 3.8 / 6.2 / 13.1 (LibriSpeech clean,
  other, FLEURS, AMI; mean 6.2, was 6.0), and FLEURS in its other 24 languages. Russian stays #207's
  (`2026-12-gigaam.md`), which ran the `v14` files too.
- **Canary 180M Flash, `v13` (`@kv8`, `2026-10-canary-decoder-speed.json`):** English 1.7 / 4.3 / 7.8 / 11.3 (mean
  6.3, as before), Spanish 7.4, German 8.9, French 11.5 (were 7.6, 8.6, 11.6).

One quality marker moves: in Finnish, Canary 1B v2's 11.4 puts Parakeet Ultra's 13.2 inside the margin
(`EngineQuality.nearBest`), so Ultra gets 3 stars there instead of 2.

`EngineRecommender.CANARY_1B_V2_RECOMMENDED` was chosen in #119 against #114's 4-bit Canary encoder alone, not the
`v14` files. Paired again with `v14` as the base (`report_114 --base kvq4 --variants parakeet-ultra/q4b32i`, the
same transcripts; `host-kvq4-vs-ultra-q4b32i.json`), Ultra minus Canary: sl +9.43 (+7.13 … +11.99), lv +6.78
(+4.29 … +9.21), el +5.43 (+2.72 … +8.19), da +4.35 (+2.64 … +6.17), ro +3.60 (+2.06 … +5.00), lt +2.39 (+0.28 …
+4.66), sv +2.16 (+0.49 … +3.75), fi +1.83 (+0.07 … +3.45), nl +1.51 (+0.26 … +2.71); Estonian +1.96 (−0.06 …
+4.01), Croatian +1.11, Czech +0.99 and Slovak +0.71 are not clear. So the same nine languages are clear, and
no recommendation changes (`RecommenderSnapshotTest` passes under rules version 11).

## Not verified

- Canary 180M was not measured on a Pixel 8a, where its SpeedBudget row came from (#47); the new cost is the 8a's
  1.92 times the 6a's ratio.
- Canary 1B v2's 4-bit row comes from one 6a run per mode (8 clips each), its lean row from one run; it was not
  measured on a Pixel 8a either.
- The self-attention K/V are still recomputed from the cached hidden states at every step (#115: 9 % of 1B v2's
  decoder time); a real KV cache needs a re-export.

## Reproduce

```sh
# Files (any Python with onnx + onnxruntime; the same bytes every run)
python tools/canary-1b-v2/cross_kv.py $C180/encoder.int8.onnx $C180/decoder.int8.onnx $OUT/c180m-kv8 --logits int8
python tools/canary-1b-v2/cross_kv.py $C1B/encoder.int8.onnx $C1B/decoder.int8.onnx $OUT/c1b-kv8 --logits int8
python tools/canary-1b-v2/cross_kv.py ... $OUT/c180m-kv    # and c1b-kv: without --logits, the exact variant
# v14's encoder: #114's calibrated 4-bit encoder (tools/quant4/README.md) with v12's decoder
python tools/canary-1b-v2/cross_kv.py $Q4/encoder.q4.onnx $C1B/decoder.int8.onnx $OUT/c1b-kvq4 --logits int8
# Host WER (venv with patches 0001-0011)
WORK=$WORK VENV=venv-117 tools/asr-bench/setup.sh
cd $WORK/harness-117 && WORK=$WORK OUT=$OUT C1B=$C1B ./run_117.sh
python -m asrbench.report_117 --work .. --earlier canary-180m-flash=results-111@fix,canary-1b-v2=results-112@encmm
python -m asrbench.report_114 --work .. --results results-117 --engine canary-1b-v2 --base base \
    --base-engine canary-1b-v2-v12 --variants kvq4,kv8          # against v12, pooled
# against #114's encoder alone: link results-114/canary-1b-v2/*@q4b32i.* and results-117/canary-1b-v2/*@kvq4.*
# into results-117q4/canary-1b-v2/, then
python -m asrbench.report_114 --work .. --results results-117q4 --engine canary-1b-v2 --base q4b32i --variants kvq4
# Phone: a debug build whose DebugEngines lists the new files under other ids (as commit 2d1834a did), both
# file sets staged, then
OUT=results tools/speed-bench/run.sh --es tag ab1 --el seed 1171 --es threads 4 \
    --es engines canary-180m-flash,canary-180m-flash-kv8,canary-1b-v2,canary-1b-v2-kv8 \
    --es clips ls05-1,ls05-2,ls05-3,ls10-1,ls10-2,ls10-3,ls20-1,ls20-2,ls20-3,ls28-1,ls28-2 --ei repeats 3 --ei cooldown 30
# runs 2 and 4 add: --ez shuffleClips true --ei repeats 1 --ez sessions false
python3 tools/speed-bench/paired.py results/ab1-*.json results/ab3-*.json --base canary-1b-v2
# Round 2: the catalog's canary-1b-v2 (v14) against the kv8 files as a DebugEngines id, 8 clips, cooldown 20
OUT=results tools/speed-bench/run.sh --es tag q4first --el seed 1171 --es threads 4 \
    --es engines canary-1b-v2,canary-1b-v2-kv8 --es clips ls05-1,ls05-2,ls10-1,ls10-2,ls20-1,ls20-2,ls28-1,ls28-2 \
    --ei cooldown 20 --ei repeats 1 --ez shuffleClips true --ez sessions false
# q4sess: --ei repeats 1 (sessions on); q4lean: as q4first plus --es tunings cpu-noarena
python3 tools/speed-bench/paired.py results/q4first-*.json --base canary-1b-v2-kv8
python3 tools/speed-bench/pooled.py results/q4sess-*.json
```

The harness ran the old files as `canary-180m-flash` / `canary-1b-v2` with `--variant base` before the rename;
their results were moved to the `canary-180m-flash-v4` / `canary-1b-v2-v12` directories `report_117.py` reads.
Raw data: `2026-10-canary-decoder-speed/` (the phone runs' JSON) and `2026-10-canary-decoder-speed.json` (the host
report).
