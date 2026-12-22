package app.marmalade.stt.data

import app.marmalade.stt.install.SttEngineCatalog
import app.marmalade.stt.util.BugReportUrl

/**
 * Static catalog of the third-party open-source components Marmalade STT
 * ships in the APK or downloads on demand (speech models), surfaced by the
 * in-app "Open-source licenses" screen
 * ([app.marmalade.stt.ui.screen.LicensesScreen]).
 *
 * This mirrors the per-component summary in the repo-root `NOTICE.md`. That
 * is the human-readable repo document; this is the app-facing data behind
 * Settings → About → Open-source licenses. **Keep them in sync** —
 * `LicenseCatalogTest` fails when a component here is missing from NOTICE.md.
 * Every component added to the APK (native libraries, the bundled VAD model,
 * downloadable speech models) needs an entry in both, in the same change.
 *
 * ## Copyright handling (why this is per-component, not per-license)
 *
 * MIT and BSD license texts embed the licensor's copyright line *as part of
 * the license* — MIT's required notice and BSD clause 1. So a single shared
 * "MIT" / "BSD" body would display the wrong copyright holder for every
 * component except the one it was written for. Therefore:
 *
 *  - **MIT / BSD components** each carry their own exact license text
 *    ([Component.textAsset]) with the correct holder — sourced verbatim from
 *    the component where it vendors one, else the canonical body + the
 *    authoritative copyright line.
 *  - **Apache-2.0 / MPL-2.0 / OFL-1.1** (and other standalone bodies such as
 *    GPL or CC) have no embedded licensor copyright (attribution lives in
 *    NOTICE files / source headers / the font's name table), so those share one
 *    body ([License.sharedAsset]) and the component's [Component.copyright]
 *    supplies the attribution. Such a component must NOT set
 *    [Component.textAsset] to the shared body: that marks the body as
 *    embedding the copyright, and the attribution would never be shown.
 *
 * Full texts for the [License.sharedAsset] / [Component.textAsset] entries
 * live in `app/src/main/assets/licenses/`. Components with neither a shared
 * body nor a per-component text fall back to the upstream [License.url]
 * (none do today; `LicenseCatalogTest` requires every text to be bundled).
 */
object LicenseCatalog {

    /**
     * A license family referenced by one or more [Component]s.
     *
     * @param id         SPDX-style identifier, also the display/group name.
     * @param sharedAsset Body shared across all components on this license —
     *                    only set for licenses with **no embedded licensor
     *                    copyright** (Apache/OFL/GPL/CC). Null for MIT/BSD,
     *                    whose components must each supply [Component.textAsset].
     * @param url        Canonical upstream URL (browser fallback / "view online").
     */
    data class License(
        val id: String,
        val sharedAsset: String?,
        val url: String,
    )

    /** One shipped third-party component. */
    data class Component(
        /** Stable slug, used as the license-text screen's nav argument. */
        val key: String,
        val name: String,
        val role: String,
        /** Where it reaches the device: "APK", "APK (source)", etc. */
        val shipsIn: String,
        /** Must match a [License.id] in [licenses]. */
        val licenseId: String,
        /** Exact copyright/attribution line(s) — always shown for this component. */
        val copyright: List<String>,
        /**
         * Per-component exact license text under `assets/licenses/`. Set for
         * MIT/BSD components (the copyright is embedded in the file). Null for
         * components that use their license family's [License.sharedAsset].
         */
        val textAsset: String? = null,
        /** Optional clarification (dual-licensed sub-parts, port provenance, …). */
        val note: String? = null,
    ) {
        /**
         * The bundled asset to display for this component, if any: the
         * per-component [textAsset] wins, else the license family's shared
         * body. Null means "no bundled text — open [License.url] instead".
         */
        fun resolvedAsset(): String? = textAsset ?: licenseFor(licenseId)?.sharedAsset

        /**
         * True when [resolvedAsset] is a per-component file that already
         * embeds the copyright line (MIT/BSD) — so the text screen must NOT
         * also prepend [copyright] (it's already in the body). False when the
         * shared family body is used (Apache/OFL), where [copyright] is the
         * separate attribution to show above the body.
         */
        fun bodyEmbedsCopyright(): Boolean = textAsset != null
    }

    /** The app's licensing posture, shown at the top of the screen. */
    object POSTURE {
        const val SOURCE = "Source code — Apache-2.0. This project's source " +
            "is licensed under the Apache License 2.0, apart from a few voice " +
            "keyboard fixes contributed under MIT, which keep their MIT notice " +
            "(listed below)."
        const val BINARY = "App binary — Apache-2.0. The APK contains no GPL or " +
            "LGPL code. Every third-party component in it is listed below " +
            "under its own license: permissive (MIT, BSD, Apache-2.0) apart " +
            "from Eigen, whose MPL-2.0 is file-level copyleft (its unmodified " +
            "source is linked below), and the brand fonts, which are OFL-1.1."
        const val SOURCE_LABEL = "Source code"
        const val SOURCE_URL = BugReportUrl.REPO_URL
    }

    val licenses: List<License> = listOf(
        // Standalone body with no embedded licensor copyright — shared. First, so the app's own
        // licence heads the list.
        License(
            "Apache-2.0", "Apache-2.0.txt",
            "https://www.apache.org/licenses/LICENSE-2.0",
        ),
        // MIT: no shared body — each component supplies its own exact text
        // with the correct copyright holder.
        License("MIT", null, "https://opensource.org/license/mit"),
        License("BSD-3-Clause", null, "https://opensource.org/license/bsd-3-clause"),
        License("BSD-2-Clause", null, "https://opensource.org/license/bsd-2-clause"),
        // The LLVM runtime's notice bundles Apache-2.0 + the LLVM Exceptions
        // with the legacy NCSA/MIT texts, which embed a copyright line — so
        // it ships as a per-component text, like MIT.
        License(
            "Apache-2.0 WITH LLVM-exception", null,
            "https://llvm.org/LICENSE.txt",
        ),
        // MPL-2.0 is a standalone body: the notice lives in each file header.
        License(
            "MPL-2.0", "MPL-2.0.txt",
            "https://www.mozilla.org/MPL/2.0/",
        ),
        // Not one license: the notices file Microsoft publishes for the
        // third-party code statically linked into libonnxruntime.so, each
        // entry carrying its own license and holder (MIT, BSD, Apache-2.0,
        // MPL-2.0 for Eigen, …). Reproduced verbatim as one text.
        License(
            "Third-party notices", null,
            "https://github.com/microsoft/onnxruntime/blob/v1.28.0/ThirdPartyNotices.txt",
        ),
        // OFL keeps the font's copyright notice separate from the license
        // body (the notice travels with the font files), so the body is
        // shareable like Apache and Component.copyright carries the per-font
        // attribution.
        License(
            "OFL-1.1", "OFL-1.1.txt",
            "https://openfontlicense.org",
        ),
        // Model licenses (the speech engines). None embeds a licensor
        // copyright, so each body is shared and Component.copyright carries
        // the attribution.
        License(
            "CC-BY-4.0", "CC-BY-4.0.txt",
            "https://creativecommons.org/licenses/by/4.0/legalcode",
        ),
        // Tatoeba's licence, the legal code in French (the only official text).
        License(
            "CC-BY-2.0-FR", "CC-BY-2.0-FR.txt",
            "https://creativecommons.org/licenses/by/2.0/fr/",
        ),
        License(
            "OpenMDW-1.1", "OpenMDW-1.1.txt",
            "https://openmdw.ai/license/1-1/",
        ),
    )

    /**
     * Declaration order is display order. Components are grouped by
     * [Component.licenseId] in the UI, preserving this order.
     */
    val components: List<Component> = listOf(
        Component(
            key = "marmalade-stt",
            name = "Marmalade STT", role = "This app", shipsIn = "APK (source; libmarmalade-cpu.so)",
            licenseId = "Apache-2.0",
            copyright = listOf("Copyright (c) 2026 Maxwell Warren"),
            note = "Includes the Granite formatter (assets/granite/formatter.int8.onnx), a model this " +
                "project trained from scratch. Its training text is credited below. It also includes the " +
                "speed calibration clip (assets/calibration/speech.wav), made for this project with the " +
                "Kokoro-82M text-to-speech model; no recording of a person. A few voice keyboard fixes were " +
                "contributed under the MIT License before the app moved to Apache-2.0; their notice is the " +
                "next entry.",
        ),
        // Outside code contributed while the app was MIT (GitHub PR 23): MIT asks that its notice stay with
        // copies of that code, so the original notice ships as its own entry (NOTICE.md, "Code contributed
        // under MIT").
        Component(
            key = "marmalade-stt-mit",
            name = "Marmalade STT code contributed under MIT",
            role = "Voice keyboard fixes to how dictated text is written into apps",
            shipsIn = "APK (source)",
            licenseId = "MIT",
            copyright = listOf("Copyright (c) 2026 marmalade-stt contributors"),
            textAsset = "marmalade-stt-mit.txt",
            note = "Contributed by Kenny John Jacob in 2026, while the app was MIT-licensed. That code stays " +
                "available under this MIT notice; the rest of the app is Apache-2.0.",
        ),

        // ---- Native speech runtime: libsherpa-onnx-jni.so --------------------
        // Built from source (docs/ARCHITECTURE.md D3) from the pinned
        // third_party/ submodules. Verified against the arm64-v8a build's
        // compiled sources and the linked .so's debug info; see NOTICE.md.
        Component(
            key = "sherpa-onnx",
            name = "sherpa-onnx", role = "Speech recognition and VAD runtime (v1.13.8, TTS off)",
            shipsIn = "APK (libsherpa-onnx-jni.so, built from source; Kotlin API in source)",
            licenseId = "Apache-2.0",
            copyright = listOf(
                "Copyright (c) 2022-2026 Xiaomi Corporation",
                "Other holders named in the compiled source headers: Cisco Systems, " +
                    "Ceva Inc, Posit Software PBC, Uniphore, Tilde SIA, Pingfeng Luo, " +
                    "zengyw, Matias Lin, Milan Leonard, Sangeet Sagar, Jingzhao Ou, " +
                    "zhifu gao, and others; Kaldi-derived code: Microsoft Corporation, " +
                    "Johns Hopkins University, Saarland University, Karel Vesely, " +
                    "Pegah Ghahremani, Tanel Alumae",
            ),
            note = "Built with TTS off, so no espeak-ng or piper code is in the " +
                "APK. Ten Kotlin API files are vendored into " +
                "com.k2fsa.sherpa.onnx, unmodified except OfflineStream.kt (cancel) " +
                "and Vad.kt (resetModel). " +
                "Modified: the build applies upstream " +
                "sherpa-onnx commit 2edc882f (#3965, Whisper text decoding) to " +
                "v1.13.8's offline-recognizer-whisper-impl.h, " +
                "offline-recognizer-whisper-tpl-impl.h, " +
                "offline-recognizer-cohere-transcribe-impl.h and text-utils-test.cc, " +
                "upstream commit 1d04ac4d (#3962, Canary's languages from its " +
                "vocabulary) to the Canary model config and recognizer, " +
                "symbol-table.h and offline_recognizer.py, " +
                "and our own changes to offline-whisper-greedy-search-decoder.cc " +
                "(no per-second cap on Whisper's output), to offline-stream.h/.cc, " +
                "the Whisper, Canary and Qwen3-ASR models and decoders and " +
                "jni/offline-stream.cc (a decode in progress can be cancelled), " +
                "to the Whisper decoder (a token budget, and a loop guard that marks " +
                "the results it stopped), to the Whisper, Canary and Qwen3-ASR " +
                "model loaders (sessions created in parallel), to the Canary model " +
                "and decoder (NeMo's decoder positions, and cross-attention keys and " +
                "values computed once in the encoder), to session.h/.cc and the " +
                "NeMo transducer and Canary models (a profiler trace per session, " +
                "for debugging), to the Cohere Transcribe model, decoder and " +
                "recognizer (version 2.0's models, and cancelling), to the " +
                "Qwen3-ASR recognizer (a decode also ends at <|endoftext|>), to the " +
                "Whisper, Cohere Transcribe, Qwen3-ASR and Canary recognizers and decoders (the " +
                "language detected among a given set), to macros.h, " +
                "jni/common.h and the JNI bindings of the recognizers, the streams, the " +
                "VAD and the speaker embedding extractor (a model that fails to load or " +
                "run throws instead of ending the process) and to " +
                "voice-activity-detector.h/.cc and its JNI binding (the VAD's state " +
                "can be reset after each segment). " +
                "Every change is listed in NOTICE.md.",
        ),
        Component(
            key = "kaldi-native-fbank",
            name = "kaldi-native-fbank", role = "Audio feature extraction (v1.22.3)",
            shipsIn = "APK (compiled into libsherpa-onnx-jni.so)",
            licenseId = "Apache-2.0",
            copyright = listOf(
                "Copyright (c) 2022-2025 Xiaomi Corporation",
                "Copyright (c) 2024 Brno University of Technology",
                "Kaldi-derived code: Copyright 2009-2011 Karel Vesely; Petr Motlicek; " +
                    "Saarland University; 2014-2016 Johns Hopkins University",
            ),
            note = "Modified: our own change to whisper-feature.h, whisper-feature.cc " +
                "and rfft.cc (a faster FFT for Whisper's features).",
        ),
        Component(
            key = "kissfft",
            name = "KISS FFT", role = "FFT used by kaldi-native-fbank (commit febd4ca)",
            shipsIn = "APK (compiled into libsherpa-onnx-jni.so)",
            licenseId = "BSD-3-Clause",
            copyright = listOf("Copyright (c) 2003-2010 Mark Borgerding . All rights reserved."),
            textAsset = "kissfft.txt",
        ),
        Component(
            key = "kaldi-decoder",
            name = "kaldi-decoder", role = "CTC decoding (v0.3.0)",
            shipsIn = "APK (compiled into libsherpa-onnx-jni.so)",
            licenseId = "Apache-2.0",
            copyright = listOf(
                "Copyright (c) 2022-2023 Xiaomi Corporation",
                "Kaldi-derived code: Copyright 2009-2018 Microsoft Corporation, " +
                    "Johns Hopkins University, Saarland University, Ondrej Glembek, " +
                    "Yanmin Qian, Lukas Burget, Mirko Hannemann, Guoguo Chen, " +
                    "Zhehuai Chen",
            ),
        ),
        Component(
            key = "kaldifst",
            name = "kaldifst", role = "Kaldi FST and I/O utilities (v1.8.0)",
            shipsIn = "APK (compiled into libsherpa-onnx-jni.so)",
            licenseId = "Apache-2.0",
            copyright = listOf(
                "Copyright (c) 2020-2023 Xiaomi Corporation",
                "Kaldi-derived code: Copyright 2009-2018 Microsoft Corporation, " +
                    "Johns Hopkins University, Saarland University, Brno University " +
                    "of Technology, University of Southern California, Telepoint " +
                    "Global Hosting Service LLC, Karel Vesely, Ondrej Glembek, " +
                    "Yanmin Qian, Jan Silovsky, Gilles Boulianne, Tanel Alumae, " +
                    "Frantisek Skala, Arnab Ghoshal, Guoguo Chen, Hainan Xu, " +
                    "Xiaohui Zhang, Dogan Can",
            ),
            note = "kaldifst's LICENSE: \"The copyright model is that authors (or " +
                "their employers, if noted in individual files) own their " +
                "individual contributions.\" Modified: our own change to kaldi-io.cc " +
                "(its pipe input and output, which ran shell commands, removed).",
        ),
        Component(
            key = "openfst",
            name = "OpenFst", role = "Finite-state transducers (csukuangfj fork, tag v1.8.5-2026-07-09)",
            shipsIn = "APK (compiled into libsherpa-onnx-jni.so)",
            licenseId = "Apache-2.0",
            copyright = listOf("Copyright 2005-2026 Google LLC."),
        ),
        Component(
            key = "simple-sentencepiece",
            name = "simple-sentencepiece", role = "Subword tokenizer (v0.7)",
            shipsIn = "APK (compiled into libsherpa-onnx-jni.so)",
            licenseId = "Apache-2.0",
            copyright = listOf("Copyright 2024 Wei Kang (wkang@pku.edu.cn)"),
            note = "Its bundled ThreadPool (zlib license, Jakob Progsch) is " +
                "replaced by an empty stub when building for Android, so it " +
                "does not ship. The darts-clone code it contains does.",
        ),
        Component(
            key = "darts-clone",
            name = "darts-clone", role = "Double-array trie (inside simple-sentencepiece)",
            shipsIn = "APK (compiled into libsherpa-onnx-jni.so)",
            licenseId = "BSD-2-Clause",
            copyright = listOf("Copyright (c) 2008-2014, Susumu Yata All rights reserved."),
            textAsset = "darts-clone.txt",
        ),
        Component(
            key = "eigen",
            name = "Eigen", role = "Linear algebra (5.0.1, header-only)",
            shipsIn = "APK (compiled into libsherpa-onnx-jni.so)",
            licenseId = "MPL-2.0",
            copyright = listOf(
                "Copyright (C) Benoit Jacob, Gael Guennebaud and the Eigen " +
                    "contributors named in each file header",
            ),
            note = "Unmodified. Source: https://gitlab.com/libeigen/eigen, tag " +
                "5.0.1 (commit bc3b39870ecb690a623a3f49149a358b95c5781d), also " +
                "in this app's source repository as the third_party/eigen submodule.",
        ),
        Component(
            key = "nlohmann-json",
            name = "JSON for Modern C++ (nlohmann/json)", role = "JSON parsing (v3.12.0)",
            shipsIn = "APK (compiled into libsherpa-onnx-jni.so)",
            licenseId = "MIT",
            copyright = listOf(
                "Copyright (c) 2013-2025 Niels Lohmann",
                "Copyright (c) 2008-2009 Björn Hoehrmann",
            ),
            textAsset = "nlohmann-json.txt",
        ),
        Component(
            key = "llvm-libcxx",
            name = "LLVM C++ runtime (libc++, libc++abi, libunwind)",
            role = "C++ standard library (Android NDK r26d, statically linked)",
            shipsIn = "APK (compiled into libsherpa-onnx-jni.so)",
            licenseId = "Apache-2.0 WITH LLVM-exception",
            copyright = listOf(
                "Copyright (c) 2009-2019 by the contributors listed in CREDITS.TXT",
                "Copyright (c) 2009-2014 by the contributors listed in CREDITS.TXT",
            ),
            textAsset = "llvm-libcxx.txt",
            note = "CREDITS.TXT: " +
                "https://github.com/llvm/llvm-project/blob/main/libcxx/CREDITS.TXT",
        ),

        // ---- ONNX Runtime: libonnxruntime.so from Maven ----------------------
        Component(
            key = "onnxruntime",
            name = "ONNX Runtime", role = "Neural network inference (1.28.0, from Maven)",
            shipsIn = "APK (libonnxruntime.so, libonnxruntime4j_jni.so and its Java API)",
            licenseId = "MIT",
            copyright = listOf("Copyright (c) Microsoft Corporation"),
            textAsset = "onnxruntime.txt",
        ),
        Component(
            key = "onnxruntime-notices",
            name = "ONNX Runtime third-party notices",
            role = "Libraries statically linked into ONNX Runtime " +
                "(XNNPACK, protobuf, Abseil, FlatBuffers, Eigen, …)",
            shipsIn = "APK (inside libonnxruntime.so)",
            licenseId = "Third-party notices",
            copyright = listOf(
                "Notices as published by Microsoft with ONNX Runtime 1.28.0 " +
                    "(ThirdPartyNotices.txt) — each entry names its own holder",
            ),
            textAsset = "onnxruntime-third-party-notices.txt",
            note = "ONNX Runtime 1.28.0 compiles in Eigen (MPL-2.0) at commit " +
                "1d8b82b0740839c0de7f1242a3585e3390ff5f33 on Eigen's 3.4 branch, " +
                "pinned in its cmake/deps.txt. Source: https://gitlab.com/libeigen/eigen.",
        ),

        // ---- Bundled model ------------------------------------------------------
        Component(
            key = "silero-vad",
            name = "Silero VAD", role = "Voice activity detection model (v4.0, ONNX export by k2-fsa)",
            shipsIn = "APK (assets/vad/silero_vad.onnx)",
            licenseId = "MIT",
            copyright = listOf("Copyright (c) 2020-present Silero Team"),
            textAsset = "silero-vad.txt",
            note = "The 16 kHz-only ONNX conversion of Silero VAD v4.0 published " +
                "by the k2-fsa / sherpa-onnx project (no retraining). Runs on-device only.",
        ),

        // ---- Smart Turn end-of-dictation (#43) ----------------------------------
        // The model is bundled in the APK (#44; pinned + hash-checked by
        // SmartTurnAssetTest); its feature extraction is ported into the app's
        // source. Review: docs/model-reviews/smart-turn-v3.md.
        Component(
            key = "smart-turn-v3",
            name = "Pipecat Smart Turn v3.2",
            role = "End-of-dictation model: decides when you have finished speaking (int8 CPU ONNX)",
            shipsIn = "APK (bundled)",
            licenseId = "BSD-2-Clause",
            copyright = listOf("Copyright (c) 2024–2025, Daily"),
            textAsset = "smart-turn.txt",
            note = "smart-turn-v3.2-cpu.onnx from huggingface.co/pipecat-ai/smart-turn-v3, unmodified. " +
                "Fine-tuned by Daily from OpenAI's Whisper Tiny encoder (see the OpenAI Whisper entry). " +
                "Runs on-device only.",
        ),
        Component(
            key = "pipecat-whisper-features",
            name = "Pipecat Whisper feature extraction",
            role = "Whisper log-mel features that Smart Turn reads, ported to Kotlin",
            shipsIn = "APK (source, ported)",
            licenseId = "BSD-2-Clause",
            copyright = listOf("Copyright (c) 2024–2026, Daily"),
            textAsset = "pipecat.txt",
            note = "Ported from pipecat's src/pipecat/audio/turn/smart_turn/_whisper_features.py " +
                "(https://github.com/pipecat-ai/pipecat, commit 31aa4ac6), which pipecat vendored from " +
                "Hugging Face Transformers' Whisper feature extractor (see that entry).",
        ),
        Component(
            key = "transformers-feature-extractors",
            name = "Hugging Face Transformers (Whisper and Granite Speech feature extractors)",
            role = "Origin of the Whisper log-mel feature code that pipecat vendored and this app ports, " +
                "and of the audio features of the Granite Speech engine",
            shipsIn = "APK (source, ported)",
            licenseId = "Apache-2.0",
            copyright = listOf(
                "Copyright 2022 The HuggingFace Inc. team.",
                "Copyright 2023 The HuggingFace Inc. team and the librosa & torchaudio authors.",
                "Copyright 2026 IBM and The HuggingFace Team. All rights reserved.",
            ),
            note = "From transformers/models/whisper/feature_extraction_whisper.py, " +
                "transformers/audio_utils.py and transformers/models/granite_speech5/" +
                "feature_extraction_granite_speech5.py (https://github.com/huggingface/transformers). Modified: " +
                "pipecat reduced the Whisper code to a numpy-only extractor, and this app ported that to Kotlin; " +
                "this app ported the Granite Speech code to numpy, for one clip at a time, and then to Kotlin.",
        ),
        Component(
            key = "torchaudio",
            name = "torchaudio (mel filterbank and deltas)",
            role = "Two steps of the Granite Speech engine's audio features, ported to Kotlin",
            shipsIn = "APK (source, ported)",
            licenseId = "BSD-2-Clause",
            copyright = listOf("Copyright (c) 2017 Facebook Inc. (Soumith Chintala)"),
            textAsset = "torchaudio.txt",
            note = "melscale_fbanks and compute_deltas from src/torchaudio/functional/functional.py " +
                "(https://github.com/pytorch/audio), which adapted its triangular filters from librosa. Modified: " +
                "ported to numpy and then to Kotlin, with the Granite Speech parameters fixed.",
        ),

        // ---- Training text of the Granite formatter (#33) ---------------------
        // The formatter (assets/granite/formatter.int8.onnx) is this app's own
        // model, under its Apache-2.0 licence; these are the texts it learned from.
        Component(
            key = "tatoeba-sentences",
            name = "Tatoeba English sentences",
            role = "Training text of the Granite formatter (case, punctuation, apostrophes)",
            shipsIn = "Not shipped: the formatter model in the APK was trained on it",
            licenseId = "CC-BY-2.0-FR",
            copyright = listOf("The Tatoeba contributors (https://tatoeba.org)"),
            note = "English sentences from Tatoeba's export, downloaded 2026-09-27. The formatter also " +
                "learned from Mozilla Common Voice's community-submitted sentences (CC0 1.0). It labels the " +
                "case and punctuation of words it is given and can't reproduce the training text.",
        ),
        Component(
            key = "common-pile-news-cc-by",
            name = "CC BY news text (Common Pile)",
            role = "Training text of the Granite formatter (case, punctuation, apostrophes)",
            shipsIn = "Not shipped: the formatter model in the APK was trained on it",
            licenseId = "CC-BY-4.0",
            copyright = listOf(
                "Global Voices, Factly, Milwaukee Neighborhood News Service, New Canadian Media, Alt News, " +
                    "360info, Balkan Diskurs, Freedom of the Press Foundation, Mekong Eye, ZimFact, " +
                    "Minority Africa and Solutions Journalism",
            ),
            note = "Articles these publishers release under CC BY 4.0, as collected in the Common Pile news " +
                "dataset (https://huggingface.co/datasets/common-pile/news). Only documents on the " +
                "publishers' own sites were used; none share-alike.",
        ),

        // ---- Noise reduction (#169; downloaded when available, #192) -------------
        // DeepFilterNet3, our stateful export, for a future "Reduce background noise" setting.
        // In the voice-cleanup pack (CleanupModels), on an engines-repo tag not published yet.
        // Review: docs/model-reviews/deepfilternet3.md.
        Component(
            key = "deepfilternet3",
            name = "DeepFilterNet3",
            role = "Noise reduction model: lowers steady background noise in the microphone audio, by at most " +
                "6 dB (one stateful ONNX graph exported for this app)",
            shipsIn = "Downloaded when available (not yet)",
            licenseId = "MIT",
            copyright = listOf("Copyright (c) 2021 Hendrik Schröter"),
            textAsset = "deepfilternet.txt",
            note = "DeepFilterNet (https://github.com/Rikorose/DeepFilterNet) is dual-licensed MIT OR Apache-2.0; " +
                "this app takes MIT. The checkpoint of DeepFilterNet v0.5.6 (models/DeepFilterNet3.zip), weights " +
                "unchanged, exported with its STFT, features, deep filtering and resynthesis as df3_stream.onnx. " +
                "Runs on-device only, on your own audio.",
        ),

        // ---- Voice isolation (#188; downloaded when available) ------------------
        // The x7-longcall student of VoxLock, which keeps the user's voice and quiets other
        // talkers. In the voice-cleanup pack (CleanupModels, #192), on an engines-repo tag not
        // published yet (Max's call). Review: docs/model-reviews/voxlock-distill-x7.md.
        Component(
            key = "voxlock-x7-longcall",
            name = "VoxLock x7-longcall",
            role = "Voice isolation model: keeps the voice that speaks first and quiets other people talking " +
                "(int8 ONNX; English)",
            shipsIn = "Downloaded when available (not yet)",
            licenseId = "Apache-2.0",
            copyright = listOf(
                "VoxLock: Copyright 2026 Arbaz Siddiqui (https://github.com/arbazsiddiqui/voxlock)",
                "x7-longcall-fd64x4-h256: distilled from VoxLock by YamiSukkehirho " +
                    "(https://huggingface.co/YamiSukkehirho/voxlock-distill, revision 5fe7d0f2)",
            ),
            note = "From VoxLock's NOTICE: \"The VoxLock model weights are fine-tuned from the REAL-TSE " +
                "tfmap_context_causal_100 baseline checkpoint, trained by Ke Zhang and released through the " +
                "REAL-TSE WeSep project (https://github.com/REAL-TSE/wesep-real-tse). Ke Zhang has confirmed " +
                "that the inference code he wrote and the parameters he trained are available under " +
                "Apache-2.0. This notice is attribution only and does not imply endorsement by the REAL-TSE " +
                "organizers.\" The files enroll.onnx and chunk_int8.onnx, unmodified. Runs on-device only: " +
                "the voice it locks onto during a dictation is held in memory and never sent anywhere. A voice " +
                "recorded at setup (optional) is kept in the app's private storage until you delete it.",
        ),
        Component(
            key = "wespeaker-ecapa",
            name = "WeSpeaker VoxCeleb ECAPA-TDNN512",
            role = "Speaker encoder inside the voice isolation model's enrol graph",
            shipsIn = "Downloaded when available (not yet), inside the VoxLock x7-longcall files",
            licenseId = "CC-BY-4.0",
            copyright = listOf(
                "Pretrained on VoxCeleb by the WeSpeaker project (https://github.com/wenet-e2e/wespeaker), " +
                    "model voxceleb_ECAPA512. No copyright notice is supplied with the model.",
            ),
            note = "Modified: fine-tuned jointly with the REAL-TSE baseline and again in VoxLock, then " +
                "exported to ONNX inside VoxLock's enrol graph. WeSpeaker's docs/pretrained.md says its " +
                "VoxCeleb models follow CC BY 4.0, its Hugging Face card says Apache-2.0; this app follows " +
                "CC BY 4.0, which satisfies both.",
        ),
        // The owner check for voice enrolment (#189): with a recorded voice, a dictation's voice
        // is compared with it once; a match uses the recorded print, else it learns live. In the
        // voice-cleanup pack too, not published yet. Review: docs/model-reviews/campplus-voxceleb.md.
        Component(
            key = "3dspeaker-campplus-voxceleb",
            name = "3D-Speaker CAM++ (VoxCeleb)",
            role = "Owner check for a recorded voice: tells whether the voice in a dictation is yours (fp32 ONNX)",
            shipsIn = "Downloaded when available (not yet)",
            licenseId = "Apache-2.0",
            copyright = listOf(
                "3D-Speaker CAM++ speech_campplus_sv_en_voxceleb_16k: Alibaba Tongyi Lab's 3D-Speaker team " +
                    "(https://github.com/modelscope/3D-Speaker)",
                "ONNX export: sherpa-onnx (k2-fsa), 3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx",
            ),
            note = "Unmodified. Runs on-device only and is never used to identify anyone: it only compares a " +
                "dictation's voice with the voice you recorded, and the voice ID it keeps from that recording " +
                "stays in the app's private storage until you delete it.",
        ),

        // ---- Downloadable speech models (not in the APK) -------------------------
        // Fetched on demand from the Engines screen (SttEngineCatalog), all from
        // our marmalade-stt-engines GitHub releases (#75). Listed here because
        // the weights reach the device through the app. Each model
        // is credited with every upstream whose weights it contains.
        Component(
            key = "openai-whisper",
            name = "OpenAI Whisper",
            role = "Speech recognition engine Whisper Large v3 Turbo (int8 ONNX export by k2-fsa); and " +
                "Whisper Tiny, the encoder Smart Turn v3.2 was fine-tuned from",
            shipsIn = "APK (inside the bundled Smart Turn weights); download (Engines screen: large-v3-turbo; " +
                "from github.com/maxwhipw/marmalade-stt-engines)",
            licenseId = "MIT",
            copyright = listOf("Copyright (c) 2022 OpenAI"),
            textAsset = "whisper.txt",
        ),

        // The user engines are Parakeet Ultra, Parakeet 110M, Parakeet 0.6B ja
        // (#60), Canary 180M, Canary 1B v2 (#112), Nemotron 3.5, Whisper turbo (#45), Qwen3-ASR (#50;
        // all 30 of its languages since #88), Omnilingual ASR (#184), Cohere Transcribe 2.0 Nano
        // (#202), GigaAM-v4 and Multilingual-v2 (#208), X-ASR-zh-en (#234) and ufakzeka-kulak (#259); Granite is a developer engine (#13), hidden
        // unless Settings → Developer engines is on, and retired (#240): kept on phones that have it, so its entry
        // stays. The same rules for all:
        // pinned, hashed, reviewed. Names are the upstream models' (attribution);
        // a role says "shown as" where the Engines screen's name differs a lot (#67).
        Component(
            key = "parakeet-ultra",
            name = "Moondream Parakeet Ultra",
            role = "Speech recognition engine (the default), 25 European languages: Moondream's post-trained " +
                "Parakeet TDT 0.6B v3 (ONNX conversion for this app: a 4-bit encoder, int8 decoder and joiner)",
            shipsIn = "Download (Engines screen; from github.com/maxwhipw/marmalade-stt-engines)",
            licenseId = "CC-BY-4.0",
            copyright = listOf(
                "Created by Moondream (M87 Labs, Inc.) (https://huggingface.co/moondream/parakeet-ultra), " +
                    "a post-trained version of NVIDIA's parakeet-tdt-0.6b-v3 " +
                    "(https://huggingface.co/nvidia/parakeet-tdt-0.6b-v3). " +
                    "No copyright notice is supplied with either model.",
                "Modified for this app: converted to ONNX and quantized to int8 " +
                    "(https://github.com/maxwhipw/marmalade-stt-engines, release v1); the encoder " +
                    "4-bit quantized by Marmalade STT (release v15).",
            ),
            note = "Licensed under CC BY 4.0. These files are an adaptation: Moondream post-trained " +
                "NVIDIA's model; its weights were then loaded into NVIDIA's v3 model graph and tokenizer, " +
                "exported to ONNX (transducer only; the voice-activity head removed) and quantized, the " +
                "encoder to 4-bit weights in blocks of 32 with calibrated scales and the decoder and joiner " +
                "to int8, without retraining. Earlier installs keep v1's int8 encoder until updated. " +
                "Provided as-is, without warranties (see Section 5 of the license). Runs on-device only.",
        ),
        Component(
            key = "parakeet-tdt_ctc-110m",
            name = "NVIDIA Parakeet TDT_CTC 110M",
            role = "English speech recognition engine, shown as Parakeet 110M (int8 ONNX export by k2-fsa)",
            shipsIn = "Download (Engines screen; from github.com/maxwhipw/marmalade-stt-engines)",
            licenseId = "CC-BY-4.0",
            copyright = listOf(
                "Created by NVIDIA NeMo and Suno.ai (https://huggingface.co/nvidia/parakeet-tdt_ctc-110m). " +
                    "No copyright notice is supplied with the model.",
                "Modified by the k2-fsa / sherpa-onnx project: converted to ONNX and quantized to int8 " +
                    "(sherpa-onnx release asr-models, " +
                    "sherpa-onnx-nemo-parakeet_tdt_transducer_110m-en-36000-int8.tar.bz2).",
                "Modified for this app: re-saved in ONNX Runtime's pre-optimised format (.ort, ONNX Runtime 1.28.0), " +
                    "the same graphs, without retraining (https://github.com/maxwhipw/marmalade-stt-engines, release v9).",
            ),
            note = "Licensed under CC BY 4.0. These files are an adaptation: the NeMo checkpoint exported " +
                "to ONNX (transducer branch only) and int8-quantized, without retraining, then re-saved as " +
                "ONNX Runtime files for faster loading; earlier installs keep the k2-fsa files, re-hosted " +
                "unchanged from a byte-identical copy at huggingface.co/punitd/" +
                "sherpa-onnx-nemo-parakeet_tdt_transducer_110m-en-36000-int8. Provided as-is, without " +
                "warranties (see Section 5 of the license). Runs on-device only.",
        ),
        Component(
            key = "parakeet-tdt_ctc-0.6b-ja",
            name = "NVIDIA Parakeet TDT_CTC 0.6B ja",
            role = "Japanese speech recognition engine, shown as Parakeet Japanese (int8 ONNX export by k2-fsa)",
            shipsIn = "Download (Engines screen; from github.com/maxwhipw/marmalade-stt-engines)",
            licenseId = "CC-BY-4.0",
            copyright = listOf(
                "Created by NVIDIA (https://huggingface.co/nvidia/parakeet-tdt_ctc-0.6b-ja). " +
                    "No copyright notice is supplied with the model.",
                "Modified by the k2-fsa / sherpa-onnx project: CTC branch exported to ONNX and quantized " +
                    "to int8 (huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt_ctc-0.6b-ja-35000-int8).",
            ),
            note = "Licensed under CC BY 4.0. These files are an adaptation: the NeMo checkpoint's CTC " +
                "branch exported to ONNX (the TDT branch is not exported) and int8-quantized, without " +
                "retraining. Provided as-is, without warranties (see Section 5 of the license). Runs " +
                "on-device only. Trained on the ReazonSpeech corpus (Japanese TV broadcast audio, Reazon " +
                "Holdings, CDLA-Sharing-1.0, used under Japanese Copyright Act Art. 30-4).",
        ),
        Component(
            key = "canary-180m-flash",
            name = "NVIDIA canary-180m-flash",
            role = "Speech recognition engine: English, German, Spanish, French " +
                "(8-bit ONNX export by k2-fsa)",
            shipsIn = "Download (Engines screen; from github.com/maxwhipw/marmalade-stt-engines)",
            licenseId = "CC-BY-4.0",
            copyright = listOf(
                "Created by NVIDIA (https://huggingface.co/nvidia/canary-180m-flash). " +
                    "No copyright notice is supplied with the model.",
                "Modified by the k2-fsa / sherpa-onnx project: ONNX conversion and 8-bit weight quantization.",
                "Modified for this app: the decoder's cross-attention projections moved into the encoder " +
                    "and an 8-bit output projection, the same weights " +
                    "(https://github.com/maxwhipw/marmalade-stt-engines, release v13).",
            ),
            note = "Licensed under CC BY 4.0. The files are the ONNX conversion that the k2-fsa / " +
                "sherpa-onnx project publishes; it re-exports the weights and quantizes them to 8 bits, " +
                "without retraining. This app rearranges that conversion so it decodes faster: the " +
                "decoder's cross-attention key and value projections run once per utterance, in the " +
                "encoder, and its output projection works on the 8-bit weights directly; no weight " +
                "changes (installs from before keep k2-fsa's files unchanged). Provided as-is, without " +
                "warranties. Transcription only; runs on-device only.",
        ),
        Component(
            key = "canary-1b-v2",
            name = "NVIDIA Canary 1B v2",
            role = "Speech recognition engine, 25 European languages (4-bit and int8 ONNX conversion for this app)",
            shipsIn = "Download (Engines screen; from github.com/maxwhipw/marmalade-stt-engines)",
            licenseId = "CC-BY-4.0",
            copyright = listOf(
                "Created by NVIDIA (https://huggingface.co/nvidia/canary-1b-v2). " +
                    "No copyright notice is supplied with the model.",
                "Modified for this app: converted to ONNX and quantized to 4 and 8 bits " +
                    "(https://github.com/maxwhipw/marmalade-stt-engines, release v14).",
            ),
            note = "Licensed under CC BY 4.0. These files are an adaptation: NVIDIA's NeMo checkpoint " +
                "(canary-1b-v2.nemo at commit d4557063) converted to ONNX (speech recognition model only, " +
                "without the bundled timestamp model) and quantized, without retraining: the encoder's " +
                "linear layers to 4 bits, with scales calibrated on held-out speech (its other convolution " +
                "layers kept in full precision), and the decoder to 8 bits; the decoder's cross-attention key " +
                "and value projections run once per utterance, in the encoder, and its output projection " +
                "works on the 8-bit weights directly. Provided as-is, without warranties " +
                "(see Section 5 of the license). Transcription only; runs on-device only.",
        ),
        Component(
            key = "nemotron-3.5-asr-streaming",
            name = "NVIDIA Nemotron 3.5 ASR Streaming 0.6B",
            role = "Streaming speech recognition engine for Hindi, Arabic and Vietnamese (int8 ONNX export by k2-fsa)",
            shipsIn = "Download (Engines screen; from github.com/maxwhipw/marmalade-stt-engines)",
            licenseId = "OpenMDW-1.1",
            copyright = listOf(
                "Nemotron 3.5 ASR Streaming 0.6B by NVIDIA " +
                    "(https://huggingface.co/nvidia/nemotron-3.5-asr-streaming-0.6b). " +
                    "NVIDIA publishes no copyright line; this is the attribution.",
                "Modified for this app: re-saved in ONNX Runtime's pre-optimised format (.ort, ONNX Runtime 1.28.0), " +
                    "the same graphs, without retraining (https://github.com/maxwhipw/marmalade-stt-engines, release v10).",
            ),
            note = "The 1120 ms streaming export, which the k2-fsa / sherpa-onnx project exported to " +
                "ONNX and quantized to int8 without retraining, re-saved as ONNX Runtime files for faster " +
                "loading (earlier installs keep k2-fsa's files). Runs on-device only.",
        ),
        Component(
            key = "granite-speech-5.0-470m-turboctc",
            name = "IBM Granite Speech 5.0 470M TurboCTC",
            role = "Developer English speech recognition engine (int8 ONNX export by qwertz92)",
            shipsIn = "Download (Engines screen, developer engines; retired, kept on phones that have it; " +
                "from github.com/maxwhipw/marmalade-stt-engines)",
            licenseId = "Apache-2.0",
            copyright = listOf(
                "Created by IBM, the IBM Granite Speech Team " +
                    "(https://huggingface.co/ibm-granite/granite-speech-5.0-470m-turboctc). " +
                    "No copyright notice is supplied with the model.",
                "Modified by qwertz92: converted to ONNX and quantized to int8 " +
                    "(https://huggingface.co/qwertz92/granite-speech-5.0-470m-turboctc-onnx).",
            ),
            note = "Licensed under Apache-2.0; neither repository has a LICENSE file, so the text is " +
                "bundled here. The ONNX graph is a modified version of IBM's checkpoint: exported with " +
                "one operation rewritten to an equivalent and its weights quantized to int8, without " +
                "retraining. tokenizer.json is IBM's, unchanged. Runs on-device only.",
        ),
        Component(
            key = "qwen3-asr-0.6b",
            name = "Qwen3-ASR 0.6B",
            role = "Speech recognition engine for 30 languages (int8 ONNX export)",
            shipsIn = "Download (Engines screen; from github.com/maxwhipw/marmalade-stt-engines)",
            licenseId = "Apache-2.0",
            copyright = listOf(
                "Copyright 2026 Alibaba Cloud",
                "Copyright 2024 Alibaba Cloud",
                "Modified for this app: re-saved in ONNX Runtime's pre-optimised format (.ort, ONNX Runtime 1.28.0), " +
                    "the same graphs, without retraining (https://github.com/maxwhipw/marmalade-stt-engines, release v11).",
            ),
            note = "Alibaba Cloud's Qwen3-ASR, built on the Qwen3-0.6B language model (whose tokenizer " +
                "it uses). The files are a third-party ONNX export with int8 quantization " +
                "(Wasser1462), re-hosted unchanged by the k2-fsa / sherpa-onnx project, then re-saved " +
                "as ONNX Runtime files for faster loading (earlier installs keep those files); no " +
                "retraining. Runs on-device only.",
        ),
        Component(
            key = "omnilingual-asr-300m",
            name = "Omnilingual ASR 300M CTC v2",
            role = "Speech recognition engine for 1,600+ languages, offered here for some of them (shown as Omnilingual ASR; " +
                "int8 ONNX export by k2-fsa)",
            shipsIn = "Download (Engines screen; from github.com/maxwhipw/marmalade-stt-engines)",
            licenseId = "Apache-2.0",
            copyright = listOf(
                "Copyright 2025 (c) Meta Platforms, Inc. and affiliates (https://github.com/facebookresearch/omnilingual-asr)",
                "Modified by the k2-fsa / sherpa-onnx project (export script Copyright 2025 Xiaomi Corp.): exported to " +
                    "ONNX and quantized to int8 (sherpa-onnx-omnilingual-asr-1600-languages-300M-ctc-v2-int8-2026-02-05).",
            ),
            note = "Meta's 300M CTC model. k2-fsa's ONNX export with its " +
                "matrix multiplications quantized to int8, without retraining; the two files are re-hosted unchanged " +
                "from k2-fsa's archive (release v17). Runs on-device only.",
        ),
        Component(
            key = "cohere-transcribe-2-nano",
            name = "Cohere Transcribe 2.0 Nano",
            role = "Speech recognition engine, 14 languages (shown as Cohere Transcribe 2 Nano; 4/8-bit ONNX conversion for this app)",
            shipsIn = "Download (Engines screen; from github.com/maxwhipw/marmalade-stt-engines)",
            licenseId = "Apache-2.0",
            copyright = listOf(
                "Created by Cohere and Cohere Labs (https://huggingface.co/CohereLabs/cohere-transcribe-2.0-nano). " +
                    "No copyright notice or NOTICE file is supplied with the model.",
                "Modified for this app: converted to ONNX and quantized to 4 and 8 bits " +
                    "(https://github.com/maxwhipw/marmalade-stt-engines, release v24).",
            ),
            note = "Cohere's 450M speech recognition model. Our conversion: exported to ONNX (an encoder, and a " +
                "decoder whose cross-attention keys and values the encoder computes once), the decoder's weights " +
                "quantized to 8 bits and the encoder's to 4 bits, its most sensitive layers to 8, without retraining. " +
                "Runs on-device only.",
        ),
        Component(
            key = "gigaam",
            name = "GigaAM-v4 and GigaAM-Multilingual-v2",
            role = "Speech recognition engines for Russian (GigaAM-v4, shown as GigaAM v4) and for Kazakh, Kyrgyz, " +
                "Uzbek, Belarusian, Tajik, Azerbaijani, Armenian, Georgian and Russian (GigaAM-Multilingual-v2, shown as " +
                "GigaAM Multilingual); int8 ONNX conversions for this app",
            shipsIn = "Download (Engines screen; from github.com/maxwhipw/marmalade-stt-engines)",
            licenseId = "MIT",
            copyright = listOf("Copyright (c) 2026 Giga"),
            textAsset = "gigaam.txt",
            note = "Sber's GigaAM speech recognition models (https://github.com/salute-developers/GigaAM, " +
                "https://huggingface.co/ai-sage/GigaAM-v4, https://huggingface.co/ai-sage/GigaAM-Multilingual-v2). Our " +
                "conversion: the encoder and the RNN-T head that writes punctuated, cased text, exported to ONNX with " +
                "their weights quantized to int8, without retraining (https://github.com/maxwhipw/marmalade-stt-engines, " +
                "releases v22 and v23). Runs on-device only.",
        ),
        Component(
            key = "x-asr-zh-en",
            name = "X-ASR-zh-en",
            role = "Streaming speech recognition engine for Chinese (shown as X-ASR); an int8 ONNX conversion for " +
                "this app of the authors' 960 ms streaming export",
            shipsIn = "Download (Engines screen; from github.com/maxwhipw/marmalade-stt-engines)",
            licenseId = "Apache-2.0",
            copyright = listOf(
                "Created by GilgameshWind (Gilgamesh-J), the X-ASR project (https://huggingface.co/GilgameshWind/X-ASR-zh-en, " +
                    "commit 689ff18c; https://github.com/Gilgamesh-J/X-ASR). No copyright notice is supplied with the " +
                    "model; this is the attribution.",
            ),
            note = "Licensed under Apache-2.0 (the model card's terms and the GitHub project's LICENSE; the Hugging Face " +
                "repository has no LICENSE file, so the text is bundled here). Trained with k2-fsa's icefall on about a " +
                "million hours of open-source and collected speech, the collected part not disclosed. Our conversion: " +
                "the encoder, decoder and joiner of the 960 ms streaming export with their matrix weights quantized to " +
                "int8, without retraining (https://github.com/maxwhipw/marmalade-stt-engines, release v25). Runs " +
                "on-device only.",
        ),
        Component(
            key = "ufakzeka-kulak",
            name = "ufakzeka-kulak",
            role = "Speech recognition engine for Turkish (shown as kulak); ufak AI's own int8 export for sherpa-onnx",
            shipsIn = "Download (Engines screen; from github.com/maxwhipw/marmalade-stt-engines)",
            licenseId = "Apache-2.0",
            copyright = listOf(
                "Created by ufak AI (https://huggingface.co/ufakai/ufakzeka-kulak, commit 886194bb). No copyright " +
                    "notice is supplied with the model; this is the attribution.",
            ),
            note = "Licensed under Apache-2.0 (its LICENSE). Trained from scratch on, as its ATTRIBUTION.md credits: " +
                "Mozilla Common Voice Scripted Speech 27.0 and Spontaneous Speech 5.0 Turkish, by the Common Voice " +
                "contributors (CC0 1.0); antalia-voice-corpus by Antalia (Patientdesk.ai) (CC BY 4.0); the Turkish " +
                "Speech Corpus (TSC) by ISSAI, Nazarbayev University, train split (CC BY 4.0); YouTube recordings " +
                "published under Creative Commons licences, through YODAS, the OWSM v4 data and YODAS v3 by ESPnet " +
                "and their original uploaders (CC BY 3.0), cut along the spans of Alania Turkish Speech Style " +
                "Captions, © 2026 PatientDesk AI (CC BY 4.0); with MUSAN noise (CC BY 4.0) and the OpenSLR " +
                "simulated room responses (Apache-2.0) for augmentation. Listing a source does not mean its authors " +
                "endorse the model. The files are ufak AI's, unchanged (https://github.com/maxwhipw/marmalade-stt-engines, " +
                "release v26; ATTRIBUTION.md in full at the commit above). Runs on-device only.",
        ),

        Component(
            key = "androidx",
            name = "AndroidX / Compose / Kotlin / Hilt / DataStore", role = "App framework",
            shipsIn = "APK",
            licenseId = "Apache-2.0",
            copyright = listOf(
                "Copyright (c) The Android Open Source Project, JetBrains, and Google",
            ),
            note = "Includes Jetpack Navigation, Lifecycle, kotlinx.coroutines, " +
                "kotlinx.serialization (JSON), " +
                "Dagger, the Material icons drawn in-app, and their transitive " +
                "dependencies (Okio, Guava's listenablefuture, javax.inject / " +
                "jakarta.inject, JetBrains annotations, JSpecify — all " +
                "Apache-2.0; plus the jsr305 annotations (BSD)). Two of them " +
                "ship small native libraries: libandroidx.graphics.path.so and " +
                "libdatastore_shared_counter.so.",
        ),
        Component(
            key = "marmalade-ui-android",
            name = "Marmalade UI (marmalade-ui-android)",
            role = "The design library this app shares with Marmalade TTS: colours, surfaces, fonts, motion and cards",
            shipsIn = "APK (built from source, a git submodule)",
            licenseId = "MIT",
            copyright = listOf(
                "Copyright (c) 2026 marmalade-tts contributors",
                "Copyright (c) 2026 marmalade-ui-android contributors",
            ),
            textAsset = "marmalade-ui-android.txt",
            note = "Brings the Manrope and Momo Trust Display fonts below.",
        ),
        // Notices below verified against each bundled TTF's name table
        // (nameID 0), per the copyright-licensing skill.
        Component(
            key = "manrope",
            name = "Manrope", role = "Brand font (body / headings)",
            shipsIn = "APK",
            licenseId = "OFL-1.1",
            copyright = listOf(
                "Copyright 2019 The Manrope Project Authors " +
                    "(https://github.com/sharanda/manrope)",
            ),
        ),
        Component(
            key = "momo-trust-display",
            name = "Momo Trust Display", role = "Brand font (wordmark)",
            shipsIn = "APK",
            licenseId = "OFL-1.1",
            copyright = listOf(
                "Copyright 2024 The Momo Trust Project Authors " +
                    "(https://github.com/typeassociates/MomoTrustDisplay)",
            ),
        ),
        Component(
            key = "fredoka",
            name = "Fredoka", role = "Brand font (wordmark fallback)",
            shipsIn = "APK",
            licenseId = "OFL-1.1",
            copyright = listOf(
                "Copyright 2016 The Fredoka Project Authors " +
                    "(https://github.com/hafontia/Fredoka-One)",
            ),
        ),
    ) + listOfNotNull(cohere2License.takeIf { SttEngineCatalog.OFFER_COHERE_2 })

    /**
     * Cohere Transcribe 2.0 (the 2B), listed once Max offers it ([SttEngineCatalog.OFFER_COHERE_2], #202).
     * Declared below [components] but read while it is built, so a getter, not a stored value.
     */
    private val cohere2License: Component
        get() = Component(
            key = "cohere-transcribe-2",
            name = "Cohere Transcribe 2.0",
            role = "Speech recognition engine, 14 languages, for phones with 8 GB of RAM or more (shown as Cohere " +
                "Transcribe 2; 8-bit ONNX conversion for this app)",
            shipsIn = "Download (Engines screen; from github.com/maxwhipw/marmalade-stt-engines)",
            licenseId = "Apache-2.0",
            copyright = listOf(
                "Created by Cohere and Cohere Labs (https://huggingface.co/CohereLabs/cohere-transcribe-2.0). " +
                    "No copyright notice or NOTICE file is supplied with the model.",
                "Modified for this app: converted to ONNX and quantized to 8 bits " +
                    "(https://github.com/maxwhipw/marmalade-stt-engines, release v20).",
            ),
            note = "Cohere's 2B speech recognition model. Our conversion: exported to ONNX (an encoder, its weights " +
                "in two files, and a decoder whose cross-attention keys and values the encoder computes once) with its " +
                "weights quantized to 8 bits, without retraining. Runs on-device only.",
        )

    /** Look up a [License] by id, or null if unknown. */
    fun licenseFor(id: String): License? = licenses.firstOrNull { it.id == id }

    /** Look up a [Component] by its [Component.key], or null if unknown. */
    fun componentFor(key: String): Component? = components.firstOrNull { it.key == key }

    /**
     * Components grouped by license, preserving [licenses] declaration order
     * for the groups and [components] order within each group. Only licenses
     * that actually have components are returned.
     */
    fun groupedByLicense(): List<Pair<License, List<Component>>> =
        licenses.mapNotNull { license ->
            val members = components.filter { it.licenseId == license.id }
            if (members.isEmpty()) null else license to members
        }
}
