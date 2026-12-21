package app.marmalade.stt.notices

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * @property answered whether the user has chosen (the opt-in card or the
 *   Settings switch); until then [enabled] is [NoticeSettings.DEFAULT_ENABLED].
 * @property lastCheckMs when the last attempt started (wall clock), or null.
 * @property file the last notices file the server gave, as fetched; null
 *   when none, or when notices are off.
 */
data class NoticePrefs(
    val enabled: Boolean,
    val answered: Boolean,
    val lastCheckMs: Long?,
    val dismissed: Set<String>,
    val file: String?,
)

/** The notices check's settings and state (#190), in the app's settings DataStore. */
@Singleton
class NoticeSettings @Inject constructor(
    private val dataStore: DataStore<Preferences>,
) {
    /** An unreadable settings file reads as nothing stored: notices off (with the default off). */
    val prefs: Flow<NoticePrefs> = dataStore.data
        .catch { e ->
            if (e !is IOException) throw e
            emit(emptyPreferences())
        }
        .map { p ->
            NoticePrefs(
                enabled = p[ENABLED] ?: DEFAULT_ENABLED,
                answered = p[ENABLED] != null,
                lastCheckMs = p[LAST_CHECK],
                dismissed = p[DISMISSED].orEmpty(),
                file = p[FILE],
            )
        }

    suspend fun current(): NoticePrefs = prefs.first()

    /**
     * Off only hides: the stored file, the last attempt and the dismissals
     * stay, so turning notices on again shows the stored file at once and
     * checks only when a check is due. Each off → on doesn't cost a request.
     */
    suspend fun setEnabled(enabled: Boolean) {
        dataStore.edit { it[ENABLED] = enabled }
    }

    /**
     * Claims this check's attempt in one edit: writes [now] as the last attempt
     * and returns true only if notices are on and the last attempt is at least
     * [intervalMs] away from [now] in either direction (a clock moved by less
     * doesn't make a check due). A switch-off just before it wins: no attempt
     * is written and no request may go out.
     */
    suspend fun claimAttempt(now: Long, intervalMs: Long): Boolean {
        var claimed = false
        dataStore.edit {
            val last = it[LAST_CHECK]
            claimed = (it[ENABLED] ?: DEFAULT_ENABLED) && (last == null || abs(now - last) >= intervalMs)
            if (claimed) it[LAST_CHECK] = now
        }
        return claimed
    }

    /**
     * What a fetch brought, written only if notices are still on, in the same
     * edit that checks it (a switch-off meanwhile wins): [text] replaces the
     * stored file, null removes it. With a file, the dismissals keep only ids
     * in [ids] (every id the file names, usable or not, so a notice broken for
     * one fetch keeps its dismissal), so the set can't grow without end.
     */
    suspend fun storeFetched(text: String?, ids: Set<String>) {
        dataStore.edit {
            if (!(it[ENABLED] ?: DEFAULT_ENABLED)) return@edit
            if (text == null) {
                it.remove(FILE)
            } else {
                it[FILE] = text
                it[DISMISSED] = it[DISMISSED].orEmpty() intersect ids
            }
        }
    }

    suspend fun setLastCheck(ms: Long) {
        dataStore.edit { it[LAST_CHECK] = ms }
    }

    /**
     * Removes the stored file if [usable] says no, in one edit, so a good file
     * stored meanwhile is judged itself and never removed by mistake.
     */
    suspend fun dropFileUnless(usable: (String) -> Boolean) {
        dataStore.edit { p -> p[FILE]?.let { if (!usable(it)) p.remove(FILE) } }
    }

    /** [text] null removes the stored file. */
    suspend fun setFile(text: String?) {
        dataStore.edit { if (text == null) it.remove(FILE) else it[FILE] = text }
    }

    suspend fun dismiss(id: String) {
        dataStore.edit { it[DISMISSED] = it[DISMISSED].orEmpty() + id }
    }

    /** Forget the choice, the attempt, the file and the dismissals (debug seeding). */
    internal suspend fun reset() {
        dataStore.edit {
            it.remove(ENABLED)
            it.remove(LAST_CHECK)
            it.remove(DISMISSED)
            it.remove(FILE)
        }
    }

    companion object {
        /**
         * Notices before the user chooses. Off: F-Droid's Tracking anti-feature
         * spares a check that is "opt-in … and disabled by default", and
         * PRIVACY.md's "the internet is used only to download speech models"
         * holds until the user says yes. Max decides (#190); when this is
         * true, the opt-in card doesn't show and Settings is the way out.
         */
        const val DEFAULT_ENABLED = false

        private val ENABLED = booleanPreferencesKey("notices_enabled")
        private val LAST_CHECK = longPreferencesKey("notices_last_check")
        private val DISMISSED = stringSetPreferencesKey("notices_dismissed")
        private val FILE = stringPreferencesKey("notices_file")
    }
}
