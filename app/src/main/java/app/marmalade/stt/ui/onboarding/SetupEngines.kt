package app.marmalade.stt.ui.onboarding

import androidx.annotation.StringRes
import app.marmalade.stt.R
import app.marmalade.stt.install.EngineRecommender.Reason
import app.marmalade.stt.install.EngineRecommender.Recommendation
import app.marmalade.stt.install.EngineLanguages
import app.marmalade.stt.install.InstallState
import app.marmalade.stt.install.LanguageOptions
import app.marmalade.stt.install.SetupChoices
import app.marmalade.stt.install.SttEngineDescriptor
import app.marmalade.stt.ui.screen.languageNameInText
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

// The model step's engines (#27, #244): the one EngineRecommender picks for
// this phone and language, a lighter one and the others (SetupChoices), the
// one the user picked among them, and the line that says why (the cards,
// SetupEngineCard.kt). No Android types, so it is unit-tested
// (SetupEnginesTest); OnboardingViewModel wires in SpeedCalibrator,
// ModelInstaller and SpeechSettings.

/**
 * Asks [load] for the step's engines, follows the picked one's install state
 * ([chosen], the recommended one unless the user picks another, [choose];
 * [onPick] keeps the pick across the activity being recreated, [initialPick]
 * brings it back), and selects ([select]) an engine it has offered that
 * finishes installing while the guide is open when its download or import
 * was the last one started here and still on its way ([started],
 * [abandoned]; [onStarted] and [initialStarted] keep it across process
 * death), or when the engine that would run isn't installed
 * ([activeInstalled]). So a late download the
 * user moved on from, or one started on the Engines tab, never takes over
 * an engine that works, and tapping another card just to look doesn't
 * lose the one on its way (#244 review). An engine already installed when
 * the guide opens is selected only when the engine that would run isn't
 * installed: a guide left mid-download and opened again. [reload] asks
 * again, after the language changed; a [load] that fails keeps the engines
 * shown before and tells [onLoadFailed], or with none yet sets [loadFailed]
 * (the step's own message, so not both).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SetupEngines(
    private val scope: CoroutineScope,
    private val load: suspend () -> SetupChoices,
    private val installState: (engineId: String) -> StateFlow<InstallState>,
    private val select: suspend (engineId: String) -> Unit,
    private val activeInstalled: suspend () -> Boolean = { true },
    initialPick: String? = null,
    private val onPick: (engineId: String) -> Unit = {},
    private val onLoadFailed: (IOException) -> Unit = {},
    initialStarted: String? = null,
    private val onStarted: (engineId: String?) -> Unit = {},
    private val onStartedInstalled: (engineId: String) -> Unit = {},
) {
    private val _choices = MutableStateFlow<SetupChoices?>(null)

    /** Null while the phone is checked (about a second, the first time) and while a new language loads. */
    val choices: StateFlow<SetupChoices?> = _choices.asStateFlow()

    private val _chosen = MutableStateFlow<String?>(null)

    /** The engine the step's Download is for; null until [choices] are known. */
    val chosen: StateFlow<String?> = _chosen.asStateFlow()

    /** The picked engine's install state; [InstallState.NotInstalled] until it is known. */
    val state: StateFlow<InstallState> = chosen
        .flatMapLatest { id -> id?.let(installState) ?: flowOf(InstallState.NotInstalled) }
        .stateIn(scope, SharingStarted.Eagerly, InstallState.NotInstalled)

    private var loading: Job? = null

    /** The engine the user tapped, kept across a [reload] while it is still offered. */
    private var picked: String? = initialPick

    /** The last engines shown, kept when a [reload] fails. */
    private var shown: SetupChoices? = null

    /** Engines whose download or import this guide started, oldest first, those that gave up ([abandoned]) taken out. */
    private val startedHere = ArrayDeque<String>().apply { initialStarted?.let(::add) }

    /** The engine whose download or import was started last in this guide and is still on its way. */
    private val lastStarted: String? get() = startedHere.lastOrNull()

    private val _loadFailed = MutableStateFlow(false)

    /** The first load failed: nothing to show, so the step offers Try again ([reload]). */
    val loadFailed: StateFlow<Boolean> = _loadFailed.asStateFlow()

    /** Engines offered so far; each is watched until the guide closes. */
    private val watched = MutableStateFlow<Set<String>>(emptySet())

    /**
     * True while an engine this guide offered is downloading: the language
     * holds (setup's Change), so a download never drops off screen.
     */
    val downloading: StateFlow<Boolean> = watched
        .flatMapLatest { ids ->
            if (ids.isEmpty()) flowOf(false)
            else combine(ids.map(installState)) { states -> states.any { it is InstallState.Downloading } }
        }
        .stateIn(scope, SharingStarted.Eagerly, false)

    init {
        reload()
    }

    private fun watch(engineId: String) {
        if (engineId in watched.value) return
        watched.value = watched.value + engineId
        scope.launch {
            finishedInstalling(installState(engineId)).collect {
                val startedLast = engineId == lastStarted
                if (startedLast || !activeInstalled()) select(engineId)
                if (startedLast) onStartedInstalled(engineId)
            }
        }
    }

    /** The user picked [engineId], one of [choices]. */
    fun choose(engineId: String) {
        if (_choices.value?.all?.any { it.id == engineId } == true) {
            picked = engineId
            onPick(engineId)
            _chosen.value = engineId
        }
    }

    /** A download or import of [engineId] was started from this guide. */
    fun started(engineId: String) {
        startedHere.remove(engineId)
        startedHere.addLast(engineId)
        onStarted(engineId)
    }

    /**
     * [engineId]'s download was cancelled, or its import ended without
     * installing it: the one started before it is the one on its way again.
     */
    fun abandoned(engineId: String) {
        if (startedHere.remove(engineId)) onStarted(lastStarted)
    }

    /** Runs [before] (a new language stored), then asks [load] again. The last call wins. */
    fun reload(before: suspend () -> Unit = {}) {
        loading?.cancel()
        _choices.value = null
        _loadFailed.value = false
        loading = scope.launch {
            before()
            val c = try {
                load()
            } catch (e: IOException) {
                _choices.value = shown
                if (shown == null) _loadFailed.value = true else onLoadFailed(e)
                return@launch
            }
            c.all.forEach { watch(it.id) }
            // The user's pick stays while it is offered; else one on its way
            // (a guide re-opened mid-download), one installed, the recommended one.
            fun firstIn(match: (InstallState) -> Boolean) = c.all.firstOrNull { match(installState(it.id).value) }?.id
            val id = picked?.takeIf { old -> c.all.any { it.id == old } }
                ?: firstIn { it is InstallState.Downloading || it is InstallState.Paused }
                ?: firstIn { it == InstallState.Installed }
                ?: c.firstPick.id
            if (installState(id).value == InstallState.Installed && !activeInstalled()) select(id)
            _chosen.value = id
            shown = c
            _choices.value = c
        }
    }
}

/**
 * Emits each time [states] turns [InstallState.Installed] after being
 * something else. The first state doesn't count: installed already is not
 * "finished installing".
 */
fun finishedInstalling(states: Flow<InstallState>): Flow<Unit> =
    states
        .map { it == InstallState.Installed }
        .distinctUntilChanged()
        .drop(1)
        .filter { it }
        .map { }

/** A string resource and its format arguments. */
data class StringWithArgs(@StringRes val res: Int, val args: List<String> = emptyList())

/**
 * The model card's one line of why, for [rec]: by its reason, naming the
 * phone's language in [locale], the UI's (rememberUiLocale).
 */
fun recommendationText(rec: Recommendation, locale: Locale, noneFits: Boolean = false): StringWithArgs {
    val language = languageNameInText(rec.language, locale)
    // EngineRecommender falls back to the English engines: nothing writes the language, or (#264) what does is too big.
    if (!rec.languageCovered) {
        val res = if (noneFits) R.string.onboarding_recommend_no_fit else R.string.onboarding_recommend_uncovered
        return StringWithArgs(res, listOf(language, languageNameInText("en", locale)))
    }
    return when (rec.reason) {
        Reason.BEST_FIT -> StringWithArgs(R.string.onboarding_recommend_best_fit, listOf(language))
        Reason.LIGHTER_FOR_PHONE -> StringWithArgs(R.string.onboarding_recommend_lighter)
        Reason.MAY_BE_SLOW -> StringWithArgs(R.string.onboarding_recommend_may_be_slow, listOf(language))
        Reason.LOW_MEMORY -> StringWithArgs(R.string.onboarding_recommend_low_memory, listOf(language))
    }
}

/**
 * The languages setup names in its "No engine for Hebrew fits this phone"
 * lines above the cards (#264): [SetupChoices.noneFitFor], minus the main one
 * when the recommended card already says it ([recommendationText]'s no-fit line).
 */
fun noneFitHeadings(choices: SetupChoices): List<String> {
    val rec = choices.recommended
    return if (rec.languageCovered) choices.noneFitFor else choices.noneFitFor - rec.language
}

/**
 * The setup card's line of why for [choices]' recommended engine (#244,
 * Max's card R): for one language, [recommendationText]; for several, that
 * it is good at each of them ([SetupChoices.servesAll]), named in [locale]
 * and joined with [separator], or that no engine here is, so it is for the
 * main one.
 */
fun setupRecommendationText(choices: SetupChoices, locale: Locale, separator: String): StringWithArgs {
    val rec = choices.recommended
    if (choices.languages.size < 2 || !rec.languageCovered) return recommendationText(rec, locale, rec.language in choices.noneFitFor)
    if (!choices.servesAll) return StringWithArgs(R.string.setup_recommend_not_all, listOf(languageNameInText(rec.language, locale)))
    val names = choices.languages.joinToString(separator) { languageNameInText(it, locale) }
    return when (rec.reason) {
        Reason.BEST_FIT, Reason.LIGHTER_FOR_PHONE -> StringWithArgs(R.string.setup_recommend_all, listOf(names))
        Reason.MAY_BE_SLOW -> StringWithArgs(R.string.onboarding_recommend_may_be_slow, listOf(names))
        Reason.LOW_MEMORY -> StringWithArgs(R.string.onboarding_recommend_low_memory, listOf(names))
    }
}

/**
 * How many languages [engine] tells apart by itself, for the model card's
 * "25 languages, detected automatically."; null for a one-language engine
 * (its name says which) and for one told the language by default: a fixed
 * default (Canary), or the phone's language (Cohere Nano, #205).
 */
fun autoDetectedLanguages(engine: SttEngineDescriptor): Int? {
    val count = EngineLanguages.of(engine).size
    val options = engine.languageOptions
    val detects = options == null || (options.default == LanguageOptions.AUTO && !options.lockToPhoneLanguage)
    return count.takeIf { it > 1 && detects }
}
