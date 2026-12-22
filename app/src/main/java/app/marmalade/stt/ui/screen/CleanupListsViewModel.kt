package app.marmalade.stt.ui.screen

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.marmalade.stt.data.TextProcSettings
import app.marmalade.stt.textproc.Replacement
import app.marmalade.stt.textproc.Snippet
import app.marmalade.stt.textproc.TextProcConfig
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One delete that can be undone. Not a data class: deleting the same entry twice is two deletes. */
class DeletedEntry(internal val putBack: suspend () -> Unit)

/**
 * The replacement dictionary and snippet editors ([DictionaryScreen],
 * [SnippetsScreen]) over [TextProcSettings]. Each edit writes the whole new
 * list; the list rules (one entry per key, merge on import) are in
 * [CleanupLists].
 *
 * Edits name the entry they change by its value (`original`), not by its row
 * index, and are applied to the list as last persisted, one at a time. Two
 * quick deletes therefore can't hit the wrong row while the first write is
 * still on its way back through [TextProcSettings.config].
 */
@HiltViewModel
class CleanupListsViewModel @Inject constructor(
    private val settings: TextProcSettings,
) : ViewModel() {

    /** Null until the settings have been read, so the list never flashes "empty". */
    val config: StateFlow<TextProcConfig?> = settings.config
        .catch { e ->
            // Unreadable settings file: show (and dictate with) the defaults.
            Log.w(TAG, "Couldn't read the cleanup settings", e)
            emit(TextProcConfig())
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _saveFailed = MutableStateFlow(false)

    /** A save failed; the screen shows a snackbar, then calls [saveFailedShown]. */
    val saveFailed: StateFlow<Boolean> = _saveFailed.asStateFlow()

    private val _deleted = MutableStateFlow<DeletedEntry?>(null)

    /**
     * The entry the last delete took out, once that is saved: the screen offers
     * Undo for it, then calls [undoDelete] or [deletedShown]. The next change to
     * the list ends the offer, so an undone entry never collides with a newer one.
     */
    val deleted: StateFlow<DeletedEntry?> = _deleted.asStateFlow()

    private val writes = Mutex()

    /** Adds [rule] ([original] null) or replaces [original] with it. */
    fun saveRule(original: Replacement?, rule: Replacement) = editRules { rules, language ->
        CleanupLists.upsertReplacement(rules, rules.indexOrNull(original), rule, language)
    }

    fun deleteRule(rule: Replacement) = save {
        val rules = settings.config.first().replacements
        val index = rules.indexOrNull(rule) ?: return@save
        settings.setReplacements(CleanupLists.deleteAt(rules, index))
        _deleted.value = DeletedEntry {
            settings.setReplacements(CleanupLists.insertAt(settings.config.first().replacements, index, rule))
        }
    }

    fun importRules(imported: List<Replacement>) = editRules { rules, language ->
        CleanupLists.mergeImported(rules, imported, language)
    }

    /** Adds [snippet] ([original] null) or replaces [original] with it. */
    fun saveSnippet(original: Snippet?, snippet: Snippet) = editSnippets { snippets, language ->
        CleanupLists.upsertSnippet(snippets, snippets.indexOrNull(original), snippet, language)
    }

    fun deleteSnippet(snippet: Snippet) = save {
        val snippets = settings.config.first().snippets
        val index = snippets.indexOrNull(snippet) ?: return@save
        settings.setSnippets(CleanupLists.deleteAt(snippets, index))
        _deleted.value = DeletedEntry {
            settings.setSnippets(CleanupLists.insertAt(settings.config.first().snippets, index, snippet))
        }
    }

    /** Puts [entry] back where it was, exactly as it was. */
    fun undoDelete(entry: DeletedEntry) = save {
        if (_deleted.value !== entry) return@save
        entry.putBack()
        _deleted.value = null
    }

    /** The Undo offer for [entry] ran out. */
    fun deletedShown(entry: DeletedEntry) {
        _deleted.compareAndSet(entry, null)
    }

    fun saveFailedShown() {
        _saveFailed.value = false
    }

    /** [edit] gets the stored rules and the cleanup's language code, which decides what counts as the same rule. */
    private fun editRules(edit: (List<Replacement>, String) -> List<Replacement>) = save {
        val config = settings.config.first()
        val rules = config.replacements
        val updated = edit(rules, config.languageCode)
        if (updated == rules) return@save
        settings.setReplacements(updated)
        _deleted.value = null
    }

    private fun editSnippets(edit: (List<Snippet>, String) -> List<Snippet>) = save {
        val config = settings.config.first()
        val snippets = config.snippets
        val updated = edit(snippets, config.languageCode)
        if (updated == snippets) return@save
        settings.setSnippets(updated)
        _deleted.value = null
    }

    private fun save(write: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                writes.withLock { write() }
            } catch (e: IOException) {
                Log.w(TAG, "Couldn't save the cleanup lists", e)
                _saveFailed.value = true
            }
        }
    }

    // Null for "add": an entry that was deleted meanwhile is added back as new
    // rather than silently dropped.
    private fun <T> List<T>.indexOrNull(item: T?): Int? =
        item?.let { indexOf(it) }?.takeIf { it >= 0 }

    private companion object {
        const val TAG = "CleanupListsViewModel"
    }
}
