# Cohere Transcribe 2: runtimes (#199, phase b)

Which runtimes can run Cohere Transcribe 2.0 (2B) and 2.0 Nano (450M) on Android and on a desktop, and how
fast our own GGUF builds run on a CPU. Survey as of 2026-12-08, four days after the release. The ONNX export to
the app's sherpa-onnx contract is phase (a), elsewhere in `tools/cohere2/`.

**Short answer.**

- Three GGUF runtimes support v2 in their source: transcribe.cpp, CrispASR and speech.cpp. **transcribe.cpp**
  fits best: an MIT tree whose only dependencies are MIT, a plain NDK cross-compile with no changes (5.2 MB
  stripped for arm64), and a Vulkan backend.
- Our GGUFs come from the official safetensors through its converter. At F16 and Q8_0 they give Cohere's
  expected transcripts: the Nano on 28 of 28 test clips byte for byte, the 2B on 27, and on the 28th it gives
  NeMo's transcript, where Cohere's two references disagree. The K-quants drift by commas and spellings
  without a WER cost on these clips.
- On a Zen 5 CPU at 4 threads, the 2B runs 8.8× real time at Q8_0 and 18× at Q4_K_M; the Nano runs 32× and 46×.
- sherpa-onnx upstream doesn't support v2 yet: there's an open issue, and a fork has the small C++ changes.

## Survey

v2 is a new architecture, not a retrained v1: FastConformer encoder with RoPE, per-head QK RMSNorm, SwiGLU
feed-forwards and RMSNorm; a Transformer decoder with grouped-query self-attention (2B: 8 heads, 4 KV heads),
QK-norm and RoPE; tied embeddings; a CTC head and a word boundary head for word times; a 6-token prompt (v1: 9).
Support for v1 (`cohere-transcribe-03-2026`) does not count. "Size" is the stripped native library for Android
arm64-v8a where we built it.

| Runtime | v2 support (evidence) | Licence (whole tree) | Android | Vulkan for v2 | Size | Verdict |
|---|---|---|---|---|---|---|
| [transcribe.cpp](https://github.com/handy-computer/transcribe.cpp) (handy-computer) | Yes: `src/arch/cohere_v2/` (GQA KV cache, NEOX RoPE on QK-normed q/k, SwiGLU), release 0.6.0 = commit `fcdf11ce` (2026-12-07); converter `scripts/convert-cohere_v2.py` | MIT; vendors ggml (MIT, pinned `2ca32666` + 6 patches), miniz (MIT), a Silero VAD port (MIT); tinyBLAS/llamafile sgemm is part of ggml. No GPL/LGPL, no network fetch at build time | Not documented, but builds with the NDK as is (we built it: plain CMake + `android.toolchain.cmake`) | Yes (`TRANSCRIBE_VULKAN`; upstream publishes Vulkan timings for this model) | 5.2 MB CPU (all 25 model families compiled in); +22.3 MB for `libggml-vulkan.so` | **Use for GGUF.** Built, measured below |
| [CrispASR](https://github.com/CrispStrobe/CrispASR) | Yes: `src/cohere_v2.cpp` (q/k norms, `dec_kv_heads`), v0.8.57 | MIT core, ggml fork submodule (MIT). Optional parts need care: espeak-ng (GPL/LGPL) is dlopen'ed by default (`CRISPASR_WITH_ESPEAK_NG=AUTO`; `ON` makes the binary GPL), Linux release tarballs bundle libgomp/OpenBLAS, a `c2pa-audio` submodule has no licence GitHub recognises, CMake fetches ogg/opus/opusfile/opencore-amr for optional codecs | `build-android.sh` (NDK, optional Vulkan) | Backend exists; for cohere_v2 "Vulkan is opt-in until measured" (its docs) | Not built: one monolith with dozens of TTS, ASR and music models | Works, but a much larger, faster-moving tree to audit and trim; second choice |
| [speech.cpp](https://github.com/nyosegawa/speech.cpp) (v0.15.0) | Yes: `src/families/cohere-transcribe/` (QK norms, `num_kv_heads`, `rope_theta`); its own GGUF layout | MIT; ggml fork (MIT), cpp-httplib (MIT), miniaudio (public domain/MIT-0) | No Android target (macOS, Windows, Linux) | Yes (its Vulkan shaders handle this model's encoder) | Not built | Desktop option; no Android path |
| [llama.cpp](https://github.com/ggml-org/llama.cpp) mtmd | Not merged: PR #34034 "mtmd, model: support cohere-transcribe-2.0" (open, 2026-12-07; adds encoder-decoder support to libllama) | MIT | Yes (llama.cpp builds for Android) | Would follow once merged | n/a | Watch |
| [whisper.cpp](https://github.com/ggml-org/whisper.cpp) | No (Whisper only; no issue or PR mentions Cohere) | MIT | Yes | n/a | n/a | No |
| [NeMo-Speech.cpp](https://github.com/NVIDIA/NeMo-Speech.cpp) | No (NeMo models only; nothing about Cohere) | Apache-2.0 | Desktop | n/a | n/a | No |
| sherpa-onnx upstream | No release supports v2 (latest v2.0.3, 2026-11-22). Issue [#4418](https://github.com/k2-fsa/sherpa-onnx/issues/4418) (open) asks for the Nano export | Apache-2.0 (our source build keeps TTS off for D3) | Yes (what the app uses) | No (ORT has no Vulkan EP) | in the app already | See the next section |
| ONNX conversions + transformers.js (`onnx-community/cohere-transcribe-2.0-ONNX`, `whisperian/…`, `Masterx/…`) | Reference only: onnx-community's layout is `encoder_model` (acoustic states + both timing outputs) and a merged cached `decoder_model_merged`, fp32 / q4 / q4f16 (the fp32 2B encoder is 8 GB of external data) | Apache-2.0 weights; transformers.js Apache-2.0 | transformers.js is JS (browser/Node), not a fit for the app | WebGPU in browsers, not validated by the card | n/a | Phase (a) makes our own export |
| [LiteRT-LM](https://github.com/google-ai-edge/LiteRT-LM) (`litert-community/cohere-transcribe-2.0`, `-nano`) | Yes for transcripts, via a `.litertlm` conversion (`hf-to-litertlm`, `asr/export_cohere_asr_v2.py`); the card ran it on a Pixel 8a CPU with LiteRT-LM v0.19.0's `omni_runner` | LiteRT-LM Apache-2.0; its runner loads Dawn's `libwebgpu_dawn.so` (BSD-3) even on the CPU | Yes (Bazel, NDK r28b, API 31+) | GPU through WebGPU/OpenCL, not Vulkan directly | not measured | One language baked into each file (English published), 30 s window, no word timestamps, speed "not benchmarked yet", Bazel build; not a fit today |
| ExecuTorch / XNNPACK | No export exists for `cohere_asr_v2` (no issue or PR mentions Cohere Transcribe; we'd have to `torch.export` the encoder and a cached decoder ourselves) | BSD-3 | Yes | Vulkan delegate exists, not for this model | n/a | Would be a new export project; no reason to prefer it over ONNX or GGUF |
| MNN, MLC-LLM | No (nothing for Cohere ASR) | Apache-2.0 | Yes | Yes (MLC) | n/a | No |
| vLLM (CPU) | Yes (`CohereLabs/cohere-transcribe-2.0-vllm`, Cohere's own) | Apache-2.0 | No | No (CUDA/ROCm; the CPU backend is x86 Python) | n/a | Server only, needs Python + PyTorch; not for the app or a light desktop loop |
| [cohere_transcribe_rs](https://github.com/second-state/cohere_transcribe_rs) | Yes (MLX or libtorch) | Apache-2.0, but libtorch (BSD-3) is a ~GB dependency | No | No (MLX = Apple GPU; libtorch CPU) | n/a | No |
| mlx-audio, Core ML conversions | Apple only | | No | No | n/a | No |

Model licence: Apache-2.0 for both checkpoints (model card), so any of these runtimes may redistribute converted
weights with attribution.

## sherpa-onnx upstream and v2

- No commit or release after v1.13.8 adds Cohere Transcribe 2.0; upstream has moved to v2.0.x (v2.0.0
  2026-10-23 … v2.0.3 2026-11-22), so even a v1 recognizer bump means a major-version upgrade. Upstream's own
  plan in #4418: export scripts under `scripts/cohere_transcribe/v2`, keeping the existing recognizer's interface.
- A fork (`graehl/sherpa-onnx-fusion`, commit `aebc9af14`, linked from #4418) runs the Nano in the existing
  `OfflineCohereTranscribeModel` with three C++ changes, all small enough to back-port onto our v1.13.8 tree:
  1. GQA head size: v1 computes `head_dim = hidden / num_heads` (256 for v2, which needs 128 with 4 KV heads);
     the fork reads it from the decoder's self-cache input shape `[layers, 1, kv_heads, max_len, head_dim]`.
  2. The 6-token v2 prompt `▁ <|startofcontext|> <|startoftranscript|> <|pnc|> <|verbatim|>|<|clean|> <|lang|>`
     instead of v1's 9 tokens, chosen from a `model_type` metadata value.
  3. A larger decode budget than v1's 6 tokens per second of audio (dense languages such as Arabic hit it).
- Same model I/O as v1 otherwise: encoder `[1, 128, T]` mel in, cross K/V out; decoder takes tokens, self K/V
  cache, cross K/V and `offset`.
- A third party (`Sporer/sherpa-onnx-cohere-transcribe-2.0-nano-int4`) avoided C++ changes altogether: its
  decoder graph ignores the 9 prompt tokens sherpa sends on prefill and rebuilds the 6-token prompt inside
  the graph from the language and the ITN flag (`use_itn` picks clean vs verbatim). That runs on stock 1.13.8,
  but the prompt hack lives in the graph and the token budget limit stays.

## Our GGUF build (transcribe.cpp)

transcribe.cpp at commit `fcdf11ce393741db1bf7a84c9d3b6d74c6684866` (release 0.6.0, 2026-12-07), unmodified.
Scripts in `ggml/` (see Reproduce).

### Conversion

- Source: the official checkpoints, `CohereLabs/cohere-transcribe-2.0` at `48365bd7` and `-nano` at `5c711e69`
  (bf16 safetensors). Their weights are those of `2562dea0`, the revision upstream's converter was pinned to:
  the later commits only edit the model card.
- Converter: transcribe.cpp's `scripts/convert-cohere_v2.py`, run through `ggml/convert_wrapper.py`. The
  converter was written against Cohere's pre-release Transformers; the released `cohere_asr_v2` processor no
  longer has five names it cross-checks against (the prompt's word-start marker, the transcript modes, and the
  CTC-vocabulary helpers, since the release reads that vocabulary from `alignment_tokenizer/` instead). The
  wrapper puts them back and runs the converter unchanged. The CTC normalisation it supplies (NFKC + casefold,
  punctuation and symbols dropped except `.`) reproduces all 14,716 pieces of the released alignment tokenizer
  at the same ids, which the converter checks; it only feeds the word-timestamp tables.
- Output: a BF16 GGUF holding every tensor bit-exact (the converter reads the file back and compares). Matrices
  BF16; norms, biases, conv kernels, the mel filterbank and both timestamp heads F32. Nano: 915 tensors,
  898 MiB, 4.5 GB peak RAM, 8 s. 2B: 1,779 tensors, 4,142 MiB, 18.3 GB peak RAM, 27 s.
- Quantisation: `transcribe-quantize` presets F16, Q8_0, Q6_K, Q5_K_M, Q4_K_M. It has no plain Q5_K/Q4_K
  preset, so the K rows use its `_M` recipes. Encoder and decoder are treated alike. What stays out of the main
  type: the timestamp heads, norms and depthwise/subsampling conv kernels stay F32 in every preset (the
  converter stores the pointwise convs as 2-D matrices, so they follow the matrices); in the `_M` presets the
  attention output projections are Q8_0, the tied token embedding (= the LM head) Q6_K,
  and every SwiGLU `down_proj` (encoder and decoder) one step up (Q6_K in Q5_K_M, Q5_K in Q4_K_M); K-quant
  rows whose width isn't a multiple of 256 fall back to Q8_0. In F16/Q8_0/Q6_K the tied embedding takes the
  main type. Quantising takes 1–16 s (Nano) and 8–70 s (2B) at 6–7 GB peak RAM for the 2B.
- The conversion is deterministic: re-running `ggml/make_ggufs.sh` gave the Nano BF16 and Q8_0 files byte
  for byte. Our files have the same sizes as the `handy-computer` GGUFs on Hugging Face but different hashes
  (metadata).

| File | Bytes | sha256 |
|---|---:|---|
| `cohere-transcribe-2.0-BF16.gguf` | 4,343,263,616 | `928f9424f94deb2ac6c54d4aafe3cf111fddd5d36fcd16a76620a923bc0bb975` |
| `cohere-transcribe-2.0-F16.gguf` | 4,343,263,616 | `aa3f4af4ab2af2c1a7d91c7f488ed33f5a8c5168b760032a8aa632352779c82e` |
| `cohere-transcribe-2.0-Q8_0.gguf` | 2,352,361,856 | `7a3be0e5dfb96a1d7d96ad23d8e395f1963304f3f148031a975139f13be3a2c0` |
| `cohere-transcribe-2.0-Q6_K.gguf` | 1,838,045,568 | `f56f6985eb0d0aa730abfc89df51033dfa93db2c121beea75c61f2ce41a952ce` |
| `cohere-transcribe-2.0-Q5_K_M.gguf` | 1,660,023,168 | `e7137336e3cbeaa744c0385a5b329cf5b1e364f46ee31f923f82d8c0d93b283a` |
| `cohere-transcribe-2.0-Q4_K_M.gguf` | 1,404,711,296 | `49f604216315ef2c4b20bc65b8c4985ea4ed07b9057d69389232512260895366` |
| `cohere-transcribe-2.0-nano-BF16.gguf` | 941,902,880 | `22cbec705a9a44defc4a4117fddafc4145ae2c4e2d62310ac6d5f9ea00826235` |
| `cohere-transcribe-2.0-nano-F16.gguf` | 941,902,880 | `0c05a7972300af9843640ac2f6d354e9585bb64a19cde161753663e4bb657bb1` |
| `cohere-transcribe-2.0-nano-Q8_0.gguf` | 527,797,280 | `a2ea145af1995efd305cb388ad6155b4d628ada535c1ca8b4e0c74076962483b` |
| `cohere-transcribe-2.0-nano-Q6_K.gguf` | 420,820,000 | `0f544202c99caf07d2150d3744996c0f52e0bc677a029600202b3e820c6ed940` |
| `cohere-transcribe-2.0-nano-Q5_K_M.gguf` | 385,788,960 | `528de1df55ead051b681a5e8c81191467e77420d4aeee736f745d6823822237a` |
| `cohere-transcribe-2.0-nano-Q4_K_M.gguf` | 334,728,224 | `c9e6e84e0f434664d741660d58930bce6cd2abd91936c772201f69d21f224770` |

### Text check against Cohere's expected outputs

The reference is each model repo's `tests/samples.json`: 28 FLEURS clips (2 per language, 488.4 s in total),
the transcript Cohere's Transformers implementation gives (greedy, fp32, verbatim) and NeMo's. Our runs use
the clip's language, verbatim style, no timestamps. "Exact" compares the text byte for byte; CER is against
that reference. As a rough accuracy number the tables also give WER/CER against the FLEURS human transcripts
(light normalisation: NFKC, casefold, punctuation removed), which is far too few clips for a benchmark.

| Model | Set | Quant | Exact /28 | Exact or = NeMo | CER % vs reference | FLEURS WER % | FLEURS CER zh/ja % |
|---|---|---|---:|---:|---:|---:|---:|
| Nano | native | F16 | 28 | 28 | 0.00 | 11.30 | 9.61 |
| Nano | native | Q8_0 | 28 | 28 | 0.00 | 11.30 | 9.61 |
| Nano | native | Q6_K | 26 | 26 | 0.08 | 11.04 | 9.61 |
| Nano | native | Q5_K_M | 25 | 25 | 0.18 | 11.04 | 10.04 |
| Nano | native | Q4_K_M | 21 | 21 | 0.41 | 10.51 | 8.30 |
| Nano | auto | Q8_0 | 26 | 26 | 0.08 | 11.43 | 8.30 |
| Nano | auto | Q4_K_M | 19 | 19 | 0.53 | 10.51 | 6.99 |
| Nano | clean | Q8_0 | 26 | 27 | 0.04 | 11.43 | 9.61 |
| 2B | native | F16 | 27 | 28 | 0.12 | 9.33 | 12.23 |
| 2B | native | Q8_0 | 27 | 28 | 0.12 | 9.33 | 12.23 |
| 2B | native | Q6_K | 26 | 26 | 0.06 | 9.33 | 12.23 |
| 2B | native | Q5_K_M | 26 | 27 | 0.18 | 9.20 | 12.23 |
| 2B | native | Q4_K_M | 21 | 22 | 0.33 | 9.20 | 12.23 |
| 2B | avx2 | F16 | 27 | 28 | 0.12 | 9.33 | 12.23 |
| 2B | avx2 | Q8_0 | 27 | 28 | 0.12 | 9.33 | 12.23 |
| 2B | avx2 | Q6_K | 26 | 26 | 0.06 | 9.33 | 12.23 |
| 2B | avx2 | Q5_K_M | 26 | 27 | 0.18 | 9.20 | 12.23 |
| 2B | avx2 | Q4_K_M | 23 | 24 | 0.29 | 9.20 | 12.23 |
| 2B | auto | Q8_0 | 25 | 25 | 0.08 | 9.33 | 12.23 |
| 2B | auto | Q4_K_M | 22 | 23 | 0.35 | 9.33 | 12.23 |
| 2B | clean | Q8_0 | 26 | 26 | 0.18 | 9.33 | 12.23 |

Sets: `native`/`avx2` = the clip's language given; `auto` = no language (the model's `<|unklang|>` prompt);
`clean` = clean transcript style, scored against Cohere's clean outputs. 8 threads; the text is byte-identical
at 1, 4, 6 and 8 threads, but the build can change it (the K-quant kernels differ between the AVX-512 and AVX2
builds).

- **F16 and Q8_0 reproduce Cohere's output.** The Nano matches all 28 clips byte for byte. The 2B matches 27;
  the 28th (`en_us-1852`) gives exactly NeMo's transcript, which is one of the two cases where Cohere's own
  references disagree (Transformers applies the feature extractor's dither at inference, NeMo doesn't; the
  file lists it under `differences`).
- **K-quants drift in small ways:** commas, hyphenation (`Trekking-Touren` → `Trekkingtouren`), a name's
  spelling, a Chinese name in characters. The FLEURS WER doesn't get worse (it ticks down by noise; the zh/ja
  CER moves both ways), so on this small set the drift shows up as lost fidelity to the reference model, not
  lost accuracy.
- **Auto language works:** every auto-mode transcript is in the right language and script (transcribe.cpp
  doesn't report the detected language; this is judged from the text). The differences from the
  forced-language output are punctuation, spelling and digits vs numerals.
- Our numbers line up with published ones on the same clips: CrispASR reports a FLEURS mean WER of 9.33 %
  for the 2B and 11.2–11.3 % for the Nano.

### Speed (CPU)

AMD Ryzen AI Max+ 395 (Zen 5, AVX-512 with VNNI and BF16), 16 cores / 32 threads, LPDDR5X; cores at
4.87 GHz during the runs. One process per row: load the GGUF (memory-mapped), one untimed warm-up clip, then
the 28 clips in a row. RTF = summed wall time of the 28 `transcribe_run` calls / 488.4 s of audio. Encode and
decode are transcribe.cpp's own timers. Load is the warm-page-cache load (mmap: the weights are read lazily
during the first run; F16 is slower because transcribe.cpp converts it at load). Peak RSS from GNU time,
including the mapped weights. Threads pinned to the first N logical CPUs (8 = 8 physical cores of one CCD),
nice 19, nothing else running on those cores. `native` = `-march=native`; `avx2` = AVX2/FMA/F16C/BMI2 only.

| Model | Build | Quant | RTF (× real time), 1 thread | 4 threads | 6 threads | 8 threads | Encode / decode s, 4 threads | Load ms | Peak RSS MB |
|---|---|---|---:|---:|---:|---:|---:|---:|---:|
| Nano | native | F16 | 0.110 (9.1×) | 0.049 (21×) | – | 0.046 (22×) | 11.4 / 11.9 | 698 | 2,975 |
| Nano | native | Q8_0 | 0.094 (11×) | 0.031 (32×) | – | 0.026 (39×) | 10.4 / 4.4 | 22 | 714 |
| Nano | native | Q6_K | 0.054 (19×) | 0.021 (48×) | – | 0.018 (55×) | 6.2 / 3.7 | 15 | 609 |
| Nano | native | Q5_K_M | 0.055 (18×) | 0.020 (49×) | – | 0.017 (57×) | 6.2 / 3.3 | 16 | 575 |
| Nano | native | Q4_K_M | 0.054 (19×) | 0.022 (46×) | – | 0.018 (57×) | 6.2 / 4.0 | 16 | 527 |
| 2B | native | F16 | 0.413 (2.4×) | 0.147 (6.8×) | – | 0.112 (8.9×) | 48.6 / 23.0 | 3275 | 12,629 |
| 2B | native | Q8_0 | 0.377 (2.7×) | 0.114 (8.8×) | – | 0.083 (12×) | 46.3 / 9.0 | 21 | 2,449 |
| 2B | native | Q6_K | 0.170 (5.9×) | 0.061 (17×) | – | 0.044 (23×) | 21.8 / 7.4 | 23 | 1,967 |
| 2B | native | Q5_K_M | 0.173 (5.8×) | 0.059 (17×) | – | 0.045 (22×) | 21.4 / 7.2 | 22 | 1,797 |
| 2B | native | Q4_K_M | 0.167 (6.0×) | 0.057 (18×) | – | 0.040 (25×) | 20.6 / 6.7 | 22 | 1,554 |
| 2B | avx2 | F16 | 0.512 (2.0×) | 0.174 (5.7×) | – | 0.132 (7.6×) | 61.7 / 22.8 | 3345 | 12,628 |
| 2B | avx2 | Q8_0 | 0.446 (2.2×) | 0.135 (7.4×) | 0.101 (9.9×) | 0.089 (11×) | 56.9 / 8.8 | 21 | 2,450 |
| 2B | avx2 | Q6_K | 0.319 (3.1×) | 0.102 (9.8×) | – | 0.072 (14×) | 42.0 / 7.4 | 22 | 1,967 |
| 2B | avx2 | Q5_K_M | 0.316 (3.2×) | 0.110 (9.1×) | – | 0.068 (15×) | 42.4 / 11.1 | 22 | 1,798 |
| 2B | avx2 | Q4_K_M | 0.309 (3.2×) | 0.100 (10.0×) | 0.073 (14×) | 0.067 (15×) | 41.1 / 7.5 | 21 | 1,554 |

- **Q4_K_M is the fastest preset and Q8_0 is not**: on this CPU the K-quants run the encoder about twice as
  fast as Q8_0 (2B, 4 threads: 20.6 s vs 46.3 s of encoder time), and they're smaller. The gap shrinks with
  the AVX2-only build (41 s vs 57 s), so part of it comes from AVX-512/VNNI kernels.
- **Decode doesn't scale past 4 threads**: decode time is flat or worse at 8 threads (one token at a time,
  thread sync dominates). Encode scales well.
- **F16 is a bad CPU choice**: transcribe.cpp converts it at load (3.3 s for the 2B) and holds about 3× the
  file in RAM (12.6 GB for the 2B).
- **Load time**: about 20 ms with the page cache warm, because the file is memory-mapped and read during the
  first run. Copying the weights instead (`TRANSCRIBE_NO_MMAP=1`) takes 547 ms (2B Q8_0), 347 ms (2B
  Q4_K_M), 156 ms (Nano Q8_0) and 104 ms (Nano Q4_K_M), also from a warm cache. A cold start adds reading the
  file from storage.

### Android

Cross-compiled with NDK r26d (26.3.11579264) for arm64-v8a, API 28 (the app's minSdk), release,
`-march=armv8.2-a+dotprod+fp16`, libc++ static, shared libraries:

| Library | Stripped bytes | NEEDED |
|---|---:|---|
| `libtranscribe.so` | 3,076,648 | libggml, libggml-cpu, libggml-base, libm, libdl, libc |
| `libggml-base.so` | 1,182,184 | libm, libdl, libc |
| `libggml-cpu.so` | 797,632 | libggml-base, libm, libdl, libc |
| `libggml.so` | 127,744 | libggml-cpu, libggml-base, libm, libdl, libc |
| **total, CPU** | **5,184,208** | |
| `libggml-vulkan.so` (Vulkan build) | 22,253,336 | libggml-base, libvulkan, libm, libdl, libc |
| **total, CPU + Vulkan** | **26,891,496** | (`libtranscribe.so` is 2,530,240 in that build) |

- Only system libraries are needed; no libc++_shared, no OpenMP.
- `libtranscribe.so` carries all 25 model families; transcribe.cpp has no switch to build one family, so a
  Cohere-only library would need a small CMake patch (not tried).
- The Vulkan build is a configuration check only (never run). It needs Vulkan-Hpp and SPIR-V headers the NDK
  doesn't ship (Khronos `Vulkan-Headers` and `SPIRV-Headers`, tag `vulkan-sdk-1.4.341.0`, Apache-2.0/MIT,
  header-only), the NDK's `glslc`, and API 28+ (`vkGetPhysicalDeviceFeatures2` is not in API 26's
  `libvulkan.so`). Most of its 22 MB is embedded SPIR-V for every ggml op and type.
- One arch flag for all phones. ggml can instead build several CPU variants and pick one at run time
  (`GGML_CPU_ALL_VARIANTS` + `GGML_BACKEND_DL`), at the cost of one `libggml-cpu-*.so` per variant.

## Voice loop (desktop)

**Runtime: transcribe.cpp.** It is a C library with a CLI and Python (`transcribe-cpp` 0.6.0 on PyPI), Rust,
Swift and TypeScript bindings; no Docker, and no Python needed when the loop links the C API. Its default
Linux Python provider ships the Vulkan backend as a loadable module and falls back to the CPU when no Vulkan
driver loads. Long audio is chunked internally (pieces up to 35 s), and there's a streaming API, Silero VAD and
an end-of-turn model in the same library.

**Vulkan for this architecture** (survey only; no GPU work was run for this report):

| Runtime | Vulkan with Cohere Transcribe 2 |
|---|---|
| transcribe.cpp | Yes; upstream measured it: on a Ryzen 7 PRO 4750U's iGPU the 2B Q8_0 runs 9.7× real time against 5.6× on its CPU (11 s clip) |
| speech.cpp | Yes (its encoder code handles the Vulkan staging precision); desktop only, has an HTTP server |
| CrispASR | Backend exists; for `cohere_v2` its docs say "Vulkan is opt-in until measured" |
| llama.cpp | Only once PR #34034 lands |
| sherpa-onnx / ONNX Runtime | No Vulkan execution provider |
| vLLM, cohere_transcribe_rs, mlx-audio | No (CUDA/ROCm, libtorch/MLX, Apple) |

**2B speed on the Zen 5 CPU** (from the tables above, RTF / × real time): Q8_0 0.377 (2.7×) at 1 thread,
0.114 (8.8×) at 4, 0.083 (12×) at 8; Q4_K_M 0.167 (6.0×), 0.057 (18×), 0.040 (25×). Peak RSS 2.4 GB (Q8_0) and
1.6 GB (Q4_K_M).

**Estimate for a 6-core i7-8750H** (Coffee Lake, AVX2/FMA/F16C, no AVX-512 or VNNI, DDR4-2666 dual channel).
Not measured on that machine. Method: start from the AVX2-only build on the Zen 5 (same ISA as the i7-8750H, so
no AVX-512/VNNI kernels), split each run into encoder and decoder time, and scale:

- Encoder (compute-bound matrix multiplies): both cores issue two 256-bit FMAs per cycle, so per-thread speed
  scales with clock. The Zen 5 ran at 4.87 GHz; the i7-8750H turbos to 3.9 GHz on all six cores, and a laptop
  under sustained load often settles near 3.0 GHz. Factor 1.25 (4.87/3.9) to 1.62 (4.87/3.0).
- Decoder (one token at a time, reading about 140 MB of Q8_0 decoder weights per token; 2,052 tokens over
  the 28 clips): that is ~20 GB/s at 1 thread and ~32 GB/s at 4 threads here, close to what dual-channel
  DDR4-2666 sustains (42.7 GB/s peak). Factor 1.25 to 2.0.
- Six threads is the most that helps there (6 cores); SMT adds little to matrix multiplies.

| 2B, i7-8750H (estimate) | 1 thread | 4 threads | 6 threads |
|---|---:|---:|---:|
| Q8_0 RTF | 0.56–0.73 (1.4–1.8×) | 0.17–0.23 (4.4–5.9×) | 0.13–0.17 (5.9–7.9×) |
| Q4_K_M RTF | 0.39–0.51 (2.0–2.6×) | 0.13–0.17 (5.9–8.0×) | 0.09–0.12 (8.1–11×) |
| F16 RTF (but needs 12.6 GB RAM) | 0.64–0.86 | 0.22–0.30 | – |

A 5 s utterance would take roughly 0.65–0.85 s with Q8_0 on 6 threads. Cross-check: upstream measured the 2B
on a Ryzen 7 PRO 4750U (Zen 2, 8 cores, AVX2, 15 W) CPU at 5.6× real time (Q8_0) and 6.4× (Q4_K_M) on an 11 s
clip, in the same range; our Q4_K_M range may be on the optimistic side.

On such a laptop the 2B F16 file is out (12.6 GB resident); Q8_0 needs about 2.5 GB and Q4_K_M 1.6 GB. If it
has a discrete GPU with a Vulkan driver (a GTX 1060 Mobile has 6 GB), the Vulkan backend is the obvious thing to
try first; it was not measured here.

## Reproduce

Scripts in `ggml/` (bash + Python; they take paths as arguments, nothing machine-specific):

- `build.sh WORK [native avx2 android android-vulkan]`: clones transcribe.cpp at the pinned commit and builds
  the host CPU builds (with `transcribe-quantize` and our `cohere2_bench` and `cohere2_serve`) and the Android libraries (needs
  `ANDROID_NDK`; prints stripped sizes).
- `make_ggufs.sh WORK SNAPSHOT REPO_ID OUT [presets]`: sets up the converter venv (torch CPU,
  transformers `581cb557`, gguf 0.19.0), converts through `convert_wrapper.py`, quantises, prints sha256.
- `cohere2_bench.c`: loads a GGUF once, transcribes a TSV of `id, language, wav` and prints one JSON line per
  clip plus a summary (load time, RTF, encode/decode split). `--auto` drops the language, `--clean` selects
  the clean style.
- `cohere2_serve.c`: loads a GGUF once and transcribes audio sent on stdin, one request at a time; the
  asr-bench harness's GGUF engines (`asrbench/cohere2.py`, `Cohere2GgufTranscriber`) send it each VAD segment.
- `run_matrix.sh BUILD VARIANT CLIPS OUT "QUANTS" "THREADS" [bench args]`: the timing runs, pinned and
  locked as described above (it waits for a quiet machine before each run).
- `score.py SAMPLES_JSON RUN.jsonl… [--mode verbatim|clean] [--clips]` and `summarise.py`: the text check
  and the tables in this file. `summarise.py` also writes one JSON line per run; ours is
  `ggml/results-2026-12-08.jsonl` (timings, peak RSS and text scores of every run above).

```bash
ANDROID_NDK=…/ndk/26.3.11579264 ggml/build.sh "$WORK"
ggml/make_ggufs.sh "$WORK" "$MODELS/cohere-transcribe-2.0" CohereLabs/cohere-transcribe-2.0 "$WORK/gguf"
ggml/make_ggufs.sh "$WORK" "$MODELS/cohere-transcribe-2.0-nano" CohereLabs/cohere-transcribe-2.0-nano "$WORK/gguf"
# clips.tsv from the repo's tests/samples.json: sample_id, language, tests/<audio>
GGUF_DIR="$WORK/gguf" LOCK_DIR="$WORK/locks" ggml/run_matrix.sh "$WORK/build-native" \
    cohere-transcribe-2.0 clips.tsv runs/native "F16 Q8_0 Q6_K Q5_K_M Q4_K_M" "8 4 1"
python ggml/summarise.py "$MODELS/cohere-transcribe-2.0/tests/samples.json" \
    "$MODELS/cohere-transcribe-2.0-nano/tests/samples.json" results.jsonl runs/native runs/avx2 runs/auto runs/clean
```

The 2B conversion needs about 18 GB of RAM and the 2B F16 run about 13 GB; everything else stays under 7 GB.
