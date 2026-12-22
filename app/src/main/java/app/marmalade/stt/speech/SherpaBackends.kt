package app.marmalade.stt.speech

import android.content.res.AssetManager
import app.marmalade.stt.install.EngineFamily
import app.marmalade.stt.install.FileRole
import app.marmalade.stt.install.ModelFile
import app.marmalade.stt.install.SttEngineDescriptor
import app.marmalade.stt.textproc.Phantoms
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineCanaryModelConfig
import com.k2fsa.sherpa.onnx.OfflineCohereTranscribeModelConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineNemoEncDecCtcModelConfig
import com.k2fsa.sherpa.onnx.OfflineOmnilingualAsrCtcModelConfig
import com.k2fsa.sherpa.onnx.OfflineQwen3AsrModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineStream
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineParaformerModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.io.File
import java.io.FileNotFoundException
import kotlin.math.ceil

/** The bundled Silero VAD model, relative to `assets/` (ARCHITECTURE.md D5). */
internal const val SILERO_VAD_ASSET = "vad/silero_vad.onnx"

/**
 * Longest single utterance; Whisper's window is 30 s (see [SherpaSileroVad]). Applies to every engine:
 * offline sessions decode at most this plus the pre-roll ([UtteranceCap.MAX_DECODE_SAMPLES]).
 * Offline engines' peak memory grows with it: [app.marmalade.stt.install.SpeedBudget.REFERENCE]'s
 * memory is for this length, so re-measure it when this changes.
 */
internal const val MAX_UTTERANCE_SECONDS = 28f

/**
 * The absolute path of each of [descriptor]'s files inside [modelDir].
 *
 * @throws FileNotFoundException naming every missing file, so a half-finished
 *   or deleted install reports what is gone instead of a native load error.
 */
internal fun modelFilePaths(descriptor: SttEngineDescriptor, modelDir: File): Map<FileRole, File> {
    // Checked file by file: a role can name several files (the 2B's two external-data parts), and the map keeps one.
    val missing = descriptor.files.map { File(modelDir, it.name) }.filterNot { it.isFile }
    if (missing.isNotEmpty()) {
        throw FileNotFoundException(
            "Model files missing for ${descriptor.id}: ${missing.joinToString { it.name }} (in $modelDir)",
        )
    }
    return descriptor.files.associate { it.role to File(modelDir, it.name) }
}

/**
 * The [FileRole.LANGUAGE_ENCODER] file [descriptor] runs in [language] in
 * place of its encoder, `encoder.<language>.int8.onnx`; null for auto-detect
 * ("") and for a language without one (#208, GigaAM Multilingual).
 */
internal fun languageEncoder(descriptor: SttEngineDescriptor, language: String): ModelFile? =
    descriptor.files.firstOrNull { it.role == FileRole.LANGUAGE_ENCODER && it.name == "encoder.$language.int8.onnx" }

/**
 * Silence appended to every decode of an offline NeMo model (Parakeet), 0.3 s (#25).
 * Parakeet-ja's CTC head (#60) gets it too: #52 measured it that way.
 *
 * A Final is the pre-roll plus Silero's segment, which ends where the speech
 * ends: the model gets no silence after the last word. Parakeet v3's int8 export
 * then drifts into English partway through some German utterances ("Denken Sie
 * daran, dass…" came out as "Think that Festival…"): FLEURS-de WER 16.2 through
 * the app's pipeline against 7.0 for the whole clip. The fp32 export doesn't
 * drift (5.9). 0.2 s of zeros already brought it to 7.9; 0.3 s gives 7.4.
 * Whisper gets the same in its own config (`tailPaddings`).
 */
internal const val NEMO_TAIL_PADDING_SAMPLES = 4_800

/**
 * Zeros fed to a streaming NeMo transducer before each utterance's
 * `inputFinished`: its chunk plus 0.2 s. sherpa-onnx v1.13.8 decodes such a
 * stream only in whole windows (121 feature frames for the 1120 ms export)
 * and `inputFinished` pads nothing, so up to a window of speech at the end of
 * an utterance was never decoded. On the host (2026-09-28,
 * `docs/benchmarks/2026-09-nemotron-chunk.md`) 1.3 s of zeros cut Nemotron
 * 3.5 1120 ms's dropped endings on AMI from 41 to 16 clips (WER 14.5 → 12.9)
 * and LibriSpeech clean WER from 3.2 to 2.8; 0.7 s helped 560 ms a little
 * (AMI 13.8 → 13.4).
 */
internal fun streamingTailPaddingSamples(chunkMs: Int?): Int =
    chunkMs?.let { (it + 200) * MIC_SAMPLE_RATE / 1000 } ?: 0

/**
 * How much of the quiet after the last word a decode of an engine that
 * [SttEngineDescriptor.trimsTrailingQuiet] keeps: 0.2 s (#208).
 *
 * GigaAM writes nothing at all for some short utterances once a pause
 * follows the last word in the audio it decodes: Sber's own PyTorch model
 * does the same, whichever head and language setting (`docs/benchmarks/2026-12-gigaam.md`,
 * "Empty texts"). Silero's segments end where the speech ends, but a Final
 * the user stops before Silero closes it (stop() within
 * [SessionOptions.DEFAULT_MIN_SILENCE_SECONDS] of the last word), and every
 * partial taken in a pause, carry that pause.
 */
internal const val TRAILING_QUIET_KEEP_SAMPLES = 3_200

/**
 * What an offline decode of [samples] feeds the model: [samples] without its
 * trailing quiet beyond [trailingQuietKeep] samples when that is set
 * ([TRAILING_QUIET_KEEP_SAMPLES], #208), then [tailPadding] zeros.
 */
internal fun offlineDecodeInput(samples: FloatArray, tailPadding: Int, trailingQuietKeep: Int?): FloatArray =
    withTailPadding(trailingQuietKeep?.let { NearSilence.trimTrailingQuiet(samples, it) } ?: samples, tailPadding)

/** [samples] followed by [padding] zeros; [samples] itself when [padding] is 0. */
internal fun withTailPadding(samples: FloatArray, padding: Int): FloatArray =
    if (padding == 0) samples else samples.copyOf(samples.size + padding)

/**
 * Whisper's own code where it differs from the app's ([app.marmalade.stt.install.EngineLanguages.normalize]).
 * sherpa-onnx fails the decode on a code Whisper doesn't know. Cantonese goes as Chinese (#247): turbo hears it
 * as "zh", and held to its own "yue" it makes more mistakes; with English beside it, it translates into English.
 */
internal val WHISPER_LANGUAGE_CODES = mapOf("nb" to "no", "fil" to "tl", "jv" to "jw", "yue" to "zh")

/**
 * Qwen3-ASR takes its language hint as an English name in the prompt
 * ("language English"), not a code: the names of `SUPPORTED_LANGUAGES` in
 * QwenLM/Qwen3-ASR's `qwen_asr/inference/utils.py`, one per
 * [app.marmalade.stt.install.EngineLanguages.QWEN3] code (#88).
 */
internal val QWEN3_LANGUAGE_NAMES = mapOf(
    "zh" to "Chinese", "en" to "English", "yue" to "Cantonese", "ar" to "Arabic", "de" to "German",
    "fr" to "French", "es" to "Spanish", "pt" to "Portuguese", "id" to "Indonesian", "it" to "Italian",
    "ko" to "Korean", "ru" to "Russian", "th" to "Thai", "vi" to "Vietnamese", "ja" to "Japanese",
    "tr" to "Turkish", "hi" to "Hindi", "ms" to "Malay", "nl" to "Dutch", "sv" to "Swedish",
    "da" to "Danish", "fi" to "Finnish", "pl" to "Polish", "cs" to "Czech", "fil" to "Filipino",
    "fa" to "Persian", "el" to "Greek", "ro" to "Romanian", "hu" to "Hungarian", "mk" to "Macedonian",
)

/**
 * Qwen3-ASR's output cap for one decode of [seconds] of audio (#50,
 * `docs/benchmarks/2026-10-qwen3-speed.md` §4): 16 tokens a second plus
 * 30, never below sherpa's own 128. Hindi, the densest language measured,
 * needed up to 15.3 a second (Chinese 4.5, Korean 7.3); sherpa's fixed 128
 * cut 10 of 40 FLEURS Hindi clips and left fast Korean at 28 s 122 tokens.
 * Qwen3 transcribes 30 languages, so the cap covers the densest; runaways
 * are #49's.
 */
internal fun qwen3MaxNewTokens(seconds: Double): Int = maxOf(QWEN3_SHERPA_MAX_NEW_TOKENS, ceil(16 * seconds).toInt() + 30)

/** sherpa-onnx v1.13.8's default `max_new_tokens` for Qwen3-ASR. */
internal const val QWEN3_SHERPA_MAX_NEW_TOKENS = 128

/**
 * Qwen3-ASR's KV cache length in tokens: prompt + audio + output. At the
 * longest decode (28 s plus the 0.6 s pre-roll) prompt and audio take 390
 * positions and [qwen3MaxNewTokens] allows 488: 878. sherpa's 512 left
 * 122. Each position costs 229 KB (28 layers × K and V × 8 heads × 128 ×
 * 4 B), so 896 is +88 MB (`SpeedBudget.REFERENCE` counts it). (#50)
 */
internal const val QWEN3_MAX_TOTAL_LEN = 896

/**
 * The sherpa-onnx model config for an offline [descriptor] whose files are
 * at [path], in [language] (a code from its language options, "" for
 * auto-detect). Threads and provider are the caller's.
 */
internal fun offlineModelConfig(descriptor: SttEngineDescriptor, path: (FileRole) -> String, language: String): OfflineModelConfig =
    when (descriptor.family) {
        EngineFamily.WHISPER -> OfflineModelConfig(
            whisper = OfflineWhisperModelConfig(
                encoder = path(FileRole.ENCODER),
                decoder = path(FileRole.DECODER),
                // English-only models take "en"; "" makes a multilingual one detect.
                language = if (descriptor.languageOptions == null) "en" else WHISPER_LANGUAGE_CODES[language] ?: language,
                task = "transcribe",
                tailPaddings = 1000,
            ),
            tokens = path(FileRole.TOKENS),
            modelType = "whisper",
        )
        EngineFamily.NEMO_TRANSDUCER -> OfflineModelConfig(
            transducer = OfflineTransducerModelConfig(
                encoder = path(FileRole.ENCODER),
                decoder = path(FileRole.DECODER),
                joiner = path(FileRole.JOINER),
            ),
            tokens = path(FileRole.TOKENS),
            modelType = "nemo_transducer",
        )
        EngineFamily.TRANSDUCER -> OfflineModelConfig(
            transducer = OfflineTransducerModelConfig(
                encoder = path(FileRole.ENCODER),
                decoder = path(FileRole.DECODER),
                joiner = path(FileRole.JOINER),
            ),
            tokens = path(FileRole.TOKENS),
            modelType = "transducer",
        )
        EngineFamily.NEMO_CTC -> OfflineModelConfig(
            nemo = OfflineNemoEncDecCtcModelConfig(model = path(FileRole.ENCODER)),
            tokens = path(FileRole.TOKENS),
        )
        EngineFamily.OMNILINGUAL_CTC -> OfflineModelConfig(
            // No language option: the CTC head writes whatever it hears (#180).
            omnilingual = OfflineOmnilingualAsrCtcModelConfig(model = path(FileRole.ENCODER)),
            tokens = path(FileRole.TOKENS),
        )
        EngineFamily.CANARY -> OfflineModelConfig(
            canary = OfflineCanaryModelConfig(
                encoder = path(FileRole.ENCODER),
                decoder = path(FileRole.DECODER),
                // Transcribe, don't translate: target = source. Among a set (#316) each stream's `languages`
                // option replaces both.
                srcLang = language.ifEmpty { "en" },
                tgtLang = language.ifEmpty { "en" },
                usePnc = true,
            ),
            tokens = path(FileRole.TOKENS),
        )
        EngineFamily.COHERE_TRANSCRIBE -> OfflineModelConfig(
            // sherpa patch 0013 (#199): v2's prompt, "" is auto-detect; clean or verbatim per stream
            // ([offlineStreamOptions], #209). The 2B's external weights sit next to the encoder; ONNX Runtime
            // finds them by name.
            cohereTranscribe = OfflineCohereTranscribeModelConfig(
                encoder = path(FileRole.ENCODER),
                decoder = path(FileRole.DECODER),
                language = language,
            ),
            tokens = path(FileRole.TOKENS),
        )
        EngineFamily.QWEN3_ASR -> OfflineModelConfig(
            qwen3Asr = OfflineQwen3AsrModelConfig(
                convFrontend = path(FileRole.CONV_FRONTEND),
                encoder = path(FileRole.ENCODER),
                decoder = path(FileRole.DECODER),
                // vocab.json, merges.txt and tokenizer_config.json are installed flat.
                tokenizer = File(path(FileRole.TOKENIZER_VOCAB)).parent.orEmpty(),
                maxTotalLen = QWEN3_MAX_TOTAL_LEN,
            ),
        )
        EngineFamily.STREAMING_TRANSDUCER, EngineFamily.STREAMING_PARAFORMER ->
            error("${descriptor.id} is a streaming model; use SherpaStreamingRecognizer")
        EngineFamily.GRANITE_CTC -> error("${descriptor.id} runs on GraniteOfflineTranscriber")
    }

/**
 * Whisper's token budget for one decode of [seconds] of audio (#54, sherpa
 * patch 0005): ceil(k × seconds) + c tokens instead of Whisper's own
 * [WHISPER_SAMPLE_LEN]. Below 224, a decode that falls into a loop stops
 * sooner: a 224-step runaway takes 8–10 s on the host and roughly 20–40 s on
 * the Pixel 8a, which the user waits through after Stop (a cancel stops it
 * at once). Above it, Hindi, whose byte-level BPE needs up to 17 tokens a
 * second, no longer loses the end of anything over about 13 s; at most
 * [WHISPER_MAX_TOKENS], all a decode can hold. Only for the languages that
 * need one (`docs/benchmarks/2026-10-whisper-token-budget.md`; #108 measured
 * every language turbo knows, `2026-10-whisper-token-rates.md`); null for
 * the others, which keep Whisper's 224.
 *
 * With a hint ([language]) the budget is the hint's. On auto-detect ("") it
 * is [budgetLanguage]'s, the language the user speaks
 * (`SpeechPrefs.budgetLanguageFor`, #127), and only where it passes 224:
 * detection may hear another language than that one, so on Auto a budget
 * only ever raises Whisper's limit.
 */
internal fun whisperMaxNewTokens(language: String, seconds: Double, budgetLanguage: String = ""): Int? =
    if (language.isNotEmpty()) {
        whisperBudget(language, seconds)
    } else {
        whisperBudget(budgetLanguage, seconds)?.takeIf { it > WHISPER_SAMPLE_LEN }
    }

/**
 * Whether [language]'s budget passes Whisper's 224 on some decode up to
 * [UtteranceCap.MAX_DECODE_SAMPLES], so it matters on auto-detect (#127):
 * Hindi, Japanese and #108's seven, not English (182 tokens at 28.6 s).
 */
internal fun whisperBudgetRaises(language: String): Boolean =
    whisperMaxNewTokens("", UtteranceCap.MAX_DECODE_SAMPLES.toDouble() / MIC_SAMPLE_RATE, language) != null

private fun whisperBudget(language: String, seconds: Double): Int? =
    WHISPER_TOKEN_BUDGETS[language]?.let { (k, c) -> minOf(ceil(k * seconds).toInt() + c, WHISPER_MAX_TOKENS) }

/**
 * (k, c) per language for [whisperMaxNewTokens]. The densest Finals measured
 * needed English 4.8 tokens a second, Japanese 8.1, Hindi 17.2; at these
 * budgets none was cut, and the 6.9 s Japanese runaway stops at 79 tokens
 * instead of 224. Hindi's reaches [WHISPER_MAX_TOKENS] at 21.6 s, so
 * Whisper's Hindi decodes are capped below that ([UtteranceCap.maxDecodeSamples]).
 *
 * #108 added the languages turbo writes usably whose FLEURS sentences pass
 * Whisper's 224 tokens, at k = 1.1 × the denser of their references' 99th
 * percentile and turbo's densest decode, rounded up (turbo's densest decodes:
 * Tamil 19.4, Armenian 20.4, Kannada 25.6, Telugu 31.6, Marathi 15.7,
 * Gujarati 46.6, Thai 14.7 tokens a second; the references' were mostly
 * denser); none of their decodes needed more. They aren't capped: Tamil
 * turbo writes about 12 tokens a second, so few decodes come near 443, and
 * a cap cost words where the budget runs out first (Tamil at 19.5 s: 1.7
 * CER points; Gujarati at 8 s: 4.3), as cutting mid-phrase does. So
 * Gujarati and Telugu decodes that pass 443 tokens (Gujarati from about
 * 10 s of continuous speech) still lose their ends
 * (`docs/benchmarks/2026-10-whisper-token-rates.md`).
 */
internal val WHISPER_TOKEN_BUDGETS = mapOf(
    "en" to (6 to 10), "ja" to (10 to 10), "hi" to (20 to 10),
    "ta" to (22 to 10), "hy" to (24 to 10), "kn" to (29 to 10), "te" to (38 to 10), "mr" to (20 to 10),
    "gu" to (52 to 10), "th" to (18 to 10),
)

/**
 * The most tokens one Whisper decode can hold: the decoder's self-attention
 * cache has n_text_ctx = 448 positions, the prompt takes 4 (start of
 * transcript, language, task, no timestamps), and sherpa stops one short of
 * the end.
 */
internal const val WHISPER_MAX_TOKENS = 443

/** Whisper's own token limit where no budget is set (OpenAI's sample_len, n_text_ctx / 2). */
internal const val WHISPER_SAMPLE_LEN = 224

/**
 * Whisper's loop guard (#104, sherpa patch 0007), the stream option
 * `loop_guard`: after every token the decoder checks whether its output now
 * ends in a loop (a block of tokens, of any length since #177, repeated at
 * least 4 times and over at least 24 tokens), and if so stops there, keeping
 * the first copy ("1"). A loop otherwise runs to the token limit: up to 224
 * decoder steps, 20 to 40 s on a Pixel 8a after the user has stopped
 * talking, for text [app.marmalade.stt.textproc.Phantoms.cutLoops] then cuts
 * (a repeated sentence it can't cut at all). On 7,911 loop-free turbo Finals
 * from earlier benchmarks the check found only loops
 * (`docs/benchmarks/2026-10-whisper-loops.md`), and the longer blocks only
 * repeated sentences on 14,516 (`docs/benchmarks/2026-11-whisper-sentence-loops.md`).
 */
internal const val WHISPER_LOOP_GUARD = "1"

/**
 * A Whisper result's `event` when the loop guard stopped the decode (#77, sherpa patch 0012;
 * Whisper has no audio events of its own). Only then does [whisperText] trim a restart.
 */
internal const val WHISPER_LOOP_STOPPED = "loop"

/**
 * One Whisper decode's text: [Phantoms.cutRestart] when the loop guard stopped the decode
 * ([event] is [WHISPER_LOOP_STOPPED]), else the model's text. Without a loop the text can't tell
 * Whisper starting over from a sentence the speaker began before a pause or the decode cap.
 */
internal fun whisperText(text: String, event: String): String =
    if (event == WHISPER_LOOP_STOPPED) Phantoms.cutRestart(text) else text

/**
 * The stream option `languages` for [descriptor] (#247, sherpa patches 0018 and 0019): [detectAmong] as the model reads them
 * (Qwen3-ASR's English names, Whisper's own codes), each with its [LanguageOptions.setBonus] where it has one,
 * e.g. `en,pl:4.0`. "" for none, and where the engine can't be held to a set.
 */
internal fun languageSetOption(descriptor: SttEngineDescriptor, detectAmong: List<String>): String {
    if (!descriptor.detectsAmongSet) return ""
    val bonus = descriptor.languageOptions?.setBonus.orEmpty()
    return detectAmong.joinToString(",") { code ->
        val name = when (descriptor.family) {
            EngineFamily.QWEN3_ASR -> QWEN3_LANGUAGE_NAMES[code] ?: code
            EngineFamily.WHISPER -> WHISPER_LANGUAGE_CODES[code] ?: code
            else -> code
        }
        bonus[code]?.takeIf { it != 0.0 }?.let { "$name:$it" } ?: name
    }
}

/**
 * The per-stream options for one decode of [seconds] of audio by a
 * [family] engine in [language], or where that is "" the best of [languages]
 * ([languageSetOption]; "" for free detection): Whisper's loop guard ([WHISPER_LOOP_GUARD])
 * and token budget ([whisperMaxNewTokens], on auto-detect [budgetLanguage]'s),
 * Qwen3-ASR's language hint (an English name) and output cap
 * ([qwen3MaxNewTokens]), Cohere Transcribe 2's transcript mode (clean, or
 * verbatim with [cohereVerbatim]: [COHERE_TRANSCRIPT_MODE]); none for the others.
 */
internal fun offlineStreamOptions(
    family: EngineFamily,
    language: String,
    seconds: Double,
    budgetLanguage: String = "",
    cohereVerbatim: Boolean = false,
    languages: String = "",
): Map<String, String> =
    (if (language.isEmpty() && languages.isNotEmpty()) mapOf("languages" to languages) else emptyMap()) + when (family) {
        EngineFamily.WHISPER -> mapOf("loop_guard" to WHISPER_LOOP_GUARD) +
            whisperMaxNewTokens(language, seconds, budgetLanguage)?.let { mapOf("max_new_tokens" to it.toString()) }.orEmpty()
        EngineFamily.QWEN3_ASR -> {
            val hint = QWEN3_LANGUAGE_NAMES[language]?.let { mapOf("language" to it) }.orEmpty()
            hint + ("max_new_tokens" to qwen3MaxNewTokens(seconds).toString())
        }
        EngineFamily.COHERE_TRANSCRIBE -> mapOf(COHERE_TRANSCRIPT_MODE to if (cohereVerbatim) "verbatim" else "clean")
        else -> emptyMap()
    }

/**
 * Cohere Transcribe 2's stream option (sherpa patch 0013): "clean" drops fillers, discourse markers
 * ("you know", "I mean") and false starts; "verbatim" keeps them. Clean is the app's default (#209,
 * Max 2026-12-18): on DisfluencySpeech it gave 9.28 WER against the cleaned reference where verbatim
 * plus the app's filler rule gave 13.90, for 0.9 % of real words dropped against 0.7 %
 * (`docs/benchmarks/2026-12-cohere-transcribe-2.md`).
 */
internal const val COHERE_TRANSCRIPT_MODE = "transcript_mode"

/**
 * An offline engine's [raw] text as its transcriber returns it: with
 * [unkIsFinalSigma] ([SttEngineDescriptor.unkIsFinalSigma]) the word-final
 * Greek `<unk>` becomes ς ([unkAsFinalSigma]). Every other `<unk>` stays: the
 * text cleanup removes them later (`TextPipeline.normalize`, #105), and it
 * must come second, or it would take the ς's `<unk>` with them.
 */
internal fun offlineEngineText(raw: String, unkIsFinalSigma: Boolean): String =
    if (unkIsFinalSigma) unkAsFinalSigma(raw) else raw

/**
 * What [SherpaOfflineTranscriber.load] builds for [descriptor] in [language] from its files in a model
 * directory: the recognizer's config, with [languageEncoder]'s graph as the encoder where the hint has one
 * (#208), and what each decode is fed after the audio ([offlineDecodeInput]). Pure, so tests check those
 * decisions without native code; the private constructor makes [of] the only way to a plan, and the
 * transcriber needs one.
 */
internal class OfflineLoadPlan private constructor(
    val config: OfflineRecognizerConfig,
    /** Zeros appended to every decode ([NEMO_TAIL_PADDING_SAMPLES] for the NeMo families). */
    val tailPadding: Int,
    /** Trailing quiet kept before the padding ([TRAILING_QUIET_KEEP_SAMPLES] where the engine trims); null: all of it. */
    val trailingQuietKeep: Int?,
) {
    companion object {
        fun of(descriptor: SttEngineDescriptor, modelDir: File, language: String, numThreads: Int, tuning: OrtTuning): OfflineLoadPlan {
            val files = modelFilePaths(descriptor, modelDir)
            val encoder = languageEncoder(descriptor, language)?.let { File(modelDir, it.name) }
            fun path(role: FileRole) = checkNotNull(if (role == FileRole.ENCODER && encoder != null) encoder else files[role]) {
                "${descriptor.id} has no ${role.name.lowercase()} file"
            }.absolutePath

            val model = offlineModelConfig(descriptor, ::path, language).apply {
                this.numThreads = numThreads
                provider = tuning.sherpaProvider()
            }
            val config = OfflineRecognizerConfig(
                // NeMo and Qwen models override the feature size from their metadata.
                featConfig = FeatureConfig(sampleRate = MIC_SAMPLE_RATE, featureDim = 80),
                modelConfig = model,
                decodingMethod = "greedy_search",
            )
            val tailPadding = when (descriptor.family) {
                EngineFamily.NEMO_TRANSDUCER, EngineFamily.NEMO_CTC -> NEMO_TAIL_PADDING_SAMPLES
                else -> 0
            }
            return OfflineLoadPlan(config, tailPadding, TRAILING_QUIET_KEEP_SAMPLES.takeIf { descriptor.trimsTrailingQuiet })
        }
    }
}

/**
 * [OfflineTranscriber] over sherpa-onnx's OfflineRecognizer, for every
 * offline family: Whisper, Parakeet (NeMo transducer and CTC), Canary, Qwen3-ASR, Omnilingual ASR and Cohere
 * Transcribe 2.
 */
internal class SherpaOfflineTranscriber private constructor(
    private val recognizer: OfflineRecognizer,
    /** How [recognizer] was configured and what each decode is fed ([OfflineLoadPlan.of]). */
    private val plan: OfflineLoadPlan,
    private val family: EngineFamily,
    /** The language hint, for the per-stream options ([offlineStreamOptions]). */
    private val language: String,
    /** The language Whisper's token budget goes by on auto-detect ([whisperMaxNewTokens]). */
    private val budgetLanguage: String,
    /** Cohere Transcribe 2 decodes verbatim, not clean ([offlineStreamOptions], #209). */
    private val cohereVerbatim: Boolean,
    /** The languages it detects among, as the model reads them ([languageSetOption], #247); "" for all. */
    private val languages: String,
    /** Cores the decoding thread is pinned to while it decodes ([OrtTuning.pinnedCores]); null: not pinned. */
    private val cores: List<Int>?,
    /** [SttEngineDescriptor.unkIsFinalSigma]: word-final Greek `<unk>` is ς. */
    private val unkIsFinalSigma: Boolean,
) : OfflineTranscriber {

    // sherpa patches 0003 and 0004: the decoder loops check the stream's flag
    // before every step, and the flag also terminates the encoder run.
    private val inFlight = InFlightDecode<OfflineStream> { it.cancel() }

    override fun transcribe(samples: FloatArray, sampleRate: Int, isCancelled: () -> Boolean): String {
        val stream = recognizer.createStream()
        // Before the features are computed: a cancel from then on stops this decode.
        inFlight.begin(stream, isCancelled)
        try {
            val seconds = samples.size.toDouble() / sampleRate
            offlineStreamOptions(family, language, seconds, budgetLanguage, cohereVerbatim, languages)
                .forEach { (key, value) -> stream.setOption(key, value) }
            stream.acceptWaveform(offlineDecodeInput(samples, plan.tailPadding, plan.trailingQuietKeep), sampleRate)
            CpuAffinity.pinned(cores) { recognizer.decode(stream) }
            val result = recognizer.getResult(stream)
            val text = offlineEngineText(result.text, unkIsFinalSigma)
            // Per decode: Whisper starting over after the last word (#77).
            return if (family == EngineFamily.WHISPER) whisperText(text, result.event) else text
        } finally {
            inFlight.end()
            stream.release()
        }
    }

    override fun cancel() = inFlight.cancel()

    override fun release() = recognizer.release()

    companion object {
        /**
         * Loads [descriptor]'s model from absolute paths in [modelDir]
         * (downloaded files, so no AssetManager). Blocking and slow (seconds):
         * call it off the main thread.
         *
         * @param language BCP-47 code from the engine's language options, or
         *   "" for auto-detect (and for engines without options).
         * @param numThreads ONNX Runtime threads; the speed benchmark (#23) varies it.
         * @param tuning execution provider, spinning and pinning (#31); the benchmark varies it.
         * @param budgetLanguage the language Whisper's token budget goes by on
         *   auto-detect (`SpeechPrefs.budgetLanguageFor`, #127); "" for none.
         * @param cohereVerbatim Cohere Transcribe 2 decodes verbatim (`SpeechPrefs.cohereVerbatimFor`, #209).
         * @param detectAmong with [language] "", the languages it detects among
         *   (`SpeechPrefs.detectAmongFor`, #247); empty for all it knows.
         */
        fun load(
            descriptor: SttEngineDescriptor,
            modelDir: File,
            language: String,
            numThreads: Int = RecognizerThreads.count,
            tuning: OrtTuning = OrtTuning.DEFAULT,
            budgetLanguage: String = "",
            cohereVerbatim: Boolean = false,
            detectAmong: List<String> = emptyList(),
        ): SherpaOfflineTranscriber {
            val plan = OfflineLoadPlan.of(descriptor, modelDir, language, numThreads, tuning)
            // Pinned here, the recognizer's ORT thread pools inherit the cores (CpuAffinity).
            val cores = tuning.pinnedCores
            val recognizer = CpuAffinity.pinned(cores) { OfflineRecognizer(config = plan.config) }
            return SherpaOfflineTranscriber(
                recognizer, plan, descriptor.family, language, budgetLanguage, cohereVerbatim,
                languageSetOption(descriptor, detectAmong), cores, descriptor.unkIsFinalSigma,
            )
        }
    }
}

/**
 * Nemotron 3.5 reads the language as a key of its `prompt_dictionary`
 * (encoder metadata). Most of its 28 languages are keys as they are;
 * Vietnamese exists only with a region (so do Japanese and Chinese, which
 * the app no longer offers it for, #37).
 */
internal val NEMOTRON_LANGUAGE_KEYS = mapOf("vi" to "vi-VN")

private val RUNS_OF_SPACES = Regex(" {2,}")

/** [StreamingRecognizer] over sherpa-onnx's OnlineRecognizer (Nemotron's cache-aware streaming, X-ASR's causal Zipformer2, the streaming Paraformer of #206). */
internal class SherpaStreamingRecognizer private constructor(
    private val recognizer: OnlineRecognizer,
    private val language: String,
    /** Zeros fed before each `inputFinished` ([streamingTailPaddingSamples]). */
    private val tailPadding: Int,
    /** As for [SherpaOfflineTranscriber]: the decoding thread's cores, or null. */
    private val cores: List<Int>?,
) : StreamingRecognizer {

    override fun createStream(): RecognizerStream {
        val stream = recognizer.createStream()
        // Multilingual Nemotron reads the language per stream; "" (unset) is
        // auto. The English model ignores it.
        if (language.isNotEmpty()) stream.setOption("language", NEMOTRON_LANGUAGE_KEYS[language] ?: language)
        return object : RecognizerStream {
            override fun acceptWaveform(samples: FloatArray) = stream.acceptWaveform(samples, MIC_SAMPLE_RATE)

            override fun decode() = CpuAffinity.pinned(cores) {
                while (recognizer.isReady(stream)) recognizer.decode(stream)
            }

            // Nemotron 3.5 emits a space token before some sentence starts
            // ("benchmark.  The"); partials and finals get single spaces.
            override fun text(): String = recognizer.getResult(stream).text.replace(RUNS_OF_SPACES, " ")
            override fun inputFinished() {
                if (tailPadding > 0) stream.acceptWaveform(FloatArray(tailPadding), MIC_SAMPLE_RATE)
                stream.inputFinished()
            }
            override fun release() = stream.release()
        }
    }

    override fun release() = recognizer.release()

    companion object {
        /**
         * Blocking and slow (seconds): call it off the main thread. [numThreads]
         * and [tuning]: as for [SherpaOfflineTranscriber.load].
         */
        fun load(
            descriptor: SttEngineDescriptor,
            modelDir: File,
            language: String,
            numThreads: Int = RecognizerThreads.count,
            tuning: OrtTuning = OrtTuning.DEFAULT,
        ): SherpaStreamingRecognizer {
            require(descriptor.family.streaming) {
                "${descriptor.id} is not a streaming model"
            }
            val files = modelFilePaths(descriptor, modelDir)
            fun path(role: FileRole) = checkNotNull(files[role]) {
                "${descriptor.id} has no ${role.name.lowercase()} file"
            }.absolutePath

            val config = OnlineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = MIC_SAMPLE_RATE, featureDim = 80),
                modelConfig = OnlineModelConfig(
                    transducer = if (descriptor.family == EngineFamily.STREAMING_PARAFORMER) {
                        OnlineTransducerModelConfig()
                    } else {
                        OnlineTransducerModelConfig(
                            encoder = path(FileRole.ENCODER),
                            decoder = path(FileRole.DECODER),
                            joiner = path(FileRole.JOINER),
                        )
                    },
                    paraformer = if (descriptor.family == EngineFamily.STREAMING_PARAFORMER) {
                        OnlineParaformerModelConfig(encoder = path(FileRole.ENCODER), decoder = path(FileRole.DECODER))
                    } else {
                        OnlineParaformerModelConfig()
                    },
                    tokens = path(FileRole.TOKENS),
                    numThreads = numThreads,
                    provider = tuning.sherpaProvider(),
                ),
                // Silero VAD ends utterances (see OnlineSession), not the model.
                enableEndpoint = false,
                decodingMethod = "greedy_search",
            )
            val cores = tuning.pinnedCores
            return SherpaStreamingRecognizer(
                CpuAffinity.pinned(cores) { OnlineRecognizer(config = config) },
                language,
                streamingTailPaddingSamples(descriptor.chunkMs),
                cores,
            )
        }
    }
}

/** [SpeechVad] over sherpa-onnx's Silero VAD, loaded from the bundled asset. */
internal class SherpaSileroVad private constructor(private val vad: Vad) : SpeechVad {
    override fun acceptWaveform(samples: FloatArray) = vad.acceptWaveform(samples)
    override fun isSpeechDetected(): Boolean = vad.isSpeechDetected()
    override fun empty(): Boolean = vad.empty()
    override fun front(): VadSegment = vad.front().let { VadSegment(it.start, it.samples) }
    override fun pop() = vad.pop()
    override fun flush() = vad.flush()
    override fun reset() = vad.reset()
    override fun resetModel() = vad.resetModel()
    override fun release() = vad.release()

    companion object {
        /** Blocking native load (fast; the model is ~0.6 MB). */
        fun create(assets: AssetManager, minSilenceSeconds: Float): SherpaSileroVad {
            val config = VadModelConfig(
                sileroVadModelConfig = SileroVadModelConfig(
                    model = SILERO_VAD_ASSET,
                    threshold = 0.5f,
                    minSilenceDuration = minSilenceSeconds,
                    minSpeechDuration = 0.25f,
                    windowSize = StreamingSession.VAD_WINDOW_SIZE,
                    // Marmalade used 60 s, but sherpa-onnx's Whisper decodes at
                    // most 29.5 s and silently drops the rest. Past this, Silero
                    // only gets eager to end the segment (a 0.1 s pause at
                    // threshold 0.9), so continuous speech can run longer; the
                    // session cuts it (UtteranceCap, #48).
                    maxSpeechDuration = MAX_UTTERANCE_SECONDS,
                ),
                sampleRate = MIC_SAMPLE_RATE,
                numThreads = 1,
                provider = "cpu",
            )
            return SherpaSileroVad(Vad(assetManager = assets, config = config))
        }
    }
}
