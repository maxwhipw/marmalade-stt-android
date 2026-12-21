# Cohere Transcribe 2.0 and 2.0 Nano: ONNX export, quantisation, host speed (#199)

Build-time tools for evaluating Cohere Transcribe 2.0 (2B parameters) and 2.0
Nano (450M) as offline engines. Nothing here ships. The export fits
sherpa-onnx's existing Cohere Transcribe (v1) recognizer, so the app could run
it with that code plus a small patch (listed at the end). The harness runs the
same files through `tools/asr-bench/asrbench/cohere2.py`, a Python copy of
that recognizer (engine ids `cohere-transcribe-2-0-{fp32,int8,int4}` and
`cohere-transcribe-2-0-nano-{fp32,int8,int4}`).

Both checkpoints are Apache-2.0: huggingface.co/CohereLabs/cohere-transcribe-2.0
at `48365bd792a8542f8a833ee468c261106a9dc80d` and
huggingface.co/CohereLabs/cohere-transcribe-2.0-nano at
`5c711e69110b7a9759876fe2e1ad4d831ab7bdc8` (`export_onnx.py` checks
model.safetensors' sha256 against the Hugging Face API's hash at those
revisions). Each repo has 28 FLEURS test clips (two per language) and
`tests/samples.json` with Cohere's own transcripts and word times.

## Venv

`requirements.txt`: Python 3.12, torch 2.11.0 (CPU), transformers pinned to
the main-branch commit that added the model (`581cb557…`, no release has it
yet), onnx 1.22.0, onnxruntime 1.28.0 (the APK's version; set
`ORT_DISABLE_TELEMETRY=1`, the scripts do), kaldi-native-fbank 1.22.3. No GPL
or LGPL.

```sh
uv venv -p 3.12 $WORK/venv-cohere2
VIRTUAL_ENV=$WORK/venv-cohere2 uv pip install --index-strategy unsafe-best-match \
  --extra-index-url https://download.pytorch.org/whl/cpu -r tools/cohere2/requirements.txt
```

The snapshots (`$SRC` below is one of them):

```sh
hf download CohereLabs/cohere-transcribe-2.0 --revision 48365bd792a8542f8a833ee468c261106a9dc80d \
  --local-dir $WORK/models/cohere-transcribe-2-0-src
hf download CohereLabs/cohere-transcribe-2.0-nano --revision 5c711e69110b7a9759876fe2e1ad4d831ab7bdc8 \
  --local-dir $WORK/models/cohere-transcribe-2-0-nano-src
```

Run every step on a machine with enough memory (the 2B's fp32 model is 8 GB;
the export peaks at 14 GB, the parity check at 14 GB), pinned to physical
cores, with `OMP_NUM_THREADS` set to the thread count.

## 1. PyTorch reference (`reference.py`)

The model card's path in fp32 (not the checkpoint's bf16): the processor's
`apply_transcription_request` (its deterministic dither 1e-5 on, as the card
runs it), greedy `generate`, `decode(skip_special_tokens=True)`, with the
language set and with `language=None` (auto, `<|unklang|>`), verbatim.

```sh
python tools/cohere2/reference.py --src $SRC --threads 8 --modes set,auto --out ref-2b-t8.json
```

Results (`ref-*.json` in the scratch dir; fp32, greedy, verbatim):

| | language set | auto (no language) |
|---|---|---|
| 2B | 28/28 identical to samples.json's transformers transcripts; 27/28 to its NeMo ones (the one difference, en_us-1852, is the dither difference samples.json lists) | 26/28 identical to the set-language text: punctuation in ar_eg-1795, "ロスB数" for "ロスビー数" in ja_jp-1744 |
| Nano | 28/28 identical to both | 27/28: "29岁" for "二十九岁" in a zh clip |

Token rates (language set, EOS included): at most 6.8 tokens per second of
audio (Greek, el_gr-1716: 170 tokens in 25.2 s); most languages 4–6.

## 2. Export (`export_onnx.py`)

```sh
python tools/cohere2/export_onnx.py export --src $WORK/models/cohere-transcribe-2-0-src \
  --out $WORK/models/cohere-transcribe-2-0-fp32
python tools/cohere2/export_onnx.py check --src $WORK/models/cohere-transcribe-2-0-src \
  --model-dir $WORK/models/cohere-transcribe-2-0-fp32 --out check-2b-fp32.json
```

The files, in sherpa-onnx v1.13.8's `OfflineCohereTranscribeModel` layout:

| file | inputs | outputs |
|---|---|---|
| `encoder.onnx` (2B: + `encoder.onnx.data`, 8.0 GB fp32) | `mel` [1, 128, T] | `n_layer_cross_k`, `n_layer_cross_v` [layers, 1, T', 1024], T' = ceil(T / 8): every decoder layer's cross-attention keys (after their RMSNorm) and values, computed once |
| `decoder.onnx` | `tokens` [1, n] int64, `in_n_layer_self_k_cache`, `in_n_layer_self_v_cache` [layers, 1, 4, 512, 128], `n_layer_cross_k`, `n_layer_cross_v`, `offset` (int64 scalar, the position of `tokens[0]`) | `logits` [1, 1, 16384] (the last token's), `out_n_layer_self_k_cache`, `out_n_layer_self_v_cache` |
| `tokens.txt` | | `<symbol> <id>` per line, tokenizer.json's vocabulary (SentencePiece-style BPE with `<0xNN>` byte fallback; no piece has an inner `▁`) |

Layers: 8 (2B) or 4 (Nano) decoder layers; both decoders are 1024 wide with 8
query heads and 4 key-value heads (grouped-query attention), so the cache
holds the 4 key-value heads. The encoder's metadata has sherpa's
`model_type` check value (`cohere-transcribe-2.0` contains
`cohere-transcribe`) plus the prompt template, languages, `head_dim`,
`max_seq_len`, `eos_id` and the front-end settings.

Rewrites for export, each exact: attention written out (no SDPA; GQA as a
broadcast over a [kv_heads, groups] split); the conformer convolution
module's pointwise Conv1d layers as MatMuls (so the quantisers see them) and
its BatchNorm folded into the depthwise convolution; the new keys and values
scattered into the fixed-size cache at `offset` (ScatterElements), with the
causal mask `position <= offset + i` over the whole cache; only the last
token's logits computed. The encoder graph is exported without weights and
the weights written one tensor at a time, because the exporter's own copies of
8 GB of weights don't fit beside the model.

`check` runs ONNX Runtime and PyTorch (transformers' own forward and
`generate`) on the same features for the 28 clips, language set and auto,
plus six lengths from 0.1 s to 35 s, and a prompt fed 1 to 6 tokens at a time
against the whole prompt at once.

Results: no text difference on any of the 62 decodes for either model; the
largest logit difference from PyTorch is 6.9e-4 (2B) and 1.4e-4 (Nano), and
1-to-6-token prompt splits agree to 6e-6. The export peaks at 14.2 GB (2B)
and 5.9 GB (Nano) of memory.

## 3. Front-end

sherpa-onnx computes the log-mel features with kaldi-native-fbank; Cohere's
`CohereAsrFeatureExtractor` with torch.stft. `asrbench.cohere2.features` has
three set-ups of knf, and `frontend_check.py` measures each against
transformers' features and the PyTorch reference text (fp32 ONNX model,
language set):

- `sherpa`: knf as sherpa's Cohere recognizer configures it today (periodic
  Hann, mel bins up to 7600 Hz because `high_freq` stays at its -400 default,
  Kaldi frame placement with reflected edges, log floored at FLT_EPSILON,
  population variance).
- `fixed`: only knf's options changed: symmetric Hann (`hanning`), bins up to
  8 kHz, 80 zeros before the audio and the extra last frame dropped (frames
  centred on multiples of 10 ms, n // 160 of them, as Cohere's).
- `cohere`: `fixed` with 200 zeros on both sides and `snip_edges` (zero
  padding like torch.stft), knf's power output with `log(x + 2^-24)` taken
  outside, and the sample variance. It matches Cohere's features to about
  1e-5 (largest difference 0.27, in the last frame, from where pre-emphasis
  meets the padding). This is the harness default and what the sherpa patch
  should do.

Dither: transformers adds deterministic noise (1e-5, seeded by the clip
length) at inference; NeMo, the training framework, doesn't. It changed no
text here.

Text against the PyTorch reference (28 clips, fp32 ONNX, language set;
`frontend_check.py`, raw CER over all characters):

| front-end | 2B: same text / CER | Nano: same text / CER | mean abs feature difference |
|---|---|---|---|
| hf (dither on) | 28/28, 0 | 28/28, 0 | 0.009 (the dither) |
| hf-nodither | 27/28, 0.12 % | 28/28, 0 | 0 |
| **cohere** | **27/28, 0.12 %** | **28/28, 0** | 0.00001 |
| fixed | 26/28, 0.14 % | 25/28, 0.08 % | 0.085 |
| sherpa (today) | 24/28, 0.31 % | 23/28, 0.18 % | 0.34 |

`cohere` gives exactly hf-nodither's text: the 2B's one difference is
en_us-1852, the clip whose text changes with the dither (Cohere's NeMo run
differs the same way). Each of today's settings put back into `fixed` alone
(CER, 2B / Nano; `fixed` itself 0.14 % / 0.08 %): Kaldi frame placement
0.65 % / 0.12 %, the 7600 Hz upper edge 0.10 % / 0.12 %, the periodic window
0.18 % / 0.08 %; on 28 clips only the frame placement stands out of the
noise. The rest of the gap from `fixed` to `cohere` is knf's log floor
(FLT_EPSILON instead of + 2^-24, which matters in FLEURS' digitally silent
stretches) and the reflected edges. The
differences are small next to quantisation, but they are free to remove.

## 4. Quantisation (`quantize.py`)

```sh
python tools/cohere2/quantize.py encoder --src fp32/encoder.onnx --out int8/encoder.onnx --bits 8 --block 32
python tools/cohere2/quantize.py decoder --src fp32/decoder.onnx --out int8/decoder.onnx --int8 channel --head int8
python tools/cohere2/quantize.py encoder --src fp32/encoder.onnx --out int4/encoder.onnx --bits 4 --block 64
python tools/cohere2/quantize.py decoder --src fp32/decoder.onnx --out int4/decoder.onnx --bits 4 --block 64 --head 8
cp fp32/tokens.txt int8/ ; cp fp32/tokens.txt int4/
```

Only MatMuls are quantised. The LM head (the decoder's MatMul with the
transposed tied embedding as a constant weight, so `quantize_dynamic` does
see it) gets its own `--head` precision. MatMulNBits weights are symmetric
with no zero-point input (checked), accuracy_level 4. `speed.py compare`
gives each variant's text against the fp32 export's on the 28 clips (raw
text, no normalisation; zh and ja in CER only); the accuracy ladder on real
test sets is a later step.

Each part quantised alone (the other fp32), then the pairs; text against the
fp32 export's (`cohere` front-end, language set, 8 threads; same = identical
clips of 28):

| variant (alone, then pairs) | 2B same | 2B CER | 2B WER | Nano same | Nano CER | Nano WER |
|---|---|---|---|---|---|---|
| enc int8 dynamic, per-tensor QUInt8 | 8 | 6.23 % | 11.5 % | 11 | 2.08 % | 4.56 % |
| enc int8 dynamic, per-channel QInt8 | 6 | 4.48 % | 9.41 % | 11 | 2.04 % | 4.56 % |
| enc 8-bit MatMulNBits, block 32 | 27 | 0.04 % | 0.26 % | 28 | 0 | 0 |
| enc 4-bit, block 32 | 20 | 0.47 % | 1.57 % | 18 | 0.49 % | 1.69 % |
| enc 4-bit, block 64 | 20 | 0.47 % | 1.18 % | 18 | 0.45 % | 1.43 % |
| dec int8 dynamic per-channel, head int8 | 23 | 0.29 % | 0.92 % | 26 | 0.20 % | 0.26 % |
| dec int8 dynamic per-channel, head fp32 | 23 | 0.28 % | 0.78 % | 27 | 0.16 % | 0 |
| dec 8-bit MatMulNBits b32, head 8-bit | 27 | 0.02 % | 0.13 % | 28 | 0 | 0 |
| dec 4-bit b32, head 8-bit | 24 | 0.14 % | 0.65 % | 23 | 0.24 % | 0.65 % |
| dec 4-bit b64, head 8-bit | 22 | 0.20 % | 1.05 % | 24 | 0.20 % | 0.52 % |
| **int8: 8-bit b32 enc + dec** | 26 | 0.08 % | 0.52 % | 28 | 0 | 0 |
| **int4: 4-bit b32 enc + dec** | 18 | 0.51 % | 1.70 % | 18 | 0.51 % | 1.56 % |
| 4-bit b64 enc + dec | 20 | 0.77 % | 1.44 % | 17 | 0.82 % | 1.69 % |

- Dynamic int8 (`quantize_dynamic`, MatMulInteger with one activation scale
  per tensor) breaks this encoder: the 2B turned a German clip into nonsense.
  Per-channel weights don't help. Weight-only 8-bit MatMulNBits (activations
  quantised per block of 32 at accuracy_level 4) is close to lossless, so
  that is the int8 kept, for both parts.
- The LM head (the tied embedding transposed, 16384 x 1024) is a constant
  MatMul weight, so the quantisers do see it. In 8-bit it costs nothing in
  text and saves 0.8–0.9 ms per token on the host (fp32 head: 67 MB read per
  token). The Nano 4-bit decoder with an fp32 head gave the same text as with
  the 8-bit head.
- int4 kept: block 32 (block 64 lost more as a pair on both models).
- The token embedding Gather stays fp32 (67 MB of each decoder file).

Kept (`$WORK/models/cohere-transcribe-2-0[-nano]-{fp32,int8,int4}/`, each
`encoder.onnx`, `decoder.onnx`, `tokens.txt`; the 2B's fp32 and int8 encoders
with `encoder.onnx.data`):

| files | encoder | decoder |
|---|---|---|
| 2B fp32 | 7 967 194 555 | 604 269 285 |
| 2B int8 | 2 247 793 222 | 218 406 018 |
| 2B int4 | 1 252 962 991 | 159 685 714 |
| Nano fp32 | 1 468 283 160 | 369 250 205 |
| Nano int8 | 415 475 573 | 152 201 422 |
| Nano int4 | 232 367 986 | 122 841 270 |

**Calibrated 4-bit encoder (#230).** `tools/quant4/quant4.py` (least-squares scales, bf16, blocks of 32) on the
fp32 encoder, its error weighted per input channel by `calib.py`'s statistics (each MatMul input's mean square
over held-out audio, on the app's `cohere` features). `calib_list.py` picks the audio: 8 FLEURS test clips per
language whose sentence no harness manifest uses. The 4-bit encoder alone left a small loss in Japanese, Korean
and Chinese, so the candidate keeps 58 layers in 8 bits (`--eight`: the subsampling and output projections, the
decoder's cross-attention keys and values, the first and last two conformer blocks). Paired with the shipped
8-bit decoder:

```sh
python tools/cohere2/calib_list.py $WORK --per-language 8 > wavs.txt
python tools/cohere2/calib.py fp32/encoder.onnx wavs.txt imatrix.npz --threads 8
B='subsampler/linear|proj/linear|[kv]_proj_2[4-7]'
python tools/quant4/quant4.py fp32/encoder.onnx q4c/encoder.onnx --block 32 --imatrix imatrix.npz --eight \
  "^/($B|(gate|up|down)_proj(_[1-3]|_4[4-7])?|[qkvo]_proj(_1|_2[23])?|pw[12](_1|_2[23])?)/MatMul\$"
cp int8/decoder.onnx int8/tokens.txt q4c/
```

The fp32 export re-made from the same snapshot, then `quantize.py`'s 8-bit, gives v19's files byte for byte.
Results: `docs/benchmarks/2026-12-nano-quant.md`.

fp16: not made. ONNX Runtime's CPU provider has no fp16 kernels for most of
these ops on x86 and only some on Arm, so an fp16 graph runs mostly as casts
around fp32 kernels; the weight-only 8- and 4-bit MatMulNBits files give the
size win with fp32 activations.

## 5. Host speed (`speed.py`)

```sh
OMP_NUM_THREADS=4 taskset -c 0-3 python tools/cohere2/speed.py clips --src $SRC --model-dir int8 --threads 4 --out s.json
python tools/cohere2/speed.py lengths --src $SRC --model-dir int8 --threads 4 --out l.json
python tools/cohere2/speed.py compare fp32.json int8.json
```

Ryzen AI Max+ 395 (Zen 5, AVX-512 VNNI), pinned to 1, 4 or 8 physical cores,
the 28 clips (488 s) decoded whole, language set. RTF = (front-end + encoder +
decoder) / audio; decoder ms per token counts the prompt call as one; load is
session creation with the files in the page cache. Host ratios between int8
and 4-bit don't carry over to Arm phones.

| model | runtime | weights | threads | RTF | encoder ms per s of audio | decoder ms per token | load s | peak RSS MB |
|---|---|---|---|---|---|---|---|---|
| 2B | PyTorch | fp32 | 1 | 0.573 | | | 2.0 | 12 952 |
| 2B | PyTorch | fp32 | 4 | 0.270 | | | 1.0 | 12 963 |
| 2B | PyTorch | fp32 | 8 | 0.200 | | | 0.8 | 12 988 |
| 2B | ORT | fp32 | 1 | 0.296 | 205 | 21.6 | 5.6 | 8 889 |
| 2B | ORT | fp32 | 4 | 0.119 | 59 | 14.0 | 5.6 | 8 873 |
| 2B | ORT | fp32 | 8 | 0.102 | 39 | 14.9 | 6.0 | 8 902 |
| 2B | ORT | int8 | 1 | 0.214 | 163 | 12.0 | 3.5 | 3 540 |
| 2B | ORT | int8 | 4 | 0.081 | 51 | 7.1 | 3.5 | 3 540 |
| 2B | ORT | int8 | 8 | 0.071 | 36 | 8.2 | 3.6 | 3 545 |
| 2B | ORT | int4 | 1 | 0.227 | 181 | 10.6 | 3.5 | 3 057 |
| 2B | ORT | int4 | 4 | 0.083 | 57 | 6.1 | 3.6 | 3 060 |
| 2B | ORT | int4 | 8 | 0.068 | 37 | 7.2 | 3.7 | 3 057 |
| Nano | PyTorch | fp32 | 1 | 0.162 | | | 0.7 | 3 294 |
| Nano | PyTorch | fp32 | 4 | 0.096 | | | 0.5 | 3 310 |
| Nano | PyTorch | fp32 | 8 | 0.083 | | | 0.5 | 3 322 |
| Nano | ORT | fp32 | 1 | 0.089 | 40 | 11.4 | 1.9 | 3 069 |
| Nano | ORT | fp32 | 4 | 0.045 | 12 | 7.6 | 1.9 | 3 114 |
| Nano | ORT | fp32 | 8 | 0.043 | 9 | 7.9 | 2.3 | 3 095 |
| Nano | ORT | int8 | 1 | 0.059 | 34 | 5.7 | 1.0 | 1 378 |
| Nano | ORT | int8 | 4 | 0.028 | 11 | 3.7 | 1.1 | 1 378 |
| Nano | ORT | int8 | 8 | 0.026 | 8 | 4.1 | 1.1 | 1 367 |
| Nano | ORT | int4 | 1 | 0.059 | 38 | 4.9 | 0.9 | 1 112 |
| Nano | ORT | int4 | 4 | 0.025 | 12 | 3.0 | 1.0 | 1 115 |
| Nano | ORT | int4 | 8 | 0.024 | 9 | 3.5 | 1.0 | 1 115 |

PyTorch rows are `reference.py` (the card's path: transformers' feature
extractor and `generate`; its RSS includes the bf16 checkpoint's 4.3 GB of
mapped pages for the 2B). The ONNX rows' front-end (knf from Python) adds
0.8 ms per second of audio. The decoder dominates: the fp32 decoders read
their 67 MB fp32 LM head and copy the 512-slot cache on every token, and 8
threads are slower than 4 for it.

Encoder time against audio length (median of 3, ms, front-end included), for
the streaming question:

| | 1 s | 2 s | 5 s | 10 s | 20 s | 30 s |
|---|---|---|---|---|---|---|
| 2B fp32, 4 threads | 186 | 226 | 372 | 628 | 1 142 | 1 717 |
| 2B fp32, 8 threads | 159 | 177 | 256 | 410 | 738 | 1 103 |
| 2B int8, 4 threads | 91 | 142 | 286 | 516 | 989 | 1 536 |
| 2B int8, 8 threads | 70 | 96 | 184 | 338 | 676 | 1 031 |
| Nano int8, 4 threads | 22 | 32 | 67 | 119 | 224 | 346 |

Re-encoding the growing utterance every second keeps up with the 2B's
encoder alone to about 25–30 s at 8 threads, but every pass also re-decodes the
text (about 5 tokens per second of audio at 7–8 ms per token for the 2B int8):
10 s costs 0.34 + 0.41 s at 8 threads, 20 s 0.68 + 0.82 s. So the 2B can
re-transcribe once a second for roughly the first 10 s of an utterance on
this CPU; the Nano (int8, 4 threads: 30 s costs 0.35 + 0.55 s) for about 30 s.
A 0.5 s cadence halves those spans. A streaming setup would also want the
decoder to reuse the previous pass's tokens (not done here).

## 6. Word timestamps (`timestamps.py`)

```sh
python tools/cohere2/export_onnx.py export --src $SRC --out ts --alignment --skip-decoder   # ts/encoder-ts.onnx
python tools/cohere2/timestamps.py --src $SRC --model-dir $WORK/models/cohere-transcribe-2-0-nano-fp32 \
  --encoder $PWD/ts/encoder-ts.onnx --out ts-nano.json
```

The two timestamp heads read encoder blocks before the final norm (2B:
blocks 8 and 24; Nano: 8 and 18). `--alignment` adds their logits as two more
encoder outputs: `ctc_logits` [1, T', 14965] (the word timestamp head, a 1x1
convolution, 80 ms frames) and `boundary_logits` [1, T, 2] (the word boundary
head, a small dilated CNN over block states and the log-mel features, 10 ms
frames); +54 MB on the Nano. sherpa v1.13.8 already runs such an encoder:
it asks for every output and uses the first two. Turning the logits into word
times (CTC forced alignment of the transcript in the alignment tokenizer's
labels, then boundary refinement) is transformers'
`CohereAsrV2Processor.align_word_timestamps`; an app would need a port of it.

Nano, 28 clips, language set:

| encoder | text = samples.json | words timed as in samples.json | mean / largest start-end difference |
|---|---|---|---|
| fp32 | 28 | 28 | 0.1 ms / 80 ms (identical to PyTorch on the same features) |
| 8-bit MatMulNBits b32 | 28 | 28 | 2.8 ms / 1.94 s (one word) |
| 4-bit b64 | 18 | 19 | 4.1 ms / 0.99 s |

The fp32 heads' logits are within 0.26 (CTC) and 0.004 (boundary) of
PyTorch's. The 4-bit row is block 64, tested before block 32 was picked. The
2B wasn't exported with the heads (another 8 GB file); the same command does
it.

`timestamp_survival.py` measures it on more clips (100 `ls-clean`, 4 of each
FLEURS set): it times one transcript per clip (the fp32 alignment encoder's)
from each encoder's logits and from PyTorch's, so the words line up one to
one; results in `docs/benchmarks/2026-12-cohere-transcribe-2-tables.md`.

```sh
python tools/cohere2/quantize.py encoder --src ts/encoder-ts.onnx --out ts-int8/encoder-ts.onnx --bits 8 --block 32
python tools/cohere2/quantize.py encoder --src ts/encoder-ts.onnx --out ts-int4/encoder-ts.onnx --bits 4 --block 32
$WORK/venv/bin/python tools/cohere2/timestamp_survival.py prep --work $WORK --out clips.npz
python tools/cohere2/timestamp_survival.py run --src $SRC --decoder-dir $WORK/models/cohere-transcribe-2-0-nano-fp32 \
  --clips clips.npz --variants fp32=ts/encoder-ts.onnx,int8=ts-int8/encoder-ts.onnx,int4=ts-int4/encoder-ts.onnx --out ts-nano.json
```

## What the sherpa-onnx patch must change

sherpa-onnx v1.13.8's Cohere code
(`offline-recognizer-cohere-transcribe-impl.h`, `offline-cohere-transcribe-model.cc`,
`offline-cohere-transcribe-greedy-search-decoder.cc`, `offline-stream.cc`)
runs these files once these change; `asrbench/cohere2.py` is the reference
for each:

1. **Prompt.** v2 is told apart by the encoder metadata `model_type`
   (`cohere-transcribe-2.0`; v1's is `cohere-transcribe-03-2026`). Its prompt is
   6 tokens, `▁ <|startofcontext|> <|startoftranscript|> <|pnc|>
   <|verbatim|> <|lang|>` (ids 13764, 7, 4, 5, 221, then e.g. 62 for en),
   instead of v1's 9 (no emotion, ITN, timestamp or diarize tokens; punctuation
   is always on, so `use_itn` / `use_punct` don't apply).
2. **Auto language.** An empty language means `<|unklang|>` (id 21) for v2;
   v1 refuses to decode without one. Card: auto matches a set language from
   4 s up; pass the language on shorter clips when it's known.
3. **Transcript mode.** A new option for `<|verbatim|>` (keeps fillers and
   repetitions, the default) or `<|clean|>` (id 222, drops them; suits
   dictation).
4. **head_dim from the cache.** v1 computes head_dim as the cross-attention
   width (1024) over the cache's head count (4: the grouped-query key-value
   heads), 256, and would allocate a cache ONNX Runtime rejects. Read it from
   the decoder's cache shape (dim 4) or the `head_dim` metadata (128).
5. **Token budget.** v1 allows 6 tokens per second of audio; FLEURS Greek runs
   at 6.8, so its decodes would lose their ends. 10 per second + 10 works
   here. Cap it at `max_seq_len` minus the prompt length: v1 caps at
   `max_seq_len`, so the last steps would write past the 512-slot cache (an
   ONNX Runtime error, caught, and the whole utterance returned empty).
6. **Special tokens.** Drop `<|…|>`, `<unk>` and `<pad>` ids from the text; v1
   appends every token's symbol. (None appeared before `<|endoftext|>` on the
   28 clips; transformers drops them.)
7. **Front-end** (the `cohere` set-up; today's gives 3–5 more clips of 28 with
   different text, CER +0.2 %): `window_type` `hanning` (symmetric),
   `high_freq` 0 (8 kHz), `snip_edges` true with 200 zero samples added on
   both sides and the last frame dropped (n // 160 frames), knf's
   `use_log_fbank` off and `log(x + 2^-24)` applied in sherpa, and the
   per-feature normalisation with the sample variance (n − 1). Pre-emphasis
   0.97 and no dither stay. `CohereHasSignal` still short-circuits digital
   silence (it normalises to 0).

Not needed: the decoder takes the whole prompt in one call and returns only
the last position's logits (shape [1, 1, 16384], which v1's
`(shape[1] - 1) * vocab` indexing handles); the `offset` input, the 5-D caches
and the cross-attention keys and values from the encoder are v1's contract.
