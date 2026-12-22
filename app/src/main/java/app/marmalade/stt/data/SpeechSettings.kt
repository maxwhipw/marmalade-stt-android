package app.marmalade.stt.data

import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import app.marmalade.stt.install.EngineFamily
import app.marmalade.stt.install.EngineLanguages
import app.marmalade.stt.install.EngineRecommender
import app.marmalade.stt.install.EngineSpeed
import app.marmalade.stt.install.LanguageOptions
import app.marmalade.stt.install.SetupChoices
import app.marmalade.stt.install.SetupEngineChoices
import app.marmalade.stt.install.SpeedBudget
import app.marmalade.stt.install.SpeedTier
import app.marmalade.stt.install.SttEngineCatalog
import app.marmalade.stt.install.SttEngineDescriptor
import app.marmalade.stt.speech.EndOfDictation
import app.marmalade.stt.speech.EndWords
import app.marmalade.stt.speech.ListenSurface
import app.marmalade.stt.speech.NoiseReduction
import app.marmalade.stt.speech.OrtTuning
import app.marmalade.stt.speech.Patience
import app.marmalade.stt.speech.SessionOptions
import app.marmalade.stt.speech.VoiceIsolation
import app.marmalade.stt.speech.WarmHoldTime
import app.marmalade.stt.speech.turn.TurnDetector
import app.marmalade.stt.speech.whisperBudgetRaises
import app.marmalade.stt.textproc.TextProcConfig
import java.io.IOException
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * The user's speech settings.
 *
 * @property minSilenceSeconds how long a pause ends an utterance (0.3–1.5 s,
 *   default [SessionOptions.DEFAULT_MIN_SILENCE_SECONDS]), in
 *   [EndOfDictation.PAUSE] mode, on the Dictate screen, and for Smart Turn
 *   if its model fails to load (and between utterances in End word and Tap
 *   stop).
 * @property keyboardEnd Settings → End of speech → Voice keyboard (#43):
 *   [EndOfDictation.SMART_TURN] by default since #235 (Max 2026-12-19: a
 *   tap stops on its own at the end of speech; a second tap always stops
 *   it; holding stays push to talk), or [EndOfDictation.TAP_STOP] ("only a
 *   tap") or another auto mode ([ListenSurface.KEYBOARD]). Only Settings
 *   stores it, so a user who chose Tap to stop keeps it and one who never
 *   chose gets the new default. "Patient mode" from before #43 never shipped
 *   in a release; its old key isn't read.
 * @property appsEnd Settings → End of speech → Other apps (#43): the
 *   speak-now sheet and the RecognitionService. [EndOfDictation.SMART_TURN]
 *   by default; one of [APPS_ENDS].
 * @property appsEndChosen the user chose [appsEnd] in Settings (it is
 *   stored): short commands then get it too ([endFor], #120).
 * @property patience how patient Smart Turn is, on every surface that uses it.
 * @property endWords the end words for [EndOfDictation.END_WORD], lower case;
 *   never empty.
 * @property keepModelLoaded Settings → Keep engine ready: keep the model in
 *   memory between sessions. Off (the default since #42, Max 2026-09-29)
 *   frees the engine's memory (about 0.6–4 GB, [SpeedBudget.REFERENCE]) after
 *   each session at the cost of a reload next time; on suits people who
 *   dictate often. A value the user set is kept.
 * @property warmHold Settings → Advanced → Keep the engine loaded after use
 *   (#262): how long the model stays after a session with Keep engine ready
 *   off ([app.marmalade.stt.speech.WarmHold]). [WarmHoldTime.AUTOMATIC] by
 *   default; only Settings stores it.
 * @property advancedExpanded Settings shows its Advanced section open
 *   (remembered, collapsed by default, #262).
 * @property selectedEngineId the engine the user picked on the Engines tab;
 *   null until they pick one. What runs is [activeEngine].
 * @property developerEngines show the developer engines (#13) on the Engines
 *   tab and let one be picked. Off by default.
 * @property recognitionLanguage Settings → Recognition language (#27): an
 *   ISO 639 code from [EngineLanguages.userChoices]; [AUTO] ("", the default)
 *   for the phone's language; or [DETECT], "Detect automatically" (#205), for
 *   people who speak more than one language. Picks the recommended engine
 *   (the phone's language on [AUTO] and [DETECT]) and is the language hint
 *   for engines that take one ([languageFor]). Choosing a language adds it
 *   to [addedLanguages] (#103, #244): it is the main one of the languages
 *   the user speaks.
 * @property addedLanguages the languages the user added to "Languages you
 *   speak" (#103, #244, [UserLanguages]), in the order added. An install
 *   from before them with a [recognitionLanguage] chosen starts with that one.
 * @property excludedLanguages languages the phone names that the user took
 *   off the list (stored as their own set, never a snapshot of the list, so
 *   a language the phone gains later shows up by itself).
 * @property autoLanguages what Recognition language's Auto stands for (#244,
 *   Max's card R): the list's languages an engine is for, the main one
 *   first, as the phone's own tags ([UserLanguages.autoTags]). A derived
 *   default that [UserLanguageStore] rewrites whenever the list or the
 *   phone's languages change, never the user's choice: the recognizer and
 *   the recommender read it without the phone's signals. Empty until first
 *   written: Auto then means the system language, as before #244.
 * @property engineLanguages per-engine language override, by engine id: the
 *   info dialog's Language row, offered only with Developer engines on, and
 *   only applied then.
 * @property deviceProbeMs the phone's CPU probe time (#27,
 *   [app.marmalade.stt.speech.SpeedProbe]); null until measured.
 * @property deviceProbeThreads the recognizer thread count when it was
 *   measured, which sets each engine's cost ([engineCosts]).
 * @property deviceTotalMemBytes the phone's RAM (`totalMem`), stored with each
 *   recommendation; null until then. Engines that fit it only without ONNX
 *   Runtime's memory arena cost more ([engineCosts], #47).
 * @property tooSlowEngineIds engines that fell behind real time in a session
 *   on this phone (#30, [app.marmalade.stt.speech.SpeechEngineManager.tooSlow]):
 *   over the speed budget whatever their reference cost. Cleared by
 *   re-measuring the phone's speed, and for one engine when it stops running
 *   its previous files (#117: the evidence was about those).
 * @property previousFilesEngineIds engines this phone runs from their
 *   [SttEngineDescriptor.previousFiles] (#119's Update not taken yet), kept
 *   in step with the installer by
 *   [app.marmalade.stt.speech.SpeedCalibrator.syncPreviousFiles]: they are
 *   priced on those files ([engineCosts], [SpeedBudget.withPrevious], #117).
 * @property recommendedEngineId the engine recommended for this phone's
 *   language and hardware ([app.marmalade.stt.install.EngineRecommender]),
 *   always a user engine.
 * @property recommendationRules the [EngineRecommender.RULES_VERSION] that
 *   [recommendedEngineId] was chosen under; null when stored before #50.
 *   When it isn't the current one, startup recommends again
 *   ([recommendationOutdated]).
 * @property ortTuningId Settings → Developer: ONNX Runtime tuning (#31,
 *   [OrtTuning.id]); null for "Default", each engine's own
 *   ([SttEngineDescriptor.ortTuning], #119). Only applied with Developer
 *   engines on.
 * @property otherEnginesExpanded the Engines tab shows its "Other engines"
 *   (remembered, collapsed by default).
 * @property removeFillers Settings → Text cleanup → Remove filler words, stored with the `:textproc`
 *   settings ([DataStoreTextProcSettings]); read here because it decides how Cohere Transcribe 2
 *   decodes ([cohereVerbatimFor], #209).
 */
data class SpeechPrefs(
    val minSilenceSeconds: Float = SessionOptions.DEFAULT_MIN_SILENCE_SECONDS,
    val keyboardEnd: EndOfDictation = EndOfDictation.SMART_TURN,
    val appsEnd: EndOfDictation = EndOfDictation.SMART_TURN,
    val appsEndChosen: Boolean = false,
    val patience: Patience = Patience.NORMAL,
    val endWords: List<String> = EndWords.DEFAULT,
    val keepModelLoaded: Boolean = false,
    val warmHold: WarmHoldTime = WarmHoldTime.AUTOMATIC,
    val advancedExpanded: Boolean = false,
    val selectedEngineId: String? = null,
    val developerEngines: Boolean = false,
    val recognitionLanguage: String = AUTO,
    val addedLanguages: List<String> = emptyList(),
    val excludedLanguages: Set<String> = emptySet(),
    val autoLanguages: List<String> = emptyList(),
    val engineLanguages: Map<String, String> = emptyMap(),
    val deviceProbeMs: Long? = null,
    val deviceProbeThreads: Int = SpeedBudget.REFERENCE_THREADS,
    val deviceTotalMemBytes: Long? = null,
    val tooSlowEngineIds: Set<String> = emptySet(),
    val previousFilesEngineIds: Set<String> = emptySet(),
    val recommendedEngineId: String? = null,
    val recommendationRules: String? = null,
    val ortTuningId: String? = null,
    val otherEnginesExpanded: Boolean = false,
    val removeFillers: Boolean = TextProcConfig().removeFillers,
) {
    /**
     * Settings → Developer's ONNX Runtime tuning, [ortTuningId] while Developer
     * engines are on; null: none picked, so each engine's files run with their
     * own ([SttEngineDescriptor.ortTuning], #119; applied by
     * [app.marmalade.stt.speech.SpeechEngineManager.tuningFor]).
     */
    val ortTuningOverride: OrtTuning?
        get() = ortTuningId?.takeIf { developerEngines }?.let { OrtTuning.parse(it) }

    /** This phone's speed against the Pixel 8a (2.0 = twice as fast), or null until measured. */
    val deviceSpeedFactor: Double? get() = deviceProbeMs?.let { SpeedBudget.speedFactor(it) }

    /** How much decode cost this phone affords, in Parakeet Ultra units ([SpeedBudget.budget]). */
    val speedBudget: Double get() = SpeedBudget.budget(deviceSpeedFactor)

    /**
     * Each engine's cost and memory on this phone: at its recognizer threads
     * ([SpeedBudget.costsAt]) and, once its RAM is known, as it runs there
     * ([SpeedBudget.forPhone]).
     */
    val engineCosts: Map<String, EngineSpeed>
        get() = SpeedBudget.costsAt(deviceProbeThreads, SpeedBudget.forPhone(deviceTotalMemBytes, costReference))

    /** The cost table for the files this phone has: [SpeedBudget.REFERENCE] with [previousFilesEngineIds]' previous rows. */
    val costReference: Map<String, EngineSpeed>
        get() = SpeedBudget.withPrevious(previousFilesEngineIds)

    /** [engine]'s speed tier on this phone ([SpeedBudget.speedTier]); null when it was never measured. */
    fun speedTier(engine: SttEngineDescriptor): SpeedTier? =
        SpeedBudget.speedTier(engine, speedBudget, engineCosts, tooSlowEngineIds)

    /**
     * "Languages you speak" (#103, #244) from the phone's [signals] and the
     * user's additions and removals; a chosen [recognitionLanguage] leads.
     */
    fun userLanguages(signals: LanguageSignals): List<UserLanguage> =
        UserLanguages.merge(signals, addedLanguages, excludedLanguages, chosenLanguage)

    /**
     * The engine to recommend for this phone ([EngineRecommender.recommend]):
     * the language spoken ([spokenLanguage] of [systemLocale]), [totalMemBytes]
     * of RAM and the speed budget. The full tag goes in, not just its
     * language: Chinese in Traditional characters (zh-TW, zh-Hant) gets
     * another engine than Simplified (#234). A plain "Chinese" chosen on a
     * phone set to Traditional characters counts as Traditional: someone on
     * a Taiwanese phone who picks Chinese almost certainly writes it. With no
     * language chosen and two or more on the list ([autoLanguages]), the
     * engine that serves them all ([SetupEngineChoices.forLanguages], #244,
     * Max's card R).
     */
    fun recommendation(
        totalMemBytes: Long,
        systemLocale: String = Locale.getDefault().toLanguageTag(),
    ): EngineRecommender.Recommendation {
        autoSet?.let { tags ->
            return SetupEngineChoices.forLanguages(tags, totalMemBytes, speedBudget, recommendationReference, tooSlowEngineIds)
        }
        return EngineRecommender.recommend(
            recommendationLanguage(systemLocale),
            totalMemBytes,
            speedBudget,
            reference = recommendationReference,
            tooSlow = tooSlowEngineIds,
        )
    }

    /** The languages the engines serve together: [autoLanguages] when no language is chosen and it has two or more. */
    private val autoSet: List<String>?
        get() = autoLanguages.takeIf { chosenLanguage == null && it.size >= 2 }

    /**
     * The setup guide's engines (#244) around [recommendation], made for these
     * same settings ([recommendation] with [totalMemBytes] and [systemLocale]).
     */
    fun setupChoices(
        recommendation: EngineRecommender.Recommendation,
        totalMemBytes: Long,
        systemLocale: String = Locale.getDefault().toLanguageTag(),
    ): SetupChoices {
        val set = autoSet
        return SetupEngineChoices.choices(
            recommendation,
            set?.first() ?: recommendationLanguage(systemLocale),
            totalMemBytes,
            speedBudget,
            reference = recommendationReference,
            tooSlow = tooSlowEngineIds,
            languages = set?.map(EngineLanguages::normalize).orEmpty(),
        )
    }

    /** The user's languages the engines are for, as tags, the main one first ([systemLocale]: as for [recommendation]). */
    fun recommendationLanguages(systemLocale: String = Locale.getDefault().toLanguageTag()): List<String> =
        autoSet ?: listOf(recommendationLanguage(systemLocale))

    /** The language tag [recommendation] asks for (see there): the chosen language, else the list's main one, else the system's. */
    private fun recommendationLanguage(systemLocale: String): String =
        chosenLanguage?.let { if (it == "zh" && EngineLanguages.isTraditionalChinese(systemLocale)) systemLocale else it }
            ?: autoLanguages.firstOrNull()
            ?: systemLocale

    /** The cost table [recommendation] reads: not yet for the phone's RAM, which recommend() applies itself. */
    private val recommendationReference: Map<String, EngineSpeed>
        get() = SpeedBudget.costsAt(deviceProbeThreads, costReference)

    /**
     * The end of speech on [surface] (#43): Pause on the Dictate screen,
     * [keyboardEnd] on the voice keyboard, [appsEnd] for other apps. One-shot
     * requests never get Tap stop or anything outside [APPS_ENDS] (#41: with
     * Tap stop no utterance would end until the caller stopped, holding the
     * mic open).
     *
     * A [shortCommand] from another app (#120: its own audio stream, or a
     * web-search hint) gets Pause while the user hasn't chosen an end of
     * speech for other apps: Max, 2026-10-25, "for the waze short commands
     * I think auto-stop is better. Longer speech yes smart turn". Smart
     * Turn's check costs about 0.9 s on a Pixel 6a, and a command has no
     * pause to think in. A choice the user made always wins.
     */
    fun endFor(surface: ListenSurface, shortCommand: Boolean = false): EndOfDictation = when (surface) {
        ListenSurface.DICTATE -> EndOfDictation.PAUSE
        ListenSurface.KEYBOARD -> keyboardEnd
        ListenSurface.APPS -> when {
            shortCommand && !appsEndChosen -> EndOfDictation.PAUSE
            else -> appsEnd.takeIf { it in APPS_ENDS } ?: DEFAULT_APPS_END
        }
    }

    /**
     * The engine's options for one session on [surface] ([endFor]).
     *
     * @param shortCommand see [endFor].
     * @param turnDetector the loaded Smart Turn model (`SmartTurnModel`), or
     *   null if it failed to load: Smart Turn then behaves as Pause.
     *   Passed on only in Smart Turn mode.
     */
    fun sessionOptions(surface: ListenSurface, shortCommand: Boolean = false, turnDetector: TurnDetector? = null): SessionOptions {
        val end = endFor(surface, shortCommand)
        return SessionOptions(
            end = end,
            minSilenceSeconds = minSilenceSeconds,
            endWords = endWords,
            turnDetector = turnDetector?.takeIf { end == EndOfDictation.SMART_TURN },
            patience = patience,
            noiseReduction = noiseReduction,
            voiceIsolation = voiceIsolation,
        )
    }

    /**
     * Sessions run DeepFilterNet3 (#169, [SessionOptions.noiseReduction]): off until its model ships, then
     * by [NoiseReduction.onByDefault] for the language the active engine writes ([cleanupLanguage]: its
     * hint, else its only language, else the language the user speaks). No setting yet: the switch waits
     * for the design lab.
     */
    val noiseReduction: Boolean
        get() = NoiseReduction.forSession(cleanupLanguage())

    /**
     * Sessions run voice isolation (#188, [SessionOptions.voiceIsolation]): off until its model ships, then
     * on beside [noiseReduction] for English ([VoiceIsolation.onByDefault], Max 2026-11-18) on a phone fast
     * enough for it ([deviceSpeedFactor], [VoiceIsolation.fastEnough]). No setting yet: the #187 lab.
     */
    val voiceIsolation: Boolean
        get() = VoiceIsolation.forSession(cleanupLanguage(), noiseReduction, deviceSpeedFactor)

    /** Some surface uses Smart Turn: its model is worth loading ahead of a session, and Settings shows its patience (#42). */
    val usesSmartTurn: Boolean
        get() = ListenSurface.entries.any { endFor(it) == EndOfDictation.SMART_TURN }

    /** True when any surface ends at an end word: Settings then shows the end words (#42). */
    val usesEndWord: Boolean
        get() = ListenSurface.entries.any { endFor(it) == EndOfDictation.END_WORD }

    /** The engine that runs: the selected one while it is visible, else the recommended one, else the default. */
    val activeEngine: SttEngineDescriptor
        get() = SttEngineCatalog.effective(selectedEngineId, developerEngines, recommendedEngineId)

    /** [engine] runs if selected ([SttEngineCatalog.runnable] under these settings). */
    fun runnable(engine: SttEngineDescriptor): Boolean = SttEngineCatalog.runnable(engine, developerEngines)

    /** The engines listed under these settings ([SttEngineCatalog.visibleTo]). */
    val visibleEngines: List<SttEngineDescriptor>
        get() = SttEngineCatalog.visibleTo(developerEngines)

    /**
     * The language the user speaks: [recognitionLanguage], or on Auto the
     * list's main one ([autoLanguages]), else the system's ([systemLocale], a
     * BCP-47 tag), as a normalised ISO 639 code.
     * The recommendation ([app.marmalade.stt.install.EngineRecommender]) and
     * the engine cards' language check use it.
     */
    fun spokenLanguage(systemLocale: String = Locale.getDefault().toLanguageTag()): String =
        EngineLanguages.normalize(chosenLanguage ?: autoLanguages.firstOrNull() ?: systemLocale)

    /** The language chosen in Settings → Recognition language; null for the phone's ([AUTO]) and for [DETECT]. */
    val chosenLanguage: String?
        get() = recognitionLanguage.takeUnless { it == AUTO || it == DETECT }

    /**
     * The info dialog's "Language for this engine" for [engine] when it
     * applies: Developer engines on and one of the engine's codes. Else null.
     */
    fun languageOverride(engine: SttEngineDescriptor): String? {
        val options = engine.languageOptions ?: return null
        return engineLanguages[engine.id]?.takeIf { developerEngines && it in options.codes }
    }

    /**
     * The language hint for [engine]; empty for auto-detect, and for engines
     * that take no hint.
     *
     * 1. With Developer engines on, the engine's own override
     *    ([engineLanguages]) wins while it is one of its options.
     * 2. A chosen [recognitionLanguage] is the hint wherever the engine takes
     *    it; an engine that doesn't gets its default (auto-detect where it
     *    has it, so it can still hear the language if it knows it).
     * 3. On [AUTO] (the user's languages, [autoLanguages], #244 card R) an
     *    engine is held to what the user speaks (#247). One language: every
     *    engine that takes it is told it (without a hint for it, by
     *    [detectAmongFor]). Two or more: engines that can choose among
     *    those do ([SttEngineDescriptor.detectsAmongSet]; one that has only
     *    one of them is told that one), the others that detect do so freely.
     * 4. On [DETECT] every engine that can detect does, among all its
     *    languages ([SttEngineDescriptor.detectsFreely]). Canary 1B v2 can't
     *    (it is wrong too often among its 25, #316): as in 3, it chooses among
     *    the user's or is told the one.
     *
     * Else, in 3 and 4, an engine that can't choose (Canary 180M) gets the
     * first of the user's languages (else the system's) that it takes, else
     * its default. Told a language other than the one spoken, Canary
     * translates.
     */
    fun languageFor(engine: SttEngineDescriptor, systemLocale: String = Locale.getDefault().toLanguageTag()): String {
        val options = engine.languageOptions ?: return ""
        languageOverride(engine)?.let { return it }
        if (recognitionLanguage == DETECT && engine.detectsFreely) return LanguageOptions.AUTO
        val spoken = autoLanguages.ifEmpty { listOf(systemLocale) }.map(EngineLanguages::normalize).distinct()
        val wanted = chosenLanguage ?: if (spoken.size == 1) spoken.single() else {
            // One that chooses among a set knows no other languages than the ones it is offered for.
            val among = if (engine.detectsAmongSet) spoken.filter { EngineLanguages.supports(engine, it) } else spoken
            if (engine.detectsAmongSet && among.size > 1 || engine.detectsFreely && among.size != 1) return LanguageOptions.AUTO
            among.firstOrNull { it in options.codes }
        }
        return wanted?.takeIf { it in options.codes } ?: options.default
    }

    /**
     * The languages [engine] detects among (#247, #316; sherpa patches 0018, 0019): the user's ([autoLanguages], else the
     * system's) that it transcribes, sorted. One alone is told that way, where the engine's hints don't have it
     * (Whisper turbo's Thai). Empty when [languageFor] tells the engine one, and when it detects among all it knows:
     * on [DETECT] (but Canary 1B v2 can't), with a developer's override, and where the engine can't be held to a set
     * ([SttEngineDescriptor.detectsAmongSet]). Part of the engine choice, so a change reloads
     * the engine.
     */
    fun detectAmongFor(engine: SttEngineDescriptor, systemLocale: String = Locale.getDefault().toLanguageTag()): List<String> {
        if (chosenLanguage != null || !engine.detectsAmongSet || languageOverride(engine) != null) return emptyList()
        if (recognitionLanguage == DETECT && engine.detectsFreely) return emptyList()
        if (languageFor(engine, systemLocale) != LanguageOptions.AUTO) return emptyList()
        return autoLanguages.ifEmpty { listOf(systemLocale) }.map(EngineLanguages::normalize).distinct()
            .filter { EngineLanguages.supports(engine, it) }
            .sorted()
    }

    /**
     * The language Whisper's token budget and decode cap go by when [engine]
     * detects the language (#127; `whisperMaxNewTokens`,
     * `UtteranceCap.maxDecodeSamples`): the language the user speaks
     * ([spokenLanguage]) for a Whisper engine on auto-detect, where its budget
     * can pass Whisper's 224 (`whisperBudgetRaises`). Else empty: with a hint
     * (the budget is the hint's), for other languages and for other engines.
     * Part of the engine choice, so empty wherever it changes nothing: a
     * different value reloads the engine.
     */
    fun budgetLanguageFor(engine: SttEngineDescriptor, systemLocale: String = Locale.getDefault().toLanguageTag()): String {
        if (engine.family != EngineFamily.WHISPER || languageFor(engine, systemLocale) != LanguageOptions.AUTO) return ""
        return spokenLanguage(systemLocale).takeIf(::whisperBudgetRaises).orEmpty()
    }

    /**
     * Whether Cohere Transcribe 2 runs verbatim for [engine] (#209, sherpa patch 0013's
     * `transcript_mode`): only when the user turned Remove filler words off where that switch applies,
     * English ([cleanupLanguageFor]; Settings greys it out for other languages). Otherwise it runs in
     * Cohere's clean mode, in every language: it drops fillers, most "you know"s and some false starts
     * (`docs/benchmarks/2026-12-cohere-transcribe-2.md`). False for other engines. Part of the engine
     * choice, so a change reloads a Cohere engine and no other.
     */
    fun cohereVerbatimFor(engine: SttEngineDescriptor, systemLocale: String = Locale.getDefault().toLanguageTag()): Boolean =
        engine.family == EngineFamily.COHERE_TRANSCRIBE && !removeFillers && cleanupLanguageFor(engine, systemLocale) == "en"

    /**
     * The language the text cleanup works in (#41, `TextProcConfig.language`):
     * its English-only rules (filler words, spoken commands and punctuation,
     * numbers as digits) run only when this is "en".
     *
     * 1. The active engine's language hint, when it sets one ([languageFor]):
     *    the engine writes that language.
     * 2. Else the engine's only language: an English-only engine writes
     *    English whatever the phone's language.
     * 3. Else the first of the user's languages that it chooses among
     *    ([detectAmongFor]): it never writes one it doesn't have.
     * 4. Else the language the user speaks ([spokenLanguage]).
     *
     * A multilingual engine on Auto (or Ultra, which takes no hint) may hear
     * another language than the phone's. The English rules then don't run on
     * English speech, which only leaves the text less tidy. The other way round
     * (English first, German spoken) they run on German; the filler words that
     * are German words are kept then ([cleanupOtherLanguagesFor]). The Japanese rules check the text itself: they
     * run only on a Final with a kana or kanji in it, so English heard on a
     * Japanese phone stays plain English (#60).
     */
    fun cleanupLanguage(systemLocale: String = Locale.getDefault().toLanguageTag()): String =
        cleanupLanguageFor(activeEngine, systemLocale)

    /**
     * [cleanupLanguage] as it would be with [engine] the active engine. The A/B
     * benchmark (#45) cleans each engine's transcript in this language.
     */
    fun cleanupLanguageFor(
        engine: SttEngineDescriptor,
        systemLocale: String = Locale.getDefault().toLanguageTag(),
    ): String {
        val hint = languageFor(engine, systemLocale)
        if (hint != LanguageOptions.AUTO) return EngineLanguages.normalize(hint)
        EngineLanguages.of(engine).singleOrNull()?.let { return it }
        val among = detectAmongFor(engine, systemLocale)
        return autoLanguages.map(EngineLanguages::normalize).firstOrNull { it in among } ?: spokenLanguage(systemLocale)
    }

    /**
     * The user's other languages that [engine] may write beside [cleanupLanguageFor]'s (#319,
     * `TextProcConfig.otherLanguages`): those of [autoLanguages] it transcribes. Empty when the engine is told
     * one language ([languageFor]) or the user chose one.
     */
    fun cleanupOtherLanguagesFor(
        engine: SttEngineDescriptor,
        systemLocale: String = Locale.getDefault().toLanguageTag(),
    ): Set<String> {
        if (chosenLanguage != null || languageFor(engine, systemLocale) != LanguageOptions.AUTO) return emptySet()
        return autoLanguages.map(EngineLanguages::normalize).filter { EngineLanguages.supports(engine, it) }.toSet() -
            cleanupLanguageFor(engine, systemLocale)
    }

    /**
     * These settings for one request that asked for [languageTag] (a caller's
     * `RecognizerIntent.EXTRA_LANGUAGE`, a BCP-47 tag): the language counts as
     * the chosen recognition language, so it is the hint wherever the engine
     * takes it ([languageFor]) and the cleanup language ([cleanupLanguage]).
     * The developer per-engine override doesn't apply: the caller asked. The
     * stored settings don't change.
     */
    fun forRequestLanguage(languageTag: String): SpeechPrefs =
        copy(recognitionLanguage = EngineLanguages.normalize(languageTag), engineLanguages = emptyMap())

    /**
     * A recommendation is stored, chosen under other rules than the current
     * [EngineRecommender.RULES_VERSION] (or before rules had a version). A
     * phone that never got one has nothing to update: the setup guide
     * recommends when it runs.
     */
    val recommendationOutdated: Boolean
        get() = recommendedEngineId != null && recommendationRules != EngineRecommender.RULES_VERSION

    /**
     * The engine to store as the selection before the recommendation becomes
     * [newRecommendation], or null: a new recommendation never switches to
     * an engine that isn't downloaded. With nothing selected the
     * recommended engine runs, so the engine running now is pinned when it
     * is installed ([isInstalled]).
     */
    fun engineToPin(newRecommendation: String, isInstalled: (String) -> Boolean): String? {
        if (selectedEngineId != null) return null
        val running = activeEngine
        if (running.id == newRecommendation) return null
        return running.id.takeIf(isInstalled)
    }

    companion object {
        /** [recognitionLanguage]: the phone's language, the default. */
        const val AUTO = ""

        /** [recognitionLanguage]: "Detect automatically" (#205), auto-detect wherever the engine can. */
        const val DETECT = "detect"

        /** The voice keyboard's choices, in the order Settings lists them; the first is the default. */
        val KEYBOARD_ENDS = listOf(
            EndOfDictation.SMART_TURN,
            EndOfDictation.TAP_STOP,
            EndOfDictation.PAUSE,
            EndOfDictation.END_WORD,
        )

        /** Other apps' choices, in the order Settings lists them; the first is the default. */
        val APPS_ENDS = listOf(EndOfDictation.SMART_TURN, EndOfDictation.PAUSE, EndOfDictation.END_WORD)

        private val DEFAULT_APPS_END = APPS_ENDS.first()

        /** A stored end mode (its enum name) if it is one of [allowed], else the first of them. */
        fun endFrom(stored: String?, allowed: List<EndOfDictation>): EndOfDictation =
            allowed.firstOrNull { it.name == stored } ?: allowed.first()

        /** The stored patience (its enum name), else Normal. */
        fun patienceFrom(stored: String?): Patience = Patience.entries.firstOrNull { it.name == stored } ?: Patience.NORMAL

        /** The stored end words (one per line), normalised; the default when none are stored. */
        fun endWordsFrom(stored: String?): List<String> =
            stored?.let { EndWords.normalize(it.lines()) }?.takeIf { it.isNotEmpty() } ?: EndWords.DEFAULT
    }
}

/** [SpeechPrefs] in the app's Preferences DataStore. */
@Singleton
class SpeechSettings @Inject constructor(
    private val dataStore: DataStore<Preferences>,
) {
    /** The stored settings. A file that can't be read gives the defaults, as for the other settings (#141). */
    val prefs: Flow<SpeechPrefs> = dataStore.data
        .catch { e ->
            if (e !is IOException) throw e
            Log.w(TAG, "Couldn't read the speech settings; defaults apply", e)
            emit(emptyPreferences())
        }
        .map(::prefsFrom)

    private fun prefsFrom(p: Preferences): SpeechPrefs =
        SpeechPrefs(
            minSilenceSeconds = (p[MIN_SILENCE] ?: SessionOptions.DEFAULT_MIN_SILENCE_SECONDS)
                .coerceIn(SessionOptions.MIN_SILENCE_RANGE_START, SessionOptions.MIN_SILENCE_RANGE_END),
            keyboardEnd = SpeechPrefs.endFrom(p[KEYBOARD_END], SpeechPrefs.KEYBOARD_ENDS),
            appsEnd = SpeechPrefs.endFrom(p[APPS_END], SpeechPrefs.APPS_ENDS),
            // Only a choice made in Settings is stored (setAppsEnd); one we can't read isn't a choice.
            appsEndChosen = SpeechPrefs.APPS_ENDS.any { it.name == p[APPS_END] },
            patience = SpeechPrefs.patienceFrom(p[PATIENCE]),
            endWords = SpeechPrefs.endWordsFrom(p[END_WORDS]),
            keepModelLoaded = p[KEEP_MODEL_LOADED] ?: false,
            warmHold = WarmHoldTime.entries.firstOrNull { it.name == p[WARM_HOLD] } ?: WarmHoldTime.AUTOMATIC,
            advancedExpanded = p[ADVANCED_EXPANDED] ?: false,
            selectedEngineId = p[SELECTED_ENGINE],
            developerEngines = p[DEVELOPER_ENGINES] ?: false,
            recognitionLanguage = recognitionLanguageFrom(p[RECOGNITION_LANGUAGE]),
            addedLanguages = addedLanguages(p),
            excludedLanguages = p[EXCLUDED_LANGUAGES] ?: emptySet(),
            autoLanguages = p[AUTO_LANGUAGES]?.split(LIST_SEPARATOR)?.filter { it.isNotBlank() }.orEmpty(),
            engineLanguages = p.asMap().entries
                .filter { it.key.name.startsWith(ENGINE_LANGUAGE_PREFIX) }
                .associate { it.key.name.removePrefix(ENGINE_LANGUAGE_PREFIX) to it.value.toString() },
            deviceProbeMs = p[DEVICE_PROBE_MS]?.takeIf { it > 0 },
            deviceProbeThreads = p[DEVICE_PROBE_THREADS] ?: SpeedBudget.REFERENCE_THREADS,
            deviceTotalMemBytes = p[DEVICE_TOTAL_MEM]?.takeIf { it > 0 },
            tooSlowEngineIds = p[TOO_SLOW_ENGINES] ?: emptySet(),
            previousFilesEngineIds = p[PREVIOUS_FILES_ENGINES] ?: emptySet(),
            recommendedEngineId = p[RECOMMENDED_ENGINE],
            recommendationRules = p[RECOMMENDATION_RULES],
            ortTuningId = p[ORT_TUNING]?.takeIf { id -> OrtTuning.PRESETS.any { it.id == id } },
            otherEnginesExpanded = p[OTHER_ENGINES_EXPANDED] ?: false,
            removeFillers = p[REMOVE_FILLERS] ?: TextProcConfig().removeFillers,
        )

    suspend fun current(): SpeechPrefs = prefs.first()

    /** Only the slider calls this, when the user lets go of it: unmoved, the default applies. */
    suspend fun setMinSilenceSeconds(seconds: Float) {
        dataStore.edit {
            it[MIN_SILENCE] = seconds.coerceIn(SessionOptions.MIN_SILENCE_RANGE_START, SessionOptions.MIN_SILENCE_RANGE_END)
        }
    }

    /** [mode] is one of [SpeechPrefs.KEYBOARD_ENDS]. */
    suspend fun setKeyboardEnd(mode: EndOfDictation) {
        dataStore.edit { it[KEYBOARD_END] = mode.name }
    }

    /** [mode] is one of [SpeechPrefs.APPS_ENDS]; anything else reads back as the default. */
    suspend fun setAppsEnd(mode: EndOfDictation) {
        dataStore.edit { it[APPS_END] = mode.name }
    }

    suspend fun setPatience(patience: Patience) {
        dataStore.edit { it[PATIENCE] = patience.name }
    }

    /**
     * Store the end words, normalised ([EndWords.normalize]). An empty list is
     * never stored (End word mode must always have a word): the words stay
     * as they were.
     */
    suspend fun setEndWords(words: List<String>) {
        val normalized = EndWords.normalize(words)
        if (normalized.isEmpty()) return
        dataStore.edit { it[END_WORDS] = normalized.joinToString("\n") }
    }

    suspend fun setKeepModelLoaded(on: Boolean) {
        dataStore.edit { it[KEEP_MODEL_LOADED] = on }
    }

    suspend fun setWarmHold(time: WarmHoldTime) {
        dataStore.edit { it[WARM_HOLD] = time.name }
    }

    suspend fun setAdvancedExpanded(expanded: Boolean) {
        dataStore.edit { it[ADVANCED_EXPANDED] = expanded }
    }

    /** Run [engineId] from the next session on. */
    suspend fun setSelectedEngine(engineId: String) {
        dataStore.edit { it[SELECTED_ENGINE] = engineId }
    }

    suspend fun setDeveloperEngines(on: Boolean) {
        dataStore.edit { it[DEVELOPER_ENGINES] = on }
    }

    /**
     * [code]: an ISO 639 code from [EngineLanguages.userChoices], [SpeechPrefs.AUTO] (stored as no
     * value: the default) or [SpeechPrefs.DETECT]. A language chosen joins
     * "Languages you speak" ([addUserLanguage]) unless [addToList] is false.
     * Only Settings sets it (#244, Max's card R): the user's explicit choice,
     * which nothing else changes; Auto stands for the list ([autoLanguages]).
     */
    suspend fun setRecognitionLanguage(code: String, addToList: Boolean = true) {
        dataStore.edit {
            // A choice from before #103 stays on the list when this one replaces it.
            it[ADDED_LANGUAGES] = addedLanguages(it).joinToString(LIST_SEPARATOR)
            if (code == SpeechPrefs.AUTO) it.remove(RECOGNITION_LANGUAGE) else it[RECOGNITION_LANGUAGE] = code
            // A language chosen here is one the user speaks (#103): it joins the list.
            if (addToList && code != SpeechPrefs.AUTO && code != SpeechPrefs.DETECT) addLanguage(it, code)
        }
    }

    /** What Auto stands for now ([SpeechPrefs.autoLanguages]); unchanged values aren't written. */
    suspend fun setAutoLanguages(tags: List<String>) {
        val joined = tags.joinToString(LIST_SEPARATOR)
        if (current().autoLanguages == tags) return
        dataStore.edit { it[AUTO_LANGUAGES] = joined }
    }

    /**
     * Add [code] (a normalised code) to "Languages you speak" (#103, #244),
     * last. One the user took off the list before is back.
     */
    suspend fun addUserLanguage(code: String) {
        dataStore.edit { addLanguage(it, code) }
    }

    /**
     * Take [code] off "Languages you speak": out of the added ones, and when
     * the phone names it too ([fromPhone]), into the excluded set, so it stays
     * off until the user adds it again. When it is the Recognition language,
     * that goes back to Auto: the engines would otherwise still be told a
     * language the user just said they don't speak.
     */
    suspend fun removeUserLanguage(code: String, fromPhone: Boolean) {
        dataStore.edit { p ->
            p[ADDED_LANGUAGES] = (addedLanguages(p) - code).joinToString(LIST_SEPARATOR)
            if (fromPhone) p[EXCLUDED_LANGUAGES] = (p[EXCLUDED_LANGUAGES] ?: emptySet()) + code
            if (p[RECOGNITION_LANGUAGE]?.let(UserLanguages::primary) == code) p.remove(RECOGNITION_LANGUAGE)
        }
    }

    private fun addLanguage(p: MutablePreferences, code: String) {
        p[ADDED_LANGUAGES] = (addedLanguages(p) + code).distinct().joinToString(LIST_SEPARATOR)
        p[EXCLUDED_LANGUAGES]?.let { if (code in it) p[EXCLUDED_LANGUAGES] = it - code }
    }

    /**
     * The added languages as stored; before the user ever changed the list
     * (no key), the Recognition language chosen before #103, if any: it was
     * the one language the user told the app they speak.
     */
    private fun addedLanguages(p: Preferences): List<String> =
        p[ADDED_LANGUAGES]?.split(LIST_SEPARATOR)?.filter { it.isNotEmpty() }
            ?: listOfNotNull(recognitionLanguageFrom(p[RECOGNITION_LANGUAGE]).takeIf { it != SpeechPrefs.AUTO && it != SpeechPrefs.DETECT })

    /** [code] is a BCP-47 code from the engine's language options, or "" for auto-detect. */
    suspend fun setEngineLanguage(engineId: String, code: String) {
        dataStore.edit { it[stringPreferencesKey(ENGINE_LANGUAGE_PREFIX + engineId)] = code }
    }

    /** Store the CPU probe's result: [ms] with [threads] recognizer threads. */
    suspend fun setDeviceProbe(ms: Long, threads: Int) {
        dataStore.edit {
            it[DEVICE_PROBE_MS] = ms
            it[DEVICE_PROBE_THREADS] = threads
        }
    }

    /** The phone's RAM, for [SpeechPrefs.engineCosts] (#47). */
    suspend fun setDeviceTotalMem(bytes: Long) {
        dataStore.edit { it[DEVICE_TOTAL_MEM] = bytes }
    }

    /** [engineId] fell behind real time on this phone (#30). */
    suspend fun addTooSlowEngine(engineId: String) {
        dataStore.edit { it[TOO_SLOW_ENGINES] = (it[TOO_SLOW_ENGINES] ?: emptySet()) + engineId }
    }

    suspend fun clearTooSlowEngines() {
        dataStore.edit { it.remove(TOO_SLOW_ENGINES) }
    }

    /**
     * The engines this phone runs from their previous files are now [ids]
     * ([SpeechPrefs.previousFilesEngineIds]). An engine that left the set (its
     * update was taken, or it was removed) loses its too-slow flag: that was
     * measured on the old files. True when the set changed.
     */
    suspend fun setPreviousFilesEngines(ids: Set<String>): Boolean {
        var changed = false
        dataStore.edit { p ->
            val before = p[PREVIOUS_FILES_ENGINES] ?: emptySet()
            if (before == ids) return@edit
            changed = true
            if (ids.isEmpty()) p.remove(PREVIOUS_FILES_ENGINES) else p[PREVIOUS_FILES_ENGINES] = ids
            val left = before - ids
            p[TOO_SLOW_ENGINES]?.let { slow -> if (slow.any { it in left }) p[TOO_SLOW_ENGINES] = slow - left }
        }
        return changed
    }

    /** [engineId] is this phone's recommendation under the current [EngineRecommender.RULES_VERSION]. */
    suspend fun setRecommendedEngine(engineId: String) {
        dataStore.edit {
            it[RECOMMENDED_ENGINE] = engineId
            it[RECOMMENDATION_RULES] = EngineRecommender.RULES_VERSION
        }
    }

    /** [id]: an [OrtTuning.id], or null for [OrtTuning.DEFAULT]. */
    suspend fun setOrtTuning(id: String?) {
        dataStore.edit { if (id == null) it.remove(ORT_TUNING) else it[ORT_TUNING] = id }
    }

    suspend fun setOtherEnginesExpanded(expanded: Boolean) {
        dataStore.edit { it[OTHER_ENGINES_EXPANDED] = expanded }
    }

    /**
     * The voice keyboard's Bluetooth key (#246, GitHub #41): listen through a
     * connected headset's mic instead of the phone's. Off by default (the
     * phone's mic is cleaner); the key's last tap is remembered, one choice
     * for every headset. Only the keyboard reads it
     * ([app.marmalade.stt.speech.HeadsetMic]).
     */
    val headsetMic: Flow<Boolean> = dataStore.data
        .catch { e ->
            if (e !is IOException) throw e
            emit(emptyPreferences())
        }
        .map { it[HEADSET_MIC] ?: false }
        .distinctUntilChanged()

    suspend fun setHeadsetMic(on: Boolean) {
        dataStore.edit { it[HEADSET_MIC] = on }
    }

    /**
     * Forget every stored engine id that is no longer in the catalog (#45:
     * engines that left the app): the selection, the recommendation, the
     * engines that fell behind and per-engine languages. Also drops
     * [NEMOTRON_CHUNK_MS], Settings → Developer's choice between Nemotron
     * 3.5's 560 ms and 1120 ms exports, which went with the 560 ms one
     * (#37), and [SELECTION_KEPT] (#89). True when the selection or the recommendation was one of them:
     * the caller then
     * recommends again, so what runs is chosen for this phone rather than
     * falling back to the default, which may not be downloaded or may not
     * fit the phone.
     */
    suspend fun forgetUnknownEngines(): Boolean {
        fun gone(id: String) = SttEngineCatalog.byId(id) == null
        var choiceGone = false
        dataStore.edit { p ->
            for (key in listOf(SELECTED_ENGINE, RECOMMENDED_ENGINE)) {
                if (p[key]?.let(::gone) == true) {
                    p.remove(key)
                    choiceGone = true
                }
            }
            p[TOO_SLOW_ENGINES]?.let { ids -> if (ids.any(::gone)) p[TOO_SLOW_ENGINES] = ids.filterNot(::gone).toSet() }
            p.asMap().keys
                .filter { it.name.startsWith(ENGINE_LANGUAGE_PREFIX) && gone(it.name.removePrefix(ENGINE_LANGUAGE_PREFIX)) }
                .forEach { p.remove(stringPreferencesKey(it.name)) }
            p.remove(NEMOTRON_CHUNK_MS)
            p.remove(SELECTION_KEPT)
        }
        return choiceGone
    }

    private companion object {
        const val TAG = "SpeechSettings"

        /**
         * The stored recognition language. Before #205, picking "Auto" stored "": that user chose
         * the engines' auto-detect over a language, so it reads as [SpeechPrefs.DETECT]. Nothing
         * stored is the default, [SpeechPrefs.AUTO].
         */
        fun recognitionLanguageFrom(stored: String?): String = when (stored) {
            null -> SpeechPrefs.AUTO
            "" -> SpeechPrefs.DETECT
            else -> stored
        }

        /** No longer read or written: [forgetUnknownEngines] removes it from older installs (#37). */
        val NEMOTRON_CHUNK_MS = intPreferencesKey("nemotron_chunk_ms")

        /**
         * No longer read or written: [forgetUnknownEngines] removes it from older installs
         * (#89). It marked a developer engine selected while it was the recommendation
         * (#50); the recommender has picked only user engines since Qwen3-ASR became one.
         */
        val SELECTION_KEPT = booleanPreferencesKey("speech_engine_kept")
        val ORT_TUNING = stringPreferencesKey("ort_tuning")
        val OTHER_ENGINES_EXPANDED = booleanPreferencesKey("other_engines_expanded")
        val HEADSET_MIC = booleanPreferencesKey("keyboard_headset_mic")
        val DEVICE_PROBE_MS = longPreferencesKey("device_probe_ms")
        val DEVICE_PROBE_THREADS = intPreferencesKey("device_probe_threads")
        val DEVICE_TOTAL_MEM = longPreferencesKey("device_total_mem")
        val RECOMMENDED_ENGINE = stringPreferencesKey("recommended_engine")
        val RECOMMENDATION_RULES = stringPreferencesKey("recommendation_rules")
        val TOO_SLOW_ENGINES = stringSetPreferencesKey("too_slow_engines")
        val PREVIOUS_FILES_ENGINES = stringSetPreferencesKey("previous_files_engines")
        val SELECTED_ENGINE = stringPreferencesKey("speech_engine")
        val DEVELOPER_ENGINES = booleanPreferencesKey("developer_engines")
        val RECOGNITION_LANGUAGE = stringPreferencesKey("recognition_language")
        val ADDED_LANGUAGES = stringPreferencesKey("user_languages_added")
        val EXCLUDED_LANGUAGES = stringSetPreferencesKey("user_languages_excluded")
        val AUTO_LANGUAGES = stringPreferencesKey("user_languages_auto")
        const val LIST_SEPARATOR = ","
        const val ENGINE_LANGUAGE_PREFIX = "engine_language_"
        val MIN_SILENCE = floatPreferencesKey("speech_min_silence_seconds")
        val KEYBOARD_END = stringPreferencesKey("speech_keyboard_end")
        val APPS_END = stringPreferencesKey("speech_apps_end")
        val PATIENCE = stringPreferencesKey("speech_smart_turn_patience")
        val END_WORDS = stringPreferencesKey("speech_end_words")
        val KEEP_MODEL_LOADED = booleanPreferencesKey("speech_keep_model_loaded")
        val WARM_HOLD = stringPreferencesKey("speech_warm_hold")
        val ADVANCED_EXPANDED = booleanPreferencesKey("settings_advanced_expanded")
    }
}
