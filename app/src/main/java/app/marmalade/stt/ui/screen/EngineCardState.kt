package app.marmalade.stt.ui.screen

import app.marmalade.stt.data.SpeechPrefs
import app.marmalade.stt.install.EngineLanguages
import app.marmalade.stt.install.EngineRecommender
import app.marmalade.stt.install.InstallState
import app.marmalade.stt.install.LanguageOptions
import app.marmalade.stt.install.SpeedBudget
import app.marmalade.stt.install.SttEngineCatalog
import app.marmalade.stt.install.SttEngineDescriptor
import java.util.Locale

// What an Engines card offers and where it sits in the list (#27). Plain
// functions so they are unit-tested; EnginesScreen only draws the result.

/** The card's radio row: shown for an installed engine, which one tap picks. */
enum class EngineSelection {
    /** Installed and in use: the radio is on. */
    SELECTED,

    /** Installed and pickable ([EngineUse.AVAILABLE]): tapping the card picks it. */
    SELECTABLE,

    /** Not installed, downloading or damaged: no radio row, the install actions instead. */
    NONE,
}

/** An engine card's radio row and its buttons. */
data class EngineCardUi(val selection: EngineSelection, val actions: List<EngineAction>)

/**
 * The card for [engine] in [state]. An intact install gets the radio row and
 * a "Remove" button ("Check files" stays in the info dialog); everything else
 * gets the info dialog's install actions ([engineActions]), so a damaged model
 * offers "Remove" next to "Download again" on the card too. [prefs] is null
 * until the settings have been read: no radio then, rather than a guess.
 * An install of previous files with an [update] (#119) keeps its radio row and
 * adds "Update", or its update's download buttons while that runs.
 */
fun engineCardUi(
    engine: SttEngineDescriptor,
    state: InstallState,
    prefs: SpeechPrefs?,
    update: InstallState? = null,
): EngineCardUi {
    if (state != InstallState.Installed) return EngineCardUi(EngineSelection.NONE, engineActions(state, onDetail = true))
    val selection = when (prefs?.let { engineUse(engine, state, it) }) {
        EngineUse.IN_USE -> EngineSelection.SELECTED
        EngineUse.AVAILABLE -> EngineSelection.SELECTABLE
        EngineUse.UNAVAILABLE, null -> EngineSelection.NONE
    }
    val actions = when (update) {
        null -> listOf(EngineAction.REMOVE)
        InstallState.NotInstalled -> listOf(EngineAction.REMOVE, EngineAction.UPDATE)
        else -> engineActions(state, onDetail = false, update)
    }
    return EngineCardUi(selection, actions)
}

/**
 * The engine ids [engineGroups] counts as on the phone: any [states] entry but
 * NotInstalled, so a paused, failed or damaged download is listed too, and a
 * retired engine's can still be finished (#240).
 */
fun onPhone(states: Map<String, InstallState>): Set<String> = states.filterValues { it != InstallState.NotInstalled }.keys

/**
 * The Engines list: [main] as full cards, then [other] as compact rows
 * behind the "Other engines" button (empty: no button).
 */
data class EngineGroups(val main: List<SttEngineDescriptor>, val other: List<SttEngineDescriptor>)

/**
 * Splits the catalog for the Engines tab (Max, 2026-09-28). [prefs] gives the
 * phone's speed and the settings; [installed] the ids with files on the phone.
 *
 * - [EngineGroups.main]: the user (non-developer) engines within this
 *   phone's speed budget, plus the default, the engine in use, the
 *   recommended one and Whisper turbo where it is the "slow only" engine for
 *   one of the user's languages ([slowOnlyFact], #264) whatever their speed.
 *   The recommended one first, or the slow-only one where the recommended
 *   one writes none of the user's languages ([shownRecommendation]).
 * - [EngineGroups.other]: the user engines over the budget, installed
 *   engines not in [EngineGroups.main] (so their files can be removed), and
 *   with Developer engines on every other engine, developer engines last.
 *
 * When the recommended engine is one of [EngineRecommender.SOLE_RECOMMENDATIONS]
 * (#202: Cohere Transcribe 2.0 Nano, recommended only for its own 14 languages),
 * [EngineGroups.main] is just it and the engine in use: every other engine
 * waits under "Other engines", still installable and usable (Max, 2026-12-10).
 *
 * An engine whose RAM gate this phone fails ([SttEngineDescriptor.allowedOn],
 * [SpeechPrefs.deviceTotalMemBytes]) shows nowhere unless it is installed or in use.
 * So does a retired engine ([SttEngineDescriptor.retired], #240: Granite Speech):
 * it isn't offered to phones that don't have it, and stays where a phone has
 * its files, even half-downloaded ones, which can still be finished there.
 *
 * Each group keeps catalog order, which runs from the everyday engines to the
 * experimental ones, so the list doesn't reshuffle when the phone's speed is
 * re-measured. [catalog] is [SttEngineCatalog.engines] (tests pass others).
 */
fun engineGroups(
    prefs: SpeechPrefs,
    installed: Set<String>,
    catalog: List<SttEngineDescriptor> = SttEngineCatalog.engines,
    systemLocale: String = Locale.getDefault().toLanguageTag(),
): EngineGroups {
    val recommendedId = prefs.recommendedEngineId
    val activeId = prefs.activeEngine.id
    // #264: Whisper turbo where it is all one of the user's languages has, whatever its speed.
    val slowOnly = catalog.firstOrNull { slowOnlyFact(it, prefs, systemLocale) != null }?.id
    val listed = catalog.filter {
        it.id in installed || it.id == activeId || it.allowedOn(prefs.deviceTotalMemBytes) && !it.retired
    }
    val sole = recommendedId in EngineRecommender.SOLE_RECOMMENDATIONS && listed.any { it.id == recommendedId }
    val pinned = if (sole) setOfNotNull(activeId, recommendedId, slowOnly) else setOfNotNull(SttEngineCatalog.default.id, activeId, recommendedId, slowOnly)
    val main = listed.filter { engine ->
        engine.id in pinned || !sole && !engine.developer &&
            !SpeedBudget.overBudget(engine, prefs.speedBudget, prefs.engineCosts, prefs.tooSlowEngineIds)
    }
    // First: the recommended engine; where its badge doesn't show (shownRecommendation), the slow-only one.
    val first = if (shownRecommendation(prefs, systemLocale) == recommendedId) recommendedId else slowOnly
    val recommended = main.firstOrNull { it.id == first }
    val other = listed.filter { engine ->
        engine !in main && (prefs.developerEngines || engine.id in installed || !engine.developer)
    }
    return EngineGroups(
        main = listOfNotNull(recommended) + (main - setOfNotNull(recommended)),
        other = other.sortedBy { it.developer },
    )
}

/**
 * The card's language line (#27): [engine] doesn't transcribe the language
 * the user speaks ([language], [SpeechPrefs.spokenLanguage]). On the engine
 * in use it names [suggestion], the engine recommended for the phone, when
 * that one does.
 *
 * @property choices non-empty for an engine that can't detect the language
 *   (Canary, #45) while Settings → Recognition language names none (the
 *   phone's language, or Detect automatically) and the
 *   system language isn't one of its own: the card asks for one of these
 *   codes instead, as the engine would otherwise get its default language.
 */
data class LanguageNote(
    val language: String,
    val suggestion: SttEngineDescriptor?,
    val choices: List<String> = emptyList(),
)

/**
 * The note for [engine], or null: it transcribes the language, the settings
 * aren't read yet, or no listed engine transcribes the language either (then
 * every card would say so, and the recommendation already fell back to
 * English). An engine without auto-detect on Auto always gets its note
 * ([LanguageNote.choices]): it would run in the wrong language whatever the
 * other engines cover. Not when Developer engines set its language
 * ([SpeechPrefs.languageOverride]), nor when it chooses among others of the
 * user's (Canary 1B v2, [SpeechPrefs.detectAmongFor]): then it runs in a
 * language it has, and only the usual note can show.
 */
fun languageNote(engine: SttEngineDescriptor, prefs: SpeechPrefs?, systemLocale: String): LanguageNote? {
    if (prefs == null) return null
    val language = prefs.spokenLanguage(systemLocale)
    if (EngineLanguages.supports(engine, language)) return null
    val options = engine.languageOptions
    if (prefs.chosenLanguage == null && options != null && LanguageOptions.AUTO !in options.codes &&
        prefs.languageOverride(engine) == null && prefs.detectAmongFor(engine, systemLocale).isEmpty()
    ) {
        return LanguageNote(language, suggestion = null, choices = options.codes)
    }
    val visible = prefs.visibleEngines
    if (visible.none { EngineLanguages.supports(it, language) }) return null
    val suggestion = prefs.recommendedEngineId?.let(SttEngineCatalog::byId)
        ?.takeIf { prefs.activeEngine.id == engine.id && it.id != engine.id && EngineLanguages.supports(it, language) }
    return LanguageNote(language, suggestion)
}

/**
 * Settings → Recognition language's note (#205): the engine in use
 * ([engine]) transcribes several languages but takes no language
 * ([SttEngineDescriptor.languageOptions] null, Parakeet Ultra), so it works
 * the language out itself and the setting can't steer it. [alternative] is
 * the recommended engine when these settings tell it the language the user
 * speaks ([language], [SpeechPrefs.languageFor]): not on Detect
 * automatically, nor with several languages on Auto.
 */
data class LanguageSettingNote(
    val engine: SttEngineDescriptor,
    val language: String,
    val alternative: SttEngineDescriptor?,
)

/** The note under [prefs], or null: the engine in use takes the language, or has only one. */
fun languageSettingNote(prefs: SpeechPrefs, systemLocale: String): LanguageSettingNote? {
    val engine = prefs.activeEngine
    if (engine.languageOptions != null || EngineLanguages.of(engine).size < 2) return null
    val language = prefs.spokenLanguage(systemLocale)
    // Only an engine that would be told the language: not one that detects on these settings.
    val alternative = prefs.recommendedEngineId?.let(SttEngineCatalog::byId)
        ?.takeIf { it.id != engine.id && EngineLanguages.normalize(prefs.languageFor(it, systemLocale)) == language }
    return LanguageSettingNote(engine, language, alternative)
}

/**
 * The language the QUALITY meters rate engines in (#76): the one the user
 * dictates in, Settings → Recognition language, or on Auto [systemLocale]
 * (the UI locale, a BCP-47 tag) ([SpeechPrefs.spokenLanguage]); the UI locale
 * too until the settings have been read ([prefs] null). Normalised.
 */
fun ratingLanguage(prefs: SpeechPrefs?, systemLocale: String): String =
    prefs?.spokenLanguage(systemLocale) ?: EngineLanguages.normalize(systemLocale)

/**
 * The languages the accuracy meters rate engines in (#227, [EngineMeters]),
 * normalised, the main one first: the user's languages ("Languages you
 * speak", #244: [SpeechPrefs.autoLanguages]) on Auto when there are two or
 * more, as the recommendation reads them; else the one [ratingLanguage].
 */
fun ratingLanguages(prefs: SpeechPrefs?, systemLocale: String): List<String> {
    val auto = prefs?.autoLanguages?.takeIf { prefs.chosenLanguage == null && it.size >= 2 }
        ?: return listOf(ratingLanguage(prefs, systemLocale))
    return auto.map(EngineLanguages::normalize).distinct()
}

/**
 * The recommended engine's id for the Engines tab's "Recommended for you"
 * ([SpeechPrefs.recommendedEngineId]), or null when it writes none of the
 * user's languages ([ratingLanguages]) while a listed engine does (#264): a
 * Hebrew phone's recommendation is an English engine, as for any language
 * no recommendable engine covers, and Whisper turbo, which writes Hebrew,
 * is shown for what it is ([slowOnlyFact]). A language nothing writes
 * (Zulu) keeps the badge on the English engine, as before.
 */
fun shownRecommendation(prefs: SpeechPrefs?, systemLocale: String): String? {
    val id = prefs?.recommendedEngineId ?: return null
    // A recommendation stored under older rules may name turbo (#264) until the calibrator redoes it.
    if (id in EngineRecommender.NOT_RECOMMENDED) return null
    val engine = SttEngineCatalog.byId(id) ?: return id
    val languages = ratingLanguages(prefs, systemLocale)
    // Another engine writes one of them and fits this phone (turbo too big for it doesn't count, #264).
    val memory = prefs.deviceTotalMemBytes
    fun fits(e: SttEngineDescriptor) = memory == null || EngineRecommender.fitsMemory(e, memory, prefs.engineCosts)
    val elsewhere = languages.none { EngineLanguages.supports(engine, it) } &&
        languages.any { code -> prefs.visibleEngines.any { EngineLanguages.supports(it, code) && fits(it) } }
    return id.takeUnless { elsewhere }
}

/**
 * Whisper turbo's "slow only" fact (#264) for the user's languages
 * ([ratingLanguages]) no engine may be recommended for
 * ([EngineRecommender.slowOnly]), with those of them no other listed engine
 * writes; null for any other engine, or where it doesn't apply.
 */
fun slowOnlyFact(engine: SttEngineDescriptor, prefs: SpeechPrefs?, systemLocale: String): EngineFact.SlowOnly? {
    if (prefs == null || engine.id != EngineRecommender.SLOW_ONLY) return null
    val memory = prefs.deviceTotalMemBytes ?: Long.MAX_VALUE
    val languages = ratingLanguages(prefs, systemLocale).filter { EngineRecommender.slowOnly(it, memory)?.id == engine.id }
    if (languages.isEmpty()) return null
    return EngineFact.SlowOnly(languages.filter { code -> prefs.visibleEngines.none { it.id != engine.id && EngineLanguages.supports(it, code) } })
}

/**
 * The user's other languages ([ratingLanguages] after the main one, which
 * [languageNote] covers) that [engine] doesn't transcribe but a listed
 * engine does: the card adds "Doesn't transcribe X" for them, as they get
 * no meter (#227). Empty until the settings are read.
 */
fun missingLanguages(engine: SttEngineDescriptor, prefs: SpeechPrefs?, systemLocale: String): List<String> {
    if (prefs == null) return emptyList()
    return ratingLanguages(prefs, systemLocale).drop(1).filter { code ->
        !EngineLanguages.supports(engine, code) && prefs.visibleEngines.any { EngineLanguages.supports(it, code) }
    }
}
