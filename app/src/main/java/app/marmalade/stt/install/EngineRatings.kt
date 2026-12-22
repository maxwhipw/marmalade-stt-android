package app.marmalade.stt.install

import java.util.Locale

/*
 * What each engine can transcribe and how well (#27): the language lists the
 * recommendation reads, and the quality markers on the engine cards. Kept
 * out of the catalog entries so new engines (#25) only add rows here.
 */

/** Which languages each engine transcribes, as normalised ISO 639 codes ([EngineLanguages.normalize]). */
object EngineLanguages {

    /**
     * Parakeet TDT 0.6B v3's 25 European languages (model card), which Parakeet
     * Ultra keeps. Canary 1B v2 has the same 25 (#112).
     */
    val EUROPEAN_25 = setOf(
        "bg", "hr", "cs", "da", "nl", "en", "et", "fi", "fr", "de", "el", "hu", "it", "lv", "lt", "mt", "pl",
        "pt", "ro", "sk", "sl", "es", "sv", "ru", "uk",
    )

    /**
     * The languages Nemotron 3.5 is offered for: Hindi, Arabic and Vietnamese
     * (Max, 2026-10-02, #37; `docs/benchmarks/2026-10-nemotron-decision.md`).
     * The model transcribes 28 (model card), but Whisper turbo beats it on
     * Japanese, Chinese, Korean, Turkish and Norwegian, and Parakeet Ultra or
     * Canary cover the European ones. Hindi is a clear win over turbo; Arabic
     * and Vietnamese are a tie, where Nemotron is much cheaper to run. Each is
     * a key of the model's prompt dictionary, so it also takes each as a hint.
     */
    val NEMOTRON_35 = setOf("hi", "ar", "vi")

    /**
     * Qwen3-ASR's 30 languages (`SUPPORTED_LANGUAGES` in QwenLM/Qwen3-ASR's
     * `qwen_asr/inference/utils.py`, the model card's list; its 22 Chinese
     * dialects count as zh / yue). A user engine for all of them since #88
     * (Max, 2026-10-17); the recommendation picks it only for Thai (#261), and
     * for Chinese and Korean where neither the Nano nor (in Chinese, #234)
     * X-ASR fits ([EngineRecommender.QWEN3_RECOMMENDED]).
     */
    val QWEN3 = setOf(
        "zh", "en", "yue", "ar", "de", "fr", "es", "pt", "id", "it", "ko", "ru", "th", "vi", "ja", "tr", "hi", "ms",
        "nl", "sv", "da", "fi", "pl", "cs", "fil", "fa", "el", "ro", "hu", "mk",
    )

    /**
     * The languages Omnilingual ASR is offered for (#184, Max's A1, 2026-11-14;
     * `docs/benchmarks/2026-11-omnilingual-engine.md`, #180). The model
     * transcribes 1,600+, but it is offered only where it was measured to help:
     *
     * - Malayalam, Nepali, Punjabi, Assamese, Sindhi, Amharic, Georgian, Burmese
     *   and Khmer, which no other engine writes ([WHISPER_TURBO_UNUSABLE]):
     *   FLEURS CER 7–23;
     * - Gujarati, Kannada, Tamil and Telugu, where it beats Whisper turbo (a
     *   quarter to a half of turbo's character errors on FLEURS, still clearly
     *   ahead on SVQ recordings outside its training data, Gujarati once its
     *   Devanagari texts are mapped back), 5–23x faster than turbo on a Pixel 6a.
     * - Marathi and Swahili (#264, Max 2026-12-20, a stopgap until a
     *   punctuation restorer, #266): FLEURS, Marathi CER 13.4 against
     *   turbo's 26.2, Swahili WER 23.8 against 37.8 (#180). Armenian, measured too, stays on GigaAM
     *   Multilingual ([GIGAAM_MULTILINGUAL]).
     *
     * Not offered where turbo, Nemotron 3.5 or Parakeet is better (Turkish,
     * Norwegian, Hebrew, Urdu, Thai, Indonesian, Hindi, English, Spanish), nor
     * in Lao (it writes Thai script). Every language here is one the
     * recommender may pick it for: it wins wherever turbo is the alternative.
     */
    val OMNILINGUAL = setOf("ta", "te", "kn", "gu", "ml", "ne", "pa", "as", "sd", "am", "ka", "my", "km", "mr", "sw")

    /**
     * The languages GigaAM Multilingual is offered for (#208, Max 2026-12-18;
     * `docs/benchmarks/2026-12-gigaam.md`, #207): Kazakh, Kyrgyz, Uzbek,
     * Belarusian, Tajik, Azerbaijani, Armenian and Georgian, where it makes 2–8x
     * fewer errors on FLEURS than the best engine offered before (Whisper turbo
     * on auto-detect, Omnilingual ASR; Kyrgyz had none), and Russian (GigaAM v4
     * is the Russian pick; this one for people who also speak another of
     * these). The model transcribes 21, but not where #207 found no clear win
     * (Polish, Romanian, German and Spanish: a tie on VoxPopuli) nor where it
     * wasn't measured (English, French, Italian, Dutch, Portuguese, Bashkir,
     * Tatar, Turkmen). These nine are also its language hints (an encoder
     * graph each in the catalog).
     */
    val GIGAAM_MULTILINGUAL = setOf("kk", "ky", "uz", "be", "tg", "az", "hy", "ka", "ru")

    /** Whisper's multilingual vocabulary (large-v3-turbo), normalised. */
    private val WHISPER_MULTILINGUAL = setOf(
        "en", "zh", "de", "es", "ru", "ko", "fr", "ja", "pt", "tr", "pl", "ca", "nl", "ar", "sv", "it", "id", "hi",
        "fi", "vi", "he", "uk", "el", "ms", "cs", "ro", "da", "hu", "ta", "nb", "th", "ur", "hr", "bg", "lt", "la",
        "mi", "ml", "cy", "sk", "te", "fa", "lv", "bn", "sr", "az", "sl", "kn", "et", "mk", "br", "eu", "is", "hy",
        "ne", "mn", "bs", "kk", "sq", "sw", "gl", "mr", "pa", "si", "km", "sn", "yo", "so", "af", "oc", "ka", "be",
        "tg", "sd", "gu", "am", "yi", "lo", "uz", "fo", "ht", "ps", "tk", "nn", "mt", "sa", "lb", "my", "bo", "fil",
        "mg", "as", "tt", "haw", "ln", "ha", "ba", "jv", "su", "yue",
    )

    /**
     * Languages in Whisper's vocabulary that turbo isn't offered for: measured
     * unusable even with the language set (#108,
     * `docs/benchmarks/2026-10-whisper-token-rates.md`). Omnilingual ASR
     * covers all but Bengali and Lao since #184 ([OMNILINGUAL]); for those two
     * no engine does, and Settings and the setup guide say so instead of
     * sending a speaker to an engine that can't write their language. Bengali
     * (GitHub #15): on auto-detect turbo took 121 of 200 FLEURS Bengali
     * clips for Gujarati or Hindi and wrote those scripts (CER 80 %); with
     * Bengali set it writes Bengali, but misspells nearly every word (WER
     * 87 %, CER 38 % even with room for every token).
     *
     * And eight it writes almost nothing right in, hinted or not (FLEURS
     * CER 64–102 %): Malayalam, Amharic, Georgian, Khmer, Burmese (a letter
     * or two, or a loop), Lao (in Thai script), Assamese (in Gujarati
     * script) and Sindhi. Nepali and Punjabi it spells by sound as Bengali
     * (CER 33 % and 50 % hinted).
     */
    val WHISPER_TURBO_UNUSABLE = setOf("bn", "ml", "am", "ka", "km", "lo", "my", "as", "sd", "ne", "pa")

    /**
     * [language] (a BCP-47 tag) is Chinese written in Traditional characters: script Hant, or Taiwan, Hong Kong
     * or Macau with no script (#234: X-ASR writes Simplified characters only). Plain "zh" is Simplified. Mandarin
     * under its own code reads the same (#296: cmn-Hant-TW).
     */
    fun isTraditionalChinese(language: String): Boolean {
        val locale = Locale.forLanguageTag(language.replace('_', '-'))
        if (locale.language != "zh" && locale.language != "cmn") return false
        return when (locale.script) {
            "Hant" -> true
            "Hans" -> false
            else -> locale.country in TRADITIONAL_CHINESE_REGIONS
        }
    }

    private val TRADITIONAL_CHINESE_REGIONS = setOf("TW", "HK", "MO")

    /** Engine id → languages. Engines missing here are treated as English-only only if their catalog entry says "en". */
    val BY_ENGINE: Map<String, Set<String>> = mapOf(
        SttEngineCatalog.PARAKEET_ULTRA to EUROPEAN_25, // post-trained v3: same languages
        SttEngineCatalog.CANARY_180M to setOf("en", "es", "de", "fr"),
        SttEngineCatalog.CANARY_1B_V2 to EUROPEAN_25,
        SttEngineCatalog.NEMOTRON_35_1120MS to NEMOTRON_35,
        SttEngineCatalog.WHISPER_TURBO to WHISPER_MULTILINGUAL - WHISPER_TURBO_UNUSABLE,
        SttEngineCatalog.QWEN3 to QWEN3,
        SttEngineCatalog.OMNILINGUAL to OMNILINGUAL,
        // #208: Russian only; its English wasn't measured.
        SttEngineCatalog.GIGAAM_V4 to setOf("ru"),
        SttEngineCatalog.GIGAAM_MULTILINGUAL to GIGAAM_MULTILINGUAL,
        // #234: Chinese only; its English wasn't measured.
        SttEngineCatalog.XASR_ZH_EN to setOf("zh"),
    )

    /**
     * [language] (a BCP-47 tag or ISO 639 code, e.g. "pt-BR", "iw") as the
     * codes above use it: lower case, the language part only, Android's old
     * codes mapped to the current ones, Norwegian as Bokmål, Mandarin
     * (`cmn-Hans-CN` in Google's speech language lists, #296) as Chinese.
     */
    fun normalize(language: String): String {
        val code = language.substringBefore('-').substringBefore('_').lowercase(Locale.ROOT)
        return when (code) {
            "iw" -> "he"
            "in" -> "id"
            "ji" -> "yi"
            "tl" -> "fil"
            "no" -> "nb"
            "jw" -> "jv"
            "cmn" -> "zh"
            else -> code
        }
    }

    /** The languages [engine] is offered for: this table, else its catalog entry's codes (skipping "mul"). */
    fun of(engine: SttEngineDescriptor): Set<String> =
        BY_ENGINE[engine.id] ?: engine.languages.filter { it != "mul" }.map(::normalize).toSet()

    fun supports(engine: SttEngineDescriptor, language: String): Boolean = normalize(language) in of(engine)

    /**
     * The languages Settings → Recognition language offers: every language a
     * user engine transcribes (developer and retired engines don't count), by code.
     * [catalog] is [SttEngineCatalog.engines] (tests pass others).
     */
    fun userChoices(catalog: List<SttEngineDescriptor> = SttEngineCatalog.engines): List<String> =
        catalog.filterNot { it.developer || it.retired }.flatMap { of(it) }.distinct().sorted()
}

/** A quality marker: [stars] from 1 (basic) to 5 (best), measured in [language]. */
data class QualityRating(val stars: Int, val language: String)

/**
 * One language's measurements: each engine's error rate in %, on the app's
 * files through the app's pipeline (the host harness, `tools/asr-bench`).
 *
 * @property sets the test sets by their published names, in the order of each engine's scores.
 * @property characters the error is the character error rate (CER: Japanese, Chinese, Korean; the
 *   Indic and other scripts of Omnilingual ASR's languages, #184), not the WER.
 * @property scores engine id → its error on each of [sets].
 */
data class LanguageScores(val sets: List<String>, val characters: Boolean, val scores: Map<String, List<Double>>) {
    init {
        require(scores.values.all { it.size == sets.size }) { "one score per set: $sets" }
    }

    /** [engineId]'s error: the mean over [sets]; null when it wasn't measured. */
    fun error(engineId: String): Double? = scores[engineId]?.average()
}

/**
 * Measured accuracy per language and engine (#27, #50): the quality markers
 * on the engine cards, and what [EngineRecommender] weighs against cost.
 * Source: one run of every shipped engine on its shipped files (#261,
 * `docs/benchmarks/2026-12-full-rerun.md` + .json), through the app's session as `tools/asr-bench` runs it,
 * 2 threads, each engine hinted as the app hints it (Whisper turbo on auto-detect with the spoken language's
 * token budget where the app offers it no hint), each Final as the app shows it (`<unk>` handling, Greek
 * word-final ς for Ultra and Canary 1B v2, `Phantoms.cutLoops`, Omnilingual's script fold), and one scorer
 * per language: CER for Japanese, Chinese, Korean, Cantonese, Thai and Omnilingual's Indic, Ethiopic,
 * Georgian, Burmese and Khmer scripts; elsewhere WER, by `normalise_world` in hi ar vi nb tr ru kk ky uz be tg
 * az hy sw id fil fa ms mk and by Whisper's normalisers in English and the other European languages (keeping
 * the words FLEURS writes in brackets, which #261 found they deleted). Qwen3-ASR's cells are from #305's rerun of all
 * of them with the app's output cap (`docs/benchmarks/2026-12-qwen3-uncapped.md` + .json): #261 had cut it at 128
 * tokens, which cost it Hindi (29.4, now 21.0) and Thai (14.6, now 10.9), and 0.3 or less elsewhere.
 *
 * - **Sets:** LibriSpeech clean and other, FLEURS-en and AMI (200 clips each) for English; FLEURS (50 clips
 *   for es de fr, Persian, Thai, Armenian, Georgian and Omnilingual's languages, 200 for Japanese, 100
 *   elsewhere), with AISHELL-1 for Chinese, Zeroth-Korean for Korean and SVQ (100 clean recordings) for
 *   Gujarati, Kannada, Tamil and Telugu; FLEURS-tr's 400 clips for Turkish, through the app's whole cleanup
 *   with "Write numbers as digits" on. 50- and 100-clip sets carry about ±2–3 points of noise.
 * - **Omnilingual ASR trained on FLEURS's train split** (its paper, §3.3), so its FLEURS errors are in-domain
 *   and flattering; SVQ is held out, and there it still leads turbo clearly. FLEURS's train split may be in
 *   GigaAM's training data too; on VoxPopuli that effect was 2–5 points (#207), far below its lead.
 * - **X-ASR** writes FLEURS's numbers as characters (二零一一年 for 2011), which counts against it there (#206).
 * - **Qwen3-ASR's Cantonese:** 38 % of its texts come out in Simplified characters, which the CER folds away.
 *
 * Markers are shown only for languages the engine is offered for
 * ([EngineLanguages.of]); the table keeps every measurement.
 */
object EngineQuality {

    private const val TURBO = SttEngineCatalog.WHISPER_TURBO
    private const val CANARY = SttEngineCatalog.CANARY_180M
    private const val CANARY_1B = SttEngineCatalog.CANARY_1B_V2
    private const val P110M = SttEngineCatalog.PARAKEET_110M
    private const val GRANITE = SttEngineCatalog.GRANITE
    private const val ULTRA = SttEngineCatalog.PARAKEET_ULTRA
    private const val NEMOTRON = SttEngineCatalog.NEMOTRON_35_1120MS
    private const val QWEN3 = SttEngineCatalog.QWEN3
    private const val PARAKEET_JA = SttEngineCatalog.PARAKEET_JA
    private const val OMNI = SttEngineCatalog.OMNILINGUAL
    private const val NANO = SttEngineCatalog.COHERE_2_NANO
    private const val GIGAAM_V4 = SttEngineCatalog.GIGAAM_V4
    private const val GIGAAM_ML = SttEngineCatalog.GIGAAM_MULTILINGUAL
    private const val XASR = SttEngineCatalog.XASR_ZH_EN
    private const val KULAK = SttEngineCatalog.KULAK_TR

    private val FLEURS = listOf("FLEURS")

    private fun fleurs(characters: Boolean = false, vararg scores: Pair<String, Double>) =
        LanguageScores(FLEURS, characters, scores.associate { (id, error) -> id to listOf(error) })

    /** FLEURS and SVQ (#180), character errors: Omnilingual ASR's and turbo's. */
    private fun fleursSvq(omni: Pair<Double, Double>, turbo: Pair<Double, Double>) = LanguageScores(
        listOf("FLEURS", "SVQ"),
        characters = true,
        mapOf(OMNI to omni.toList(), TURBO to turbo.toList()),
    )

    val SCORES: Map<String, LanguageScores> = mapOf(
        "en" to LanguageScores(
            listOf("LibriSpeech clean", "LibriSpeech other", "FLEURS", "AMI"),
            characters = false,
            mapOf(
                TURBO to listOf(1.8, 5.2, 5.0, 13.9),
                CANARY to listOf(1.7, 4.3, 6.0, 11.2),
                CANARY_1B to listOf(1.5, 3.8, 4.5, 13.2),
                NEMOTRON to listOf(2.8, 7.1, 7.8, 12.7),
                QWEN3 to listOf(2.0, 6.2, 5.7, 10.7),
                P110M to listOf(1.8, 5.5, 6.6, 12.3),
                ULTRA to listOf(1.3, 3.6, 4.3, 8.9), // the 4-bit encoder (#119)
                NANO to listOf(1.4, 4.1, 4.3, 8.0),
                GRANITE to listOf(1.1, 3.0, 4.8, 9.4), // it trained on AMI
            ),
        ),
        "es" to fleurs(false, TURBO to 2.0, ULTRA to 2.5, CANARY to 7.1, NEMOTRON to 7.0, QWEN3 to 7.6, CANARY_1B to 3.6, NANO to 2.2),
        "de" to fleurs(false, TURBO to 4.1, ULTRA to 4.6, CANARY to 7.8, NEMOTRON to 9.5, QWEN3 to 8.4, CANARY_1B to 4.5, NANO to 3.9),
        "fr" to fleurs(false, TURBO to 6.2, ULTRA to 4.9, CANARY to 8.9, NEMOTRON to 11.0, QWEN3 to 12.8, CANARY_1B to 5.3, NANO to 3.9),
        "ja" to fleurs(true, PARAKEET_JA to 5.4, TURBO to 6.2, NEMOTRON to 14.4, QWEN3 to 13.5, NANO to 3.8),
        "zh" to LanguageScores(
            listOf("FLEURS", "AISHELL-1"),
            characters = true,
            mapOf(
                TURBO to listOf(10.0, 9.0), NEMOTRON to listOf(21.3, 15.3), QWEN3 to listOf(9.0, 3.1), NANO to listOf(10.3, 7.6),
                XASR to listOf(11.2, 3.8),
            ),
        ),
        "ko" to LanguageScores(
            listOf("FLEURS", "Zeroth-Korean"),
            characters = true,
            mapOf(TURBO to listOf(4.3, 5.1), NEMOTRON to listOf(8.9, 5.0), QWEN3 to listOf(6.6, 6.1), NANO to listOf(4.6, 5.2)),
        ),
        "hi" to fleurs(false, TURBO to 30.8, NEMOTRON to 14.3, QWEN3 to 21.0),
        "ar" to fleurs(false, TURBO to 9.9, NEMOTRON to 10.6, QWEN3 to 24.6, NANO to 5.0),
        // FLEURS-tr's 400 clips (#245's set) through the app's whole cleanup, digits on.
        "tr" to fleurs(false, TURBO to 7.2, NEMOTRON to 15.3, QWEN3 to 29.2, KULAK to 10.1),
        "vi" to fleurs(false, TURBO to 10.3, NEMOTRON to 15.0, QWEN3 to 14.1, NANO to 6.6),
        "nb" to fleurs(false, TURBO to 9.0, NEMOTRON to 23.7),
        // The other 21 of Canary 1B v2's and Ultra's 25 languages (Greek: both with <unk> as ς).
        "bg" to fleurs(false, ULTRA to 9.9, CANARY_1B to 10.2),
        "cs" to fleurs(false, ULTRA to 11.6, CANARY_1B to 10.6),
        "da" to fleurs(false, ULTRA to 17.9, CANARY_1B to 13.3),
        "el" to fleurs(false, ULTRA to 22.3, CANARY_1B to 16.8, NANO to 7.1),
        "et" to fleurs(false, ULTRA to 16.2, CANARY_1B to 14.1),
        "fi" to fleurs(false, ULTRA to 11.4, CANARY_1B to 9.5),
        "hr" to fleurs(false, ULTRA to 10.9, CANARY_1B to 10.4),
        "hu" to fleurs(false, ULTRA to 13.9, CANARY_1B to 13.2),
        "it" to fleurs(false, ULTRA to 2.3, CANARY_1B to 4.2, NANO to 2.1),
        "lt" to fleurs(false, ULTRA to 18.0, CANARY_1B to 15.5),
        "lv" to fleurs(false, ULTRA to 21.7, CANARY_1B to 14.9),
        "mt" to fleurs(false, ULTRA to 16.4, CANARY_1B to 26.9),
        "nl" to fleurs(false, ULTRA to 8.1, CANARY_1B to 6.8, NANO to 5.0),
        "pl" to fleurs(false, ULTRA to 6.6, CANARY_1B to 6.8, NANO to 6.3),
        "pt" to fleurs(false, ULTRA to 3.4, CANARY_1B to 3.7, NANO to 3.3),
        "ro" to fleurs(false, ULTRA to 11.6, CANARY_1B to 8.2),
        // Ultra is within GigaAM v4's margin; EngineRecommender.preference puts GigaAM v4 first (#261).
        "ru" to fleurs(false, ULTRA to 5.8, CANARY_1B to 8.2, TURBO to 6.3, GIGAAM_V4 to 3.8, GIGAAM_ML to 4.6),
        "sk" to fleurs(false, ULTRA to 8.8, CANARY_1B to 8.0),
        "sl" to fleurs(false, ULTRA to 22.0, CANARY_1B to 12.5),
        "sv" to fleurs(false, ULTRA to 13.3, CANARY_1B to 10.9),
        "uk" to fleurs(false, ULTRA to 5.6, CANARY_1B to 13.1),
        // #184: Omnilingual ASR (FLEURS-trained) against turbo, FLEURS then SVQ (CER).
        "gu" to fleursSvq(omni = 6.9 to 14.0, turbo = 26.8 to 31.9),
        "kn" to fleursSvq(omni = 6.1 to 14.8, turbo = 19.6 to 26.5),
        "te" to fleursSvq(omni = 11.3 to 16.2, turbo = 25.1 to 28.7),
        "ta" to fleursSvq(omni = 10.7 to 11.4, turbo = 24.1 to 21.1),
        // The nine only Omnilingual writes (#175, #180), CER.
        "ml" to fleurs(true, OMNI to 9.1),
        "ne" to fleurs(true, OMNI to 13.7),
        "pa" to fleurs(true, OMNI to 14.2),
        "as" to fleurs(true, OMNI to 15.0),
        "sd" to fleurs(true, OMNI to 20.7),
        "am" to fleurs(true, OMNI to 11.6),
        "ka" to fleurs(true, OMNI to 7.1, GIGAAM_ML to 1.7),
        "my" to fleurs(true, OMNI to 15.0),
        "km" to fleurs(true, OMNI to 22.9),
        // #180's rows for languages Omnilingual wasn't offered in then: Marathi and Swahili since #264 (Marathi CER; WER).
        "mr" to fleurs(true, TURBO to 26.3, OMNI to 13.4),
        "hy" to fleurs(false, TURBO to 48.5, OMNI to 27.3, GIGAAM_ML to 5.5),
        "sw" to fleurs(false, TURBO to 37.7, OMNI to 23.9),
        // #208: GigaAM Multilingual's languages that only turbo served (Kyrgyz: nothing), FLEURS WER.
        "kk" to fleurs(false, TURBO to 24.3, OMNI to 25.0, GIGAAM_ML to 5.4),
        "ky" to fleurs(false, OMNI to 27.1, GIGAAM_ML to 6.1),
        "uz" to fleurs(false, TURBO to 101.0, OMNI to 39.9, GIGAAM_ML to 5.1),
        "be" to fleurs(false, TURBO to 75.0, OMNI to 30.0, GIGAAM_ML to 4.4),
        "tg" to fleurs(false, TURBO to 112.4, OMNI to 22.8, GIGAAM_ML to 11.2),
        "az" to fleurs(false, TURBO to 24.8, OMNI to 40.9, GIGAAM_ML to 6.3),
        // #261: Qwen3-ASR (hinted) against turbo (auto-detect, Indonesian hinted) in seven more of Qwen3's languages.
        // Cantonese CER as Chinese (Traditional folded); Thai CER without spaces; the rest WER.
        "yue" to fleurs(true, QWEN3 to 8.5, TURBO to 11.3),
        "th" to fleurs(true, QWEN3 to 10.9, TURBO to 15.5),
        "id" to fleurs(false, QWEN3 to 16.9, TURBO to 7.0),
        "fil" to fleurs(false, QWEN3 to 45.6, TURBO to 15.3),
        "fa" to fleurs(false, QWEN3 to 57.6, TURBO to 30.8),
        "ms" to fleurs(false, QWEN3 to 28.5, TURBO to 8.6),
        "mk" to fleurs(false, QWEN3 to 71.0, TURBO to 18.0),
    )

    /**
     * How far behind the best measured engine another may be and still count
     * as about as good (#50): [MARGIN_POINTS] absolute or [MARGIN_RATIO]
     * relative, whichever is looser. Two points is about the noise of a
     * 100-clip FLEURS set; the ratio widens it where errors are high.
     */
    const val MARGIN_POINTS = 2.0
    const val MARGIN_RATIO = 1.2

    /** [engineId]'s error in [language] (normalised), or null when not measured. */
    fun error(engineId: String, language: String): Double? = SCORES[language]?.error(engineId)

    /** An error of [error] is about as good as [best] ([MARGIN_POINTS], [MARGIN_RATIO]). */
    fun nearBest(error: Double, best: Double): Boolean = error <= maxOf(best + MARGIN_POINTS, best * MARGIN_RATIO)

    /** English: the mean of the four sets. */
    fun englishStars(wer: Double): Int = when {
        wer <= 7.0 -> 5
        wer <= 8.0 -> 4
        wer <= 9.5 -> 3
        wer <= 11.0 -> 2
        else -> 1
    }

    /** Other WER languages (FLEURS). */
    fun fleursStars(wer: Double): Int = when {
        wer <= 5.0 -> 5
        wer <= 8.0 -> 4
        wer <= 11.0 -> 3
        wer <= 15.0 -> 2
        else -> 1
    }

    /**
     * Japanese, Chinese, Korean (CER): a point stricter than [fleursStars]
     * below 15, as the best engines reach 3–6 % on these sets. Also Omnilingual
     * ASR's CER languages (#184).
     */
    fun cerStars(cer: Double): Int = when {
        cer <= 4.0 -> 5
        cer <= 7.0 -> 4
        cer <= 10.0 -> 3
        cer <= 15.0 -> 2
        else -> 1
    }

    /**
     * The fewest stars an engine about as good as the best one measured in
     * the language ([nearBest]) gets, whatever its error (Max, 2026-10-10,
     * #80): in a hard language the best engines' errors are high in absolute
     * terms, but they are still the best there is. Nemotron 3.5's Hindi
     * (14.3, the best) reads Good, not Fair. Its Vietnamese (15.0) did too,
     * and Canary 1B v2's Greek (16.8), until Cohere Transcribe 2.0 Nano
     * measured far better there (6.6 and 7.1, #202, #240, #261).
     */
    const val NEAR_BEST_MIN_STARS = 3

    /**
     * [error]'s stars in [language]: its scale ([englishStars], [cerStars],
     * [fleursStars]), raised to [NEAR_BEST_MIN_STARS] when [error] is
     * [nearBest] the lowest error measured there.
     */
    fun stars(language: String, error: Double): Int {
        val scale = when {
            language == "en" -> englishStars(error)
            SCORES[language]?.characters == true -> cerStars(error)
            else -> fleursStars(error)
        }
        val best = SCORES[language]?.let { scores -> scores.scores.keys.mapNotNull(scores::error).minOrNull() }
        return if (best != null && nearBest(error, best)) maxOf(scale, NEAR_BEST_MIN_STARS) else scale
    }

    /**
     * The fewest stars an engine may have in a language, where it was
     * measured, to count for it (#103's shared rule, Max 2026-11-07; card T,
     * still his call in the #244 walkthrough): the Languages screen offers
     * the languages some engine counts for. 2 (Fair) drops only the Basic
     * ones, which get a third or more of the words wrong.
     */
    const val LISTING_MIN_STARS = 2

    /**
     * [engine] counts for [language] (a normalised code): offered for it
     * ([EngineLanguages.supports]) and, where it was measured there, rated
     * at least [LISTING_MIN_STARS]. An engine nobody measured in the language
     * counts: a language few engines know keeps its only one.
     */
    fun countsFor(engine: SttEngineDescriptor, language: String): Boolean {
        if (!EngineLanguages.supports(engine, language)) return false
        val error = error(engine.id, language) ?: return true
        return stars(language, error) >= LISTING_MIN_STARS
    }
}
