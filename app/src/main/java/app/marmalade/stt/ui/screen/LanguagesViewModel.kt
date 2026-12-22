package app.marmalade.stt.ui.screen

import android.content.Context
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.marmalade.stt.data.LanguageChoice
import app.marmalade.stt.data.UserLanguageStore
import app.marmalade.stt.data.UserLanguages
import app.marmalade.stt.install.EngineLanguages
import app.marmalade.stt.install.EngineQuality
import app.marmalade.stt.install.SttEngineCatalog
import app.marmalade.stt.speech.SpeedCalibrator
import app.marmalade.stt.ui.uiLocale
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.text.Normalizer
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * State and actions for [LanguagesScreen], "Languages you speak" (#103,
 * Max's layout C2): one list of the user's languages and every other
 * language an engine counts for ([UserLanguageStore.choices]), ticked or
 * not. Ticking adds a language, unticking takes it off. The rows keep the
 * order they first had ([UserLanguages.keepOrder]) for as long as this view
 * model lives, the screen's time on screen. Each change is the user's
 * choice, and what Auto stands for follows it ([UserLanguageStore.set]);
 * the app recommends again ([SpeedCalibrator.recommendAgain], what the
 * Engines tab shows), and the setup guide offers the engines for the
 * ticked languages when it is back on screen (OnboardingViewModel).
 */
@HiltViewModel
class LanguagesViewModel(
    private val store: UserLanguageStore,
    private val calibrator: SpeedCalibrator,
    uiLocale: Locale,
) : ViewModel() {

    /** The rows show the names in the UI's language, so they are sorted in it, not the phone's (#301). */
    @Inject
    constructor(store: UserLanguageStore, calibrator: SpeedCalibrator, @ApplicationContext context: Context) :
        this(store, calibrator, uiLocale(context.resources))

    private var frozen: List<String>? = null
    private var frozenMine = 0

    /** The rows, the user's languages first, the first ticked one the main language; null until read. */
    val rows: StateFlow<List<LanguageChoice>?> = store.choices(sortedLanguageCodes(pickable(), uiLocale))
        .map { fresh -> fresh?.let(::stable) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private fun stable(fresh: List<LanguageChoice>): List<LanguageChoice> {
        val order = frozen ?: fresh.map { it.code }.also { codes ->
            frozen = codes
            frozenMine = fresh.count { it.ticked || it.sources.isNotEmpty() }
        }
        return UserLanguages.keepOrder(order, frozenMine, fresh)
    }

    private val _saveFailed = MutableStateFlow(false)

    /** A save failed; the screen shows a snackbar, then calls [saveFailedShown]. */
    val saveFailed: StateFlow<Boolean> = _saveFailed.asStateFlow()

    fun saveFailedShown() {
        _saveFailed.value = false
    }

    /** Read the phone's languages again (the screen calls it on resume). */
    fun refresh() {
        viewModelScope.launch { store.refresh() }
    }

    /** Tick or untick [choice]; the last language an engine is for stays ([canToggle], checked again under the store's lock). */
    fun set(choice: LanguageChoice, ticked: Boolean) {
        viewModelScope.launch {
            try {
                store.set(choice, ticked, keepLast = true)
                calibrator.recommendAgain()
            } catch (e: IOException) {
                Log.w(TAG, "Couldn't save the languages", e)
                _saveFailed.value = true
            }
        }
    }

    companion object {
        private const val TAG = "LanguagesViewModel"

        /**
         * Whether [row] can be tapped: always to tick, but the last ticked
         * language stays, and so does the last ticked one an engine is for
         * (#103: an empty list would mean English unseen; #244 round 7: the
         * setup guide's line only shows the list, so the rule lives here).
         */
        fun canToggle(rows: List<LanguageChoice>, row: LanguageChoice): Boolean {
            if (!row.ticked) return true
            val ticked = rows.filter { it.ticked }
            if (ticked.size <= 1) return false
            val engines = EngineLanguages.userChoices().toSet()
            return row.code !in engines || ticked.count { it.code in engines } > 1
        }

        /** The languages the screen offers: those a user engine counts for ([EngineQuality.countsFor], about 90). Retired engines don't count. */
        fun pickable(): List<String> {
            val user = SttEngineCatalog.engines.filterNot { it.developer || it.retired }
            return EngineLanguages.userChoices().filter { code -> user.any { EngineQuality.countsFor(it, code) } }
        }

        /**
         * The rows [search] finds for [query], in their order: the user's
         * languages sit first, so their matches come first.
         */
        fun searchRows(rows: List<LanguageChoice>, query: String, locale: Locale): List<LanguageChoice> {
            val found = search(rows.map { it.code }, query, locale).toSet()
            return rows.filter { it.code in found }
        }

        /**
         * [codes] whose name in [locale], own name or code contains [query],
         * ignoring case and accents ("espa" finds Español, "fran" Français).
         */
        fun search(codes: List<String>, query: String, locale: Locale): List<String> {
            val q = fold(query.trim())
            if (q.isEmpty()) return codes
            return codes.filter { code ->
                listOf(languageName(code, locale), ownName(code), code).any { fold(it).contains(q) }
            }
        }

        /** "Deutsch" for "de": the language in its own words. */
        fun ownName(code: String): String = languageName(code, Locale.forLanguageTag(code))

        private fun fold(text: String): String =
            Normalizer.normalize(text, Normalizer.Form.NFD).replace(MARKS, "").lowercase(Locale.ROOT)

        private val MARKS = Regex("\\p{Mn}+")
    }
}
