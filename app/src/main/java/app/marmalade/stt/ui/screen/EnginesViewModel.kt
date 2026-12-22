package app.marmalade.stt.ui.screen

import android.util.Log
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.marmalade.stt.R
import app.marmalade.stt.data.SpeechPrefs
import app.marmalade.stt.data.SpeechSettings
import app.marmalade.stt.data.UserLanguageStore
import app.marmalade.stt.install.InstallState
import app.marmalade.stt.install.ModelDownloads
import app.marmalade.stt.install.ModelFileTransfers
import app.marmalade.stt.install.ModelInstaller
import app.marmalade.stt.install.SttEngineCatalog
import app.marmalade.stt.install.Transfer
import app.marmalade.stt.install.TransferOutcome
import app.marmalade.stt.speech.SpeedCalibrator
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * State and actions for [EnginesScreen], its cards and rows and the engine details dialog.
 * Install state is the installer's own per-engine flow, so a download started
 * here, in the setup guide, or before the user left the tab shows the same
 * progress everywhere. Downloads go through [ModelDownloads] (app-wide scope)
 * so they outlive this ViewModel, and so does Remove (#142); "Check files"
 * is short and runs here.
 *
 * The list is [engineGroups]: cards for the engines offered within this
 * phone's speed budget (#24), rows behind "Other engines" for the rest.
 * Install states cover the whole catalog, so a developer engine that is still
 * downloading when the setting goes off keeps its state for when it comes back. Opening the tab
 * measures the phone's speed once ([SpeedCalibrator.ensureMeasured]) if it
 * never was.
 *
 * Picking an engine and its language are [SpeechSettings] writes;
 * SpeechEngineManager follows the prefs and rebuilds the engine itself.
 */
@HiltViewModel
class EnginesViewModel @Inject constructor(
    private val installer: ModelInstaller,
    private val downloads: ModelDownloads,
    private val settings: SpeechSettings,
    private val calibrator: SpeedCalibrator,
    private val fileTransfers: ModelFileTransfers,
    private val userLanguages: UserLanguageStore,
) : ViewModel() {

    init {
        calibrator.ensureMeasured()
    }

    /**
     * "Languages you speak" (#103, #244, [UserLanguageStore]), main first, as
     * codes: the line on top of the tab. Null until the phone's languages
     * have been read ([refresh]).
     */
    val languages: StateFlow<List<String>?> = userLanguages.languages
        .map { list -> list?.map { it.code } }
        .catch { e ->
            Log.w(TAG, "Couldn't read the languages", e)
            emit(null)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /**
     * The speech settings: which engine runs, whether developer engines are
     * shown, the recommended engine, the language picks, the phone's speed.
     * Null until DataStore has been read, so no card flashes the wrong radio.
     */
    val prefs: StateFlow<SpeechPrefs?> = settings.prefs
        .catch { e ->
            // Unreadable settings file: show (and listen with) the defaults.
            Log.w(TAG, "Couldn't read the speech settings", e)
            emit(SpeechPrefs())
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val ids = SttEngineCatalog.engines.map { it.id }

    /** [states] and [updates] from one source, null until the installer has probed them off the main thread (#142). */
    private val installs: StateFlow<Installs?> = flow {
        installer.warmUp(ids)
        val states = combine(ids.map { installer.state(it) }) { values -> ids.zip(values).toMap() }
        val updates = combine(ids.map { installer.update(it) }) { values ->
            ids.zip(values).mapNotNull { (id, u) -> u?.let { id to it } }.toMap()
        }
        emitAll(combine(states, updates, ::Installs))
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Live install state per engine id, for every catalog engine; empty until read. */
    val states: StateFlow<Map<String, InstallState>> = installs
        .map { it?.states.orEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    /**
     * Per engine id, the update its install of previous files offers (#119,
     * [ModelInstaller.update]): NotInstalled when offered, or its download's
     * state. Engines with none are absent.
     */
    val updates: StateFlow<Map<String, InstallState>> = installs
        .map { it?.updates.orEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    /**
     * Per engine id, the state its card shows ([shownState]: an update's
     * download counts as the engine's), for the end-of-download
     * announcements; null until read, so a state from before the tab opened
     * isn't announced as news.
     */
    val shownStates: StateFlow<Map<String, InstallState>?> = installs
        .map { i -> i?.states?.mapValues { (id, state) -> shownState(state, i.updates[id]) } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /**
     * The engines to list ([engineGroups]): full cards for the engines offered
     * on this phone, compact rows behind "Other engines" for the rest. Empty
     * until the settings and the install states have been read, so the order
     * never jumps when the recommended engine arrives.
     */
    val engines: StateFlow<EngineGroups> = combine(prefs, installs) { p, i ->
        if (p == null || i == null) return@combine NO_ENGINES
        engineGroups(p, onPhone(i.states))
    }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), NO_ENGINES)

    private val _checking = MutableStateFlow<Set<String>>(emptySet())

    /** The engines whose files "Check files" is re-hashing. */
    val checking: StateFlow<Set<String>> = _checking.asStateFlow()

    private val _message = MutableStateFlow<Int?>(null)

    /** A one-off snackbar message (a string resource), cleared by [messageShown]. */
    val message: StateFlow<Int?> = _message.asStateFlow()

    /**
     * Cheap disk re-probe of every catalog engine (sizes and install record,
     * no hashing), so files removed behind the app's back show up. The
     * installer publishes the result; a running download is left alone.
     */
    fun refresh() {
        viewModelScope.launch {
            for (engine in SttEngineCatalog.engines) installer.verify(engine.id)
        }
        // A keyboard language turned on meanwhile shows on the line.
        viewModelScope.launch { userLanguages.refresh() }
    }

    /** Start, resume or retry a download; also re-downloads over damaged files, and takes an update (#119). */
    fun download(engineId: String) = downloads.start(engineId)

    /** Stop a running download. The bytes so far are kept (Paused). */
    fun cancel(engineId: String) = downloads.cancel(engineId)

    /** Delete a partial download. */
    fun removeDownload(engineId: String) {
        viewModelScope.launch {
            installer.discardDownload(engineId).onFailure { e ->
                Log.w(TAG, "Couldn't remove the download of $engineId", e)
                show(R.string.engine_remove_download_failed)
            }
        }
    }

    /**
     * Re-hash every installed file ("Check files"). The installer publishes
     * Installed or Corrupt to [states]; the snackbar says which.
     */
    fun checkFiles(engineId: String) {
        if (engineId in _checking.value) return
        _checking.update { it + engineId }
        viewModelScope.launch {
            try {
                when (installer.verify(engineId, deep = true)) {
                    InstallState.Installed -> show(R.string.engine_check_ok)
                    is InstallState.Corrupt -> show(R.string.engine_check_damaged)
                    // Something else changed the files meanwhile; the status line shows what.
                    else -> Unit
                }
            } catch (e: IOException) {
                Log.w(TAG, "Check files failed for $engineId", e)
                show(R.string.engine_check_failed)
            } finally {
                _checking.update { it - engineId }
            }
        }
    }

    /**
     * Delete the model. A running download is cancelled first; uninstall
     * waits for it to stop, and for the engine to be idle. Removing the
     * engine in use goes on with another installed one, if there is any
     * ([selectionAfterRemoving]). Runs in the app scope
     * ([ModelDownloads.remove]): Back right after Remove still removes (#142).
     */
    fun remove(engineId: String) {
        downloads.remove(engineId) { result ->
            result
                .onSuccess {
                    try {
                        val prefs = settings.current()
                        val languages = prefs.recommendationLanguages(calibrator.recommendationTag(prefs))
                        selectionAfterRemoving(engineId, prefs, languages) { installer.installedModel(it) != null }
                            ?.let { settings.setSelectedEngine(it) }
                    } catch (e: IOException) {
                        // The selection still names this engine; with its files
                        // gone, dictation reports that no model is installed.
                        Log.w(TAG, "Couldn't reset the engine choice after removing $engineId", e)
                        show(R.string.engine_use_failed)
                    }
                }
                .onFailure { e ->
                    Log.w(TAG, "Couldn't remove $engineId", e)
                    show(R.string.engine_remove_failed)
                }
        }
    }

    /** A card's "Use" or a tap on an installed row: run [engineId] from the next listening session on. */
    fun select(engineId: String) = save(engineId, R.string.engine_use_failed) { settings.setSelectedEngine(engineId) }

    /** Show or hide "Other engines"; remembered. */
    fun setOtherEnginesExpanded(expanded: Boolean) {
        viewModelScope.launch {
            try {
                settings.setOtherEnginesExpanded(expanded)
            } catch (e: IOException) {
                Log.w(TAG, "Couldn't save the Other engines state", e)
            }
        }
    }

    /** [code] is one of the engine's language options, or "" for auto-detect. */
    fun setLanguage(engineId: String, code: String) =
        save(engineId, R.string.engine_language_failed) { settings.setEngineLanguage(engineId, code) }

    private fun save(engineId: String, @StringRes failure: Int, write: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                write()
            } catch (e: IOException) {
                Log.w(TAG, "Couldn't save a speech setting for $engineId", e)
                show(failure)
            }
        }
    }

    /** The import or export running per engine id (#211). */
    val transfers: StateFlow<Map<String, Transfer>> = fileTransfers.busy

    /** Each engine's last import or export outcome, wherever it was started, until [transferOutcomeShown]. */
    val transferOutcomes: StateFlow<Map<String, TransferOutcome>> = fileTransfers.outcomes

    fun transferOutcomeShown(engineId: String) = fileTransfers.outcomeShown(engineId)

    /** The engine details' Import / Export buttons for [engineId] (#211); [busy] is its running transfer. */
    fun fileActions(engineId: String, busy: Transfer?) = ModelFileActions(
        busy = busy,
        onImportFiles = { uris -> fileTransfers.importDocuments(engineId, uris.map { it.toString() }) },
        onImportFolder = { fileTransfers.importFolder(engineId, it.toString()) },
        onExport = { fileTransfers.export(engineId, it.toString()) },
        onCancel = { fileTransfers.cancel(engineId) },
    )

    fun messageShown() {
        _message.value = null
    }

    private fun show(@StringRes message: Int) {
        _message.value = message
    }

    private data class Installs(val states: Map<String, InstallState>, val updates: Map<String, InstallState>)

    private companion object {
        const val TAG = "EnginesViewModel"
        val NO_ENGINES = EngineGroups(emptyList(), emptyList())
    }
}
