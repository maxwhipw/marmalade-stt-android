package app.marmalade.stt.install

import androidx.annotation.StringRes
import app.marmalade.stt.R
import app.marmalade.stt.speech.FinishedUtterances
import app.marmalade.stt.speech.OrtTuning
import app.marmalade.stt.textproc.Phantoms
import app.marmalade.stt.textproc.Recognizer

/**
 * Which recognizer family a catalog entry is. Decides how the speech layer
 * builds a sherpa-onnx config from the installed files, and which session
 * type runs it (ARCHITECTURE.md D4).
 */
enum class EngineFamily {
    /** Offline Whisper (encoder + decoder + tokens), run as simulated streaming over Silero VAD. */
    WHISPER,

    /** Offline NeMo transducer (Parakeet TDT: encoder + decoder + joiner + tokens), same session as Whisper. */
    NEMO_TRANSDUCER,

    /**
     * Offline icefall Zipformer transducer (AudenAI's auden-asr-zh-en, #206: encoder + decoder + joiner +
     * tokens), sherpa-onnx's `transducer` model type. Same session as Whisper. Debug-only candidates so far.
     */
    TRANSDUCER,

    /**
     * Offline NeMo CTC (Parakeet TDT_CTC 0.6B ja's CTC branch, #60): one
     * graph, its [FileRole.ENCODER], plus tokens. Same session as Whisper.
     */
    NEMO_CTC,

    /** Offline NeMo Canary (encoder + decoder + tokens), same session as Whisper. */
    CANARY,

    /** Offline Qwen3-ASR (conv frontend + encoder + LLM decoder + BPE tokenizer), same session as Whisper. */
    QWEN3_ASR,

    /**
     * True streaming transducer (NeMo's cache-aware Nemotron 3.5, or icefall's
     * causal Zipformer2: X-ASR, #234; sherpa-onnx tells them apart by
     * the ONNX metadata): sherpa-onnx's OnlineRecognizer emits partials as audio
     * arrives. Silero VAD still decides where utterances start and end.
     */
    STREAMING_TRANSDUCER,

    /**
     * True streaming Paraformer (FunASR's streaming Paraformer-large, k2-fsa's
     * export: encoder + decoder + tokens, #206): sherpa-onnx's OnlineRecognizer
     * with its paraformer config, run in the same session as
     * [STREAMING_TRANSDUCER]. Debug-only candidates so far.
     */
    STREAMING_PARAFORMER,

    /**
     * Offline CTC (IBM Granite Speech, #32): one ONNX graph run on ONNX
     * Runtime's Java API with the app's own front-end, not sherpa-onnx. The
     * graph is its [FileRole.ENCODER] and the vocabulary its [FileRole.TOKENS]
     * (`tokenizer.json`). Same session as Whisper.
     */
    GRANITE_CTC,

    /**
     * Offline CTC over raw audio (Meta's Omnilingual ASR, a wav2vec 2.0
     * encoder with a CTC head, #180): one graph, its [FileRole.ENCODER], plus
     * tokens. It takes no language: it writes whatever it hears, in lower
     * case, without punctuation. Same session as Whisper.
     */
    OMNILINGUAL_CTC,

    /**
     * Offline encoder-decoder (Cohere Transcribe 2.0 and 2.0 Nano, #199):
     * encoder, decoder and tokens (the 2B's encoder with its weights in
     * [FileRole.EXTERNAL_DATA] files), run by sherpa-onnx's Cohere Transcribe
     * recognizer with patch 0013 (v2's prompt and front-end; "" for the
     * language is auto-detect). Same session as Whisper.
     */
    COHERE_TRANSCRIBE,
    ;

    /** True for the family that decodes audio as it arrives instead of re-decoding whole utterances. */
    val streaming: Boolean get() = this == STREAMING_TRANSDUCER || this == STREAMING_PARAFORMER

    /** Whose phantom phrases `:textproc` checks this family's text against (#57). */
    val recognizer: Recognizer
        get() = when (this) {
            WHISPER -> Recognizer.WHISPER
            QWEN3_ASR -> Recognizer.QWEN3
            CANARY -> Recognizer.CANARY
            NEMO_TRANSDUCER, TRANSDUCER, NEMO_CTC, STREAMING_TRANSDUCER, STREAMING_PARAFORMER, GRANITE_CTC,
            OMNILINGUAL_CTC, COHERE_TRANSCRIBE,
            -> Recognizer.OTHER
        }
}

/** What a downloaded file is for. The speech layer looks files up by role, never by name. */
enum class FileRole {
    /** The encoder; for a single-graph model (NeMo CTC, Granite, Omnilingual) the whole model. */
    ENCODER,
    DECODER,
    JOINER,

    /** The vocabulary: sherpa-onnx's `tokens.txt`, or Granite's `tokenizer.json`. */
    TOKENS,

    /** Qwen3-ASR's convolutional audio frontend. */
    CONV_FRONTEND,

    /** Qwen3-ASR's BPE tokenizer: vocab.json, merges.txt and tokenizer_config.json, side by side. */
    TOKENIZER_VOCAB,
    TOKENIZER_MERGES,
    TOKENIZER_CONFIG,

    /** The voice-cleanup models' files ([CleanupModels], #192): DeepFilterNet3's stateful graph. */
    DENOISER,

    /** x7-longcall's enrol graph (the voice print) and its streaming chunk graph. */
    ISOLATION_ENROL,
    ISOLATION_CHUNK,

    /** The owner check's speaker-embedding model (CAM++). */
    SPEAKER_EMBEDDING,

    /**
     * Weights an ONNX graph keeps outside itself (protobuf holds at most 2 GB), next to it under
     * the name the graph records; ONNX Runtime opens them itself, so nothing looks them up. The
     * Cohere Transcribe 2 encoder's (#199), in files under GitHub's 2 GiB asset limit.
     */
    EXTERNAL_DATA,

    /**
     * An encoder graph set to one language, `encoder.<code>.int8.onnx`, used in place of the
     * [ENCODER] when that language is the hint (`languageEncoder`). GigaAM Multilingual's (#208):
     * graph-only copies, reading the weights from the same [EXTERNAL_DATA] file.
     */
    LANGUAGE_ENCODER,
}

/**
 * One file of a model, downloaded on its own from a URL pinned to an
 * immutable revision and checked against [sha256] before it is kept.
 *
 * @property name file name inside the engine's install directory.
 */
data class ModelFile(
    val role: FileRole,
    val name: String,
    val url: String,
    val sha256: String,
    val sizeBytes: Long,
) {
    /**
     * The name the file downloads under, its URL's last segment (`<engine id>-<name>` on the
     * engines repo): what an export writes and the download links fetch (#211).
     */
    val downloadName: String get() = url.substringAfterLast('/')
}

/**
 * Something [ModelInstaller] downloads, verifies and installs under `models/<id>/`: an engine
 * ([SttEngineDescriptor]) or a voice-cleanup model ([CleanupModel], #192).
 */
interface ModelDownload {
    /** Install directory name and state key; unique across engines and cleanup models. */
    val id: String

    /** The files to download, each pinned by URL and SHA-256. */
    val files: List<ModelFile>

    /** An older file set that still counts as installed ([SttEngineDescriptor.previousFiles]); empty for most. */
    val previousFiles: List<ModelFile>

    /** Total download size, which is also the installed size (files are stored as downloaded). */
    val sizeBytes: Long get() = files.sumOf { it.sizeBytes }
}

/**
 * The languages a user can pick for an engine that takes a language hint.
 *
 * @property codes BCP-47 language codes in display order. [AUTO] means the
 *   model detects the language itself.
 * @property default what the engine gets where the language wanted is none of
 *   [codes]: [AUTO] wherever it can detect.
 * @property setBonus for an engine that detects among the user's languages
 *   ([SttEngineDescriptor.detectsAmongSet]): what is added to each language's
 *   score before the best is taken; a language missing here gets 0 (#247,
 *   [SttEngineCatalog.COHERE_NANO_LANGUAGE_BONUS]; #316,
 *   [SttEngineCatalog.CANARY_1B_V2_LANGUAGE_BONUS]).
 */
data class LanguageOptions(val codes: List<String>, val default: String, val setBonus: Map<String, Double> = emptyMap()) {
    init {
        require(default in codes) { "default $default is not one of $codes" }
    }

    companion object {
        /** Let the model detect the language. */
        const val AUTO = ""
    }
}

/**
 * One installable speech engine (a model plus the family that runs it).
 *
 * @property id stable key: install directory name, settings value, state key.
 * @property displayName the name users see, untranslated (#67): short and
 *   recognisable, with no underscores, no architecture jargon (TDT_CTC) and no
 *   "(English)" (the LANGUAGES spec says that). NOTICE.md and
 *   [app.marmalade.stt.data.LicenseCatalog] keep the upstream model name.
 * @property description the card's one-line summary, a string resource so
 *   it is translated (#51).
 * @property languages BCP-47 codes the model transcribes; `mul` for a long list.
 * @property licenseKey the model's [app.marmalade.stt.data.LicenseCatalog]
 *   component key, so the Engines screen can link to its license text.
 * @property developer hidden unless Settings → Developer engines is on. These
 *   are candidates Max benchmarks, not engines offered to everyone.
 * @property livePartials offline families only: re-decode the utterance in
 *   progress every 200 ms for live partials. False for models whose decode is
 *   too slow for that; they show text when each utterance ends.
 * @property partialBudgetMs with [livePartials], how long one partial decode
 *   may take on the phone it runs on (#201): partials then decode only the
 *   audio the phone gets through in that time, and stop where even 4 s takes
 *   longer ([app.marmalade.stt.speech.PartialPace]). 0: a fixed 6 s window,
 *   for engines whose decode time hardly grows with length or is small.
 * @property languageOptions the per-engine language setting, or null for a
 *   model that takes no hint (English-only, or detects the language itself).
 * @property chunkMs streaming engines: the chunk the export was made for, so
 *   how often text arrives. sherpa-onnx bakes it into the ONNX files.
 * @property lowerCaseLatin the model writes Latin letters in lower case only, so
 *   cleanup puts short runs in capitals as acronyms ("fbi" → "FBI"; Parakeet ja, #60).
 * @property preSpeechPhantom text the model writes for the noise before speech
 *   (Parakeet ja's 「うん」, #60): dropped when it is a session's first text and
 *   more speech follows ([isPreSpeechPhantom]).
 * @property foldsIndicScripts the model takes no language and sometimes writes a
 *   neighbouring Indic script (Omnilingual ASR, #184: a quarter of SVQ's Gujarati in
 *   Devanagari): cleanup moves letters of the other Indic blocks into the script of the
 *   language the user speaks ([app.marmalade.stt.textproc.IndicScripts]).
 * @property unkIsFinalSigma the model writes `<unk>` for the Greek final sigma,
 *   which its vocabulary lacks (Canary 1B v2, #112; Parakeet Ultra, #105: Parakeet
 *   v3's vocabulary, which has every other modern Greek letter but ϋ, ΐ and ΰ): its
 *   text gets ς there ([app.marmalade.stt.speech.unkAsFinalSigma]) before anything
 *   strips `<unk>`.
 * @property previousFiles the file set an older app version installed, when
 *   [files] changed format (#78: `.onnx` → pre-optimised `.ort`). An install
 *   whose record names exactly this set stays Installed and runs from these
 *   files ([ModelInstaller.installedModel]); nothing downloads them any more.
 *   The Engines tab offers such an install an update to [files] (#119,
 *   [ModelInstaller.update]); nothing downloads without the user's tap. Set it
 *   with [SttEngineCatalog.replacingFiles].
 * @property updateLabel the label of that offer's button (a string resource,
 *   e.g. "Update: more accurate, smaller"; #119); null for the plain
 *   "Update".
 * @property ortTuning how ONNX Runtime runs [files] unless Settings → Developer
 *   picks a tuning ([app.marmalade.stt.data.SpeechPrefs.ortTuningOverride]).
 *   Previous files run with [OrtTuning.DEFAULT] ([ModelInstaller.installedModel]).
 * @property trimsTrailingQuiet offline decodes drop the quiet after the last word beyond 0.2 s
 *   (`speech/SherpaBackends` TRAILING_QUIET_KEEP_SAMPLES, #208): GigaAM writes nothing for some short
 *   utterances followed by a pause.
 * @property minTotalMemBytes offered only on phones with at least this much RAM
 *   (`totalMem`, [allowedOn]): neither listed nor recommended elsewhere, nor while
 *   the phone's RAM isn't known yet (#202: Cohere Transcribe 2's 2B). Null for most.
 * @property retired not offered to phones that don't have it, kept for phones that do
 *   (#240, Max's ruling 16: Granite Speech). It stays in the catalog, so the startup cleanup
 *   (`cleanUpRemovedEngines`) keeps its files and a stored choice of it, and it runs
 *   as before; but nothing offers it where it isn't on the phone: the Engines tab
 *   lists it only while it is installed (or in use; a paused, failed or damaged
 *   download counts, so it can still be finished), [SttEngineCatalog.visibleTo]
 *   (what could be downloaded) leaves it out, and Settings → Recognition language
 *   doesn't count its languages. Never recommended. Retiring doesn't change who may
 *   run it: a retired developer engine still needs Developer engines on.
 */
data class SttEngineDescriptor(
    override val id: String,
    val displayName: String,
    @StringRes val description: Int,
    val family: EngineFamily,
    val languages: List<String>,
    val licenseId: String,
    val licenseKey: String,
    override val files: List<ModelFile>,
    val developer: Boolean = false,
    val livePartials: Boolean = true,
    val partialBudgetMs: Long = 0L,
    val languageOptions: LanguageOptions? = null,
    val chunkMs: Int? = null,
    val lowerCaseLatin: Boolean = false,
    val preSpeechPhantom: String? = null,
    val unkIsFinalSigma: Boolean = false,
    val foldsIndicScripts: Boolean = false,
    override val previousFiles: List<ModelFile> = emptyList(),
    @StringRes val updateLabel: Int? = null,
    val ortTuning: OrtTuning = OrtTuning.DEFAULT,
    val minTotalMemBytes: Long? = null,
    val trimsTrailingQuiet: Boolean = false,
    val retired: Boolean = false,
) : ModelDownload {

    fun file(role: FileRole): ModelFile = files.first { it.role == role }

    /**
     * Its decoder names the language before the text, so it can be held to a set of languages (#247, #316; sherpa
     * patches 0018 and 0019): it then takes the likeliest of those, in the same decode. Of the two Canarys only 1B
     * v2, which was trained to predict that token: 180M scores its languages at random. The other engines that
     * detect (Nemotron 3.5, GigaAM Multilingual, Parakeet Ultra) never name one: they can be told a language, or
     * nothing at all.
     */
    val detectsAmongSet: Boolean
        get() = when (family) {
            EngineFamily.WHISPER, EngineFamily.QWEN3_ASR, EngineFamily.COHERE_TRANSCRIBE -> true
            EngineFamily.CANARY -> id == SttEngineCatalog.CANARY_1B_V2
            else -> false
        }

    /**
     * It works out the language by itself, out of all it knows: it has auto-detect ([LanguageOptions.AUTO]) or takes
     * no hint. Canary 1B v2 doesn't, though it chooses among a few ([detectsAmongSet]).
     */
    val detectsFreely: Boolean get() = languageOptions.let { it == null || LanguageOptions.AUTO in it.codes }

    /** Offered on a phone with [totalMemBytes] of RAM (null: not known yet): [minTotalMemBytes] or no gate. */
    fun allowedOn(totalMemBytes: Long?): Boolean =
        minTotalMemBytes == null || totalMemBytes != null && totalMemBytes >= minTotalMemBytes

    /**
     * [text] is what this model writes for the noise before speech: [preSpeechPhantom], or
     * its family's pre-speech phrases (#57: Whisper's distinctive phrases and 「おわり」,
     * Qwen3's 「システム」). A session holds it back when it comes first and drops it when
     * speech follows ([FinishedUtterances]).
     */
    fun isPreSpeechPhantom(text: String): Boolean =
        FinishedUtterances.isPhantom(text, preSpeechPhantom) || Phantoms.isPreSpeechPhantom(text, family.recognizer)
}

/**
 * Every engine the app can install (ARCHITECTURE.md D4, D5). The user
 * engines (Max, 2026-10-02, #45), in list order: Parakeet Ultra (the main
 * engine, 25 European languages), Cohere Transcribe 2.0 Nano (#202: the one
 * recommended engine for its 14 languages, Max 2026-12-10), Parakeet TDT_CTC 110M (the small English
 * option, #25), Parakeet TDT_CTC 0.6B ja (Japanese, #60), Canary 180M
 * Flash (tiny; English, Spanish, German and French), Canary 1B v2 (25
 * European languages, #112; the most accurate in 13), Nemotron 3.5
 * Streaming (text as you speak; Hindi, Arabic and Vietnamese since #37),
 * and Whisper Large v3 Turbo (Whisper's ~100 languages, for those nothing
 * else covers), and Qwen3-ASR (its 30 languages since #88, Max 2026-10-17;
 * Chinese and Korean from #50), and Omnilingual ASR (#184:
 * nine languages nothing else covers, and Gujarati, Kannada, Tamil and
 * Telugu, where it beats turbo), and GigaAM v4 (#208: Russian) and GigaAM
 * Multilingual (#208: Kazakh, Kyrgyz, Uzbek, Belarusian, Tajik, Azerbaijani,
 * Armenian, Georgian and Russian), and X-ASR (#234: Chinese), and kulak (#259: Turkish). Granite is a
 * developer engine (#13) for benchmarking, retired since #240 ([SttEngineDescriptor.retired]):
 * kept where it is installed, not offered elsewhere. Zipformer Turkish (#183) was dropped
 * before any release, and Cohere Transcribe 2's 2B stays off and debug-only (#240, Max's ruling 16).
 *
 * Adding an engine touches all of these. The test named after each fails
 * until it is done; the licence review itself and Whisper's token budgets have none:
 * - its licence review before anything else (no model-ethics review for speech-to-text models, Max
 *   2026-12-19; `docs/RESEARCH-max-rulings.md`);
 * - its family's language maps in `speech/SherpaBackends`, where it has them:
 *   Qwen3-ASR's names, Nemotron's keys, Whisper's codes (LanguageHintTest) and
 *   Whisper's token budgets;
 * - the entry here, its id a `const val` below;
 * - its `engine_desc_*` string in every locale (TranslationsTest);
 * - its languages in [EngineLanguages.BY_ENGINE] unless [SttEngineDescriptor.languages]
 *   lists them (EngineRatingsTest);
 * - its measured errors in [EngineQuality.SCORES], English at least unless it
 *   transcribes one other language only or isn't offered for English (EngineRatingsTest);
 * - its cost and memory in [SpeedBudget.REFERENCE] (SpeedBudgetTest), and a
 *   [SpeedBudget.PREVIOUS_REFERENCE] row when [replacingFiles] swaps in other
 *   graphs rather than another format of the same ones (SpeedBudgetTest);
 * - a user engine in [EngineRecommender.preference] (EngineRecommenderTest);
 * - [EngineRecommender.RULES_VERSION] bumped when that changes what any phone
 *   is recommended (RecommenderSnapshotTest, which then writes the new
 *   snapshot), as does any row change in those tables;
 * - its license in NOTICE.md and [app.marmalade.stt.data.LicenseCatalog]
 *   (LicenseCatalogTest);
 * - its download URLs in `tools/release/engine-urls.txt` (SttEngineCatalogTest).
 *
 * Every file is a release asset of our `marmalade-stt-engines` GitHub repo
 * ([ENGINES_REPO], D5), pinned by tag and sha256: one release per engine, and a
 * published tag's assets are never replaced; new files get a new tag (#39).
 * Files we convert ourselves (Parakeet Ultra, `v1`, and its 4-bit encoder, `v15`; Canary 1B v2, `v14`;
 * Canary 180M Flash's faster decoder, `v13`, #117; Cohere Transcribe 2.0 Nano, `v24` (#240; its
 * 8-bit encoder's `v19` never published), and the 2B, `v20`, #199; GigaAM v4, `v22`, and Multilingual, `v23`, #208; X-ASR's int8 copy, `v25`, #234) are made there; the others
 * (`v2` to `v8`, #75; kulak's `v26`, #259) are third-party int8 exports re-hosted byte for byte from
 * the Hugging Face commit NOTICE.md names for each, so no download goes to
 * Hugging Face (Max, 2026-10-08); Omnilingual ASR's (`v17`, #184) from the tarball NOTICE.md names. Those exports are k2-fsa's (Fangjun Kuang
 * publishes them as `csukuangfj` and `csukuangfj2`), apart from Granite's
 * (qwertz92) and kulak's (ufak AI's own). Parakeet 110M's exist only as a tarball in sherpa-onnx's
 * `asr-models` GitHub release; its files came from a mirror holding the same
 * bytes (sha256 checked against the extracted tarball, #25). Omnilingual ASR's
 * exist only as a tarball there too: its two files are extracted from it.
 */
object SttEngineCatalog {

    /**
     * The base of Whisper turbo's language hints: auto-detect plus the major
     * languages. Short on purpose. Nemotron 3.5 and Qwen3-ASR (#88) list
     * their own.
     */
    private val MULTILINGUAL_HINTS = listOf(
        LanguageOptions.AUTO, "en", "de", "es", "fr", "it", "pt", "nl", "pl", "ru", "ja", "ko", "zh",
    )

    /**
     * Whisper turbo also takes the hint for the languages it shares only with
     * Nemotron 3.5 (#37): hinted, its FLEURS Hindi WER is 31 instead of 45 on
     * auto-detect; the others gain little but lose nothing. SherpaBackends
     * maps "nb" to Whisper's "no". Hebrew and Urdu (#104), which only
     * turbo transcribes: on auto-detect it wrote 12 of 200 FLEURS Hebrew
     * clips in Arabic or Persian script (WER 30.6 against 28.1 hinted), and
     * Urdu's WER was 38.9 against 26.1. Persian, Swahili and Tamil gained
     * under a point from a hint (`docs/benchmarks/2026-10-whisper-loops.md`).
     * #108: Kannada, Telugu, Gujarati and Marathi, which auto-detect took for
     * Tamil, Hindi or Gujarati: hinted, Kannada's FLEURS CER went from 101 to
     * 20, Telugu's 106 to 25, Gujarati's 76 to 27, Marathi's 35 to 26
     * (`docs/benchmarks/2026-10-whisper-token-rates.md`). Tamil, Armenian and
     * Thai, which auto-detect heard right, were hints only so their token
     * budgets applied; since #127 a budget follows the language the user speaks
     * on auto-detect too (`SpeechPrefs.budgetLanguageFor`), so they detect
     * again: a hint holds every word to its language. Hinted, FLEURS English
     * had 91 % WER under Thai and 44 % under Tamil against 6 % detected;
     * Tamil's own CER is 0.7 points better hinted (95 % +0.0 to +1.7),
     * Armenian's and Thai's the same
     * (`docs/benchmarks/2026-11-turbo-budget-on-auto.md`).
     * #173: Indonesian, so a user who picks it (or a caller asking for it)
     * gets it. On detection turbo took Indonesian for Icelandic on SVQ's
     * recordings with background speech, twice as often with "Reduce
     * background noise" on (#172).
     * #247: this list is for a chosen or requested language. On Auto, a user's
     * one language that isn't here is told as a set of one
     * (`SpeechPrefs.detectAmongFor`).
     */
    private val WHISPER_TURBO_HINTS = MULTILINGUAL_HINTS +
        listOf("hi", "ar", "tr", "vi", "nb", "he", "ur", "kn", "te", "gu", "mr", "id")

    /**
     * Nemotron 3.5 takes a hint for each of its languages (prompt dictionary
     * keys, #27; `NEMOTRON_LANGUAGE_KEYS` in SherpaBackends maps each to its locale).
     */
    private val NEMOTRON_35_HINTS = listOf(LanguageOptions.AUTO) + EngineLanguages.NEMOTRON_35.sorted()

    /** Qwen3-ASR takes a hint for each of its 30 languages (#88; `QWEN3_LANGUAGE_NAMES` in SherpaBackends names each). */
    private val QWEN3_HINTS = listOf(LanguageOptions.AUTO) + EngineLanguages.QWEN3.sorted()

    /** Our engines repo (D5): every engine's files are release assets there, ours (#39) and re-hosted ones (#75). */
    private const val ENGINES_REPO = "maxwhipw/marmalade-stt-engines"

    private fun githubRelease(repo: String, tag: String) = "https://github.com/$repo/releases/download/$tag"

    /** A release asset of [ENGINES_REPO], named `<engine id>-<name>` there and installed as [name]. */
    private fun asset(role: FileRole, base: String, engineId: String, name: String, sha256: String, size: Long) =
        ModelFile(role, name, "$base/$engineId-$name", sha256, size)

    /** Cohere Transcribe 2's 14 languages (model card), each a hint, or auto-detect (#199). */
    val COHERE_LANGUAGES = listOf("ar", "de", "el", "en", "es", "fr", "it", "ja", "ko", "nl", "pl", "pt", "vi", "zh")

    /**
     * What is added to each language's score when the Nano detects among the user's languages (#247,
     * [LanguageOptions.setBonus]). The less it hears, the more it leans to English: on noise alone English scores
     * 2 to 4 above the others, so quiet Polish came out in English. These are those distances, English's mean score
     * on noise minus the language's, not fitted to any speech (`docs/benchmarks/2026-12-language-lock.md`).
     *
     * They belong to this encoder and decoder, by the hashes below: new files need new numbers, from
     * `tools/cohere2/language_prior.py`. `LanguageSetTest` fails until they have them, and asr-bench's copy
     * (`cohere2.py`) must match.
     */
    val COHERE_NANO_LANGUAGE_BONUS = mapOf(
        "ar" to 2.4, "de" to 2.5, "el" to 3.9, "en" to 0.0, "es" to 3.1, "fr" to 2.6, "it" to 2.8, "ja" to 2.1,
        "ko" to 2.9, "nl" to 3.8, "pl" to 4.0, "pt" to 2.9, "vi" to 3.5, "zh" to 3.0,
    )

    /** The files [COHERE_NANO_LANGUAGE_BONUS] was measured on: the Nano's encoder and decoder (sha256). */
    val COHERE_NANO_LANGUAGE_BONUS_FILES = setOf(
        "03ab166485e64e0a492bd69439e30df1064cbc71a87f298dee5a367dbc9d9893",
        "037de299bc7f69d36ccefa0c01eb034f086478b4f6361d528113df91fdb5a7f6",
    )

    /**
     * The same for Canary 1B v2 (#316), over noise alone as well: English's mean score minus the language's
     * (`docs/benchmarks/2026-12-canary-language-set.md`). They belong to this encoder and decoder, by the hashes
     * below: new files need new numbers, from `tools/asr-bench/asrbench/canary_set_study.py prior`.
     * `LanguageSetTest` fails until they have them, and asr-bench's copy (`engines.py`) must match.
     */
    val CANARY_1B_V2_LANGUAGE_BONUS = mapOf(
        "bg" to 2.5, "cs" to 0.6, "da" to 1.5, "de" to 2.0, "el" to 2.1, "en" to 0.0, "es" to 1.3, "et" to 2.7,
        "fi" to 2.4, "fr" to 1.5, "hr" to 2.3, "hu" to 2.0, "it" to 1.9, "lt" to 2.8, "lv" to 1.8, "mt" to 2.2,
        "nl" to 1.4, "pl" to 0.5, "pt" to 1.7, "ro" to 2.4, "ru" to 0.8, "sk" to 0.8, "sl" to 2.7, "sv" to 2.4,
        "uk" to 1.6,
    )

    /** The files [CANARY_1B_V2_LANGUAGE_BONUS] was measured on: its encoder and decoder (sha256). */
    val CANARY_1B_V2_LANGUAGE_BONUS_FILES = setOf(
        "5f192f972dbcfcb19f41eaf65cfc5ae4161ddc117c7170cc661ef6a631ec010d",
        "5aeae1bbbe18df605d89e0c9220f299a8f13e7df6c78e8eeed5f4540c89108d0",
    )

    /**
     * How long one Cohere partial may take ([SttEngineDescriptor.partialBudgetMs], #201): about what
     * Parakeet Ultra's 6 s partials take on a Pixel 6a.
     */
    const val COHERE_PARTIAL_BUDGET_MS = 1_000L

    // Cohere Transcribe 2.0 Nano (Apache-2.0, Cohere and Cohere Labs, CohereLabs/cohere-transcribe-2.0-nano at
    // 5c711e69), our ONNX export (tools/cohere2: export_onnx.py, then quantize.py's weight-only 8-bit
    // MatMulNBits in blocks of 32, the LM head 8-bit), run by sherpa patch 0013 (#199). Its encoder is the mixed
    // 4/8-bit build (#230, Max's ruling 16, #240): tools/quant4/quant4.py --block 32 --imatrix on
    // tools/cohere2/calib.py's statistics, its 58 most exposed of 298 layers (the subsampler, the output
    // projection, the decoder's cross-attention keys and values, the first and last two conformer blocks) 8-bit
    // (--eight), with the 8-bit decoder and tokens: 420 instead of 568 MB, as accurate as the 8-bit encoder on all
    // 16 sets (docs/benchmarks/2026-12-nano-quant.md), 0.92x its decode time in 0.77x the memory on a Pixel 6a,
    // so it fits 4 GB phones. The 8-bit encoder (tag v19) was never published, so no install has it. 14 languages, each a hint,
    // or auto-detect. Not one of #199's 1,450 auto-detected FLEURS texts (full sentences) came out in another
    // language, but short phrases did (#204), so it runs in the phone's language unless the user picks another
    // or "Detect automatically" (#205). The one recommended engine for all 14 (#202, Max 2026-12-10, option B): its accuracy is about
    // Ultra's or better in 13 of them (docs/benchmarks/2026-12-cohere-transcribe-2.md), behind Qwen3-ASR in
    // Chinese, at about Ultra's speed on a Pixel 6a. Live partials re-decode the utterance in progress, and its
    // encoder's cost grows with the audio, so each partial decodes only what this phone gets through in
    // COHERE_PARTIAL_BUDGET_MS (#201). Files and tag: tools/cohere2/PACKAGING.md.
    private val cohere2Nano = githubRelease(ENGINES_REPO, "v24").let { base ->
        SttEngineDescriptor(
            id = COHERE_2_NANO,
            displayName = "Cohere Transcribe 2 Nano",
            description = R.string.engine_desc_cohere_2_nano,
            family = EngineFamily.COHERE_TRANSCRIBE,
            languages = COHERE_LANGUAGES,
            licenseId = "Apache-2.0",
            licenseKey = COHERE_2_NANO,
            partialBudgetMs = COHERE_PARTIAL_BUDGET_MS,
            languageOptions = LanguageOptions(
                listOf(LanguageOptions.AUTO) + COHERE_LANGUAGES,
                LanguageOptions.AUTO,
                setBonus = COHERE_NANO_LANGUAGE_BONUS,
            ),
            files = listOf(
                asset(FileRole.ENCODER, base, COHERE_2_NANO, "encoder.onnx", "03ab166485e64e0a492bd69439e30df1064cbc71a87f298dee5a367dbc9d9893", 267_999_222L),
                asset(FileRole.DECODER, base, COHERE_2_NANO, "decoder.onnx", "037de299bc7f69d36ccefa0c01eb034f086478b4f6361d528113df91fdb5a7f6", 152_201_422L),
                asset(FileRole.TOKENS, base, COHERE_2_NANO, "tokens.txt", "21ab6cd6f8e45f78021764f2e904e66434ff3a82508463a7f0a218eada320899", 207_432L),
            ),
        )
    }

    /**
     * Max's switch for Cohere Transcribe 2.0 (the 2B) on phones (#202): still open, so off. Off, release
     * builds don't know the engine and debug builds keep it as a candidate ([DebugEngines]). To offer it,
     * set this true, then follow the tests that fail: `tools/release/engine-urls.txt` gains its five
     * files, NOTICE.md its component (the in-app licence follows this switch in [app.marmalade.stt.data.LicenseCatalog]), the
     * recommender snapshot a [EngineRecommender.RULES_VERSION] bump if anything changed; and its files
     * must be on the engines repo (release v20, Max's yes). It is listed only on phones with
     * [COHERE_2_MIN_TOTAL_MEM_BYTES] of RAM and never recommended ([EngineRecommender.NOT_RECOMMENDED]).
     */
    const val OFFER_COHERE_2 = false

    /**
     * The 2B's RAM gate ([SttEngineDescriptor.minTotalMemBytes]): 8 GB phones (Max's proposal, #202), so
     * the Pixel 8a yes and the Pixel 6a no. Phones report a little under their nominal size (a Pixel 6a's
     * 6 GB is 5.47 GiB), so 7 GiB splits 8 GB phones from 6 GB ones. On a Pixel 6a it needed 3.3 GB of its
     * own and took 4x Ultra's decode time (#199).
     */
    const val COHERE_2_MIN_TOTAL_MEM_BYTES = 7L * 1024 * 1024 * 1024

    // The 2B (CohereLabs/cohere-transcribe-2.0 at 48365bd7), the same recipe as the Nano. Its int8 encoder's
    // 2.25 GB of weights are split in two files under GitHub's 2 GiB asset limit
    // (tools/cohere2/shard_external.py); ONNX Runtime opens them by the names the graph records.
    internal val cohere2: SttEngineDescriptor = githubRelease(ENGINES_REPO, "v20").let { base ->
        cohere2Nano.copy(
            id = COHERE_2,
            displayName = "Cohere Transcribe 2",
            description = R.string.engine_desc_cohere_2,
            licenseKey = COHERE_2,
            // The Nano's bonuses are the Nano's: the 2B's lean on noise isn't measured (#247).
            languageOptions = cohere2Nano.languageOptions?.copy(setBonus = emptyMap()),
            minTotalMemBytes = COHERE_2_MIN_TOTAL_MEM_BYTES,
            files = listOf(
                asset(FileRole.ENCODER, base, COHERE_2, "encoder.onnx", "76074ccd0e7757d39f47d6bd894114fcde554b15d7fe00e2a5227b6ab11c2f4d", 1_274_396L),
                asset(FileRole.EXTERNAL_DATA, base, COHERE_2, "encoder.onnx.data", "dbc97ae7f587fe5405f8359ccecdfaf4f425925677ed91cbcf584cd424fcd10c", 1_899_880_448L),
                asset(FileRole.EXTERNAL_DATA, base, COHERE_2, "encoder.onnx.data1", "658d54d83708199e5bb26808dcc88dc3ac4b3934fc17d9e5994a3445b0e8e160", 348_438_528L),
                asset(FileRole.DECODER, base, COHERE_2, "decoder.onnx", "f891237e171f52e616073bbcd10081f02efac373b362abff06842349ba57b26d", 218_406_018L),
                asset(FileRole.TOKENS, base, COHERE_2, "tokens.txt", "21ab6cd6f8e45f78021764f2e904e66434ff3a82508463a7f0a218eada320899", 207_432L),
            ),
        )
    }

    val engines: List<SttEngineDescriptor> = listOf(
        // ---- User engines, everyday first ----------------------------------------
        // Moondream's post-trained Parakeet v3 (#25): v3's graph and vocabulary with Moondream's
        // weights, converted by tools/parakeet-ultra/convert.py and hosted on ENGINES_REPO (#39).
        // The main engine (#45). v3 returned empty text when >= 0.3 s of silence came right before
        // an abrupt, mid-word start (#15); Ultra never did on the same clips (#25). Before changing
        // the offline pre-roll, run `python -m asrbench.regress` (tools/asr-bench).
        // v1 holds our int8 conversion; v15 (#119) the 4-bit encoder that replaced it.
        githubRelease(ENGINES_REPO, "v1").let { base ->
            SttEngineDescriptor(
                id = PARAKEET_ULTRA,
                displayName = "Parakeet Ultra",
                description = R.string.engine_desc_parakeet_ultra,
                family = EngineFamily.NEMO_TRANSDUCER,
                languages = listOf("mul"),
                licenseId = "CC-BY-4.0",
                licenseKey = "parakeet-ultra",
                unkIsFinalSigma = true,
                files = listOf(
                    asset(FileRole.ENCODER, base, PARAKEET_ULTRA, "encoder.int8.onnx", "7ef3ca4ffb49d60d4faa757b2930c8cec9927e73c24f6155d5b23a00229a7ed6", 652_282_526L),
                    asset(FileRole.DECODER, base, PARAKEET_ULTRA, "decoder.int8.onnx", "1fab98fe6c12aded87d2da66272cc9e148d0a0044ce3850a12fe56302ec4a922", 11_845_274L),
                    asset(FileRole.JOINER, base, PARAKEET_ULTRA, "joiner.int8.onnx", "8ba94c6919c17a6bd27368fb89533628a72ffc81d4acedebf3cdcb2cae331dbb", 6_355_277L),
                    // Parakeet v3's vocabulary, unchanged.
                    asset(FileRole.TOKENS, base, PARAKEET_ULTRA, "tokens.txt", "d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d", 93_939L),
                ),
            )
        }.let { int8 ->
            // The encoder's 265 linear layers as symmetric 4-bit MatMulNBits in blocks of 32, scales
            // weighted by calibration audio (tools/quant4: quant4.py --block 32 --imatrix), with v1's
            // decoder, joiner and tokens (#119, Max 2026-10-24). More accurate than the int8 encoder
            // (FLEURS in the other 24 languages 16.8 -> 13.4 WER, English 5.3 -> 4.8), 402 instead of
            // 671 MB, 0.94x its decode time on a Pixel 6a: docs/benchmarks/2026-10-4bit.md (#114).
            // Without ORT's thread spinning its live-session Finals come as soon as int8 Ultra's or sooner;
            // with it, up to 1.24x later. Phones with the int8 files keep running them until the user
            // takes the update the Engines tab offers.
            int8.replacingFiles(
                githubRelease(ENGINES_REPO, "v15").let { base ->
                    listOf(
                        asset(FileRole.ENCODER, base, PARAKEET_ULTRA, "encoder.q4.onnx", "e92dbb55a9620d8fac62e6cdea5e46e9aa142bc59fbdc28c26f2d34c15f11003", 383_757_142L),
                    )
                } + int8.files.filter { it.role != FileRole.ENCODER },
                updateLabel = R.string.engine_update_parakeet_ultra,
            ).copy(ortTuning = OrtTuning(spinning = false))
        },
        // The one recommended engine for its 14 languages (#202); the Engines tab shows it first there.
        cohere2Nano,
        // The TDT head of NVIDIA's TDT_CTC 110M, the small option (#25, #27). Its CTC head (another
        // k2-fsa export) was behind on every host set at the same speed (#25). Its source: see the object's doc.
        githubRelease(ENGINES_REPO, "v2").let { base ->
            SttEngineDescriptor(
                id = PARAKEET_110M,
                displayName = "Parakeet 110M",
                description = R.string.engine_desc_parakeet_110m,
                family = EngineFamily.NEMO_TRANSDUCER,
                languages = listOf("en"),
                licenseId = "CC-BY-4.0",
                licenseKey = "parakeet-tdt_ctc-110m",
                files = listOf(
                    asset(FileRole.ENCODER, base, PARAKEET_110M, "encoder.int8.onnx", "0f35509ddeb9b39002fb077d979a9fe74f06eb0bc4dd5c34f512f82e5111d657", 131_113_202L),
                    asset(FileRole.DECODER, base, PARAKEET_110M, "decoder.int8.onnx", "f7c331c5504c2e593c76ed22b728e3f554af6c4a383dde862e719ced08b1da19", 3_955_863L),
                    asset(FileRole.JOINER, base, PARAKEET_110M, "joiner.int8.onnx", "bf7dff69e9f2cdbe9943d70da358f38b361c115ba0105bae7e908e0d6ec782f6", 1_411_403L),
                    asset(FileRole.TOKENS, base, PARAKEET_110M, "tokens.txt", "450e56bd2f036fe5b6aa821865838cc5aa9d8b0106134ce9a9ba0664abe6cd10", 9_953L),
                ),
            )
        }.replacingFiles(
            // Pre-optimised ONNX Runtime files (#78): the same graphs, loading 31-37 % faster on a Pixel 6a.
            githubRelease(ENGINES_REPO, "v9").let { base ->
                listOf(
                    asset(FileRole.ENCODER, base, PARAKEET_110M, "encoder.int8.ort", "fe0bab3304a93108bea8f5a63b64f4b422679a95da815ec400ecb4fd704a404f", 131_508_352L),
                    asset(FileRole.DECODER, base, PARAKEET_110M, "decoder.int8.ort", "6486b1f9ba5555985e1dd5c1c61a17c7267a73054116676b367ca4d30a15fe5a", 3_962_088L),
                    asset(FileRole.JOINER, base, PARAKEET_110M, "joiner.int8.ort", "87ac4bf5573c73887d33d1c1532451f328597d79b3e63c4874e2baae6d187bb2", 1_418_128L),
                    asset(FileRole.TOKENS, base, PARAKEET_110M, "tokens.txt", "450e56bd2f036fe5b6aa821865838cc5aa9d8b0106134ce9a9ba0664abe6cd10", 9_953L),
                )
            },
        ),
        // NVIDIA's Japanese Parakeet, the Japanese engine (#60): the most accurate on real Japanese
        // speech at about Ultra's cost, a tenth of turbo's (docs/benchmarks/2026-10-japanese.md, #52).
        // k2-fsa exports only its CTC branch. Trained on ReazonSpeech (Japanese TV), which Max
        // accepted on 2026-10-03 (docs/model-reviews/reazonspeech-japanese.md).
        githubRelease(ENGINES_REPO, "v3").let { base ->
            SttEngineDescriptor(
                id = PARAKEET_JA,
                displayName = "Parakeet Japanese",
                description = R.string.engine_desc_parakeet_ja,
                family = EngineFamily.NEMO_CTC,
                languages = listOf("ja"),
                licenseId = "CC-BY-4.0",
                licenseKey = "parakeet-tdt_ctc-0.6b-ja",
                // Its vocabulary has Latin only as lower-case letters, and it writes 「うん」
                // for the noise before speech in 28 of 200 FLEURS-ja clips (#60).
                lowerCaseLatin = true,
                preSpeechPhantom = "うん",
                files = listOf(
                    asset(FileRole.ENCODER, base, PARAKEET_JA, "model.int8.onnx", "3addd00ef5bd1742078389e540b77394e4a508bdf2f4c9ad1b4a76d93e76598e", 655_542_604L),
                    asset(FileRole.TOKENS, base, PARAKEET_JA, "tokens.txt", "732f64c53909f2620c713f4106b487d92e6f54a6915b3cd3d1dbd32f9f4f392a", 28_557L),
                ),
            )
        },
        githubRelease(ENGINES_REPO, "v4").let { base ->
            SttEngineDescriptor(
                id = CANARY_180M,
                displayName = "Canary 180M Flash",
                description = R.string.engine_desc_canary_180m,
                family = EngineFamily.CANARY,
                languages = listOf("en", "es", "de", "fr"),
                licenseId = "CC-BY-4.0",
                licenseKey = "canary-180m-flash",
                languageOptions = LanguageOptions(listOf("en", "es", "de", "fr"), "en"),
                files = listOf(
                    asset(FileRole.ENCODER, base, CANARY_180M, "encoder.int8.onnx", "7a75b4e2a5857a6dcc0819503bbe3fad66943db4a3ccf21d3f27c633667d303f", 132_678_643L),
                    asset(FileRole.DECODER, base, CANARY_180M, "decoder.int8.onnx", "e41a2ab9c0c2fe81a1e8ade5a45fb02a74bc4db7d1f91b89a54a25e2cf79cba2", 74_437_848L),
                    asset(FileRole.TOKENS, base, CANARY_180M, "tokens.txt", "2dae6fc7815f9640645e0c765522b278ee0cef49b482d91f6913e334628d3e77", 53_555L),
                ),
            )
        }.replacingFiles(
            // k2-fsa's files with the decoder's cross-attention keys and values computed once per utterance
            // in the encoder and an int8 output projection (tools/canary-1b-v2/cross_kv.py --logits int8,
            // #117; sherpa patch 0011 reads them): docs/benchmarks/2026-10-canary-decoder-speed.md. Phones
            // holding v4's files keep running them (0011 loads both).
            githubRelease(ENGINES_REPO, "v13").let { base ->
                listOf(
                    asset(FileRole.ENCODER, base, CANARY_180M, "encoder.kv.int8.onnx", "8f01c71c1ba938227e67a960d8da221a2fd99a084a2fd0aef25c532ad99b34c5", 141_187_689L),
                    asset(FileRole.DECODER, base, CANARY_180M, "decoder.kv.int8.onnx", "7e338b6178851066a87338402556cc39722f30b13bcb8cc2b2c978c8642e9ea9", 65_911_312L),
                    asset(FileRole.TOKENS, base, CANARY_180M, "tokens.txt", "2dae6fc7815f9640645e0c765522b278ee0cef49b482d91f6913e334628d3e77", 53_555L),
                )
            },
        ),
        // NVIDIA's 1B Canary for its 25 European languages (#112, Max 2026-10-24), recommended where
        // it clearly beats Ultra (EngineRecommender.CANARY_1B_V2_RECOMMENDED, 10 since #261), on phones that
        // carry it: docs/benchmarks/2026-10-canary-1b-v2.md (#109). Our conversion: the encoder's linear
        // layers 4-bit, calibrated (tools/quant4, blocks of 32, #114, Max 2026-10-24), from
        // tools/canary-1b-v2/export.py's fp32 export; the decoder int8 as k2-fsa's 180M recipe. Its 21
        // languages beyond en/es/de/fr need sherpa patch 0008, and NeMo's decoder positions patch 0009
        // (#111). Its vocabulary has no final sigma. Since #117 the decoder's cross-attention keys and
        // values are computed once per utterance in the encoder and its output projection is int8
        // (tools/canary-1b-v2/cross_kv.py --logits int8; sherpa patch 0011).
        githubRelease(ENGINES_REPO, "v14").let { base ->
            SttEngineDescriptor(
                id = CANARY_1B_V2,
                displayName = "Canary 1B v2",
                description = R.string.engine_desc_canary_1b_v2,
                family = EngineFamily.CANARY,
                languages = listOf("mul"),
                licenseId = "CC-BY-4.0",
                licenseKey = "canary-1b-v2",
                languageOptions = LanguageOptions(EngineLanguages.EUROPEAN_25.sorted(), "en", CANARY_1B_V2_LANGUAGE_BONUS),
                unkIsFinalSigma = true,
                files = listOf(
                    asset(FileRole.ENCODER, base, CANARY_1B_V2, "encoder.kv.q4.onnx", "5f192f972dbcfcb19f41eaf65cfc5ae4161ddc117c7170cc661ef6a631ec010d", 529_955_468L),
                    asset(FileRole.DECODER, base, CANARY_1B_V2, "decoder.kv.int8.onnx", "5aeae1bbbe18df605d89e0c9220f299a8f13e7df6c78e8eeed5f4540c89108d0", 136_043_113L),
                    asset(FileRole.TOKENS, base, CANARY_1B_V2, "tokens.txt", "2c9efe6104fd29522ea27ce0e3aef5d37c690af4e5a4232e643e23ca403ffea3", 208_022L),
                ),
            )
        },
        // NVIDIA's multilingual streaming model, kept for Hindi, Arabic and Vietnamese only (Max,
        // 2026-10-02, #37: docs/benchmarks/2026-10-nemotron-decision.md); Whisper turbo beats it on the
        // rest. sherpa-onnx fixes the chunk at export: this is the 1120 ms export, as accurate as the
        // 560 ms one or better on every set and about 40 % cheaper to run. The 320 ms (#45) and 560 ms
        // (#37) exports left the app.
        githubRelease(ENGINES_REPO, "v5").let { base ->
            SttEngineDescriptor(
                id = NEMOTRON_35_1120MS,
                displayName = "Nemotron 3.5",
                description = R.string.engine_desc_nemotron_35,
                family = EngineFamily.STREAMING_TRANSDUCER,
                languages = listOf("mul"),
                licenseId = "OpenMDW-1.1",
                licenseKey = "nemotron-3.5-asr-streaming",
                languageOptions = LanguageOptions(NEMOTRON_35_HINTS, LanguageOptions.AUTO),
                chunkMs = 1120,
                files = listOf(
                    asset(FileRole.ENCODER, base, NEMOTRON_35_1120MS, "encoder.int8.onnx", "2fff2166acaa535bd969fb223c1f0783d71029f143cb298bc54c2afe85abf772", 657_601_521L),
                    asset(FileRole.DECODER, base, NEMOTRON_35_1120MS, "decoder.int8.onnx", "19f9c98fc6d0a2c33a65a43b36fdb2e914c26c0aa9764be3aebc502a1e982fb0", 14_978_075L),
                    asset(FileRole.JOINER, base, NEMOTRON_35_1120MS, "joiner.int8.onnx", "4101c7c679a0bc30483794b27a059e34e79232aa2068d78d51231a22c8b0d7ce", 9_504_438L),
                    asset(FileRole.TOKENS, base, NEMOTRON_35_1120MS, "tokens.txt", "729cc103155bafa785f9cd45746cd41cabe97eab7182fc04d594129587958f8a", 131_440L),
                ),
            )
        }.replacingFiles(
            // Pre-optimised ONNX Runtime files (#78): the same graphs, loading 24-50 % faster on a Pixel 6a.
            githubRelease(ENGINES_REPO, "v10").let { base ->
                listOf(
                    asset(FileRole.ENCODER, base, NEMOTRON_35_1120MS, "encoder.int8.ort", "804929d57aa6a661fee7ff9ea6eeecb4c544b995cc40c1338b496c4931737eb6", 657_662_096L),
                    asset(FileRole.DECODER, base, NEMOTRON_35_1120MS, "decoder.int8.ort", "6159f5af06499469a32d47e57115a8de37e4708c5e9ed61bf694926df50b3571", 14_986_960L),
                    asset(FileRole.JOINER, base, NEMOTRON_35_1120MS, "joiner.int8.ort", "9cf237a2533855cb987b1d4a4d12379834cd1749c25e6d63bbac353c7a7bd3df", 9_511_160L),
                    asset(FileRole.TOKENS, base, NEMOTRON_35_1120MS, "tokens.txt", "729cc103155bafa785f9cd45746cd41cabe97eab7182fc04d594129587958f8a", 131_440L),
                )
            },
        ),
        // For the languages nothing above covers (#45).
        githubRelease(ENGINES_REPO, "v6").let { base ->
            SttEngineDescriptor(
                id = WHISPER_TURBO,
                displayName = "Whisper Large v3 Turbo",
                description = R.string.engine_desc_whisper_turbo,
                family = EngineFamily.WHISPER,
                languages = listOf("mul"),
                licenseId = "MIT",
                licenseKey = "openai-whisper",
                // Turbo's decoder is too slow to re-run five times a second.
                livePartials = false,
                languageOptions = LanguageOptions(WHISPER_TURBO_HINTS, LanguageOptions.AUTO),
                files = listOf(
                    asset(FileRole.ENCODER, base, WHISPER_TURBO, "turbo-encoder.int8.onnx", "b02dcdf54f348741e93fe732b67d933c8dcb6735655f710640143081db38878b", 674_716_297L),
                    asset(FileRole.DECODER, base, WHISPER_TURBO, "turbo-decoder.int8.onnx", "20accd02388482eb3a46bd615631adfdc85e1eb2c7db9ea3f02a40ffe6b81547", 361_080_764L),
                    asset(FileRole.TOKENS, base, WHISPER_TURBO, "turbo-tokens.txt", "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126", 816_730L),
                ),
            )
        },

        // ---- Developer engines: IBM, retired (#240) ---------------------------------
        // The community int8 export (#26 checked its hash, WER and speed against our own export,
        // `tools/asr-bench/granite/export_onnx.py`): Apache-2.0, with its conversion scripts.
        // Retired (#230's audit, Max's ruling 16): a benchmark reference whose English the Nano and Ultra
        // match, on a pipeline of its own (GraniteTranscriber). Phones that have it keep it; no new downloads.
        githubRelease(ENGINES_REPO, "v7").let { base ->
            SttEngineDescriptor(
                id = GRANITE,
                displayName = "Granite Speech",
                description = R.string.engine_desc_granite,
                family = EngineFamily.GRANITE_CTC,
                languages = listOf("en"),
                licenseId = "Apache-2.0",
                licenseKey = "granite-speech-5.0-470m-turboctc",
                developer = true,
                retired = true,
                files = listOf(
                    asset(FileRole.ENCODER, base, GRANITE, "model_int8.onnx", "8173a50ea67f864801971a40622a2e5c7d62fd230912bde94b745f92c74d60e9", 551_294_349L),
                    asset(FileRole.TOKENS, base, GRANITE, "tokenizer.json", "3ee80b02f0119a040a70eb909c20fac8271c173d7e71d195a3b35f77780061e6", 1_137_492L),
                ),
            )
        },

        // ---- Qwen: a user engine for its 30 languages (#88), recommended for Thai (#261) ----
        githubRelease(ENGINES_REPO, "v8").let { base ->
            SttEngineDescriptor(
                id = QWEN3,
                displayName = "Qwen3-ASR",
                description = R.string.engine_desc_qwen3,
                family = EngineFamily.QWEN3_ASR,
                languages = listOf("mul"),
                licenseId = "Apache-2.0",
                licenseKey = "qwen3-asr-0.6b",
                livePartials = false,
                languageOptions = LanguageOptions(QWEN3_HINTS, LanguageOptions.AUTO),
                files = listOf(
                    asset(FileRole.CONV_FRONTEND, base, QWEN3, "conv_frontend.onnx", "d22dc4423e0940e49884e903d2ea2f7e5567c14fc1aed97e4e26d6b8f208ef9e", 44_148_281L),
                    asset(FileRole.ENCODER, base, QWEN3, "encoder.int8.onnx", "60748d3e6744a57c9c91e1b17424a6c2990567e8adceb0783940c03ed98fa9d9", 182_491_662L),
                    asset(FileRole.DECODER, base, QWEN3, "decoder.int8.onnx", "4f6885be5959ae26af3089d38ee7972c5fafbeeb1cf8d5e76eab6d8b61ca5771", 755_914_231L),
                    asset(FileRole.TOKENIZER_VOCAB, base, QWEN3, "vocab.json", "ca10d7e9fb3ed18575dd1e277a2579c16d108e32f27439684afa0e10b1440910", 2_776_833L),
                    asset(FileRole.TOKENIZER_MERGES, base, QWEN3, "merges.txt", "8831e4f1a044471340f7c0a83d7bd71306a5b867e95fd870f74d0c5308a904d5", 1_671_853L),
                    asset(FileRole.TOKENIZER_CONFIG, base, QWEN3, "tokenizer_config.json", "4942d005604266809309cabc9f4e9cb89ce855d59b14681fdc0e1cc62ea26c4c", 12_487L),
                ),
            )
        }.replacingFiles(
            // Pre-optimised ONNX Runtime files (#78): the same graphs, loading 20 % faster on a Pixel 6a.
            githubRelease(ENGINES_REPO, "v11").let { base ->
                listOf(
                    asset(FileRole.CONV_FRONTEND, base, QWEN3, "conv_frontend.ort", "a4e120496b7b66f452303121def15c3204c4042af2523e08dad7486fec216f71", 44_167_416L),
                    asset(FileRole.ENCODER, base, QWEN3, "encoder.int8.ort", "3cbaab59db7ec7900a57aee077fd9213fa48624ca8205bfba289ba76740bd750", 182_684_104L),
                    asset(FileRole.DECODER, base, QWEN3, "decoder.int8.ort", "2c56875df87054decd46e08eff5f46920960c989ddeb641becd6809d34392cff", 756_556_392L),
                    asset(FileRole.TOKENIZER_VOCAB, base, QWEN3, "vocab.json", "ca10d7e9fb3ed18575dd1e277a2579c16d108e32f27439684afa0e10b1440910", 2_776_833L),
                    asset(FileRole.TOKENIZER_MERGES, base, QWEN3, "merges.txt", "8831e4f1a044471340f7c0a83d7bd71306a5b867e95fd870f74d0c5308a904d5", 1_671_853L),
                    asset(FileRole.TOKENIZER_CONFIG, base, QWEN3, "tokenizer_config.json", "4942d005604266809309cabc9f4e9cb89ce855d59b14681fdc0e1cc62ea26c4c", 12_487L),
                )
            },
        ),

        // ---- Omnilingual ASR: the languages nothing else covers, and four over turbo (#184, Max's A1) ----
        // Meta's Omnilingual ASR 300M CTC v2 (Apache-2.0), k2-fsa's int8 sherpa-onnx export: the two files of
        // sherpa-onnx-omnilingual-asr-1600-languages-300M-ctc-v2-int8-2026-02-05.tar.bz2 (sherpa-onnx's
        // `asr-models` GitHub release, the only place k2-fsa publishes it), extracted and re-hosted byte for
        // byte. 1,600+ languages but offered only where it was measured to help
        // (EngineLanguages.OMNILINGUAL): no language option, lower case, no punctuation, numbers in words;
        // in close language pairs some texts come out in the neighbour's script, which the cleanup maps back
        // ([SttEngineDescriptor.foldsIndicScripts]). docs/benchmarks/2026-11-omnilingual-engine.md (#180).
        githubRelease(ENGINES_REPO, "v17").let { base ->
            SttEngineDescriptor(
                id = OMNILINGUAL,
                displayName = "Omnilingual ASR",
                description = R.string.engine_desc_omnilingual,
                family = EngineFamily.OMNILINGUAL_CTC,
                languages = listOf("mul"),
                licenseId = "Apache-2.0",
                licenseKey = "omnilingual-asr-300m",
                foldsIndicScripts = true,
                files = listOf(
                    asset(FileRole.ENCODER, base, OMNILINGUAL, "model.int8.onnx", "e3042b2f3b3ef0af2211bf99d2b4bf94a21f5ac0e9898827e7dd6d003a860e91", 365_841_453L),
                    asset(FileRole.TOKENS, base, OMNILINGUAL, "tokens.txt", "7d99997ef207ff14c2cfe825f2aa037528ea250113cc3c6392bfe49326884ba6", 90_630L),
                ),
            )
        },

        // ---- GigaAM: Russian, and the languages of Central Asia and the Caucasus (#208, GitHub #24) ----
        // Sber's GigaAM (salute-developers/GigaAM, MIT, "Copyright (c) 2026 Giga"): Zapformer encoders with an
        // RNN-T head, our int8 export of the e2e head (cased, punctuated; tools/gigaam/export.py), run by sherpa-onnx
        // v1.13.8 unpatched as a GigaAM NeMo transducer (the encoder's `is_giga_am` metadata). Offline, with live
        // partials as for Ultra. docs/benchmarks/2026-12-gigaam.md (#207): FLEURS WER 3.8 in Russian against Ultra's
        // 6.4, at half Ultra's decode time on a Pixel 6a.
        githubRelease(ENGINES_REPO, "v22").let { base ->
            SttEngineDescriptor(
                id = GIGAAM_V4,
                displayName = "GigaAM v4",
                description = R.string.engine_desc_gigaam_v4,
                family = EngineFamily.NEMO_TRANSDUCER,
                languages = listOf("ru", "en"),
                licenseId = "MIT",
                licenseKey = "gigaam",
                trimsTrailingQuiet = true,
                files = listOf(
                    asset(FileRole.ENCODER, base, GIGAAM_V4, "encoder.int8.onnx", "a145051019e8a69590f84deba3c957aef3730ccdbead8024eb820610dcd15e89", 240_076_304L),
                    asset(FileRole.DECODER, base, GIGAAM_V4, "decoder.int8.onnx", "983746f279073a3da09d397564f64e08c09ad9939298f656cbe0340f711f3177", 1_159_410L),
                    asset(FileRole.JOINER, base, GIGAAM_V4, "joiner.int8.onnx", "a3746e1aa426631cd39a5ab48d4e297a966067d306889ff338d131ca1ce2b27e", 696_278L),
                    asset(FileRole.TOKENS, base, GIGAAM_V4, "tokens.txt", "4af4f59269ff664ea6a55838b12fa0cb5e07bd5e019202b4d38b3fbc9275e923", 9_982L),
                ),
            )
        },
        // GigaAM-Multilingual-v2: 21 languages, offered for the nine #207 measured it far ahead in
        // (EngineLanguages.GIGAAM_MULTILINGUAL). Its encoder takes a language vector, which the int8 graph carries
        // as an initializer sherpa doesn't feed, set to the "auto" slot in encoder.int8.onnx and to one language in
        // each encoder.<code>.int8.onnx (FileRole.LANGUAGE_ENCODER), all graphs naming one weights file
        // (FileRole.EXTERNAL_DATA), which ONNX Runtime finds next to them. #208: on auto, short Uzbek phrases came
        // out in Cyrillic 29 times in 697, against 0 with Uzbek set (docs/benchmarks/2026-12-gigaam.md), so the
        // nine languages are hints and the phone's language is the default, as for Cohere's Nano (#205).
        githubRelease(ENGINES_REPO, "v23").let { base ->
            SttEngineDescriptor(
                id = GIGAAM_MULTILINGUAL,
                displayName = "GigaAM Multilingual",
                description = R.string.engine_desc_gigaam_multilingual,
                family = EngineFamily.NEMO_TRANSDUCER,
                languages = listOf(
                    "kk", "ky", "uz", "be", "tg", "az", "hy", "ka", "ru", "en", "fr", "es", "ba", "ro", "tk", "de", "it",
                    "nl", "pl", "pt", "tt",
                ),
                licenseId = "MIT",
                licenseKey = "gigaam",
                trimsTrailingQuiet = true,
                languageOptions = LanguageOptions(
                    listOf(LanguageOptions.AUTO) + EngineLanguages.GIGAAM_MULTILINGUAL,
                    LanguageOptions.AUTO,
                ),
                files = listOf(
                    asset(FileRole.ENCODER, base, GIGAAM_MULTILINGUAL, "encoder.int8.onnx", "5114ca00f92e86077edb812cc0f3f56ce02e17c2e266a8548183c8856fd32cf5", 2_975_800L),
                    asset(FileRole.LANGUAGE_ENCODER, base, GIGAAM_MULTILINGUAL, "encoder.kk.int8.onnx", "66009907ff2323dd0d590c9a0897c52af56447078ce205dbdbb69f9c3458d886", 2_975_800L),
                    asset(FileRole.LANGUAGE_ENCODER, base, GIGAAM_MULTILINGUAL, "encoder.ky.int8.onnx", "f7718d5aa5fe8b9c8f88642d20a7045ebfc3454d183e0d43c8a2cf4b80f3207d", 2_975_800L),
                    asset(FileRole.LANGUAGE_ENCODER, base, GIGAAM_MULTILINGUAL, "encoder.uz.int8.onnx", "d665df954d0ae3cc996c07fbee0a2e90464d0bf4adf7349e9febce9ea7648b65", 2_975_800L),
                    asset(FileRole.LANGUAGE_ENCODER, base, GIGAAM_MULTILINGUAL, "encoder.be.int8.onnx", "8210ae99512f4f2d3d373f818fa64aad0f76500013b2f276d0810d67e245e621", 2_975_800L),
                    asset(FileRole.LANGUAGE_ENCODER, base, GIGAAM_MULTILINGUAL, "encoder.tg.int8.onnx", "465498298376a1db7eac75308c6ffd8351bd46297b39e8152777a5809cebed05", 2_975_800L),
                    asset(FileRole.LANGUAGE_ENCODER, base, GIGAAM_MULTILINGUAL, "encoder.az.int8.onnx", "cf2204bfa9adcbb6d431abff144fe77a4c6d5a3a0561c003ed4b29d1052997ec", 2_975_800L),
                    asset(FileRole.LANGUAGE_ENCODER, base, GIGAAM_MULTILINGUAL, "encoder.hy.int8.onnx", "4bac53787d01e39328c21e68b798863f9e189b3e426b723ae001f1bab5e8c87e", 2_975_800L),
                    asset(FileRole.LANGUAGE_ENCODER, base, GIGAAM_MULTILINGUAL, "encoder.ka.int8.onnx", "7866683e69dcbef4ba82e2ed8d0c65b41c30f66227f80248a8330bf9ed37de27", 2_975_800L),
                    asset(FileRole.LANGUAGE_ENCODER, base, GIGAAM_MULTILINGUAL, "encoder.ru.int8.onnx", "88a9cb94919f28399b49c641d771103c87673702c20b18536287e9b39f1781b6", 2_975_800L),
                    asset(FileRole.EXTERNAL_DATA, base, GIGAAM_MULTILINGUAL, "encoder.int8.weights", "7388e251ab0f2ac7cd9f309ce35f3a050f7233b6bf68d3d9ca5eba1d296f2233", 775_085_056L),
                    asset(FileRole.DECODER, base, GIGAAM_MULTILINGUAL, "decoder.int8.onnx", "98bc2d2f0e2a303eb37ec1e1d4e3289dd4e7ec5bb61210a54b43ee8685ad0ed5", 2_120_052L),
                    asset(FileRole.JOINER, base, GIGAAM_MULTILINGUAL, "joiner.int8.onnx", "3eac418ce92bacd974da2c82ebff913d01a85a68de43147ea3b11c78ad0dbe22", 1_765_856L),
                    asset(FileRole.TOKENS, base, GIGAAM_MULTILINGUAL, "tokens.txt", "0d6873073f5ba056dcd2ecd57654f27ff84c2474c7b399b6d39a9dfecdf533f1", 40_401L),
                ),
            )
        },

        // ---- X-ASR zh-en: the Chinese engine (#234, Max 2026-12-19; #206) ----
        // GilgameshWind's X-ASR-zh-en (Apache-2.0, card and GitHub; no LICENSE file on HF): an icefall cache-aware
        // streaming Zipformer2 transducer for Chinese and English, its authors' 960 ms export (HF commit 689ff18c,
        // fp32 only) in our int8 copy (tools/asr-bench/int8_206.py: dynamic MatMul QInt8, metadata kept). sherpa
        // reads the model type from the ONNX metadata (a Zipformer2, not Nemotron's NeMo export). Writes commas (with a space after
        // each, which the cleanup drops, #234) and casing, almost never a full stop, numbers as characters.
        // docs/benchmarks/2026-12-chinese-candidates.md: FLEURS-zh CER without numbers 6.9 (Qwen3-ASR 6.6, not
        // significant; Cohere Nano 8.3), AISHELL-1 3.8; on a Pixel 6a its Final 1.5 s after speech at any length
        // (Qwen3 4-28 s) in 240 MB of its own. Offered for Chinese only (its English is unmeasured).
        githubRelease(ENGINES_REPO, "v25").let { base ->
            SttEngineDescriptor(
                id = XASR_ZH_EN,
                displayName = "X-ASR",
                description = R.string.engine_desc_xasr,
                family = EngineFamily.STREAMING_TRANSDUCER,
                languages = listOf("zh", "en"),
                licenseId = "Apache-2.0",
                licenseKey = "x-asr-zh-en",
                chunkMs = 960,
                files = listOf(
                    asset(FileRole.ENCODER, base, XASR_ZH_EN, "encoder-960ms.onnx", "ef5189e4971ef590ec38331d55319d7f9f4e92045840bbaaef28e6abbf2b7a13", 154_891_398L),
                    asset(FileRole.DECODER, base, XASR_ZH_EN, "decoder-960ms.onnx", "e8cc7b0f3ab24e28d6cd02be76d06d5a396236202654ab1802547b25445fa1af", 10_524_352L),
                    asset(FileRole.JOINER, base, XASR_ZH_EN, "joiner-960ms.onnx", "c0815405d1721f5b4e54998d1d12fb1bb3543639d830ce350edbc00c930b61f8", 2_581_422L),
                    asset(FileRole.TOKENS, base, XASR_ZH_EN, "tokens.txt", "b818a60878b9aae978cbb8ad594acbd403d76d1af2e31ef4197c84e2dbdba27c", 58_806L),
                ),
            )
        },

        // ---- kulak: the Turkish engine on every phone (#259, Max 2026-12-20; #245) ----
        // ufak AI's ufakzeka-kulak (Apache-2.0): a 31.6M FastConformer TDT trained from scratch on Turkish, its
        // own sherpa-onnx int8 export (sherpa-onnx-tdt/ at HF commit 886194bb) re-hosted byte for byte. Offline,
        // per VAD segment as Parakeet, with live partials by re-decoding. Writes casing, full stops, commas and
        // apostrophes, numbers as words (the cleanup's Turkish digits turn most into figures).
        // docs/benchmarks/2026-12-turkish-small.md: FLEURS-tr WER 10.1 against turbo's 7.2 (turbo without the clip
        // the bench's turbo looped on), 0.02x turbo's decode time on a Pixel 6a, 43 MB. Its card applies an input
        // gain of 8 in sherpa-onnx; at the app's levels gains 1-16 are within 0.3 points, so none is applied.
        githubRelease(ENGINES_REPO, "v26").let { base ->
            SttEngineDescriptor(
                id = KULAK_TR,
                displayName = "kulak",
                description = R.string.engine_desc_kulak,
                family = EngineFamily.NEMO_TRANSDUCER,
                languages = listOf("tr"),
                licenseId = "Apache-2.0",
                licenseKey = "ufakzeka-kulak",
                files = listOf(
                    asset(FileRole.ENCODER, base, KULAK_TR, "encoder.int8.onnx", "8b19aa33674fc55ef6a37f01569be19e1b7fed5057ec1bea483c19d3ef07e4ea", 37_776_818L),
                    asset(FileRole.DECODER, base, KULAK_TR, "decoder.int8.onnx", "ef9ae1cc76112970f959da1351b702436ace8a3c94e7631952ba54cb4c806919", 3_955_864L),
                    asset(FileRole.JOINER, base, KULAK_TR, "joiner.int8.onnx", "526499204410eb962dac609aed2140dbeff8d5f7e98037c187d735031ef80664", 1_247_562L),
                    asset(FileRole.TOKENS, base, KULAK_TR, "tokens.txt", "af3092629f214e420ee9a4b563663227cd1998cdd23e1a08a41d489142499c03", 10_138L),
                ),
            )
        },
    ) + listOfNotNull(cohere2.takeIf { OFFER_COHERE_2 }) +
        DebugEngines.listed // debug builds made with -PlistDebugEngines only (#110)

    const val COHERE_2_NANO = "cohere-transcribe-2-nano"
    const val COHERE_2 = "cohere-transcribe-2"
    const val PARAKEET_ULTRA = "parakeet-ultra"
    const val PARAKEET_110M = "parakeet-tdt-110m-en"
    const val PARAKEET_JA = "parakeet-ja"
    const val CANARY_180M = "canary-180m-flash"
    const val CANARY_1B_V2 = "canary-1b-v2"
    const val WHISPER_TURBO = "whisper-turbo"
    const val GRANITE = "granite-speech-5-470m"
    const val QWEN3 = "qwen3-asr-0-6b"
    const val OMNILINGUAL = "omnilingual-300m-ctc-v2"
    const val GIGAAM_V4 = "gigaam-v4-rnnt"
    const val GIGAAM_MULTILINGUAL = "gigaam-multilingual-v2-rnnt"

    /** X-ASR zh-en (#234): the int8 files' id, as the bench harness names them (its plain id is the authors' fp32). */
    const val XASR_ZH_EN = "xasr-zh-en-int8-streaming-960ms"

    /** kulak (#259): ufak AI's Turkish TDT, the id the bench harness gave it in #245. */
    const val KULAK_TR = "kulak-tdt"

    /** Nemotron 3.5 Streaming, the 1120 ms export: the id stored settings use, so it stays. */
    const val NEMOTRON_35_1120MS = "nemotron-3-5-streaming-1120ms"

    /**
     * The engine that runs when nothing else can: no pick stored, or a pick
     * the user can no longer see. Parakeet Ultra, the main engine (#45). The
     * setup guide installs and picks the engine [EngineRecommender] chooses
     * for the phone's language and hardware, which is often not this one.
     */
    val default: SttEngineDescriptor get() = checkNotNull(byId(PARAKEET_ULTRA))

    /** The engine with [id], including debug builds' unlisted candidates ([DebugEngines], #110). */
    fun byId(id: String): SttEngineDescriptor? =
        engines.firstOrNull { it.id == id } ?: DebugEngines.engines.firstOrNull { it.id == id }

    /**
     * This engine with [files] as its download, its files until now kept as
     * [SttEngineDescriptor.previousFiles] (#78), so phones holding them keep
     * running them without a re-download. Appended to an entry when its files
     * change format, the old list left as it was:
     * `githubRelease(ENGINES_REPO, "v1").let { … }.replacingFiles(githubRelease(ENGINES_REPO, "v9").let { base -> listOf(asset(…), …) })`.
     * The new files get a new tag (a published tag's assets are never
     * replaced). Only one previous set is kept: a second change drops the
     * oldest, whose installs then show as outdated and download again. The
     * Engines tab offers the new files to phones running the previous ones
     * (#119), its button labelled [updateLabel] or "Update".
     */
    internal fun SttEngineDescriptor.replacingFiles(files: List<ModelFile>, @StringRes updateLabel: Int? = null): SttEngineDescriptor =
        copy(files = files, previousFiles = this.files, updateLabel = updateLabel)

    /**
     * The engines on offer, the ones a user could download: every user
     * (non-developer) engine, plus the developer engines when [showDeveloper]
     * is on (Settings → Developer engines), never a [SttEngineDescriptor.retired]
     * one (the Engines tab lists those only where installed, `engineGroups`).
     * Catalog order.
     */
    fun visibleTo(showDeveloper: Boolean): List<SttEngineDescriptor> =
        engines.filter { !it.retired && runnable(it, showDeveloper) }

    /**
     * Whether [engine] runs when it is the stored choice: a user engine, or
     * any engine with Developer engines on. The recommender picks only user
     * engines, so no exception is needed for the recommended one (#89).
     */
    fun runnable(engine: SttEngineDescriptor, showDeveloper: Boolean): Boolean = showDeveloper || !engine.developer

    /**
     * The engine that actually runs for a stored choice: [selectedId] if it is
     * a known engine that is [runnable], otherwise the engine recommended for
     * this phone ([recommendedId]), otherwise [default]. So turning Developer
     * engines off falls back without forgetting the choice, and a phone
     * recommended Nemotron doesn't fall back to an uninstalled Parakeet when
     * the setup guide was left before the download finished.
     */
    fun effective(selectedId: String?, showDeveloper: Boolean, recommendedId: String? = null): SttEngineDescriptor =
        selectedId?.let(::byId)?.takeIf { runnable(it, showDeveloper) }
            ?: recommendedId?.let(::byId)?.takeIf { runnable(it, showDeveloper) }
            ?: default
}
