package app.marmalade.stt.recognizer

import app.marmalade.stt.data.SpeechPrefs
import app.marmalade.stt.install.EngineLanguages
import app.marmalade.stt.install.EngineRecommender
import app.marmalade.stt.install.SetupEngineChoices
import app.marmalade.stt.install.SttEngineCatalog
import app.marmalade.stt.install.SttEngineDescriptor

/**
 * Which engine serves a request in a caller's language (#90): another app
 * asking for a language means it (a language-learning app asks for the
 * language being learned), so a request is never run by an engine that
 * can't hear it.
 */
sealed interface LanguageRoute {
    /** The active engine: no language asked, or the active engine transcribes it (or nothing is installed yet). */
    data object Active : LanguageRoute

    /** Another installed engine transcribes it: [engine] runs this request, the stored choice stays. */
    data class Engine(val engine: SttEngineDescriptor) : LanguageRoute

    /**
     * No installed engine transcribes it. [downloadable]: an engine the user
     * could download does (`ERROR_LANGUAGE_UNAVAILABLE`); otherwise none
     * does (`ERROR_LANGUAGE_NOT_SUPPORTED`).
     */
    data class Unavailable(val downloadable: Boolean) : LanguageRoute
}

/**
 * The route for a request in [language] (a BCP-47 tag, or null when the
 * caller set none).
 *
 * - The active engine keeps it when it transcribes the language.
 * - Otherwise the best installed engine for it that may run under [prefs]
 *   (the recommender's near-best order, `EngineRecommender.nearBest`, then
 *   its preference order). Canary 1B v2 only in its 9 languages
 *   (`EngineRecommender.CANARY_1B_V2_RECOMMENDED`, #112, #119) or where no other
 *   installed engine has the language: elsewhere it is about twice Ultra's
 *   cost (since #117; 4x before) and no better than what the recommender picks.
 * - X-ASR (#234) writes Simplified characters only: a request in Traditional
 *   ones (`EngineLanguages.isTraditionalChinese`: zh-TW, zh-Hant, …) goes to
 *   another installed Chinese engine, even past an active X-ASR, and to X-ASR
 *   only when no other is installed.
 * - With nothing installed at all, the active engine still takes a language
 *   some engine could transcribe, so the caller hears "no model" as before
 *   (`ERROR_LANGUAGE_UNAVAILABLE` too); one no engine knows is unsupported.
 *
 * @param installed whether an engine's model is installed.
 */
fun routeLanguage(prefs: SpeechPrefs, language: String?, installed: (String) -> Boolean): LanguageRoute {
    if (language == null) return LanguageRoute.Active
    val code = EngineLanguages.normalize(language)
    val downloadable = prefs.visibleEngines.any { EngineLanguages.supports(it, code) }
    val active = prefs.activeEngine
    val usable = SttEngineCatalog.engines.filter { prefs.runnable(it) && installed(it.id) }
    if (usable.isEmpty()) return if (downloadable) LanguageRoute.Active else LanguageRoute.Unavailable(downloadable = false)
    if (active in supporting(language, usable)) return LanguageRoute.Active
    enginesFor(language, usable).firstOrNull()?.let { return LanguageRoute.Engine(it) }
    return LanguageRoute.Unavailable(downloadable)
}

/** The engines of [usable] that transcribe [language], X-ASR not for Traditional characters while another does. */
private fun supporting(language: String, usable: List<SttEngineDescriptor>): List<SttEngineDescriptor> {
    val traditional = EngineLanguages.isTraditionalChinese(language)
    return usable.filter { EngineLanguages.supports(it, language) }
        .let { all -> all.filterNot { traditional && it.id == SttEngineCatalog.XASR_ZH_EN }.ifEmpty { all } }
}

/** The engines of [usable] for [language] (a BCP-47 tag), best first ([routeLanguage]'s order). */
private fun enginesFor(language: String, usable: List<SttEngineDescriptor>): List<SttEngineDescriptor> {
    val code = EngineLanguages.normalize(language)
    val supporting = supporting(language, usable)
    val candidates = byPreference(
        supporting.filterNot { it.id == SttEngineCatalog.CANARY_1B_V2 && code !in EngineRecommender.CANARY_1B_V2_RECOMMENDED }
            .ifEmpty { supporting },
    )
    return EngineRecommender.nearBest(candidates, code)
}

/**
 * The best of the [usable] engines for the user's [languages] (BCP-47 tags,
 * the main one first; #293): the main language's best that serves them all
 * ([SetupEngineChoices.firstServingAll]), else its best, else the next language's.
 * An engine for none of them still beats no engine. Null only when [usable]
 * is empty.
 */
fun bestEngineFor(languages: List<String>, usable: List<SttEngineDescriptor>): SttEngineDescriptor? {
    val codes = languages.map(EngineLanguages::normalize)
    for (language in languages) {
        val engines = enginesFor(language, usable)
        (SetupEngineChoices.firstServingAll(engines, codes) ?: engines.firstOrNull())?.let { return it }
    }
    return byPreference(usable).firstOrNull()
}

/** [engines] in the recommender's preference order, the rest after them in catalog order. */
private fun byPreference(engines: List<SttEngineDescriptor>): List<SttEngineDescriptor> =
    engines.sortedBy { EngineRecommender.preference.indexOf(it.id).let { i -> if (i < 0) Int.MAX_VALUE else i } }

/**
 * The languages the RecognitionService reports (`onCheckRecognitionSupport`,
 * the language-details broadcast), as BCP-47 tags.
 *
 * @property installed what the installed engines that may run transcribe now:
 *   the active engine's first, the spoken language
 *   ([SpeechPrefs.spokenLanguage]) leading, then the other engines'.
 * @property downloadable what an engine the user could download would add.
 */
data class RecognitionLanguages(val installed: List<String>, val downloadable: List<String>)

/**
 * [RecognitionLanguages] under [prefs]. The phone's full tag ([systemLocale],
 * e.g. "en-US": [app.marmalade.stt.data.phoneLanguageTag]) follows its language, so a caller asking for its own locale
 * finds it.
 */
fun recognitionLanguages(prefs: SpeechPrefs, systemLocale: String, installed: (String) -> Boolean): RecognitionLanguages {
    val spoken = prefs.spokenLanguage(systemLocale)
    val active = prefs.activeEngine
    val usable = SttEngineCatalog.engines.filter { prefs.runnable(it) && installed(it.id) }
    val installedCodes = listOfNotNull(active.takeIf { it in usable }).plus(usable - active)
        .flatMap { EngineLanguages.of(it).sorted() }
        .distinct()
        .sortedByDescending { it == spoken }
    val downloadable = prefs.visibleEngines.filterNot { it in usable }
        .flatMap { EngineLanguages.of(it) }
        .distinct()
        .filterNot { it in installedCodes }
        .sorted()
    val system = EngineLanguages.normalize(systemLocale)
    fun withSystemTag(codes: List<String>) =
        codes.flatMap { if (it == system && systemLocale != it) listOf(it, systemLocale) else listOf(it) }
    return RecognitionLanguages(withSystemTag(installedCodes), withSystemTag(downloadable))
}
