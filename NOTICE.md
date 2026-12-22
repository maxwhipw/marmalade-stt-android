# NOTICE

This file summarizes the licensing of **marmalade-stt-android** and the
third-party components it builds on. It is informational; the binding
texts are the per-component licenses referenced below.

## Source code and APK: Apache-2.0

The Marmalade STT source code in this repository is licensed under the
**Apache License 2.0** — see [`LICENSE`](LICENSE).

    Copyright (c) 2026 Maxwell Warren

Releases up to and including 1.2.3 were MIT-licensed, and copies of them stay
under MIT. Code that outside contributors gave under MIT keeps its MIT
notice: see "Code contributed under MIT" below.
The licence covers the project's own files; third-party files keep their own
licences (below). Apache-2.0 grants no rights to the project's name or logo
(section 6).

The distributed APK is Apache-2.0 too. Unlike Marmalade TTS, it contains no GPL
or LGPL code: nothing in it needs espeak-ng. Keeping it that way is a hard
rule for this repository (see `docs/ARCHITECTURE.md`, D2 and D3). Every
third-party component in the APK is listed below under its own license.
All code in it is under permissive licenses (MIT, BSD, Apache-2.0) except
**Eigen**, which is **MPL-2.0** and is compiled into both native libraries.
MPL-2.0 is file-level copyleft: it covers Eigen's own files only, and their
source is available as described under "Eigen source (MPL-2.0)" below. The
brand fonts are OFL-1.1.

## Code contributed under MIT

Kenny John Jacob contributed three voice keyboard fixes in GitHub pull
request #23 (commits `a70049b5`, `d9a89d07` and `a0e2659a`, November 2026),
while the app was MIT-licensed. They changed how dictated text is written
into apps: `app/src/main/java/app/marmalade/stt/ime/ImeTextWriter.kt` and its
tests (`ImeTextWriterTest.kt`, `ImeTextWriterAndroidTest.kt`, `FakeEditor.kt`
under `app/src/test/java/app/marmalade/stt/ime/`). That code is distributed
as part of this Apache-2.0 project, which MIT allows, and its MIT notice
stays with it:

```
MIT License

Copyright (c) 2026 marmalade-stt contributors

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

The in-app licenses screen shows the same notice as "Marmalade STT code
contributed under MIT" (`assets/licenses/marmalade-stt-mit.txt`).
`LicenseCatalogTest` checks that the two stay identical.

## In-app licenses screen

The running app shows the same list under **Settings → About → Open-source
licenses**, with the full license text for each component bundled in the
APK under `app/src/main/assets/licenses/`. That screen is driven by
`app/src/main/java/app/marmalade/stt/data/LicenseCatalog.kt`. **Keep this
file and the catalog in sync**; `LicenseCatalogTest` fails if a catalog
component or its license is missing here.

License texts that embed the licensor's copyright (MIT, BSD) ship per
component with the correct holder. Standalone bodies that embed no
copyright (Apache-2.0, MPL-2.0, OFL-1.1) are shared, with the attribution
shown per component. The LLVM C++ runtime's notice (Apache-2.0 WITH
LLVM-exception plus its legacy MIT/NCSA texts) and ONNX Runtime 1.28.0's
`ThirdPartyNotices.txt` ship verbatim as texts of their own.

## Per-component summary

| Component | Role | Where it ships | License |
|---|---|---|---|
| Marmalade STT | This app, including its Granite formatter model (`assets/granite/formatter.int8.onnx`) and `libmarmalade-cpu.so`, a small C helper that pins threads to CPU cores | APK (source; `libmarmalade-cpu.so`) | **Apache-2.0** |
| Marmalade STT code contributed under MIT | Voice keyboard fixes to how dictated text is written into apps, contributed by Kenny John Jacob while the app was MIT (see "Code contributed under MIT") | APK (source) | MIT |
| sherpa-onnx | Speech recognition and VAD runtime, v1.13.8 built from source with TTS off — Copyright (c) 2022-2026 Xiaomi Corporation and the other contributors named in its file headers | APK (`libsherpa-onnx-jni.so`; ten Kotlin API files vendored in source) | Apache-2.0 |
| kaldi-native-fbank | Audio feature extraction, v1.22.3 — Copyright (c) 2022-2025 Xiaomi Corporation; Brno University of Technology; Kaldi authors | APK (compiled in) | Apache-2.0 |
| KISS FFT | FFT used by kaldi-native-fbank, commit febd4ca — Copyright (c) 2003-2010 Mark Borgerding | APK (compiled in) | BSD-3-Clause |
| kaldi-decoder | CTC decoding, v0.3.0 — Copyright (c) 2022-2023 Xiaomi Corporation; Kaldi authors (Microsoft Corporation, Johns Hopkins University, …) | APK (compiled in) | Apache-2.0 |
| kaldifst | Kaldi FST and I/O utilities, v1.8.0 — Copyright (c) 2020-2023 Xiaomi Corporation; Kaldi authors. Its LICENSE: "The copyright model is that authors (or their employers, if noted in individual files) own their individual contributions." | APK (compiled in) | Apache-2.0 |
| OpenFst | Finite-state transducers, csukuangfj fork at tag v1.8.5-2026-07-09 — Copyright 2005-2026 Google LLC. | APK (compiled in) | Apache-2.0 |
| simple-sentencepiece | Subword tokenizer, v0.7 — Copyright 2024 Wei Kang | APK (compiled in) | Apache-2.0 |
| darts-clone | Double-array trie inside simple-sentencepiece — Copyright (c) 2008-2014, Susumu Yata | APK (compiled in) | BSD-2-Clause |
| Eigen | Linear algebra, 5.0.1, header-only, unmodified — Eigen contributors (Benoit Jacob, Gael Guennebaud and others named in each file) | APK (compiled in) | **MPL-2.0** |
| JSON for Modern C++ (nlohmann/json) | JSON parsing, v3.12.0 — Copyright (c) 2013-2025 Niels Lohmann; includes Björn Hoehrmann's UTF-8 decoder (MIT) | APK (compiled in) | MIT |
| LLVM C++ runtime (libc++, libc++abi, libunwind) | C++ standard library from Android NDK r26d, statically linked (`c++_static`) | APK (compiled in) | Apache-2.0 WITH LLVM-exception (legacy code: MIT / NCSA) |
| ONNX Runtime | Neural network inference, 1.28.0 — Copyright (c) Microsoft Corporation | APK (`libonnxruntime.so`, `libonnxruntime4j_jni.so` and the Java API, from Maven) | MIT |
| ONNX Runtime third-party notices | Libraries statically linked into ONNX Runtime (XNNPACK, protobuf, Abseil, FlatBuffers, Eigen, …) | APK (inside `libonnxruntime.so`) | Third-party notices: per entry, as published with ONNX Runtime 1.28.0 (MIT, BSD, Apache-2.0, **MPL-2.0** for Eigen, …) |
| Silero VAD | Voice activity detection model, v4.0 — Copyright (c) 2020-present Silero Team | APK (`assets/vad/silero_vad.onnx`) | MIT |
| Speed calibration clip | 3.6 s spoken English sentence ("Please attach the file…") that the app decodes once to measure the phone's speed (#24). Made for this project with the Kokoro-82M text-to-speech model (Apache-2.0); no recording of a person | APK (`assets/calibration/speech.wav`) | Apache-2.0 (part of Marmalade STT) |
| Pipecat Smart Turn v3.2 | End-of-dictation model (int8 CPU ONNX), fine-tuned from OpenAI Whisper Tiny — Copyright (c) 2024–2025, Daily | APK (bundled) | BSD-2-Clause |
| Pipecat Whisper feature extraction | Whisper log-mel features that Smart Turn reads, ported to Kotlin from pipecat — Copyright (c) 2024–2026, Daily | APK (source, ported) | BSD-2-Clause |
| DeepFilterNet3 | Noise reduction model for a future "Reduce background noise" setting (#169): DeepFilterNet 0.5.6's released checkpoint, re-exported for this app as one stateful ONNX graph — Copyright (c) 2021 Hendrik Schröter | Downloaded when available: not yet (the voice-cleanup pack, #192; no setting) | MIT (dual-licensed MIT OR Apache-2.0; this app takes MIT) |
| VoxLock x7-longcall | Voice isolation model (#188): keeps the voice that speaks first and quiets other people talking, English; a distilled student of VoxLock — VoxLock Copyright 2026 Arbaz Siddiqui; student by YamiSukkehirho; weights fine-tuned from Ke Zhang's REAL-TSE baseline | Downloaded when available: not yet (the voice-cleanup pack, #192; no setting) | Apache-2.0 |
| WeSpeaker VoxCeleb ECAPA-TDNN512 | Speaker encoder inside the voice isolation model's enrol graph, fine-tuned — pretrained by the WeSpeaker project | Downloaded when available, inside the VoxLock x7-longcall files: not yet | CC-BY-4.0 |
| 3D-Speaker CAM++ (VoxCeleb) | Owner check for voice enrolment (#189): tells whether the voice in a dictation is the phone owner's recorded voice — Alibaba Tongyi Lab's 3D-Speaker team; ONNX export by sherpa-onnx (k2-fsa) | Downloaded when available: not yet (the voice-cleanup pack, #192; no setting) | Apache-2.0 |
| Hugging Face Transformers (Whisper and Granite Speech feature extractors) | Origin of the feature code pipecat vendored, and of the Granite Speech engine's audio features — Copyright 2022 The HuggingFace Inc. team.; Copyright 2023 The HuggingFace Inc. team and the librosa & torchaudio authors.; Copyright 2026 IBM and The HuggingFace Team. All rights reserved. | APK (source, ported) | Apache-2.0 |
| torchaudio (mel filterbank and deltas) | Two steps of the Granite Speech engine's audio features, ported to Kotlin — Copyright (c) 2017 Facebook Inc. (Soumith Chintala) | APK (source, ported) | BSD-2-Clause |
| Tatoeba English sentences | Training text of the Granite formatter (the app's own model, in the APK) — by the Tatoeba contributors | Not shipped (training text) | CC-BY-2.0-FR |
| CC BY news text (Common Pile) | Training text of the Granite formatter — Global Voices, Factly, Milwaukee Neighborhood News Service and nine other publishers | Not shipped (training text) | CC-BY-4.0 |
| LibriSpeech test clips | Two LibriSpeech test-clean utterances of speaker 2830 (`2830-3980-0018`, `2830-3980-0040`), unchanged, that the asr-bench level-jump VAD test joins (`tools/asr-bench/tests/fixtures/librispeech/`, #239) — LibriSpeech ASR corpus (c) 2014 by Vassil Panayotov, https://www.openslr.org/12; its audio comes from LibriVox public-domain recordings | Not shipped (repository test files only, not in the APK) | CC-BY-4.0 |
| Store screenshot speech clips | Two synthetic sentences written for this project (`tools/release/store-screenshots/audio/`, #318), read by Kokoro-82M (hexgrad, Apache-2.0) with its `ff_siwis` voice, which is trained on the SIWIS French Speech Synthesis Database (Idiap; CC-BY-4.0) | Not shipped (repository tool files only, not in the APK) | Apache-2.0 model output; voice data CC-BY-4.0 |
| OpenAI Whisper | Speech recognition engine Whisper Large v3 Turbo (int8 ONNX export by k2-fsa); and Whisper Tiny, the encoder Smart Turn v3.2 was fine-tuned from — Copyright (c) 2022 OpenAI | APK (inside the bundled Smart Turn weights); download (Engines screen: large-v3-turbo; from github.com/maxwhipw/marmalade-stt-engines), not in the APK | MIT |
| Moondream Parakeet Ultra | Speech recognition engine (the default), 25 European languages: a post-trained Parakeet TDT 0.6B v3, ONNX conversion for this app (encoder 4-bit quantized by Marmalade STT, decoder and joiner int8) — created by Moondream (M87 Labs, Inc.) from NVIDIA's model | Download (Engines screen; from github.com/maxwhipw/marmalade-stt-engines), not in the APK | CC-BY-4.0 |
| NVIDIA Parakeet TDT_CTC 110M | Speech recognition engine (English; shown in the app as Parakeet 110M), int8 ONNX export by k2-fsa — created by NVIDIA NeMo and Suno.ai | Download (Engines screen; from github.com/maxwhipw/marmalade-stt-engines), not in the APK | CC-BY-4.0 |
| NVIDIA Parakeet TDT_CTC 0.6B ja | Speech recognition engine (Japanese; shown in the app as Parakeet Japanese), int8 ONNX export of the CTC branch by k2-fsa — created by NVIDIA; trained on the ReazonSpeech corpus | Download (Engines screen; from github.com/maxwhipw/marmalade-stt-engines), not in the APK | CC-BY-4.0 |
| NVIDIA canary-180m-flash | Speech recognition engine (en/es/de/fr), 8-bit ONNX export by k2-fsa — created by NVIDIA | Download (Engines screen; from github.com/maxwhipw/marmalade-stt-engines), not in the APK | CC-BY-4.0 |
| NVIDIA Canary 1B v2 | Speech recognition engine, 25 European languages, 4-bit and int8 ONNX conversion for this app — created by NVIDIA | Download (Engines screen; from github.com/maxwhipw/marmalade-stt-engines), not in the APK | CC-BY-4.0 |
| NVIDIA Nemotron 3.5 ASR Streaming 0.6B | Streaming speech recognition engine for Hindi, Arabic and Vietnamese (the 1120 ms export), int8 ONNX by k2-fsa — by NVIDIA | Download (Engines screen; from github.com/maxwhipw/marmalade-stt-engines), not in the APK | OpenMDW-1.1 |
| Qwen3-ASR 0.6B | Speech recognition engine for 30 languages, int8 ONNX export — Copyright 2026 Alibaba Cloud; Qwen3-0.6B tokenizer, Copyright 2024 Alibaba Cloud | Download (Engines screen; from github.com/maxwhipw/marmalade-stt-engines), not in the APK | Apache-2.0 |
| Omnilingual ASR 300M CTC v2 | Speech recognition engine for 1,600+ languages, offered here for some of them, int8 ONNX export by k2-fsa — Copyright 2025 (c) Meta Platforms, Inc. and affiliates | Download (Engines screen; from github.com/maxwhipw/marmalade-stt-engines), not in the APK | Apache-2.0 |
| Cohere Transcribe 2.0 Nano | Speech recognition engine, 14 languages (shown in the app as Cohere Transcribe 2 Nano), 4/8-bit ONNX conversion for this app — created by Cohere and Cohere Labs | Download (Engines screen; from github.com/maxwhipw/marmalade-stt-engines), not in the APK | Apache-2.0 |
| GigaAM-v4 and GigaAM-Multilingual-v2 | Speech recognition engines for Russian (shown in the app as GigaAM v4) and for Kazakh, Kyrgyz, Uzbek, Belarusian, Tajik, Azerbaijani, Armenian, Georgian and Russian (shown as GigaAM Multilingual), int8 ONNX conversions for this app — Copyright (c) 2026 Giga (Sber's GigaAM) | Download (Engines screen; from github.com/maxwhipw/marmalade-stt-engines), not in the APK | MIT |
| X-ASR-zh-en | Streaming speech recognition engine for Chinese (shown in the app as X-ASR), int8 ONNX conversion for this app of the authors' 960 ms streaming export — by GilgameshWind (Gilgamesh-J), the X-ASR project | Download (Engines screen; from github.com/maxwhipw/marmalade-stt-engines), not in the APK | Apache-2.0 |
| ufakzeka-kulak | Speech recognition engine for Turkish (shown in the app as kulak), int8 sherpa-onnx export by ufak AI — created by ufak AI; trained on the sources its `ATTRIBUTION.md` credits | Download (Engines screen; from github.com/maxwhipw/marmalade-stt-engines), not in the APK | Apache-2.0 |
| IBM Granite Speech 5.0 470M TurboCTC | Developer speech recognition engine (English), int8 ONNX export by qwertz92 — created by IBM (IBM Granite Speech Team) | Download (Engines screen, developer engines; retired since #240, kept on phones that have it; from github.com/maxwhipw/marmalade-stt-engines), not in the APK | Apache-2.0 |
| AndroidX / Compose / Kotlin / Hilt / DataStore | App framework, with Jetpack Navigation, Lifecycle, kotlinx.coroutines, kotlinx.serialization (JSON), Dagger, Material icons and their transitive dependencies (Okio, Guava listenablefuture, javax.inject / jakarta.inject, JetBrains annotations, JSpecify — Apache-2.0; jsr305 annotations — BSD) | APK (including two small AndroidX native libraries, `libandroidx.graphics.path.so` and `libdatastore_shared_counter.so`) | Apache-2.0 |
| Marmalade UI (marmalade-ui-android) | The design library this app shares with Marmalade TTS (colours, surfaces, fonts, motion, cards), a git submodule under `third_party/marmalade-ui-android` built from source — Copyright (c) 2026 marmalade-tts contributors; Copyright (c) 2026 marmalade-ui-android contributors | APK | MIT |
| Manrope | Brand font (body / headings) — Copyright 2019 The Manrope Project Authors | APK | OFL-1.1 |
| Momo Trust Display | Brand font (wordmark) — Copyright 2024 The Momo Trust Project Authors | APK | OFL-1.1 |
| Fredoka | Brand font (wordmark fallback) — Copyright 2016 The Fredoka Project Authors | APK | OFL-1.1 |

Font copyright lines are taken from each bundled font file's name table.
Manrope and Momo Trust Display ship from the Marmalade UI library's
resources, Fredoka from the app's own.

## Native speech runtime

### sherpa-onnx, built from source

`lib/<abi>/libsherpa-onnx-jni.so` is built from source by
`app/src/main/cpp/CMakeLists.txt` (`docs/ARCHITECTURE.md`, D3). It is
**not** the prebuilt sherpa-onnx AAR, which statically links espeak-ng
(GPL-3.0). The build sets `SHERPA_ONNX_ENABLE_TTS=OFF`, so neither
espeak-ng nor piper-phonemize is compiled, and the Gradle native-license
guard fails the build if either string appears in a packaged `.so`.

Everything compiled into the library comes from git submodules under
`third_party/`, pinned to the versions sherpa-onnx v1.13.8 asks for:

| Submodule | Upstream | Pin |
|---|---|---|
| `sherpa-onnx` | https://github.com/k2-fsa/sherpa-onnx | v1.13.8 (`11afbd00`), plus the upstream patches below |
| `kaldi-native-fbank` | https://github.com/csukuangfj/kaldi-native-fbank | v1.22.3 (`b09e686f`), plus our patch below |
| `kissfft` | https://github.com/mborgerding/kissfft | commit `febd4cae` |
| `kaldi-decoder` | https://github.com/k2-fsa/kaldi-decoder | v0.3.0 (`62fda2d7`) |
| `kaldifst` | https://github.com/k2-fsa/kaldifst | v1.8.0 (`ab5bdd01`) |
| `openfst` | https://github.com/csukuangfj/openfst | v1.8.5-2026-07-09 (`f702a631`) |
| `eigen` | https://gitlab.com/libeigen/eigen | 5.0.1 (`bc3b3987`) |
| `simple-sentencepiece` | https://github.com/pkufool/simple-sentencepiece | v0.7 (`62dd423d`) |
| `json` | https://github.com/nlohmann/json | v3.12.0 (`55f93686`) |

**Modified files.** The build applies the patches in
`third_party/patches/sherpa-onnx/` to a copy of sherpa-onnx's sources, so
the shipped library differs from v1.13.8 (Apache-2.0). Upstream commits keep
their original header; our own patches say so in theirs:

- `0001-byte-level-bpe-itn-3965.patch`: upstream commit `2edc882f`
  (k2-fsa/sherpa-onnx #3965, by Paolo Antinori), which changes
  `offline-recognizer-whisper-impl.h`,
  `offline-recognizer-whisper-tpl-impl.h`,
  `offline-recognizer-cohere-transcribe-impl.h` and `text-utils-test.cc`
  so Whisper no longer drops characters split across byte-level BPE tokens.
- `0002-whisper-no-per-second-token-cap.patch`: our own change (#37) to
  `offline-whisper-greedy-search-decoder.cc`, which removes the decoder's
  cap of 6 tokens per second of audio so Whisper no longer cuts sentences
  short.
- `0003-cancellable-offline-decodes.patch`: our own change (#49) to
  `offline-stream.h`, `offline-stream.cc`, `offline-whisper-decoder.h`,
  `offline-whisper-greedy-search-decoder.h`,
  `offline-whisper-greedy-search-decoder.cc`,
  `offline-recognizer-whisper-impl.h`, `offline-recognizer-canary-impl.h`,
  `offline-recognizer-qwen3-asr-impl.cc` and `jni/offline-stream.cc`, which
  lets the app stop a decode in progress (`OfflineStream.cancel`, so the
  vendored `OfflineStream.kt` gains that one function).
- `0004-cancel-terminates-encoder-run.patch`: our own change (#54) to
  `offline-stream.h`, `offline-stream.cc`, `offline-whisper-model.h`,
  `offline-whisper-model.cc`, `offline-canary-model.h`,
  `offline-canary-model.cc`, `offline-qwen3-asr-model.h`,
  `offline-qwen3-asr-model.cc`, `offline-recognizer-whisper-impl.h`,
  `offline-recognizer-canary-impl.h`, `offline-recognizer-qwen3-asr-impl.h`
  and `offline-recognizer-qwen3-asr-impl.cc`, which makes that cancel also
  stop the encoder run in progress (ONNX Runtime's `RunOptions` terminate
  flag).
- `0005-whisper-token-budget.patch`: our own change (#54) to
  `offline-whisper-decoder.h`, `offline-whisper-greedy-search-decoder.h`,
  `offline-whisper-greedy-search-decoder.cc` and
  `offline-recognizer-whisper-impl.h`, which lets the app set how many
  tokens one Whisper decode may produce (the stream option
  `max_new_tokens`).
- `0006-parallel-session-create.patch`: our own change (#78) to
  `offline-whisper-model.cc`, `offline-canary-model.cc`,
  `offline-qwen3-asr-model.cc` and `offline-recognizer-qwen3-asr-impl.cc`,
  which creates those models' ONNX Runtime sessions, and Qwen3-ASR's
  tokenizer, on two threads at once so the engines load faster.
- `0007-whisper-loop-guard.patch`: our own change (#104) to
  `CMakeLists.txt`, `offline-whisper-decoder.h`,
  `offline-whisper-greedy-search-decoder.h`,
  `offline-whisper-greedy-search-decoder.cc` and
  `offline-recognizer-whisper-impl.h`, and the new
  `offline-whisper-loop-guard.h`, `offline-whisper-loop-guard.cc` and
  `offline-whisper-loop-guard-test.cc`, which stops a Whisper decode that has
  fallen into a loop (the stream option `loop_guard`).
- `0008-canary-vocab-languages-3962.patch`: upstream commit `1d04ac4d`
  (k2-fsa/sherpa-onnx #3962, by Paolo Antinori), which changes
  `offline-canary-model-config.cc`, `offline-recognizer-canary-impl.h`,
  `offline-recognizer-canary-impl-test.cc`, `symbol-table.h` and the Python
  wrapper's `offline_recognizer.py` so Canary reads its languages from the
  model's vocabulary instead of only en, es, de and fr.
- `0009-canary-nemo-decoder-positions.patch`: our own change (#111) to
  `offline-canary-model-meta-data.h`, `offline-canary-model.cc`,
  `offline-recognizer-canary-impl.h` and
  `offline-recognizer-canary-impl-test.cc`, which feeds Canary's generated
  tokens to the decoder at the positions after the prompt, as NeMo does, and
  an optional prompt prefix from the model's metadata.
- `0010-profile-file-per-session.patch`: our own change (#115) to
  `session.h`, `session.cc`, `offline-transducer-nemo-model.cc` and
  `offline-canary-model.cc`, which gives each ONNX Runtime session of those
  models its own profiler trace when the provider's config file asks for
  profiling (used only by the debug speed benchmark).
- `0011-canary-cross-kv-from-encoder.patch`: our own change (#117) to
  `offline-canary-model.h`, `offline-canary-model.cc`,
  `offline-recognizer-canary-impl.h` and
  `offline-recognizer-canary-impl-test.cc`, which feeds Canary's decoder the
  cross-attention keys and values our model files compute once per utterance
  in the encoder (each decoder input from the encoder output of the same
  name).
- `0012-whisper-loop-stopped-flag.patch`: our own change (#77) to
  `offline-whisper-model-config.h`,
  `offline-whisper-greedy-search-decoder.cc` and
  `offline-recognizer-whisper-impl.h`, which marks a Whisper result whose
  decode the loop guard stopped (its `event` is `loop`).
- `0013-cohere-transcribe-v2.patch`: our own change (#199) to
  `offline-cohere-transcribe-model.{h,cc}`,
  `offline-cohere-transcribe-decoder.h`,
  `offline-cohere-transcribe-greedy-search-decoder.{h,cc}`,
  `offline-recognizer-cohere-transcribe-impl.h` and its test, which runs
  Cohere Transcribe 2.0 exports (their prompt, auto-detect, front-end,
  token budget and grouped-query cache) and lets a cancel stop a Cohere
  decode.
- `0014-vad-fresh-state-per-segment.patch`: our own change (#239) to
  `voice-activity-detector.{h,cc}`, its JNI binding
  (`jni/voice-activity-detector.cc`) and its Python binding
  (`python/csrc/voice-activity-detector.cc`), which adds `ResetModel()`: the
  app resets the VAD model's state after each segment with it, so quieter
  speech straight after louder speech is detected (the vendored `Vad.kt`
  gains `resetModel()` for it).
- `0015-qwen3-stop-at-endoftext.patch`: our own change (#307) to
  `offline-recognizer-qwen3-asr-impl.cc`, which ends a Qwen3-ASR decode at
  `<|endoftext|>` too.
- `0016-jni-load-errors-throw.patch`: our own change (#310) to `macros.h`,
  `jni/common.h`, `jni/offline-recognizer.cc` and `jni/online-recognizer.cc`,
  which turns a model file that fails to load into a Java exception instead of
  ending the process.
- `0017-jni-calls-throw.patch`: our own change (#313) to
  `jni/speaker-embedding-extractor.cc`, `jni/voice-activity-detector.cc`,
  `jni/online-recognizer.cc`, `jni/online-stream.cc`,
  `jni/offline-recognizer.cc` and `jni/offline-stream.cc`, which does the same
  for the other calls the app makes.
- `0018-language-set.patch`: our own change (#247), a new `language-set.h`
  with its test, and changes to `offline-whisper-model.{h,cc}`,
  `offline-whisper-decoder.h`,
  `offline-whisper-greedy-search-decoder.{h,cc}`,
  `offline-recognizer-whisper-impl.h`,
  `offline-cohere-transcribe-decoder.h`,
  `offline-cohere-transcribe-greedy-search-decoder.{h,cc}`,
  `offline-recognizer-cohere-transcribe-impl.h` and
  `offline-recognizer-qwen3-asr-impl.{h,cc}`, which lets Whisper, Cohere
  Transcribe 2.0 and Qwen3-ASR detect the language among a given set, and
  Qwen3-ASR write a given language itself.
- `0019-canary-language-set.patch`: our own change (#316) to
  `offline-recognizer-canary-impl.h` and its test, and to a comment in
  `language-set.h`, which lets Canary 1B v2 choose the language among a given
  set.

Ten files of sherpa-onnx's Kotlin API are vendored in
`app/src/main/java/com/k2fsa/sherpa/onnx/`. `OfflineStream.kt` (`cancel()`,
patch 0003) and `Vad.kt` (`resetModel()`, patch 0014) are modified; the other
eight are unmodified apart from the header that names their source.

The build also applies `third_party/patches/kaldi-native-fbank/` to a copy
of kaldi-native-fbank's sources, so the shipped feature extraction differs
from v1.22.3 (Apache-2.0):

- `0001-whisper-feature-kissfft.patch`: our own change (#53) to
  `whisper-feature.h`, `whisper-feature.cc` and `rfft.cc`. Whisper's log-mel
  uses kaldi-native-fbank's kissfft-based `Rfft` instead of a recursive FFT
  with a naive DFT (code from whisper.cpp, MIT, which the patch removes), and
  `Rfft` builds its FFT plan once instead of on every frame. The changed
  lines are marked "Marmalade STT".

It also applies `third_party/patches/kaldifst/` to a copy of kaldifst's
sources, so the shipped FST and I/O code differs from v1.8.0 (Apache-2.0):

- `0001-no-pipe-io.patch`: our own change (#129) to `kaldi-io.cc` (and a
  new gtest). Its pipe input and output, which ran a filename like
  `"cmd |"` as a shell command, are removed; opening one fails. The added
  lines are marked "Marmalade STT".

The component list above was checked against the arm64-v8a build (the
sources in `build.ninja`, their header closure, and the debug info of the
linked `.so`), not only against the submodule list. What that check found:

- **darts-clone ships.** simple-sentencepiece's `ssentencepiece.cc`
  includes its copy of darts-clone's `darts.h` (BSD-2-Clause, Susumu Yata).
- **simple-sentencepiece's ThreadPool does not ship.** Its `threadpool.h`
  (zlib license, Jakob Progsch and Václav Zeman) is overwritten with an
  empty stub by sherpa-onnx's `cmake/simple-sentencepiece.cmake` when
  building for Android. That happens on a copy in the build tree, so the
  submodule stays clean. No ThreadPool code is compiled.
- **libc++-derived code in kaldifst does not ship** (since #129).
  kaldifst's `basic-filebuf.h` (from Kaldi), a modified copy of libc++'s
  `std::basic_filebuf`, was used only by its pipe input, which kaldifst
  patch 0001 removes; the arm64 build's debug info no longer names the file.
- **The LLVM C++ runtime ships.** The library links the NDK's `c++_static`,
  so libc++, libc++abi and libunwind from Android NDK r26d are compiled in.
  They are Apache-2.0 WITH LLVM-exception. The exception waives the
  attribution conditions for runtime code embedded this way, so the entry is
  a courtesy, but it also carries the legacy MIT notice.
- **Eigen's non-MPL files do not ship.** Eigen is primarily MPL-2.0; its
  `COPYING.BSD`, `COPYING.APACHE` and `COPYING.MINPACK` cover third-party
  code in a few files. Three such files are in the header closure of
  `Eigen/Dense`: `Half.h` (BSD, Fabian Giesen), `BFloat16.h` (Apache-2.0,
  The TensorFlow Authors) and `MKL_support.h` (BSD-3-Clause, Intel). None of
  them contributes code to the linked library (the app does not use
  half-precision, bfloat16 or MKL). The Eigen code that ships is MPL-2.0.
- **nlohmann/json's third-party parts.** The shipped code includes Björn
  Hoehrmann's UTF-8 decoder (MIT, credited in the bundled text) and a
  small Abseil-derived helper (upstream marks the file MIT; its README
  credits Abseil under Apache-2.0). Hedley (CC0-1.0) is macros only. The
  bundled text reproduces the README's credits for all of these.

### Eigen source (MPL-2.0)

Eigen reaches the APK twice, in both cases unmodified and header-only. The
MPL-2.0 text is bundled in the app; Eigen's source is available here:

- **In `libsherpa-onnx-jni.so`:** Eigen **5.0.1**, commit
  `bc3b39870ecb690a623a3f49149a358b95c5781d`, from
  **https://gitlab.com/libeigen/eigen** (tag `5.0.1`). The same source is in
  this repository as the `third_party/eigen` submodule. The code that uses
  it (sherpa-onnx and kaldi-decoder) includes only `Eigen/Dense`.
- **In `libonnxruntime.so`:** ONNX Runtime 1.28.0 compiles in Eigen at
  commit `1d8b82b0740839c0de7f1242a3585e3390ff5f33` on Eigen's 3.4 branch,
  pinned in ONNX Runtime's `cmake/deps.txt` at tag `v1.28.0`. Source:
  **https://gitlab.com/libeigen/eigen**.

### ONNX Runtime

`libonnxruntime.so` comes from the Maven artifact
`com.microsoft.onnxruntime:onnxruntime-android:1.28.0`, unmodified.
`libsherpa-onnx-jni.so` links against that `libonnxruntime.so`
dynamically. Since #32 the artifact's Java API (`ai.onnxruntime`) and its JNI
binding (`libonnxruntime4j_jni.so`) ship too, unmodified: the Granite engine
runs on them. The app bundles ONNX Runtime's `LICENSE` (MIT) and
`ThirdPartyNotices.txt`, both from tag `v1.28.0` of
https://github.com/microsoft/onnxruntime.

### Silero VAD model

`app/src/main/assets/vad/silero_vad.onnx` is one of the three models bundled
in the APK; the others are the Granite formatter (next section) and Smart
Turn v3.2 (see "Smart Turn end-of-dictation").
Speech-recognition models are downloaded separately (D5); see
"Downloadable speech models" below.

> `silero_vad.onnx` (643,854 bytes, SHA-256
> 9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6) is the Silero VAD v4.0 voice activity
> detection model by the Silero Team (https://github.com/snakers4/silero-vad), distributed under the MIT
> License. This copy is the 16 kHz-only ONNX conversion published by the k2-fsa / sherpa-onnx project
> (https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx, introduced in
> https://github.com/k2-fsa/sherpa-onnx/pull/2372). That conversion re-exported the upstream v4.0 TorchScript
> model to ONNX, removed the 8 kHz branch and simplified the graph, without retraining. The model runs entirely
> on-device to detect the start and end of speech. It does not transmit, store or identify audio.

The bundled license text is Silero's `LICENSE` at tag v4.0
(https://github.com/snakers4/silero-vad/blob/v4.0/LICENSE). The model
ethics review is in
[`docs/model-reviews/silero-vad.md`](docs/model-reviews/silero-vad.md).

### Granite formatter model

`app/src/main/assets/granite/formatter.int8.onnx` restores case, punctuation
and apostrophes in the Granite engine's lowercase text (#33). It is this
project's own model, trained from scratch (no pretrained weights) with
`tools/asr-bench/granite/format_model.py`, and ships under the app's
Apache-2.0 license.

> `formatter.int8.onnx` (7,528,683 bytes, SHA-256
> 3e311315fa95d393d417192d9a9e32c7ce2c56d0b1b2b3cfad51ab3b174e265e) is the Granite formatter, Marmalade STT's own model,
> trained from scratch on: sentences from Tatoeba (https://tatoeba.org) by the Tatoeba contributors, licensed
> CC BY 2.0 FR (https://creativecommons.org/licenses/by/2.0/fr/); sentences from Mozilla Common Voice
> (https://github.com/common-voice/common-voice), CC0 1.0; and news text published under CC BY 4.0
> (https://creativecommons.org/licenses/by/4.0/) by Global Voices, Factly, Milwaukee Neighborhood News
> Service, New Canadian Media, Alt News, 360info, Balkan Diskurs, Freedom of the Press Foundation, Mekong Eye,
> ZimFact, Minority Africa and Solutions Journalism, as collected in the Common Pile `news` dataset
> (https://huggingface.co/datasets/common-pile/news). The model can't reproduce text from these sources: it
> only labels the case and punctuation of words it is given. It runs entirely on-device.

Whether trained weights adapt their training text is unsettled, so the
sources are credited as CC BY asks. The CC BY 2.0 FR legal code (French, the
only official text) and CC BY 4.0 are bundled in the app
(`assets/licenses/`). The model ethics review is in
[`docs/model-reviews/granite-formatter.md`](docs/model-reviews/granite-formatter.md);
the measurements are in
[`docs/benchmarks/2026-09-granite-formatting.md`](docs/benchmarks/2026-09-granite-formatting.md).

## Smart Turn end-of-dictation

The default end-of-dictation mode (#43) asks a small model whether the
speaker has finished, instead of waiting out a fixed silence. The model is
bundled in the APK (#44), pinned by revision and hash; a unit test checks the
committed file against the hash below. The code that turns audio into the
model's input is ported into the app.

### Pipecat Smart Turn v3.2 model

> `smart-turn-v3.2-cpu.onnx` (8,679,182 bytes, SHA-256
> 2bb026316b14a660486a75b1733cd3fbab8c2fd0314dc9af7be49f8cca967e4f) is the int8 CPU build of Smart Turn v3.2, an
> end-of-turn detection model by Daily (https://github.com/pipecat-ai/smart-turn), distributed under the BSD
> 2-Clause License. It is bundled unmodified, as downloaded from
> https://huggingface.co/pipecat-ai/smart-turn-v3/resolve/f766f81d3cfdf7737ac64aad813d91bbfd56bf93/smart-turn-v3.2-cpu.onnx
> (commit `f766f81d3cfdf7737ac64aad813d91bbfd56bf93`, "Smart Turn v3.2", 2026-01-07). Daily fine-tuned it from
> OpenAI's Whisper Tiny encoder (MIT) with a small classifier head, on its published datasets
> (https://huggingface.co/datasets/pipecat-ai/smart-turn-data-v3.2-train): mostly synthetic speech, plus human
> recordings made with the speakers' consent. The model runs entirely on-device and outputs only whether the speaker
> sounds finished. It does not transmit, store or identify audio.

The model card's license is `bsd-2-clause` with no further terms; the model
repository has no LICENSE file, so the bundled text is the `LICENSE` of
https://github.com/pipecat-ai/smart-turn (unchanged since commit `24c72033`,
2025-03-06), "Copyright (c) 2024–2025, Daily". Whisper Tiny's notice is the
OpenAI Whisper MIT text already listed. The training datasets carry no
license of their own; none of their audio ships. The model ethics review is
in [`docs/model-reviews/smart-turn-v3.md`](docs/model-reviews/smart-turn-v3.md).

### Whisper log-mel feature code (ported from pipecat)

The app computes Smart Turn's input (80-bin Whisper log-mel features over an
8 s window) with a Kotlin port of pipecat's
`src/pipecat/audio/turn/smart_turn/_whisper_features.py`
(https://github.com/pipecat-ai/pipecat, the file's only commit `31aa4ac6`,
2026-05-21), made via marmalade-stt-cli's Python port. The algorithm is
kept bit-faithful so the model sees the features it was trained on.

- **pipecat:** BSD 2-Clause License, "Copyright (c) 2024–2026, Daily" (the
  file's header and pipecat's `LICENSE` at that commit, bundled as its own
  text).
- **Hugging Face Transformers:** pipecat's file says it is "Vendored from
  `transformers.WhisperFeatureExtractor`" and mirrors
  `transformers.models.whisper.feature_extraction_whisper` and
  `transformers.audio_utils` (https://github.com/huggingface/transformers,
  Apache-2.0). Their headers: "Copyright 2022 The HuggingFace Inc. team." and
  "Copyright 2023 The HuggingFace Inc. team and the librosa & torchaudio
  authors." Transformers has no NOTICE file to pass on. Changes: pipecat cut
  the extractor down to numpy-only code with fixed Smart Turn parameters;
  this app ported that to Kotlin.

The asr-bench harness (`tools/asr-bench/`) carries a Python copy of the same
code for measurement. It is not in the APK.

### Granite Speech feature code (ported from Transformers)

The Granite Speech engine's audio features (stacked log-mel and deltas) are
computed by `GraniteFrontend.kt`, a Kotlin port of the harness's numpy port
(`tools/asr-bench/asrbench/granite.py`, not in the APK). The code is in every
APK, though the engine is retired.

- **Hugging Face Transformers:** both follow `GraniteSpeech5FeatureExtractor`
  in `src/transformers/models/granite_speech5/feature_extraction_granite_speech5.py`
  (https://github.com/huggingface/transformers, commit `efdc97d81473`,
  2026-08-25, Apache-2.0, shared body). Its header: "Copyright 2026 IBM and The
  HuggingFace Team. All rights reserved." Transformers has no NOTICE file to
  pass on. Changes: rewritten without PyTorch, for one mono 16 kHz clip at a
  time (no batching, padding options or attention mask) and with the default
  parameters fixed; first in numpy, then in Kotlin with an FFT of its own.
- **torchaudio:** the mel filterbank and the deltas follow `melscale_fbanks`
  and `compute_deltas` in `src/torchaudio/functional/functional.py`
  (https://github.com/pytorch/audio), BSD 2-Clause License, "Copyright (c)
  2017 Facebook Inc. (Soumith Chintala)" (its `LICENSE` at commit
  `15d772fe8bda`, bundled as its own text). torchaudio adapted the triangular
  filters from librosa. Changes: the same ports, with the parameters fixed (80
  HTK mel bins to 8 kHz without normalisation; a 3-frame delta window).

## Noise reduction (downloaded when available)

A "Reduce background noise" setting (#169) would run DeepFilterNet3 on the
microphone audio before the voice detector, its attenuation capped at 6 dB.
It is not in any release: no setting reaches it and the APK doesn't contain
the model. Since #192 the file is part of the voice-cleanup pack, downloaded
like the engines' files from the engines repository (release v18, with the
two models below), once that release is published (Max's decision) and only
when something in the app asks for it, which nothing in a release does yet.
The in-app licenses screen lists it as "Downloaded when available".

### DeepFilterNet3 (stateful ONNX export for this app)

> `df3_stream.onnx` (8,784,321 bytes, SHA-256
> e3badf556db6b7c646a9549fb6d55b9c083a00da8068eb186b9e8d20d17822c8) is DeepFilterNet3, a speech enhancement
> model by Hendrik Schröter (https://github.com/Rikorose/DeepFilterNet), exported by Marmalade STT
> (`tools/df3-export/export.py`) from the checkpoint `DeepFilterNet3/checkpoints/model_120.ckpt.best` in
> `models/DeepFilterNet3.zip` of DeepFilterNet v0.5.6 (tag v0.5.6, commit `978576aa`; the zip's SHA-256
> 49c52edc8947ae1f9bf50d81530beaf3a2c3245aeaf34b6f31ff535cd22284d2). The weights are unchanged; the export
> puts the model, its STFT and features, deep filtering and resynthesis in one graph that carries its
> state between calls. It runs on-device, on the user's own audio, and doesn't transmit, store or
> identify anything.

DeepFilterNet is dual-licensed under the MIT License or the Apache License
2.0, at the user's option (`LICENSE` at v0.5.6); this app takes **MIT**, and
the text to bundle is `LICENSE-MIT` at v0.5.6, "Copyright (c) 2021 Hendrik
Schröter". The grant covers the model weights explicitly since the author's
commit `7b14b895` (2026-11-06: "All code and model weights in this
repository are dual-licensed"). It trained on Microsoft's DNS Challenge 4
data; none of that audio ships. The model ethics review is in
[`docs/model-reviews/deepfilternet3.md`](docs/model-reviews/deepfilternet3.md).

## Voice isolation (downloaded when available)

Voice isolation (#188) keeps the voice that speaks first in a dictation and
quiets other people talking, on English dictation beside the noise reduction
above. It is not in any release yet: the APK doesn't contain the model, and
the files come with the voice-cleanup pack (#192, engines repository release
v18, with the noise reduction model above and the owner check's below), once
that release is published (Max's decision) and only when something in the app
asks for it, which nothing in a release does yet; the in-app licenses screen
already lists both entries below as "Downloaded when available". The voice it locks onto during a dictation is held in
memory and never sent anywhere. With voice enrolment (#189, an optional setup step,
also not in any release yet), the user's recorded voice print and its voice ID
(below) are stored in the app's private storage on the phone, never sent anywhere,
and deleted when the user deletes them.

### VoxLock x7-longcall (YamiSukkehirho/voxlock-distill)

> `enroll.onnx` (16,722,476 bytes, SHA-256 88b7ed5f9d85a525dfb22f439d31421cc36e9e0a72074f8a07671bb22814ca77) and
> `chunk_int8.onnx` (15,672,847 bytes, SHA-256 16c5082074588407a846636d78a85fee0d0f3b45fdaabd6dd59f2b5bdf5b9779)
> are the plain ONNX files of the `x7-longcall-fd64x4-h256` student in
> https://huggingface.co/YamiSukkehirho/voxlock-distill (revision `5fe7d0f22e05d0dea42c1283dcecd426d847d497`,
> folder `x7-longcall-fd64x4-h256/onnx/`), used unmodified. YamiSukkehirho distilled it from VoxLock
> (https://github.com/arbazsiddiqui/voxlock; Hugging Face `arbazsiddiqui/voxlock`) on LibriSpeech and AMI
> (both CC BY 4.0). The app runs VoxLock's live streaming loop, ported to Kotlin from the harness's
> `tools/asr-bench/asrbench/voxlock.py` (itself a port of VoxLock 1.3.0's `voxlock/core.py`, Apache-2.0).

Both repositories are licensed under the Apache License 2.0 (`LICENSE` and
the model card's `license: apache-2.0` at the pinned revision). The repository's
`NOTICE`, passed through as Apache-2.0 asks (its parts about the demo files and
WeSep's code don't concern these files):

> VoxLock
> Copyright 2026 Arbaz Siddiqui
>
> The VoxLock model weights are fine-tuned from the REAL-TSE tfmap_context_causal_100 baseline checkpoint, trained by
> Ke Zhang and released through the REAL-TSE WeSep project (https://github.com/REAL-TSE/wesep-real-tse). Ke Zhang has
> confirmed that the inference code he wrote and the parameters he trained are available under Apache-2.0. This
> notice is attribution only and does not imply endorsement by the REAL-TSE organizers.

### WeSpeaker VoxCeleb ECAPA-TDNN512

The enrol graph contains WeSpeaker's `voxceleb_ECAPA512` speaker encoder
(https://github.com/wenet-e2e/wespeaker), fine-tuned jointly with the REAL-TSE
baseline and again in VoxLock. WeSpeaker's `docs/pretrained.md` (commit
`8f53b6485d9f88a207bd17e7f8dba899495ec794`) says its VoxCeleb models follow the
Creative Commons Attribution 4.0 International License (CC-BY-4.0); its Hugging
Face card says Apache-2.0. This app follows CC BY 4.0, which satisfies both.
Changes: fine-tuned as above and exported to ONNX inside `enroll.onnx`. The
model ethics review is in
[`docs/model-reviews/voxlock-distill-x7.md`](docs/model-reviews/voxlock-distill-x7.md).

### 3D-Speaker CAM++ VoxCeleb (the owner check)

> `3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx` (29,596,979 bytes, SHA-256
> 98daf9bcf1c8abf3db374fec4c27a5eda7c58705bb3f180d057b085a72a88bb5) is sherpa-onnx's ONNX export
> (https://github.com/k2-fsa/sherpa-onnx/releases/tag/speaker-recongition-models, `checksum.txt`) of the
> 3D-Speaker CAM++ speaker-verification model `iic/speech_campplus_sv_en_voxceleb_16k`
> (https://modelscope.cn/models/iic/speech_campplus_sv_en_voxceleb_16k; https://github.com/modelscope/3D-Speaker),
> trained by Alibaba Tongyi Lab's 3D-Speaker team on VoxCeleb2. Used unmodified.

With a recorded voice, each English dictation that runs voice isolation compares
the voice it has heard with the recorded one once, after about 3 s of speech: a
match uses the recorded voice print, anything else learns the voice live (#189;
the choice is benched in `docs/benchmarks/2026-11-speaker-check.md`). It only
answers "is this the phone's owner?"; it is never used to identify anyone. The
app runs it through sherpa-onnx's `SpeakerEmbeddingExtractor` (the Kotlin API in
`app/src/main/java/com/k2fsa/sherpa/onnx/Speaker.kt`, vendored unmodified). The
3D-Speaker repository, the ModelScope model card and sherpa-onnx are licensed
under the Apache License 2.0; neither ships a NOTICE file. The model ethics
review is in [`docs/model-reviews/campplus-voxceleb.md`](docs/model-reviews/campplus-voxceleb.md).

## Downloadable speech models

Speech-recognition models are not in the APK. The user downloads them from
the **Engines** screen, file by file, from release assets of our
https://github.com/maxwhipw/marmalade-stt-engines repository (one release per
engine, pinned by tag; a published release's files are never replaced), and
each file is checked against the SHA-256 below before it is kept
(`app/src/main/java/app/marmalade/stt/install/SttEngineCatalog.kt`). Parakeet
Ultra, Canary 1B v2, Cohere Transcribe 2.0 Nano, GigaAM-v4, GigaAM-Multilingual-v2 and X-ASR-zh-en are our own conversions; every other engine's files are re-hosted there
unchanged, byte for byte, from the source named in its section below (#75).
That repository carries each model's attribution in its `NOTICE` and the
license texts in `LICENSES/`, and names its assets `<engine id>-<file>`. They
are listed here and in the in-app licenses screen because the app fetches
them and runs them.

The user engines (#45) are Parakeet Ultra, Cohere Transcribe 2.0 Nano (#202), Parakeet TDT_CTC 110M,
Parakeet TDT_CTC 0.6B ja (#60), canary-180m-flash, Canary 1B v2 (#112), Nemotron 3.5 ASR Streaming (1120 ms; Hindi, Arabic, Vietnamese),
Whisper large-v3-turbo, Qwen3-ASR 0.6B (Chinese and Korean in #50; all 30 of its languages since #88), Omnilingual ASR 300M CTC v2 (#184), GigaAM-v4 (Russian, #208), GigaAM-Multilingual-v2 (#208), X-ASR-zh-en (Chinese, #234) and ufakzeka-kulak (Turkish, #259). Granite Speech is a **developer
engine** (#13): hidden unless Settings → Developer engines is on, offered
so it can be benchmarked, and retired since #240: not offered to phones that don't
have it, kept on phones that do. They are held to the same rules: pinned, hashed
and license-listed before they are selectable. The engines added before
X-ASR-zh-en also have a model ethics review, linked in their sections.

### OpenAI Whisper large-v3-turbo (int8, k2-fsa export)

> The Whisper Large v3 Turbo engine is OpenAI's Whisper `large-v3-turbo` checkpoint
> (https://github.com/openai/whisper), distributed under the MIT License, in the int8 ONNX conversion
> published by the k2-fsa / sherpa-onnx project at
> https://huggingface.co/csukuangfj/sherpa-onnx-whisper-turbo (commit `2ca6ff69fc878651b770880507669577ac41c2ff`):
>
> | File | Bytes | SHA-256 |
> |---|---|---|
> | `turbo-encoder.int8.onnx` | 674,716,297 | `b02dcdf54f348741e93fe732b67d933c8dcb6735655f710640143081db38878b` |
> | `turbo-decoder.int8.onnx` | 361,080,764 | `20accd02388482eb3a46bd615631adfdc85e1eb2c7db9ea3f02a40ffe6b81547` |
> | `turbo-tokens.txt` | 816,730 | `b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126` |
>
> k2-fsa's conversion loaded OpenAI's original checkpoint, exported it to ONNX with sherpa-onnx's
> `scripts/whisper/export-onnx.py` and quantized the weights to int8 with ONNX Runtime, without retraining.
> large-v3-turbo is OpenAI's large-v3 with its decoder reduced from 32 to 4 layers and fine-tuned. The model runs
> entirely on-device. It does not transmit or store audio.
>
> The app downloads these files, unchanged, from release `v6` of
> https://github.com/maxwhipw/marmalade-stt-engines (assets `whisper-turbo-<file>`).

The binding text is `LICENSE` of https://github.com/openai/whisper (commit `6e3be77e`, the file's only revision),
which covers the code and model weights, including large-v3-turbo (added in commit `25e5c364`). Copyright line:
"Copyright (c) 2022 OpenAI". The k2-fsa Hugging Face repository has no license file or license tag; the upstream
MIT terms govern. The model ethics review is in
[`docs/model-reviews/whisper-family.md`](docs/model-reviews/whisper-family.md).

### Moondream Parakeet Ultra (4-bit encoder and int8, our conversion)

> The Parakeet Ultra engine (the default) is Moondream's `parakeet-ultra`
> model (https://huggingface.co/moondream/parakeet-ultra, commit `73175eb7`), created by
> Moondream (M87 Labs, Inc.), a post-trained version of NVIDIA's `parakeet-tdt-0.6b-v3`
> (https://huggingface.co/nvidia/parakeet-tdt-0.6b-v3). Both are licensed under the Creative
> Commons Attribution 4.0 International License (CC BY 4.0,
> https://creativecommons.org/licenses/by/4.0/legalcode). These files are a modified version:
> Moondream post-trained NVIDIA's model. For this app, Moondream's weights were loaded into
> NVIDIA's v3 model graph and tokenizer (`parakeet-tdt-0.6b-v3.nemo`, SHA-256
> 3cbdc85877e668ca7b82d0d56770eb1fac76691f55d6b97545e8d61ca588d10d; the mel filterbank and
> window are v3's), exported to ONNX (transducer only; the voice-activity head removed) and
> quantized to int8, without retraining (`tools/parakeet-ultra/convert.py`). They are published
> as release `v1` of https://github.com/maxwhipw/marmalade-stt-engines:
>
> | File | Bytes | SHA-256 |
> |---|---|---|
> | `encoder.int8.onnx` | 652,282,526 | `7ef3ca4ffb49d60d4faa757b2930c8cec9927e73c24f6155d5b23a00229a7ed6` |
> | `decoder.int8.onnx` | 11,845,274 | `1fab98fe6c12aded87d2da66272cc9e148d0a0044ce3850a12fe56302ec4a922` |
> | `joiner.int8.onnx` | 6,355,277 | `8ba94c6919c17a6bd27368fb89533628a72ffc81d4acedebf3cdcb2cae331dbb` |
> | `tokens.txt` | 93,939 | `d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d` |
>
> Since #119 the app downloads a 4-bit encoder in place of `encoder.int8.onnx`, with the other
> three files above: 4-bit quantized by Marmalade STT from the fp32 encoder of the same
> conversion, its 265 linear layers as 4-bit weights in blocks of 32 with scales chosen on
> calibration audio, without retraining (`tools/quant4/quant4.py --block 32 --imatrix`). It is
> published as release `v15` of the same repo:
>
> | File | Bytes | SHA-256 |
> |---|---|---|
> | `encoder.q4.onnx` | 383,757,142 | `e92dbb55a9620d8fac62e6cdea5e46e9aa142bc59fbdc28c26f2d34c15f11003` |
>
> Phones that installed the int8 encoder keep running it until the user takes the update.
>
> Moondream does not disclose its post-training data. The model runs entirely on-device. It
> does not transmit or store audio.

Neither Moondream nor NVIDIA supplies a copyright notice with the model; the credit is to them
as creators. The model is provided as-is, without warranties (Section 5 of the license). The
CC BY 4.0 legal code is bundled in the app (`assets/licenses/CC-BY-4.0.txt`). The hosting repo
carries the same attribution in its `NOTICE` and the legal code in `LICENSES/CC-BY-4.0.txt`;
its release assets are named `parakeet-ultra-<file>`. The conversion tooling (NeMo,
ONNX Runtime, and `tools/quant4`; Apache-2.0 / MIT) does not ship with the model. The model ethics review is in
[`docs/model-reviews/parakeet-ultra.md`](docs/model-reviews/parakeet-ultra.md); its base model's, NVIDIA's
Parakeet TDT 0.6B v3 (trained on NVIDIA's Granary corpus and NeMo ASR Set 3.0), in
[`docs/model-reviews/parakeet-tdt-0.6b-v3.md`](docs/model-reviews/parakeet-tdt-0.6b-v3.md).

### NVIDIA Parakeet TDT_CTC 110M (int8, k2-fsa export via a mirror)

> The Parakeet TDT_CTC 110M engine (a user engine) is the
> `parakeet-tdt_ctc-110m` model (https://huggingface.co/nvidia/parakeet-tdt_ctc-110m),
> created by NVIDIA NeMo and Suno.ai and licensed under the Creative Commons
> Attribution 4.0 International License (CC BY 4.0,
> https://creativecommons.org/licenses/by/4.0/legalcode). These files are a modified
> version: the k2-fsa / sherpa-onnx project converted the NeMo checkpoint to ONNX,
> kept only the transducer branch, and quantized the weights to int8, without
> retraining. k2-fsa publishes them in the sherpa-onnx `asr-models` release as
> `sherpa-onnx-nemo-parakeet_tdt_transducer_110m-en-36000-int8.tar.bz2`
> (https://github.com/k2-fsa/sherpa-onnx/releases/tag/asr-models, SHA-256
> `f628312e9fdf8686374cb01a69425c41732529d540860311f16f37cbc32cfe9b`). The files
> below are byte-identical copies of the files in that archive, taken from
> https://huggingface.co/punitd/sherpa-onnx-nemo-parakeet_tdt_transducer_110m-en-36000-int8,
> commit `66a4fa70643dc7ce25c9b38b2f87e1b35ddad33d`:
>
> | File | Bytes | SHA-256 |
> |---|---|---|
> | `encoder.int8.onnx` | 131,113,202 | `0f35509ddeb9b39002fb077d979a9fe74f06eb0bc4dd5c34f512f82e5111d657` |
> | `decoder.int8.onnx` | 3,955,863 | `f7c331c5504c2e593c76ed22b728e3f554af6c4a383dde862e719ced08b1da19` |
> | `joiner.int8.onnx` | 1,411,403 | `bf7dff69e9f2cdbe9943d70da358f38b361c115ba0105bae7e908e0d6ec782f6` |
> | `tokens.txt` | 9,953 | `450e56bd2f036fe5b6aa821865838cc5aa9d8b0106134ce9a9ba0664abe6cd10` |
>
> The app downloads these files, unchanged, from release `v2` of
> https://github.com/maxwhipw/marmalade-stt-engines (assets `parakeet-tdt-110m-en-<file>`).
>
> Since #78 the app downloads the model files re-saved in ONNX Runtime's pre-optimised
> format: we converted the ONNX files above with ONNX Runtime 1.28.0
> (`python -m onnxruntime.tools.convert_onnx_models_to_ort`, optimization style
> Fixed, target arm). The graphs are the same, without retraining; the format
> only loads faster. From release `v9` of
> https://github.com/maxwhipw/marmalade-stt-engines (assets `parakeet-tdt-110m-en-<file>`):
>
> | File | Bytes | SHA-256 |
> |---|---|---|
> | `encoder.int8.ort` | 131,508,352 | `fe0bab3304a93108bea8f5a63b64f4b422679a95da815ec400ecb4fd704a404f` |
> | `decoder.int8.ort` | 3,962,088 | `6486b1f9ba5555985e1dd5c1c61a17c7267a73054116676b367ca4d30a15fe5a` |
> | `joiner.int8.ort` | 1,418,128 | `87ac4bf5573c73887d33d1c1532451f328597d79b3e63c4874e2baae6d187bb2` |
> | `tokens.txt` | 9,953 | `450e56bd2f036fe5b6aa821865838cc5aa9d8b0106134ce9a9ba0664abe6cd10` |
>
> Engines installed before keep the files above.
> The model runs entirely on-device. It does not transmit or store audio.

No copyright notice is supplied with the model; the credit is to its creators. The model
is provided as-is, without warranties (Section 5 of the license). The mirror repository has
no license file or card and adds no terms; the SHA-256 pins make its bytes k2-fsa's. The
model ethics review is in
[`docs/model-reviews/parakeet-tdt_ctc-110m.md`](docs/model-reviews/parakeet-tdt_ctc-110m.md).

### NVIDIA Parakeet TDT_CTC 0.6B ja (int8, k2-fsa export)

> The Parakeet TDT_CTC 0.6B (Japanese) engine (a user engine) is NVIDIA's
> `parakeet-tdt_ctc-0.6b-ja` model (https://huggingface.co/nvidia/parakeet-tdt_ctc-0.6b-ja,
> commit `44edb27e`), created by NVIDIA and licensed under the Creative Commons
> Attribution 4.0 International License (CC BY 4.0,
> https://creativecommons.org/licenses/by/4.0/legalcode). These files are a modified
> version: the k2-fsa / sherpa-onnx project exported the model's CTC branch to ONNX
> and quantized the weights to int8, without retraining; the TDT branch is not
> exported. They are published at
> https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt_ctc-0.6b-ja-35000-int8,
> commit `bef18eb066808c90bd0f5df5be685767b0732de8`:
>
> | File | Bytes | SHA-256 |
> |---|---|---|
> | `model.int8.onnx` | 655,542,604 | `3addd00ef5bd1742078389e540b77394e4a508bdf2f4c9ad1b4a76d93e76598e` |
> | `tokens.txt` | 28,557 | `732f64c53909f2620c713f4106b487d92e6f54a6915b3cd3d1dbd32f9f4f392a` |
>
> The app downloads these files, unchanged, from release `v3` of
> https://github.com/maxwhipw/marmalade-stt-engines (assets `parakeet-ja-<file>`).
> The model runs entirely on-device. It does not transmit or store audio.

No copyright notice is supplied with the model; the credit is to NVIDIA as its creator. The
model is provided as-is, without warranties (Section 5 of the license). The CC BY 4.0 legal
code is bundled in the app (`assets/licenses/CC-BY-4.0.txt`). The k2-fsa Hugging Face
repository has no README, license file or license tag and adds no terms; the conversion
tooling (sherpa-onnx, Apache-2.0) does not ship with the model. Trained on the ReazonSpeech
corpus (Japanese TV broadcast audio, Reazon Holdings, CDLA-Sharing-1.0, used under Japanese
Copyright Act Art. 30-4). The model ethics review is in
[`docs/model-reviews/reazonspeech-japanese.md`](docs/model-reviews/reazonspeech-japanese.md).

### NVIDIA canary-180m-flash (int8, k2-fsa export)

> The Canary engine is NVIDIA's `canary-180m-flash` model
> (https://huggingface.co/nvidia/canary-180m-flash), created by NVIDIA and
> distributed under the Creative Commons Attribution 4.0 International License
> (CC BY 4.0, https://creativecommons.org/licenses/by/4.0/), in the 8-bit ONNX
> conversion published by the k2-fsa / sherpa-onnx project at
> https://huggingface.co/csukuangfj/sherpa-onnx-nemo-canary-180m-flash-en-es-de-fr-int8,
> commit `9077164e0d3dd1d5353743e89ceaa1d3a770838c`:
>
> | File | Bytes | SHA-256 |
> |---|---|---|
> | `encoder.int8.onnx` | 132,678,643 | `7a75b4e2a5857a6dcc0819503bbe3fad66943db4a3ccf21d3f27c633667d303f` |
> | `decoder.int8.onnx` | 74,437,848 | `e41a2ab9c0c2fe81a1e8ade5a45fb02a74bc4db7d1f91b89a54a25e2cf79cba2` |
> | `tokens.txt` | 53,555 | `2dae6fc7815f9640645e0c765522b278ee0cef49b482d91f6913e334628d3e77` |
>
> **Modified:** k2-fsa's conversion exported the published checkpoint to ONNX
> with sherpa-onnx's `scripts/nemo/canary/export_onnx_180m_flash.py` and
> quantized the weights to 8 bits with ONNX Runtime, without retraining. The
> model is provided as-is, without warranties (CC BY 4.0, Section 5). It runs
> entirely on-device and is used only to transcribe. It does not transmit or
> store audio.
>
> Since #117 the app downloads a modified version from release `v13` of
> https://github.com/maxwhipw/marmalade-stt-engines (assets `canary-180m-flash-<file>`):
>
> | File | Bytes | SHA-256 |
> |---|---|---|
> | `encoder.kv.int8.onnx` | 141,187,689 | `8f01c71c1ba938227e67a960d8da221a2fd99a084a2fd0aef25c532ad99b34c5` |
> | `decoder.kv.int8.onnx` | 65,911,312 | `7e338b6178851066a87338402556cc39722f30b13bcb8cc2b2c978c8642e9ea9` |
> | `tokens.txt` | 53,555 | `2dae6fc7815f9640645e0c765522b278ee0cef49b482d91f6913e334628d3e77` |
>
> **Modified for this app** (`tools/canary-1b-v2/cross_kv.py --logits int8`), without retraining
> and with the same weights: the decoder's cross-attention key and value projections, which depend
> only on the audio, were moved from the decoder graph to the end of the encoder graph, so they run
> once per utterance; and the decoder's output projection multiplies its 8-bit weights directly
> instead of expanding them to 32-bit floats first. Phones that installed release `v4`'s files,
> unchanged, keep running those.

NVIDIA supplies no copyright notice with the model, so none is reproduced
here; attribution is to NVIDIA as creator. The CC BY 4.0 legal code is
bundled in the app (`assets/licenses/CC-BY-4.0.txt`). The k2-fsa Hugging Face
repository has no license file or license tag; the conversion tooling
(sherpa-onnx, Apache-2.0) does not ship with the model. The model ethics
review is in
[`docs/model-reviews/canary-180m-flash.md`](docs/model-reviews/canary-180m-flash.md).

### NVIDIA Canary 1B v2 (4-bit and int8, our conversion)

> The Canary 1B v2 engine is NVIDIA's `canary-1b-v2` model
> (https://huggingface.co/nvidia/canary-1b-v2, commit `d4557063`), created by NVIDIA and
> licensed under the Creative Commons Attribution 4.0 International License (CC BY 4.0,
> https://creativecommons.org/licenses/by/4.0/legalcode). These files are a modified version:
> for this app, its speech recognition model (`canary-1b-v2.nemo`, SHA-256
> ae5ef1bf06812a95a1594a8f5f0ee9c51f35418e5ba96939fa6b98ab00431094; without the bundled
> timestamp model) was converted from NeMo to ONNX (`tools/canary-1b-v2/export.py`) and quantized
> without retraining: the encoder's linear layers (its MatMul and pointwise convolution layers) to
> 4 bits in blocks of 32, with scales weighted by their inputs' statistics on held-out speech
> (`tools/quant4/quant4.py --block 32 --imatrix`, #114; its other convolution layers stay fp32), and
> the decoder to 8 bits (`export.py`, as k2-fsa's Canary 180M recipe); then the decoder's cross-attention key
> and value projections were moved, unchanged, to the end of the encoder graph, so they run once per
> utterance, and the decoder's output projection multiplies its 8-bit weights directly
> (`tools/canary-1b-v2/cross_kv.py --logits int8`, #117). They are published as release
> `v14` of https://github.com/maxwhipw/marmalade-stt-engines:
>
> | File | Bytes | SHA-256 |
> |---|---|---|
> | `encoder.kv.q4.onnx` | 529,955,468 | `5f192f972dbcfcb19f41eaf65cfc5ae4161ddc117c7170cc661ef6a631ec010d` |
> | `decoder.kv.int8.onnx` | 136,043,113 | `5aeae1bbbe18df605d89e0c9220f299a8f13e7df6c78e8eeed5f4540c89108d0` |
> | `tokens.txt` | 208,022 | `2c9efe6104fd29522ea27ce0e3aef5d37c690af4e5a4232e643e23ca403ffea3` |
>
> The model is provided as-is, without warranties (CC BY 4.0, Section 5). It runs entirely
> on-device and is used only to transcribe (it can also translate; the app doesn't use that).
> It does not transmit or store audio.

NVIDIA supplies no copyright notice with the model, so none is reproduced here; attribution is
to NVIDIA as creator. The CC BY 4.0 legal code is bundled in the app
(`assets/licenses/CC-BY-4.0.txt`). The hosting repo carries the same attribution in its
`NOTICE` and the legal code in `LICENSES/CC-BY-4.0.txt`; its release assets are named
`canary-1b-v2-<file>`. The conversion tooling (NeMo, PyTorch, ONNX Runtime; Apache-2.0 / BSD /
MIT) and the export script (our own, adapted from sherpa-onnx's Apache-2.0 Canary 180M export)
do not ship with the model. The model ethics review is in
[`docs/model-reviews/canary-1b-v2.md`](docs/model-reviews/canary-1b-v2.md); its training data is
Parakeet TDT 0.6B v3's (Granary and NeMo ASR Set 3.0), reviewed in
[`docs/model-reviews/parakeet-tdt-0.6b-v3.md`](docs/model-reviews/parakeet-tdt-0.6b-v3.md).

### NVIDIA Nemotron 3.5 ASR Streaming 0.6B (int8, k2-fsa export)

> The Nemotron 3.5 streaming engine is NVIDIA's
> `nemotron-3.5-asr-streaming-0.6b` model (https://huggingface.co/nvidia/nemotron-3.5-asr-streaming-0.6b),
> distributed under the OpenMDW License Agreement, version 1.1, in the int8 ONNX conversion published by
> the k2-fsa / sherpa-onnx project, exported with a 1120 ms chunk:
>
> | File | Bytes | SHA-256 |
> |---|---|---|
> | `encoder.int8.onnx` | 657,601,521 | `2fff2166acaa535bd969fb223c1f0783d71029f143cb298bc54c2afe85abf772` |
> | `decoder.int8.onnx` | 14,978,075 | `19f9c98fc6d0a2c33a65a43b36fdb2e914c26c0aa9764be3aebc502a1e982fb0` |
> | `joiner.int8.onnx` | 9,504,438 | `4101c7c679a0bc30483794b27a059e34e79232aa2068d78d51231a22c8b0d7ce` |
> | `tokens.txt` | 131,440 | `729cc103155bafa785f9cd45746cd41cabe97eab7182fc04d594129587958f8a` |
>
> https://huggingface.co/csukuangfj2/sherpa-onnx-nemotron-3.5-asr-streaming-0.6b-1120ms-int8-2026-06-11,
> commit `cba1c96ca5ef0e8393b50584ae153a79145dc492`. The 560 ms export left the app in #37. k2-fsa's conversion exported the published checkpoint to
> ONNX with sherpa-onnx's `scripts/nemo/nemotron-3.5-asr-streaming-0.6b/export_onnx.py` at a fixed chunk size and
> quantized the weights to int8 with ONNX Runtime, without retraining. The model runs entirely on-device. It does
> not transmit or store audio.
>
> The app downloads these files, unchanged, from release `v5` of
> https://github.com/maxwhipw/marmalade-stt-engines (assets `nemotron-3-5-streaming-1120ms-<file>`).
>
> Since #78 the app downloads the model files re-saved in ONNX Runtime's pre-optimised
> format: we converted the ONNX files above with ONNX Runtime 1.28.0
> (`python -m onnxruntime.tools.convert_onnx_models_to_ort`, optimization style
> Fixed, target arm). The graphs are the same, without retraining; the format
> only loads faster. From release `v10` of
> https://github.com/maxwhipw/marmalade-stt-engines (assets `nemotron-3-5-streaming-1120ms-<file>`):
>
> | File | Bytes | SHA-256 |
> |---|---|---|
> | `encoder.int8.ort` | 657,662,096 | `804929d57aa6a661fee7ff9ea6eeecb4c544b995cc40c1338b496c4931737eb6` |
> | `decoder.int8.ort` | 14,986,960 | `6159f5af06499469a32d47e57115a8de37e4708c5e9ed61bf694926df50b3571` |
> | `joiner.int8.ort` | 9,511,160 | `9cf237a2533855cb987b1d4a4d12379834cd1749c25e6d63bbac353c7a7bd3df` |
> | `tokens.txt` | 131,440 | `729cc103155bafa785f9cd45746cd41cabe97eab7182fc04d594129587958f8a` |
>
> Engines installed before keep the files above.

The license text is bundled in the app as `OpenMDW-1.1.txt`: `1.1/LICENSE.OpenMDW-1.1` of
https://github.com/OpenMDW/openmdw (commit `b26b32b3`; the file's only revision), identical to
https://openmdw.ai/license/1-1/. NVIDIA's model card names it as the governing terms and publishes no copyright
line. OpenMDW-1.1 asks redistributors to keep a copy of the agreement and all notices of origin. Our engines
repository redistributes these files, so release `v5` keeps the agreement (`LICENSES/OpenMDW-1.1.txt`) and NVIDIA's
credit and the export's origin (`NOTICE`); the app credits NVIDIA and shows the license too. The k2-fsa repositories add no license of their own. The model ethics review is in
[`docs/model-reviews/nemotron-3.5-asr-streaming-0.6b.md`](docs/model-reviews/nemotron-3.5-asr-streaming-0.6b.md).

### IBM Granite Speech 5.0 470M TurboCTC (int8, qwertz92 export; developer engine)

> The Granite Speech engine (developer engines only) is IBM's
> `granite-speech-5.0-470m-turboctc` model
> (https://huggingface.co/ibm-granite/granite-speech-5.0-470m-turboctc), created by the
> IBM Granite Speech Team and distributed under the Apache License 2.0. The ONNX file is a
> modified version: a community conversion by qwertz92 exported IBM's checkpoint
> (`model.safetensors`, SHA-256
> 8b98a8c34fd5fcb081caef719638eded31bb6d197d62053eefc5c1703aaf1ad4) to ONNX, replacing two
> `unfold` operations with mathematically equivalent `avg_pool1d` ones, and quantized the
> weights to int8 with ONNX Runtime, without retraining. It is published, with its
> conversion scripts, at https://huggingface.co/qwertz92/granite-speech-5.0-470m-turboctc-onnx,
> commit `e6e3b4d6f590ac51a05f25028b53591d4b260786`:
>
> | File | Bytes | SHA-256 |
> |---|---|---|
> | `onnx/model_int8.onnx` | 551,294,349 | `8173a50ea67f864801971a40622a2e5c7d62fd230912bde94b745f92c74d60e9` |
> | `tokenizer.json` | 1,137,492 | `3ee80b02f0119a040a70eb909c20fac8271c173d7e71d195a3b35f77780061e6` |
>
> `tokenizer.json` is IBM's, byte for byte (the same SHA-256 as IBM's repository at commit
> `286456107c8ba1161f5c22dfe85466402c88333b`). The app computes the model's audio features
> and decodes its output itself (a Kotlin port of transformers' feature extractor, credited
> under "Granite Speech feature code" above, and greedy CTC decoding). IBM trained the model on publicly available speech data (MLS,
> YODAS, Common Voice, LibriSpeech, VoxPopuli, AMI, Earnings-22) and synthetic speech.
> The model runs entirely on-device. It does not transmit or store audio.
>
> The app downloads these files, unchanged, from release `v7` of
> https://github.com/maxwhipw/marmalade-stt-engines (assets `granite-speech-5-470m-<file>`).

Apache-2.0 (shared body). IBM's model repository has no LICENSE or NOTICE file (its card
and tag say Apache-2.0) and supplies no copyright line, so the credit is to IBM as creator;
qwertz92's repository has the Apache-2.0 tag and no LICENSE file either. The Apache-2.0
text is bundled in the app (`assets/licenses/Apache-2.0.txt`). The conversion tooling
does not ship with the model. The model ethics review is in
[`docs/model-reviews/granite-speech-5.0-470m-turboctc.md`](docs/model-reviews/granite-speech-5.0-470m-turboctc.md).

### Qwen3-ASR 0.6B (int8 ONNX export)

> The Qwen3-ASR engine is Alibaba Cloud's Qwen3-ASR 0.6B model
> (https://huggingface.co/Qwen/Qwen3-ASR-0.6B, commit `5eb14417`), distributed
> under the Apache License 2.0, in the int8 ONNX conversion that the k2-fsa /
> sherpa-onnx project re-hosts at
> https://huggingface.co/csukuangfj2/sherpa-onnx-qwen3-asr-0.6B-int8-2026-03-25,
> commit `68818b2313fe77bd06f6a7c5068ff3ef59d02b8a`:
>
> | File | Bytes | SHA-256 |
> |---|---|---|
> | `conv_frontend.onnx` | 44,148,281 | `d22dc4423e0940e49884e903d2ea2f7e5567c14fc1aed97e4e26d6b8f208ef9e` |
> | `encoder.int8.onnx` | 182,491,662 | `60748d3e6744a57c9c91e1b17424a6c2990567e8adceb0783940c03ed98fa9d9` |
> | `decoder.int8.onnx` | 755,914,231 | `4f6885be5959ae26af3089d38ee7972c5fafbeeb1cf8d5e76eab6d8b61ca5771` |
> | `tokenizer/merges.txt` | 1,671,853 | `8831e4f1a044471340f7c0a83d7bd71306a5b867e95fd870f74d0c5308a904d5` |
> | `tokenizer/tokenizer_config.json` | 12,487 | `4942d005604266809309cabc9f4e9cb89ce855d59b14681fdc0e1cc62ea26c4c` |
> | `tokenizer/vocab.json` | 2,776,833 | `ca10d7e9fb3ed18575dd1e277a2579c16d108e32f27439684afa0e10b1440910` |
>
> Qwen3-ASR 0.6B pairs an audio encoder with a decoder built on the Qwen3-0.6B
> language model (Apache-2.0), whose tokenizer the three tokenizer files are,
> unchanged. The ONNX files were modified from the original checkpoint: a
> third-party export (https://github.com/Wasser1462/Qwen3-ASR-onnx, published at
> https://modelscope.cn/models/zengshuishui/Qwen3-ASR-onnx) converted it to ONNX
> and quantized the weights to int8 with ONNX Runtime, without retraining; k2-fsa
> re-hosts those files byte-for-byte. The app installs the tokenizer files next to
> the model files. The model runs entirely on-device. It does not transmit or
> store audio.
>
> The app downloads these files, unchanged, from release `v8` of
> https://github.com/maxwhipw/marmalade-stt-engines (assets `qwen3-asr-0-6b-<file>`).
>
> Since #78 the app downloads the three model files (the tokenizer files unchanged) re-saved in ONNX Runtime's pre-optimised
> format: we converted the ONNX files above with ONNX Runtime 1.28.0
> (`python -m onnxruntime.tools.convert_onnx_models_to_ort`, optimization style
> Fixed, target arm). The graphs are the same, without retraining; the format
> only loads faster. From release `v11` of
> https://github.com/maxwhipw/marmalade-stt-engines (assets `qwen3-asr-0-6b-<file>`):
>
> | File | Bytes | SHA-256 |
> |---|---|---|
> | `conv_frontend.ort` | 44,167,416 | `a4e120496b7b66f452303121def15c3204c4042af2523e08dad7486fec216f71` |
> | `encoder.int8.ort` | 182,684,104 | `3cbaab59db7ec7900a57aee077fd9213fa48624ca8205bfba289ba76740bd750` |
> | `decoder.int8.ort` | 756,556,392 | `2c56875df87054decd46e08eff5f46920960c989ddeb641becd6809d34392cff` |
> | `merges.txt` | 1,671,853 | `8831e4f1a044471340f7c0a83d7bd71306a5b867e95fd870f74d0c5308a904d5` |
> | `tokenizer_config.json` | 12,487 | `4942d005604266809309cabc9f4e9cb89ce855d59b14681fdc0e1cc62ea26c4c` |
> | `vocab.json` | 2,776,833 | `ca10d7e9fb3ed18575dd1e277a2579c16d108e32f27439684afa0e10b1440910` |
>
> Engines installed before keep the files above.

Apache-2.0 (shared body). Copyright lines, from the upstream LICENSE files:
"Copyright 2026 Alibaba Cloud" (`LICENSE` of https://github.com/QwenLM/Qwen3-ASR,
commit `9567667698`, the file's only revision) and "Copyright 2024 Alibaba Cloud"
(https://huggingface.co/Qwen/Qwen3-0.6B/blob/main/LICENSE). Neither upstream ships
a NOTICE file. The k2-fsa repository has no license file or tag and adds no terms.
Qwen does not disclose the model's training data; see the model ethics review in
[`docs/model-reviews/qwen3-asr-0.6b.md`](docs/model-reviews/qwen3-asr-0.6b.md).

### Omnilingual ASR 300M CTC v2 (int8, k2-fsa export)

> The Omnilingual ASR engine is Meta's Omnilingual ASR 300M CTC v2
> (https://github.com/facebookresearch/omnilingual-asr), Copyright 2025 (c) Meta Platforms, Inc.
> and affiliates, licensed under the Apache License, Version 2.0. These files are a modified
> version: the k2-fsa / sherpa-onnx project exported Meta's checkpoint to ONNX (opset 14),
> replaced its metadata, and quantized its matrix multiplications to int8 (dynamic, QUInt8),
> without retraining (export script Copyright 2025 Xiaomi Corp., Apache-2.0,
> https://github.com/k2-fsa/sherpa-onnx/blob/master/scripts/omnilingual-asr/export-onnx.py).
> k2-fsa publishes them only in the sherpa-onnx `asr-models` release as
> `sherpa-onnx-omnilingual-asr-1600-languages-300M-ctc-v2-int8-2026-02-05.tar.bz2`
> (https://github.com/k2-fsa/sherpa-onnx/releases/tag/asr-models, 292,313,120 bytes, SHA-256
> `951b32409aade32bd525310bb39e9666773ba3fc611a39e817f620936d76c631`). The files below are
> byte-identical copies of the files in that archive:
>
> | File | Bytes | SHA-256 |
> |---|---|---|
> | `model.int8.onnx` | 365,841,453 | `e3042b2f3b3ef0af2211bf99d2b4bf94a21f5ac0e9898827e7dd6d003a860e91` |
> | `tokens.txt` | 90,630 | `7d99997ef207ff14c2cfe825f2aa037528ea250113cc3c6392bfe49326884ba6` |
>
> The model runs entirely on-device. It does not transmit or store audio.
>
> The app downloads these files, unchanged, from release `v17` of
> https://github.com/maxwhipw/marmalade-stt-engines (assets `omnilingual-300m-ctc-v2-<file>`).
> Meta's `LICENSE` notice from the same archive sits beside them there as
> `omnilingual-300m-ctc-v2-LICENSE`.

Apache-2.0 (shared body). The copyright line is Meta's `LICENSE` file, which k2-fsa copies
into the archive (581 bytes, SHA-256
`a70a523bafbb595c2844104feb313d204904dac91c3d186c05f22a10a71c7a94`); Meta's repository has no
NOTICE file. The archive's four test recordings are not re-hosted or shipped. The model
ethics review is in
[`docs/model-reviews/omnilingual-asr-300m.md`](docs/model-reviews/omnilingual-asr-300m.md).

### Cohere Transcribe 2.0 Nano (4/8-bit, our conversion)

> The Cohere Transcribe 2 Nano engine is Cohere Transcribe 2.0 Nano
> (https://huggingface.co/CohereLabs/cohere-transcribe-2.0-nano, commit
> `5c711e69110b7a9759876fe2e1ad4d831ab7bdc8`), created by Cohere and Cohere Labs and licensed
> under the Apache License, Version 2.0. These files are a modified version: for this app, its
> checkpoint (`model.safetensors`, SHA-256
> `4b59b6cec716eb988ac7e2e519293d42c5ddd6c615f58914849508f6d2bedc14`) was exported to ONNX as an
> encoder and a decoder, the decoder's cross-attention keys and values computed once in the encoder
> (`tools/cohere2/export_onnx.py`); the decoder's weights quantized to 8 bits in blocks of 32
> (weight-only MatMulNBits, `tools/cohere2/quantize.py`), and the encoder's to 4 bits in blocks of 32
> with scales weighted by calibration audio, its 58 most sensitive layers to 8 bits
> (`tools/quant4/quant4.py`, `tools/cohere2/calib.py`), without retraining. They are published as
> release `v24` of https://github.com/maxwhipw/marmalade-stt-engines:
>
> | File | Bytes | SHA-256 |
> |---|---|---|
> | `encoder.onnx` | 267,999,222 | `03ab166485e64e0a492bd69439e30df1064cbc71a87f298dee5a367dbc9d9893` |
> | `decoder.onnx` | 152,201,422 | `037de299bc7f69d36ccefa0c01eb034f086478b4f6361d528113df91fdb5a7f6` |
> | `tokens.txt` | 207,432 | `21ab6cd6f8e45f78021764f2e904e66434ff3a82508463a7f0a218eada320899` |
>
> The model runs entirely on-device. It does not transmit or store audio.

Apache-2.0 (shared body). Cohere's repository has no LICENSE or NOTICE file and no copyright
line: its model card's metadata says `license: apache-2.0`, and its prose "This model is governed
by an Apache 2.0 license", so the credit is to Cohere and Cohere Labs as creators. `tokens.txt` is
the model's own vocabulary, written out for sherpa-onnx. The export and quantisation scripts (our
own; PyTorch, Transformers, ONNX and ONNX Runtime at build time) do not ship with the model, and
the app runs it with sherpa-onnx's Cohere Transcribe recognizer and patch
`0013-cohere-transcribe-v2.patch` (above). The hosting repo's release assets are named
`cohere-transcribe-2-nano-<file>`. The model ethics review is in
[`docs/model-reviews/cohere-transcribe-2.md`](docs/model-reviews/cohere-transcribe-2.md).

### GigaAM-v4 and GigaAM-Multilingual-v2 (int8, our conversion)

> The GigaAM v4 and GigaAM Multilingual engines are Sber's GigaAM-v4
> (https://huggingface.co/ai-sage/GigaAM-v4, commit `180301a192bb45bc2b2ca122e0d4aab24ffe7a96`) and
> GigaAM-Multilingual-v2 (https://huggingface.co/ai-sage/GigaAM-Multilingual-v2, commit
> `c9d7aee4afe99fcc50064ac3ebab35d7db6fbc36`), Copyright (c) 2026 Giga, licensed under the MIT License. These
> files are a modified version: for this app, the RNN-T checkpoints (`v4_rnnt`, MD5
> `af1027b4fa8b306c7aa1974e4b740fe0`; `multilingual_v2_rnnt`, MD5 `4c24acddcf2f81d512563067b40ca36d`, as Sber's
> `gigaam` package pins them) were exported to ONNX as an encoder and the `e2e` head's decoder and joiner, in
> sherpa-onnx's NeMo transducer layout, with the weights quantized to int8 (`tools/gigaam/export.py`), without
> retraining. Multilingual-v2's `encoder.<language>.int8.onnx` files are copies of its encoder graph with the
> language vector set to one language; all of its encoder graphs read the weights from `encoder.int8.weights`.
> They are published as releases `v22` (GigaAM-v4) and `v23` (GigaAM-Multilingual-v2) of
> https://github.com/maxwhipw/marmalade-stt-engines:
>
> | File | Bytes | SHA-256 |
> |---|---|---|
> | v4 `encoder.int8.onnx` | 240,076,304 | `a145051019e8a69590f84deba3c957aef3730ccdbead8024eb820610dcd15e89` |
> | v4 `decoder.int8.onnx` | 1,159,410 | `983746f279073a3da09d397564f64e08c09ad9939298f656cbe0340f711f3177` |
> | v4 `joiner.int8.onnx` | 696,278 | `a3746e1aa426631cd39a5ab48d4e297a966067d306889ff338d131ca1ce2b27e` |
> | v4 `tokens.txt` | 9,982 | `4af4f59269ff664ea6a55838b12fa0cb5e07bd5e019202b4d38b3fbc9275e923` |
> | Multilingual-v2 `encoder.int8.onnx` | 2,975,800 | `5114ca00f92e86077edb812cc0f3f56ce02e17c2e266a8548183c8856fd32cf5` |
> | Multilingual-v2 `encoder.int8.weights` | 775,085,056 | `7388e251ab0f2ac7cd9f309ce35f3a050f7233b6bf68d3d9ca5eba1d296f2233` |
> | Multilingual-v2 `encoder.kk.int8.onnx` | 2,975,800 | `66009907ff2323dd0d590c9a0897c52af56447078ce205dbdbb69f9c3458d886` |
> | Multilingual-v2 `encoder.ky.int8.onnx` | 2,975,800 | `f7718d5aa5fe8b9c8f88642d20a7045ebfc3454d183e0d43c8a2cf4b80f3207d` |
> | Multilingual-v2 `encoder.uz.int8.onnx` | 2,975,800 | `d665df954d0ae3cc996c07fbee0a2e90464d0bf4adf7349e9febce9ea7648b65` |
> | Multilingual-v2 `encoder.be.int8.onnx` | 2,975,800 | `8210ae99512f4f2d3d373f818fa64aad0f76500013b2f276d0810d67e245e621` |
> | Multilingual-v2 `encoder.tg.int8.onnx` | 2,975,800 | `465498298376a1db7eac75308c6ffd8351bd46297b39e8152777a5809cebed05` |
> | Multilingual-v2 `encoder.az.int8.onnx` | 2,975,800 | `cf2204bfa9adcbb6d431abff144fe77a4c6d5a3a0561c003ed4b29d1052997ec` |
> | Multilingual-v2 `encoder.hy.int8.onnx` | 2,975,800 | `4bac53787d01e39328c21e68b798863f9e189b3e426b723ae001f1bab5e8c87e` |
> | Multilingual-v2 `encoder.ka.int8.onnx` | 2,975,800 | `7866683e69dcbef4ba82e2ed8d0c65b41c30f66227f80248a8330bf9ed37de27` |
> | Multilingual-v2 `encoder.ru.int8.onnx` | 2,975,800 | `88a9cb94919f28399b49c641d771103c87673702c20b18536287e9b39f1781b6` |
> | Multilingual-v2 `decoder.int8.onnx` | 2,120,052 | `98bc2d2f0e2a303eb37ec1e1d4e3289dd4e7ec5bb61210a54b43ee8685ad0ed5` |
> | Multilingual-v2 `joiner.int8.onnx` | 1,765,856 | `3eac418ce92bacd974da2c82ebff913d01a85a68de43147ea3b11c78ad0dbe22` |
> | Multilingual-v2 `tokens.txt` | 40,401 | `0d6873073f5ba056dcd2ecd57654f27ff84c2474c7b399b6d39a9dfecdf533f1` |
>
> The models run entirely on-device. They do not transmit or store audio.

MIT; the full text with its copyright line is `app/src/main/assets/licenses/gigaam.txt`, the `LICENSE` file of
both Hugging Face repositories at the commits above (byte-identical), also the licence of Sber's code
(https://github.com/salute-developers/GigaAM). `tokens.txt` is each head's SentencePiece vocabulary, written out
for sherpa-onnx. The export script (our own; PyTorch, ONNX, ONNX Runtime and Sber's `gigaam` package at build
time) does not ship with the models, and the app runs them with sherpa-onnx's NeMo transducer recognizer, which
reads GigaAM's features from the encoder's `is_giga_am` metadata. The hosting repo's release assets are named
`gigaam-v4-rnnt-<file>` and `gigaam-multilingual-v2-rnnt-<file>`.

### X-ASR-zh-en (streaming 960 ms, int8, our conversion)

> The X-ASR engine is X-ASR-zh-en by GilgameshWind (Gilgamesh-J), the X-ASR project
> (https://huggingface.co/GilgameshWind/X-ASR-zh-en, commit `689ff18c584d29910da37b6fe904db0c1489c9d1`;
> https://github.com/Gilgamesh-J/X-ASR), licensed under the Apache License 2.0: a cache-aware streaming
> Zipformer2 transducer for Chinese and English, trained with k2-fsa's icefall (Apache-2.0). These files are a
> modified version: for this app, the authors' fp32 streaming 960 ms export
> (`deployment/models/chunk-960ms-model/`) had the weights of its matrix multiplications quantized to int8
> with ONNX Runtime's dynamic quantization, its metadata kept (`tools/asr-bench/int8_206.py`), without
> retraining; `tokens.txt` is the authors' file, unchanged. They are published as release `v25` of
> https://github.com/maxwhipw/marmalade-stt-engines:
>
> | File | Bytes | SHA-256 |
> |---|---|---|
> | `encoder-960ms.onnx` | 154,891,398 | `ef5189e4971ef590ec38331d55319d7f9f4e92045840bbaaef28e6abbf2b7a13` |
> | `decoder-960ms.onnx` | 10,524,352 | `e8cc7b0f3ab24e28d6cd02be76d06d5a396236202654ab1802547b25445fa1af` |
> | `joiner-960ms.onnx` | 2,581,422 | `c0815405d1721f5b4e54998d1d12fb1bb3543639d830ce350edbc00c930b61f8` |
> | `tokens.txt` | 58,806 | `b818a60878b9aae978cbb8ad594acbd403d76d1af2e31ef4197c84e2dbdba27c` |
>
> The model runs entirely on-device. It does not transmit or store audio.

Apache-2.0 (shared body). The licence is the model card's: its metadata says
`license: apache-2.0` and its prose "This model is released under the **Apache-2.0
License**"; the GitHub project's `LICENSE` is the Apache-2.0 text with no copyright line
filled in, and the Hugging Face repository has no LICENSE or NOTICE file, so the credit is
the project's name as the card gives it. The card's header shows the logos of Shanghai Jiao
Tong University, Shanghai Innovation Institute, Fudan University and Huazhong University of
Science and Technology. It was trained on "approximately 1 million
hours of open-source and collected speech data"; the collected part is not disclosed. The
card's inference scripts and its desktop app are not used or shipped. The hosting repo's
release assets are named `xasr-zh-en-int8-streaming-960ms-<file>`.

### ufakzeka-kulak (int8, ufak AI's sherpa-onnx export)

> The kulak engine is ufakzeka-kulak by ufak AI (https://huggingface.co/ufakai/ufakzeka-kulak, commit
> `886194bb06f71460169cd741e1fd8ed515fd9d1c`), licensed under the Apache License 2.0: a 31.6M-parameter
> FastConformer TDT transducer for Turkish, trained from scratch. These files are ufak AI's own int8 export
> for sherpa-onnx (`sherpa-onnx-tdt/` in that commit), unchanged:
>
> | File | Bytes | SHA-256 |
> |---|---|---|
> | `encoder.int8.onnx` | 37,776,818 | `8b19aa33674fc55ef6a37f01569be19e1b7fed5057ec1bea483c19d3ef07e4ea` |
> | `decoder.int8.onnx` | 3,955,864 | `ef9ae1cc76112970f959da1351b702436ace8a3c94e7631952ba54cb4c806919` |
> | `joiner.int8.onnx` | 1,247,562 | `526499204410eb962dac609aed2140dbeff8d5f7e98037c187d735031ef80664` |
> | `tokens.txt` | 10,138 | `af3092629f214e420ee9a4b563663227cd1998cdd23e1a08a41d489142499c03` |
>
> The model runs entirely on-device. It does not transmit or store audio.
>
> The app downloads these files, unchanged, from release `v26` of
> https://github.com/maxwhipw/marmalade-stt-engines (assets `kulak-tdt-<file>`); that repository's NOTICE
> carries the credits below.
>
> Training data, as its `ATTRIBUTION.md` credits it (4,977 hours, each source under a licence that allows
> commercial use; the recordings are not redistributed with the model, and listing a source does not mean
> its authors endorse the model):
>
> - Mozilla Common Voice contributors, Common Voice Scripted Speech 27.0 and Spontaneous Speech 5.0 Turkish
>   (CC0 1.0).
> - Antalia (Patientdesk.ai), antalia-voice-corpus (CC BY 4.0,
>   https://huggingface.co/datasets/cloud0day3/antalia-voice-corpus).
> - Turkish Speech Corpus (TSC) by the Institute of Smart Systems and Artificial Intelligence (ISSAI),
>   Nazarbayev University (Mussakhojayeva, Dauletbek, Yeshpanov, Varol, Multilingual Speech Recognition for
>   Turkic Languages, Information 14(2):74, 2023), train split, licensed under CC BY 4.0.
> - YouTube recordings published under Creative Commons licences, through YODAS (Li et al., ASRU 2023), the
>   OWSM v4 data (Peng et al., Interspeech 2025) and YODAS v3 (Chen et al., Interspeech 2026) by ESPnet, and
>   their original uploaders (CC BY 3.0); cut along the spans of Alania Turkish Speech Style Captions by
>   PatientDesk AI (https://huggingface.co/datasets/cloud0day3/alania-speech-captions-tr), licensed under
>   CC BY 4.0, © 2026 PatientDesk AI.
> - For augmentation: MUSAN (Snyder, Chen, Povey; CC BY 4.0) noise and the OpenSLR Room Impulse Response
>   and Noise Database's simulated room responses (Ko et al., ICASSP 2017; Apache-2.0).

Apache-2.0 (shared body). ufak AI's `LICENSE` is the plain Apache-2.0 text (11,358 bytes, SHA-256
`cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30`) with no copyright line, and the
repository has no NOTICE file, so the credit is the publisher's name as its card gives it ("Developed by:
ufak AI"). The credits above shorten its `ATTRIBUTION.md` (16,804 bytes, SHA-256
`75c4c24277e818af05be751933a69d1317a4d43bbbe075dda996a7248221e3b6`), which also names the models used
as data tools (Whisper large-v3-turbo wrote, and Omnilingual ASR CTC 7B v2 checked, the YouTube
transcripts; neither is part of the model) and the evaluation sets; the full file is at the pinned
commit. The antalia-voice-corpus card asks that its audio and anything trained on it not be used to
impersonate anyone or for fraud; kulak is a recogniser and makes no speech. No model ethics review
(speech-to-text models need none since 2026-12-19); data-curator's record
`records/models/ufakai-ufakzeka-kulak.md` is the licence review.
