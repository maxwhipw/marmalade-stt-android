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
     * Hindi comes first: it is the main language [EngineQuality.rating] falls
     * back to.
     */
    val NEMOTRON_35 = setOf("hi", "ar", "vi")

    /**
     * Qwen3-ASR's 30 languages (`SUPPORTED_LANGUAGES` in QwenLM/Qwen3-ASR's
     * `qwen_asr/inference/utils.py`, the model card's list; its 22 Chinese
     * dialects count as zh / yue). A user engine for all of them since #88
     * (Max, 2026-10-17); the recommendation still picks it for Chinese and
     * Korean only ([EngineRecommender.QWEN3_RECOMMENDED]), where neither the
     * Nano nor (in Chinese, #234) X-ASR fits.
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
     * Tamil comes first: it is the main language [EngineQuality.rating] falls back to.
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
     * graph each in the catalog). Kazakh comes first: it is the main language
     * [EngineQuality.rating] falls back to.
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
     * or Macau with no script (#234: X-ASR writes Simplified characters only). Plain "zh" is Simplified.
     */
    fun isTraditionalChinese(language: String): Boolean {
        val locale = Locale.forLanguageTag(language.replace('_', '-'))
        if (locale.language != "zh") return false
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
     * codes mapped to the current ones, Norwegian as Bokmål.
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
 * Sources, all normalised as their docs say:
 *
 * - **English:** `docs/benchmarks/2026-09-host-wer.md` (#14/#15, #25, #26):
 *   WER on LibriSpeech clean, LibriSpeech other, FLEURS-en and AMI.
 *   Nemotron 3.5's with the app's tail padding.
 * - **Spanish, German, French:** the same docs, FLEURS with the language set
 *   (50 clips each, so ±3 points is noise). One FLEURS-fr reference is
 *   truncated, which costs every engine the same few insertions.
 * - **Canary 180M Flash in its four languages (#251):** its shipped `v13` files (#117's K/V once and int8
 *   output projection, `@kv8`), from #117's run (`docs/benchmarks/2026-10-canary-decoder-speed.md` and
 *   `2026-10-canary-decoder-speed.json`): the same clips as above, with sherpa patches 0001–0011. Its `v4`
 *   files in that run reproduce #111's rows (`docs/benchmarks/2026-10-canary-decoder-fix.md`) to the digit.
 * - **Japanese:** `docs/benchmarks/2026-10-japanese.md` (+ .json, #52):
 *   CER on FLEURS-ja, 200 clips (95 % intervals ±1–3 points). The same
 *   clips as #37, with the pipeline since #43 (turbo 8.1 there).
 * - **Canary 1B v2 in all 25 languages (#251):** its shipped `v14` files (#117's K/V once and int8 output
 *   projection on #114's calibrated 4-bit encoder, `@kvq4`), from #117's run
 *   (`docs/benchmarks/2026-10-canary-decoder-speed/host-kvq4-vs-v12.json`): FLEURS (100 clips; 50 for
 *   es/de/fr) and the English sets above, the same clips as #112's
 *   (`docs/benchmarks/2026-10-canary-1b-v2-app.md`), with patches 0001–0011; Greek with word-final `<unk>`
 *   read as ς, as the app does ([SttEngineDescriptor.unkIsFinalSigma]). The never-shipped `v12` files in
 *   that run reproduce #112's rows, which these replace, to the digit. Russian is #207's (below), also `v14`.
 *   Whisper turbo isn't in these rows: #109 hinted it in every language, and
 *   the app offers it a hint in only five of them.
 * - **Parakeet Ultra in all 25 languages (#119):** its 4-bit encoder, from
 *   #114's run (`docs/benchmarks/2026-10-4bit.md` + .json): the English sets
 *   above and the same FLEURS clips as Canary 1B v2's, through the app's
 *   pipeline, scored with `<unk>` as the app writes it since #105
 *   (`docs/benchmarks/2026-10-unk-greek.md`: Greek with ς, and a space for an
 *   `<unk>` between two letters). The int8 files, scored the same way from
 *   the same run, reproduce #112's rows for them to the digit. `encoder.q4.onnx` (sha256 `e92dbb55…`) is
 *   the file release `v15` ships.
 * - **Chinese, Korean, Hindi, Arabic, Turkish, Vietnamese,
 *   Norwegian:** `docs/benchmarks/2026-10-nemotron-decision.md` (+ .json,
 *   #37): FLEURS (100 clips), plus AISHELL-1 for Chinese and
 *   Zeroth-Korean for Korean (CER, 95 % intervals ±1–3 points); WER
 *   elsewhere, with the language hint set. Turkish's turbo row is #245's since #259 (below).
 * - **Omnilingual ASR (#184) and Whisper turbo in Omnilingual's languages:**
 *   `docs/benchmarks/2026-11-omnilingual-engine.md` (#180): FLEURS (50 clips)
 *   and, for Gujarati, Kannada, Tamil and Telugu, SVQ (100 clean recordings),
 *   turbo as the app runs it (hinted, Tamil on auto-detect), Omnilingual's
 *   texts with the cleanup's script fold ([app.marmalade.stt.textproc.IndicScripts]),
 *   as #184's rerun scored them. **Omnilingual trained on FLEURS's train
 *   split** (its paper, §3.3), so its FLEURS errors are in-domain and
 *   flattering; SVQ is held out, and there it still leads turbo clearly.
 *   CER for the Indic, Ethiopic, Georgian, Burmese and Khmer scripts (long
 *   agglutinated words, or no spaces at all), as #175 and #180 scored them;
 *   WER for Armenian and Swahili. Turbo's rows here are new: before #184 its
 *   cards in these languages showed its English rating.
 *
 * - **Cohere Transcribe 2.0 Nano (#202), its 4/8-bit encoder (#240):** FLEURS in all 14 of its languages
 *   and LibriSpeech clean and other from #230's run of the shipped files
 *   (`docs/benchmarks/2026-12-nano-quant.md`: #199's sets, the app's session, hinted, verbatim; each set the
 *   8-bit files' error there plus the paired difference, none of them significant); AMI, AISHELL-1 and
 *   Zeroth-Korean are the 8-bit files' from #202's run on the sets the rows above use
 *   (`docs/benchmarks/2026-12-cohere-transcribe-2-tables.md` table 8; the 4-bit Ultra's AMI row, scored again
 *   there, is 8.9 as above), not run again. It trails Qwen3-ASR on AISHELL-1 (7.7 against 2.7) and in
 *   FLEURS-zh (10.3 against 9.2): Good, not Great, in Chinese.
 *
 * - **GigaAM v4 and GigaAM Multilingual (#208):** `docs/benchmarks/2026-12-gigaam.md` (#207): FLEURS (100
 *   clips; 50 for Armenian and Georgian) through the app's session, Multilingual hinted, as the app runs it on
 *   a phone in that language (auto was within 0.3 points of the hint in each). The Russian row is all from that run (the 4-bit Ultra 6.4 there, 8.6 in #114's older pipeline;
 *   Canary 1B v2 8.4 against 10.9; turbo hinted, as the app hints Russian). Turbo in kk uz be tg az hy on
 *   auto-detect with the spoken language's token budget, as the app runs it there; Omnilingual's rows in those
 *   languages are for comparison (it isn't offered in them). FLEURS's train split may be in GigaAM's training
 *   data, which would flatter these rows; on VoxPopuli that effect was 2–5 points in Polish and Romanian, far
 *   below its lead here. Georgian is CER, as for Omnilingual.
 *
 * - **X-ASR (#234):** `docs/benchmarks/2026-12-chinese-candidates.md` (#206): the same FLEURS-zh and AISHELL-1
 *   clips through the app's session, our int8 files. FLEURS counts its numbers written as characters (二零一一年
 *   where FLEURS has 2011) against it: without the 27 clips with digits it is 6.9 against Qwen3-ASR's 6.6, not a
 *   significant difference. In that run Qwen3 scored 9.0 and 3.1 (the row's 9.2 and 2.7 are #37's).
 *
 * - **kulak and Whisper turbo in Turkish (#259):** `docs/benchmarks/2026-12-turkish-small.md` (#245): FLEURS-tr
 *   400 clips through the app's session and cleanup (digits on), apostrophes split as FLEURS writes them (as
 *   #181 scored Turkish), on the 399 clips without the one where the bench's turbo looped: its build predated
 *   #177's loop guard, which stops that loop in the app (#256); turbo's 7.2 was 8.3 with the loop (#37's 100
 *   clips: 8.3 as well). kulak's 10.1 is its run without an input gain, as the app runs it (`@gain1`, all 400
 *   clips: it writes the looped one right; 10.3 at its card's gain 8). With apostrophes joined, 6.2 and 8.8.
 *   Nemotron 3.5 and Qwen3-ASR keep #37's figures (Nemotron isn't offered for Turkish; Qwen3-ASR is, among its
 *   30 languages, but not recommended there).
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
                TURBO to listOf(1.7, 5.2, 6.7, 14.4),
                CANARY to listOf(1.7, 4.3, 7.8, 11.3),
                CANARY_1B to listOf(1.5, 3.8, 6.2, 13.1),
                NEMOTRON to listOf(2.8, 7.1, 9.5, 12.9),
                QWEN3 to listOf(2.0, 6.5, 7.6, 10.6),
                P110M to listOf(1.9, 5.2, 8.6, 12.0),
                ULTRA to listOf(1.3, 3.6, 6.2, 8.9), // the 4-bit encoder (#119)
                NANO to listOf(1.4, 4.1, 6.0, 7.9),
                GRANITE to listOf(1.2, 2.8, 6.7, 9.3), // it trained on AMI
            ),
        ),
        "es" to fleurs(false, TURBO to 3.1, ULTRA to 3.5, CANARY to 7.4, NEMOTRON to 7.2, QWEN3 to 8.9, CANARY_1B to 3.7, NANO to 2.8),
        "de" to fleurs(false, TURBO to 5.8, ULTRA to 5.5, CANARY to 8.9, NEMOTRON to 10.0, QWEN3 to 10.1, CANARY_1B to 5.5, NANO to 4.5),
        "fr" to fleurs(false, TURBO to 9.4, ULTRA to 7.4, CANARY to 11.5, NEMOTRON to 13.0, QWEN3 to 16.2, CANARY_1B to 7.6, NANO to 6.1),
        "ja" to fleurs(true, PARAKEET_JA to 5.4, TURBO to 7.2, NEMOTRON to 14.5, QWEN3 to 13.4, NANO to 3.8),
        "zh" to LanguageScores(
            listOf("FLEURS", "AISHELL-1"),
            characters = true,
            mapOf(
                TURBO to listOf(9.6, 9.3), NEMOTRON to listOf(22.2, 24.4), QWEN3 to listOf(9.2, 2.7), NANO to listOf(10.3, 7.7),
                XASR to listOf(11.2, 3.8),
            ),
        ),
        "ko" to LanguageScores(
            listOf("FLEURS", "Zeroth-Korean"),
            characters = true,
            mapOf(TURBO to listOf(4.4, 4.9), NEMOTRON to listOf(8.9, 5.1), QWEN3 to listOf(6.5, 4.9), NANO to listOf(4.6, 5.3)),
        ),
        "hi" to fleurs(false, TURBO to 31.2, NEMOTRON to 14.4, QWEN3 to 27.3),
        "ar" to fleurs(false, TURBO to 10.3, NEMOTRON to 10.6, QWEN3 to 24.6, NANO to 5.0),
        // #259: turbo and kulak from #245's run (above); Nemotron and Qwen3 are #37's.
        "tr" to fleurs(false, TURBO to 7.2, NEMOTRON to 13.1, QWEN3 to 29.3, KULAK to 10.1),
        "vi" to fleurs(false, TURBO to 14.1, NEMOTRON to 15.0, QWEN3 to 16.3, NANO to 6.6),
        "nb" to fleurs(false, TURBO to 9.2, NEMOTRON to 23.7),
        // #112: the other 21 of Canary 1B v2's and Ultra's 25 languages (Greek: both with <unk> as ς, Ultra's since #105).
        // Ultra's are its 4-bit encoder's (#119), Canary 1B v2's its v14 files' (#251).
        "bg" to fleurs(false, ULTRA to 10.5, CANARY_1B to 10.9),
        "cs" to fleurs(false, ULTRA to 14.2, CANARY_1B to 13.2),
        "da" to fleurs(false, ULTRA to 20.9, CANARY_1B to 16.6),
        "el" to fleurs(false, ULTRA to 23.8, CANARY_1B to 18.5, NANO to 8.9),
        "et" to fleurs(false, ULTRA to 17.7, CANARY_1B to 15.7),
        "fi" to fleurs(false, ULTRA to 13.2, CANARY_1B to 11.4),
        "hr" to fleurs(false, ULTRA to 13.1, CANARY_1B to 12.0),
        "hu" to fleurs(false, ULTRA to 16.2, CANARY_1B to 15.7),
        "it" to fleurs(false, ULTRA to 3.8, CANARY_1B to 5.5, NANO to 2.9),
        "lt" to fleurs(false, ULTRA to 19.3, CANARY_1B to 16.9),
        "lv" to fleurs(false, ULTRA to 24.3, CANARY_1B to 17.6),
        "mt" to fleurs(false, ULTRA to 19.4, CANARY_1B to 30.0),
        "nl" to fleurs(false, ULTRA to 9.8, CANARY_1B to 8.2, NANO to 6.8),
        "pl" to fleurs(false, ULTRA to 8.6, CANARY_1B to 8.5, NANO to 8.4),
        "pt" to fleurs(false, ULTRA to 5.9, CANARY_1B to 6.4, NANO to 5.9),
        "ro" to fleurs(false, ULTRA to 13.2, CANARY_1B to 9.6),
        // #208: all from #207's run (above).
        "ru" to fleurs(false, ULTRA to 6.4, CANARY_1B to 8.4, TURBO to 6.3, GIGAAM_V4 to 3.8, GIGAAM_ML to 4.6),
        "sk" to fleurs(false, ULTRA to 10.8, CANARY_1B to 10.0),
        "sl" to fleurs(false, ULTRA to 23.3, CANARY_1B to 13.9),
        "sv" to fleurs(false, ULTRA to 16.6, CANARY_1B to 14.4),
        "uk" to fleurs(false, ULTRA to 7.3, CANARY_1B to 14.7),
        // #184: Omnilingual ASR (FLEURS-trained) against turbo, FLEURS then SVQ (CER).
        "gu" to fleursSvq(omni = 6.9 to 14.0, turbo = 26.8 to 31.9),
        "kn" to fleursSvq(omni = 6.1 to 14.8, turbo = 19.6 to 26.5),
        "te" to fleursSvq(omni = 11.3 to 16.2, turbo = 25.1 to 29.0),
        "ta" to fleursSvq(omni = 10.7 to 11.4, turbo = 24.1 to 21.1),
        // The nine only Omnilingual writes (#175, #180), CER.
        "ml" to fleurs(true, OMNI to 9.1),
        "ne" to fleurs(true, OMNI to 13.7),
        "pa" to fleurs(true, OMNI to 14.2),
        "as" to fleurs(true, OMNI to 15.0),
        "sd" to fleurs(true, OMNI to 21.1),
        "am" to fleurs(true, OMNI to 11.6),
        "ka" to fleurs(true, OMNI to 7.1, GIGAAM_ML to 1.7),
        "my" to fleurs(true, OMNI to 15.0),
        "km" to fleurs(true, OMNI to 22.9),
        // #180's rows for languages Omnilingual wasn't offered in then: Marathi and Swahili since #264 (Marathi CER; WER).
        "mr" to fleurs(true, TURBO to 26.2, OMNI to 13.4),
        "hy" to fleurs(false, TURBO to 48.5, OMNI to 27.3, GIGAAM_ML to 5.5),
        "sw" to fleurs(false, TURBO to 37.8, OMNI to 23.8),
        // #208: GigaAM Multilingual's languages that only turbo served (Kyrgyz: nothing), FLEURS WER.
        "kk" to fleurs(false, TURBO to 24.2, OMNI to 25.1, GIGAAM_ML to 5.3),
        "ky" to fleurs(false, OMNI to 27.1, GIGAAM_ML to 6.1),
        "uz" to fleurs(false, TURBO to 101.0, OMNI to 39.9, GIGAAM_ML to 5.1),
        "be" to fleurs(false, TURBO to 75.0, OMNI to 30.0, GIGAAM_ML to 4.4),
        "tg" to fleurs(false, TURBO to 112.4, OMNI to 22.8, GIGAAM_ML to 11.2),
        "az" to fleurs(false, TURBO to 27.7, OMNI to 40.9, GIGAAM_ML to 6.3),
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
     * (14.4, the best) reads Good, not Fair. Its Vietnamese (15.0) and
     * turbo's (14.1) did too, and Canary 1B v2's Greek (18.5), until Cohere
     * Transcribe 2.0 Nano measured far better there (6.6 and 8.9, #202, #240).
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

    /**
     * [engine]'s marker for [language], the language the user speaks
     * (`SpeechPrefs.spokenLanguage`, #76), measured (check
     * [QualityRating.language]):
     *
     * 1. in [language] when the engine is offered for it;
     * 2. else in English when it is offered for English;
     * 3. else in its main language: the first of [EngineLanguages.of] that was
     *    measured (Japanese for Parakeet Japanese, Hindi for Nemotron 3.5).
     *    The card says "Tested in Japanese" and,
     *    from [app.marmalade.stt.ui.screen.languageNote], that it doesn't
     *    transcribe the user's language; "Not rated" would hide a measured
     *    engine as if nobody had tested it.
     *
     * Null only for an engine measured in none of its languages.
     *
     * The app no longer reads it since #227: the meters rate each language on
     * its own ([stars], `engineAccuracy`), "?" where it wasn't measured.
     * EngineRatingsTest still pins every language's stars through it; moving
     * those tests to [stars] and removing this waits for #261, which edits the
     * same tests.
     */
    fun rating(engine: SttEngineDescriptor, language: String): QualityRating? {
        fun measured(code: String): QualityRating? {
            if (!EngineLanguages.supports(engine, code)) return null
            return error(engine.id, code)?.let { QualityRating(stars(code, it), code) }
        }
        return measured(EngineLanguages.normalize(language)) ?: measured("en")
            ?: EngineLanguages.of(engine).firstNotNullOfOrNull(::measured)
    }
}
