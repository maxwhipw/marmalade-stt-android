package app.marmalade.stt.data

import android.util.Log
import app.marmalade.stt.install.EngineLanguages
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * "Languages you speak" (#103, #244; Max's ruling 23: chosen in setup,
 * editable afterwards) for the screens that show it: the setup guide's model
 * step, the Engines tab, Settings and the languages screen. The stored
 * additions and removals ([SpeechSettings]) merged with the phone's signals
 * ([PhoneLanguages]), which the screens re-read on resume ([refresh]): a
 * keyboard language turned on meanwhile shows up.
 *
 * The list is the user's languages (#244, Max's card R): the languages
 * screen ticks and unticks it, and those changes are the user's
 * explicit choices (added / excluded), which nothing here overrides.
 * Recognition language's Auto stands for the list: each refresh and change
 * rewrites [SpeechPrefs.autoLanguages], a derived default, from it ([syncAuto]).
 * A Recognition language chosen in Settings is on the list (choosing one
 * adds it; taking it off sets Auto) and is never changed here.
 */
@Singleton
class UserLanguageStore @Inject constructor(
    private val phone: PhoneLanguages,
    private val settings: SpeechSettings,
) {
    private val signals = MutableStateFlow<LanguageSignals?>(null)

    /** One change and its [syncAuto] at a time, so Auto never stands for a list a quicker tap just changed. */
    private val changes = Mutex()

    /** The list, the main language first ([UserLanguages.merge]); null until the phone has been read ([refresh]). */
    val languages: Flow<List<UserLanguage>?> = combine(settings.prefs, signals) { prefs, s -> s?.let(prefs::userLanguages) }

    /**
     * The list in its own order, the Recognition language not moved to the
     * front: setup's line when no language an engine is for is on it. Null
     * until the phone has been read.
     */
    val inOrder: Flow<List<UserLanguage>?> = combine(settings.prefs, signals) { prefs, s ->
        s?.let { UserLanguages.merge(it, prefs.addedLanguages, prefs.excludedLanguages) }
    }

    /**
     * The languages screen's rows ([UserLanguages.choices]), [offered] the
     * other languages in display order; null until the phone has been read.
     */
    fun choices(offered: List<String>): Flow<List<LanguageChoice>?> = combine(settings.prefs, signals) { prefs, s ->
        s?.let { UserLanguages.choices(it, prefs.addedLanguages, prefs.excludedLanguages, prefs.chosenLanguage, offered) }
    }

    /** Read the phone's languages again, and what Auto stands for with them. */
    suspend fun refresh() {
        readPhone()
        changes.withLock { syncAutoLocked() }
    }

    private suspend fun readPhone() {
        signals.value = withContext(Dispatchers.IO) { phone.read() }
    }

    /** Add [code] (a [UserLanguages.primary] code) to the end of the list. */
    suspend fun add(code: String) = changes.withLock {
        settings.addUserLanguage(code)
        syncAutoLocked()
    }

    /**
     * Tick [choice] (add it) or untick it (take it off the list; a phone
     * language is stored as excluded). With [keepLast] (the languages screen), the
     * list's last language, and its last one an engine is for, stay: checked
     * here, under the lock, so two quick taps can't both pass.
     */
    suspend fun set(choice: LanguageChoice, ticked: Boolean, keepLast: Boolean = false) = changes.withLock {
        if (!ticked && keepLast) {
            val prefs = settings.current()
            val list = UserLanguages.merge(currentSignals(), prefs.addedLanguages, prefs.excludedLanguages)
            val codes = list.map { it.code }
            if (codes == listOf(choice.code) || UserLanguages.offered(list, EngineLanguages.userChoices()) == listOf(choice.code)) return@withLock
        }
        if (ticked) settings.addUserLanguage(choice.code) else settings.removeUserLanguage(choice.code, fromPhone = choice.fromPhone)
        syncAutoLocked()
    }

    /**
     * Settings → Recognition language ([SpeechSettings.setRecognitionLanguage]),
     * one change at a time with the list's. Only Settings sets it: the
     * user's explicit choice ([addToList]: a language chosen joins the list).
     */
    suspend fun setRecognitionLanguage(code: String, addToList: Boolean = true) = changes.withLock {
        settings.setRecognitionLanguage(code, addToList)
        syncAutoLocked()
    }

    // --- For the engine lists and the recommender (#247) -----------------------

    /** The user's languages now, the main one first, as codes ([UserLanguages.primary]); reads the phone the first time. */
    suspend fun current(): List<String> = currentList().map { it.code }

    /** The main language now ([UserLanguages.main]): the one setup offered engines for. */
    suspend fun main(): String = UserLanguages.main(current(), EngineLanguages.userChoices())

    /** Rewrite what Auto stands for ([SpeechPrefs.autoLanguages]) from the list now; reads the phone the first time. */
    suspend fun syncAuto() = changes.withLock { syncAutoLocked() }

    /** A derived cache: a write that fails is logged and retried at the next refresh or change, never the caller's error. */
    private suspend fun syncAutoLocked() {
        try {
            val phone = currentSignals()
            // In the list's own order: a language chosen in Settings leads the list but doesn't change what Auto means.
            val prefs = settings.current()
            val list = UserLanguages.merge(phone, prefs.addedLanguages, prefs.excludedLanguages)
            settings.setAutoLanguages(UserLanguages.autoTags(list, phone, EngineLanguages.userChoices()))
        } catch (e: IOException) {
            Log.w(TAG, "Couldn't save what Auto stands for", e)
        }
    }

    private suspend fun currentList(): List<UserLanguage> = settings.current().userLanguages(currentSignals())

    private suspend fun currentSignals(): LanguageSignals {
        if (signals.value == null) readPhone()
        return checkNotNull(signals.value)
    }

    private companion object {
        const val TAG = "UserLanguageStore"
    }
}
