package app.marmalade.stt.install

import app.marmalade.stt.BuildConfig
import app.marmalade.stt.R

/**
 * Engines only debug builds know (#110): candidates measured on a phone
 * before Max decides whether they ship. [SttEngineCatalog.byId] finds them,
 * so the installer keeps and loads their files and the speed bench
 * (`--es cmd install` / `run --es engines <id>`) can run them. They aren't
 * in [SttEngineCatalog.engines], so no list shows them (Engines screen,
 * recommender, language routing), unless the build was made with
 * `-PlistDebugEngines` ([listed]): a test build for trying them in the
 * Engines tab. Unlisted, one selected through the bench (`--es cmd use`)
 * runs for the keyboard and Dictate, but language routing for apps that
 * pass a language (`LanguageRoute`) only sees listed engines and picks
 * another. Their files are pushed over adb (`tools/speed-bench/`); the
 * URLs name a tag that doesn't exist, so nothing downloads them. Release
 * builds compile the empty lists in `src/release`.
 */
internal object DebugEngines {

    private const val UNPUBLISHED = "https://github.com/maxwhipw/marmalade-stt-engines/releases/download/unpublished"

    const val FLUID_SPEECH_MINI = "fluid-speech-mini"
    const val FLUID_SPEECH_MINI_4BIT = "fluid-speech-mini-4bit"
    const val BARK_3_0_CLEAN = "bark-3-0-clean"
    const val COHERE_2_Q4 = "cohere-transcribe-2-q4"
    const val PARAFORMER_ZH = "paraformer-zh-streaming-600ms"
    const val AUDEN_ZH_EN = "auden-asr-zh-en-int8"
    const val MIHU_TR = "mihu-tr-v2-streaming-320ms"

    private fun file(role: FileRole, id: String, name: String, sha256: String, size: Long, base: String = UNPUBLISHED) =
        ModelFile(role, name, "$base/$id-$name", sha256, size)

    /** An engines-repo tag picked for a candidate's files (#199): not published, so nothing downloads them yet. */
    private fun futureTag(tag: String) = "https://github.com/maxwhipw/marmalade-stt-engines/releases/download/$tag"

    // FluidVoice's Fluid Speech Mini, the int8-compute build of tools/fluid/wrap.py (#107): English
    // only, Ultra's decoder and joiner, a 2/4-bit encoder. 1.2-1.5x Ultra's decode time on a Pixel 6a.
    private val fluid = SttEngineDescriptor(
        id = FLUID_SPEECH_MINI,
        displayName = "Fluid Speech Mini int8c",
        description = R.string.engine_desc_fluid_debug,
        family = EngineFamily.NEMO_TRANSDUCER,
        languages = listOf("en"),
        licenseId = "CC-BY-4.0",
        licenseKey = FLUID_SPEECH_MINI,
        files = listOf(
            file(FileRole.ENCODER, FLUID_SPEECH_MINI, "encoder.onnx", "bff69e641140dcb8c2de70b17d8095688e43707e3cfd6e03b5f9e27c445be3f9", 273_528_870L),
            file(FileRole.DECODER, FLUID_SPEECH_MINI, "decoder.onnx", "d3960d66c41a25a11da8e513a806643eb1b315950c6384ad3084e0f3677d0b7e", 24_461_964L),
            file(FileRole.JOINER, FLUID_SPEECH_MINI, "joiner.onnx", "e2c4697c9447de00d3101512eb0e07a47eed08b28c4d93ac036b9cc117f4dc73", 11_840_650L),
            // Parakeet v3's vocabulary, byte-identical to Ultra's tokens.txt.
            file(FileRole.TOKENS, FLUID_SPEECH_MINI, "tokens.txt", "d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d", 93_939L),
        ),
    )

    // The same weights with every 2-bit layer stored as 4-bit (exactly: q4 = q2 + 6, same scales), so
    // all 264 layers take ONNX Runtime's 4-bit CompInt8 kernels (KleidiAI on arm64) instead of the
    // newer 2-bit NEON ones: Ultra's decode time on a Pixel 6a. tools/fluid/repack4.py. The build to ship.
    private val fluid4bit = fluid.copy(
        id = FLUID_SPEECH_MINI_4BIT,
        displayName = "Fluid Speech Mini",
        files = listOf(
            file(FileRole.ENCODER, FLUID_SPEECH_MINI_4BIT, "encoder.onnx", "63ebd14ce2dc6775afe74b03b329dff3e5eec5dbca0aa64d70c48c2d1847f51e", 327_792_734L),
        ) + fluid.files.filter { it.role != FileRole.ENCODER }.map { it.copy(url = it.url.replace("/$FLUID_SPEECH_MINI-", "/$FLUID_SPEECH_MINI_4BIT-")) },
    )

    // Conway Research's Underdog Bark 3.0 Clean: Bark 3.0 Plus post-trained to drop fillers, discourse
    // markers, false starts and repeats. tools/bark/convert.py --model clean (Ultra's int8 recipe, a
    // per-channel joiner).
    private val barkClean = SttEngineDescriptor(
        id = BARK_3_0_CLEAN,
        displayName = "Bark 3.0 Clean",
        description = R.string.engine_desc_bark_clean_debug,
        family = EngineFamily.NEMO_TRANSDUCER,
        languages = listOf("en"),
        licenseId = "CC-BY-4.0",
        licenseKey = BARK_3_0_CLEAN,
        files = listOf(
            file(FileRole.ENCODER, BARK_3_0_CLEAN, "encoder.int8.onnx", "607c3b3d14a29b83a2ead1615ea12bacc1953d6c539d978309171811015d7d51", 652_282_666L),
            file(FileRole.DECODER, BARK_3_0_CLEAN, "decoder.int8.onnx", "41a905b266adb3ef3254540ef02408857dd71938f3ebd26003a5a4aa07c304f9", 11_845_274L),
            file(FileRole.JOINER, BARK_3_0_CLEAN, "joiner.int8.onnx", "afef2f719ba4ca27d555010c50a3e7a827ed8f35303d5ca71e242f87e1b07db3", 6_402_684L),
            file(FileRole.TOKENS, BARK_3_0_CLEAN, "tokens.txt", "d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d", 93_939L),
        ),
    )

    // The 2B (SttEngineCatalog.cohere2) with 4-bit encoder and decoder (blocks of 32, the LM head 8-bit): 1.4
    // instead of 2.5 GB, for phones where the int8 files don't fit in memory. Its files and tag:
    // tools/cohere2/PACKAGING.md.
    private val cohere2q4 get() = SttEngineCatalog.cohere2.copy(
        id = COHERE_2_Q4,
        displayName = "Cohere Transcribe 2 4-bit",
        description = R.string.engine_desc_cohere_2_q4_debug,
        licenseKey = COHERE_2_Q4,
        minTotalMemBytes = null,
        files = futureTag("v21").let { base ->
            listOf(
                file(FileRole.ENCODER, COHERE_2_Q4, "encoder.onnx", "8e76010358fad0b14c2b00d94ad1bb159ac07969b3afcc568deac61caa10c008", 1_252_962_991L, base),
                file(FileRole.DECODER, COHERE_2_Q4, "decoder.onnx", "889a3294ce2500a82aeba27303f34576dc8ec3fd39669cc1cbec2cc69fa50508", 159_685_714L, base),
                file(FileRole.TOKENS, COHERE_2_Q4, "tokens.txt", "21ab6cd6f8e45f78021764f2e904e66434ff3a82508463a7f0a218eada320899", 207_432L, base),
            )
        },
    )

    // Chinese candidates (#206, docs/benchmarks/2026-12-chinese-candidates.md), timed on the 6a against Cohere
    // Nano and Qwen3-ASR 0.6B. X-ASR-zh-en, the one that shipped (#234), is SttEngineCatalog.XASR_ZH_EN now.
    // FunASR's streaming Paraformer-large (Apache-2.0), k2-fsa's int8 export
    // (csukuangfj/sherpa-onnx-streaming-paraformer-bilingual-zh-en): 600 ms is FunASR's online chunk.
    private val paraformer = SttEngineDescriptor(
        id = PARAFORMER_ZH,
        displayName = "Paraformer zh streaming",
        description = R.string.engine_desc_paraformer_debug,
        family = EngineFamily.STREAMING_PARAFORMER,
        languages = listOf("zh", "en"),
        licenseId = "Apache-2.0",
        licenseKey = PARAFORMER_ZH,
        chunkMs = 600,
        files = listOf(
            file(FileRole.ENCODER, PARAFORMER_ZH, "encoder.int8.onnx", "81a70226a8934e6ed92aa1d4fc486b428b5398e2f2619ed4897b7294cab90e9a", 165_462_184L),
            file(FileRole.DECODER, PARAFORMER_ZH, "decoder.int8.onnx", "f3cca9f77bb9d93c8fcbfb63ae617b6b1ee96818df3aa3b151c40658fe38594f", 71_664_561L),
            file(FileRole.TOKENS, PARAFORMER_ZH, "tokens.txt", "59aba8873a2ed1e122c25fee421e25f283b63290efbde85c1f01a853d83cb6e6", 75_756L),
        ),
    )

    // AudenAI's auden-asr-zh-en (Apache-2.0): an offline Zipformer transducer, our export
    // (tools/asr-bench/auden_206/) with an int8 encoder and fp32 decoder and joiner (their int8 copies broke).
    private val auden = SttEngineDescriptor(
        id = AUDEN_ZH_EN,
        displayName = "Auden zh-en",
        description = R.string.engine_desc_auden_debug,
        family = EngineFamily.TRANSDUCER,
        languages = listOf("zh", "en"),
        licenseId = "Apache-2.0",
        licenseKey = AUDEN_ZH_EN,
        files = listOf(
            file(FileRole.ENCODER, AUDEN_ZH_EN, "encoder.onnx", "e8465b9c2d292a230040c80759beb307032c6d4a1cf85b2074b3bade7f572682", 157_804_444L),
            file(FileRole.DECODER, AUDEN_ZH_EN, "decoder.onnx", "fe5cb775adacb2164658af8152770443cd8e338673fc28119d61e44c8015f606", 21_291_037L),
            file(FileRole.JOINER, AUDEN_ZH_EN, "joiner.onnx", "062a872651d1a730bc72604cd3c8ffee946c4c61d6f0c7c904a720858026e456", 20_261_916L),
            file(FileRole.TOKENS, AUDEN_ZH_EN, "tokens.txt", "d49a754471f998441fc483aa8ecc3ad34ab12c3ea41b5cc6f418232b0d9bba99", 106_689L),
        ),
    )

    // The small Turkish candidate left (#245, docs/benchmarks/2026-12-turkish-small.md; kulak shipped, #259),
    // timed on the 6a against Whisper turbo and Zipformer Turkish. mihu's turkish-stt-66m-v2 at HF commit
    // e93f4b62: a streaming Zipformer2 under the custom mihu Community License 1.0, whose use is Max's call, so these files are only
    // ever pushed to a test phone, never published. Its card decodes with a 4-path beam; the app is greedy.
    private val mihuTr = SttEngineDescriptor(
        id = MIHU_TR,
        displayName = "mihu Turkish v2",
        description = R.string.engine_desc_mihu_tr_debug,
        family = EngineFamily.STREAMING_TRANSDUCER,
        languages = listOf("tr"),
        licenseId = "LicenseRef-mihu-Community-1.0",
        licenseKey = MIHU_TR,
        chunkMs = 320,
        files = listOf(
            file(FileRole.ENCODER, MIHU_TR, "encoder.int8.onnx", "bb045300f990cd17216f21213069e40e494d9f997b39276efdc74df5a0c25ea5", 70_489_381L),
            file(FileRole.DECODER, MIHU_TR, "decoder.int8.onnx", "9aabfabc289ce9ae738c1a0d77b7105d26678e75651bf9b696f52d6eb2e33a51", 540_688L),
            file(FileRole.JOINER, MIHU_TR, "joiner.int8.onnx", "ce373faa5d418a66f853406282a247c352e03f00c4d24a8a60bc73e310066757", 259_417L),
            file(FileRole.TOKENS, MIHU_TR, "tokens.txt", "fc8914b269d37890a06052c7e63cb096e80edf66e63eb73d3409b05e13267f75", 4_236L),
        ),
    )

    /**
     * Lazy: it reads [SttEngineCatalog], whose engine list reads [listed] while it is built. Cohere
     * Transcribe 2's 2B is a candidate here until Max offers it ([SttEngineCatalog.OFFER_COHERE_2], #202).
     */
    val engines: List<SttEngineDescriptor> by lazy {
        listOf(fluid, fluid4bit, barkClean, cohere2q4, paraformer, auden, mihuTr) + listOfNotNull(SttEngineCatalog.cohere2.takeUnless { SttEngineCatalog.OFFER_COHERE_2 })
    }

    /** The candidates a `-PlistDebugEngines` build shows in the Engines tab: the ones a person would try. */
    val listed: List<SttEngineDescriptor> = if (BuildConfig.LIST_DEBUG_ENGINES) listOf(fluid4bit, barkClean) else emptyList()
}
