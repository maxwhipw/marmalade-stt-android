package app.marmalade.stt.ui.screen

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.marmalade.stt.data.TextProcSettings
import app.marmalade.stt.install.InstallState
import app.marmalade.stt.install.ModelInstaller
import app.marmalade.stt.speech.EngineHold
import app.marmalade.stt.speech.ListenRequest
import app.marmalade.stt.speech.ListenSurface
import app.marmalade.stt.speech.ListenTiming
import app.marmalade.stt.speech.SessionStop
import app.marmalade.stt.speech.SpeechEngineManager
import app.marmalade.stt.speech.SttErrorKind
import app.marmalade.stt.speech.SttEvent
import app.marmalade.stt.system.awaitScreenOff
import app.marmalade.stt.textproc.TextPipeline
import app.marmalade.stt.transcribe.FileNotice
import app.marmalade.stt.transcribe.FileRun
import app.marmalade.stt.transcribe.FileTranscription
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * State and actions for [DictateScreen]. The transcript lives here, in
 * memory only; it is never written to disk (ARCHITECTURE.md D10). Two
 * exceptions: [FileTranscription]'s, an audio file's text nobody has seen yet
 * (#222); and [KeptBoxText], the box's text while the Save as file picker is
 * open (#254, [savePickerOpening] to [savePickerClosed]).
 *
 * One listening session at a time runs in [viewModelScope]. [stop] asks the
 * engine to flush what it heard (the Final still arrives), and so do leaving
 * the screen and the phone's screen going off ([finish]); [onCleared] cancels
 * outright.
 *
 * While the screen is on show ([onVisible] to [onBackground]) it holds the
 * engine and preloads it ([SpeechEngineManager.hold], #78): the user who
 * opens it is about to dictate, and a second tap doesn't reload the model.
 *
 * Finals go through a `TextPipeline` built from the user's cleanup settings
 * ([TextProcSettings]) and rebuilt whenever they change, so a change made in
 * Settings applies from the next utterance.
 *
 * An audio file (#137, [transcribeFile]) is transcribed by [FileTranscription],
 * which outlives this ViewModel; this one owns the run it started (or one it
 * adopted from a screen that closed meanwhile) and appends each of its Finals
 * to the transcript through the same pipeline ([Dictation.fileFinal]). One at a
 * time: no file while dictating, no dictation while a file runs.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class DictateViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val engines: SpeechEngineManager,
    installer: ModelInstaller,
    textProc: TextProcSettings,
    private val files: FileTranscription,
    private val keptBox: KeptBoxText,
) : ViewModel() {

    // The stock config until the settings have been read, a few milliseconds
    // after this ViewModel is created, long before a first Final can arrive.
    @Volatile
    private var dictation = Dictation()
    private val _state = MutableStateFlow(DictationState())

    /**
     * The screen state without the level, so the 10-per-second level
     * updates don't recompose the transcript. The meter reads [level].
     */
    val state: StateFlow<DictationState> = _state
        .map { it.copy(level = 0f) }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, _state.value)

    /** Mic input level, 0..1. */
    val level: StateFlow<Float> = _state
        .map { it.level }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, 0f)

    /**
     * True when the active engine's model is installed. Follows the engine the
     * user picked (Engines tab) and updates live as downloads finish or files
     * are removed.
     */
    val modelReady: StateFlow<Boolean> = engines.activeEngine
        .flatMapLatest { installer.state(it.id) }
        .map { it == InstallState.Installed }
        .distinctUntilChanged()
        .stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            installer.state(engines.activeEngine.value.id).value == InstallState.Installed,
        )

    private var listenJob: Job? = null
    private var sessionStop: SessionStop? = null

    /** Open while the screen is on show; survives a rotation with this ViewModel. */
    private var engineHold: EngineHold? = null

    /**
     * The file run this ViewModel last owned, how many of its Finals are in
     * the transcript, and whether its end (the notice) was shown. Kept after
     * the run ends: the run stays until a screen on show has it, and this
     * screen may get it again. Main thread.
     */
    private var fileRunId: Long? = null
    private var fileFinalsApplied = 0
    private var fileEndShown = false

    /** This run's Finals changed the transcript (#222): only then is there something for the done card to save. */
    private var fileChangedBox = false

    /**
     * The user's cleanup settings are in [dictation]: until then no file run's
     * Finals are applied (#222). A run kept from an earlier process is applied
     * in the screen's first moment, and its raw Finals are deleted once seen,
     * so the stock cleanup must never be the one that writes them.
     */
    private val configLoaded = MutableStateFlow(false)

    /** [configLoaded], for tests: what a file run waits for, besides the screen being on show. */
    internal val cleanupLoaded: StateFlow<Boolean> get() = configLoaded

    /** The Dictate screen is resumed and the current tab (#222): what "on show" means for a file's text. */
    private val resumedFlow = MutableStateFlow(false)
    private val resumed get() = resumedFlow.value

    /** Reports a finished run [FileTranscription.delivered] once its text has been on show for [SEEN_AFTER_MS]. */
    private var seenJob: Job? = null
    private var seenId: Long? = null

    /**
     * This screen has the box's kept copy (#254): it kept it for its open
     * picker ([pickerOpen]), or read an earlier process's back into its box.
     * It goes at the picker's result ([savePickerClosed]) or a Clear; a box
     * read back with no picker open also goes once on show for [SEEN_AFTER_MS]
     * (no result comes: the app was swiped away with the picker open). Main thread.
     */
    private var hasCopy = false
    private var boxSeenJob: Job? = null

    /** This screen's Save picker is open ([savePickerOpening] to [savePickerClosed]). Main thread. */
    private var pickerOpen = false

    /** [savePickerClosed] is waiting for the read-back to delete the copy. Main thread. */
    private var closeWaiting = false

    /** A picker result's save is writing the box ([savePicked]): its own end deletes the copy, not the seen moment. */
    private var saving = false

    /** Reads back what an earlier process kept of the box (#254): a picker result waits for it ([boxForSave]). */
    private val boxRestore: Job = viewModelScope.launch {
        val box = keptBox.takeOnce() ?: return@launch
        // A box with text already (a file's kept text came first) isn't replaced; the copy stays until a picker
        // result deletes it (savePickerClosed), or, with none, for a later process.
        if (_state.value.transcript.isNotEmpty()) return@launch
        _state.update { dictation.restored(it, box.text, box.done) }
        hasCopy = true
        if (resumed) boxSeen()
    }

    init {
        viewModelScope.launch(Dispatchers.Default) {
            textProc.config
                .catch { e ->
                    // Unreadable settings file: keep the stock cleanup.
                    Log.w(TAG, "Couldn't read the cleanup settings", e)
                    configLoaded.value = true
                }
                // Building a pipeline compiles its rules, hence Default.
                .collect { config ->
                    dictation = Dictation(TextPipeline(config))
                    configLoaded.value = true
                }
        }
        // The first config is in: apply what a file run held back meanwhile.
        viewModelScope.launch {
            configLoaded.first { it }
            onFileRun(files.run.value)
        }

        // A model that finishes installing while the screen is open, or a
        // switch to another installed engine: load it now if it is kept
        // (Keep engine ready, or this screen's hold), so the first tap
        // doesn't wait. (At startup the Application already warms up an
        // installed model, hence drop(1).)
        viewModelScope.launch(Dispatchers.Default) {
            combine(engines.activeEngine, modelReady) { engine, ready -> engine.id to ready }
                .distinctUntilChanged()
                .drop(1)
                .filter { (_, ready) -> ready }
                .collect { engines.warmUp() }
        }

        // A file run's progress; and the Finals and end of one this screen owns (started or was handed).
        viewModelScope.launch { combine(files.run, files.ownerChanges) { run, _ -> run }.collect { onFileRun(it) } }
    }

    /**
     * Every Dictate screen shows a running file's progress, with Cancel. The
     * one that owns the run (it started it, or [FileTranscription] handed it
     * over) also appends the Finals it hasn't yet, and at the run's end shows
     * its notice once and reports it [FileTranscription.delivered].
     */
    private fun onFileRun(run: FileRun?) {
        if (!configLoaded.value) return
        val mine = run != null && files.owns(run.id, this)
        var newRun = false
        val new = if (mine) {
            if (run!!.id != fileRunId) {
                fileRunId = run.id
                fileFinalsApplied = 0
                fileEndShown = false
                fileChangedBox = false
                newRun = true
            }
            // coerceAtMost: an older snapshot of the run than the last one seen gives nothing, and doesn't count back.
            run.finals.subList(fileFinalsApplied.coerceAtMost(run.finals.size), run.finals.size).toList()
                .also { fileFinalsApplied = maxOf(fileFinalsApplied, run.finals.size) }
        } else {
            emptyList()
        }
        val endNow = mine && !run!!.running && !fileEndShown
        _state.update { state ->
            // A new run of this screen's, or one going on anywhere: its progress card, not a done card. By id too: a
            // run that fails at once (a file it can't read) may end before this screen ever sees it running.
            val base = if (newRun || run?.running == true) dictation.fileStarted(state, newRun) else state
            val written = new.fold(base) { s, final -> dictation.fileFinal(s, final) }
            // Finals the cleanup drops entirely (a phantom "Thank you.") leave the box as it was.
            if (written.transcript != base.transcript) fileChangedBox = true
            val ended = if (endNow) {
                val done = FileDone(run!!.name, stopped = run.stoppedEarly || run.cancelled)
                dictation.fileEnded(written, done, hadText = fileChangedBox)
            } else {
                written
            }
            ended.copy(
                file = run?.takeIf { it.running }?.let { FileProgress(it.name, it.fraction) },
                notice = if (endNow) run!!.notice?.dictationNotice() ?: written.notice else written.notice,
            )
        }
        if (mine && !run!!.running) {
            fileEndShown = true
            reportSeen(run.id)
        }
    }

    /**
     * The finished run [id]'s text is in the box: once it has been on show for
     * [SEEN_AFTER_MS] it counts as seen ([FileTranscription.delivered]: the
     * kept copy and the notification go). Leaving before that (Home, another
     * tab, or the Settings gear's way in, which shows Dictate for an instant on
     * its way to Settings) cancels it; the next time on show starts again.
     */
    private fun reportSeen(id: Long) {
        if (!resumed || (seenId == id && seenJob?.isActive == true)) return
        seenJob?.cancel()
        seenId = id
        seenJob = viewModelScope.launch {
            delay(SEEN_AFTER_MS)
            if (resumed) files.delivered(id, this@DictateViewModel)
        }
    }

    /**
     * The user acted on a finished run's text (Clear, the done card's ✕) before
     * [SEEN_AFTER_MS] passed: they have seen it, so it goes now. Otherwise a
     * cleared text would come back after the process's end.
     */
    private fun seenNow() {
        val id = seenId ?: return
        if (seenJob?.isActive != true) return
        seenJob?.cancel()
        seenJob = null
        files.delivered(id, this)
    }

    /**
     * Transcribe the audio file at [uri] into the transcript (#137), from the
     * upload icon or a share. Not while dictating; a refusal (another file
     * running, no model) is a notice.
     */
    fun transcribeFile(uri: Uri) {
        if (listenJob?.isActive == true) {
            _state.update { it.copy(notice = DictationNotice.FILE_WHILE_DICTATING) }
            return
        }
        viewModelScope.launch {
            // A share can arrive before the screen is in front (a cold start, or another tab): wait for the user's
            // cleanup and for the screen to be on show (#222), then first take over a finished run nobody has seen
            // (one kept from before the app was closed), so the new run never replaces its text unseen. A share
            // whose screen the user left waits until they come back.
            configLoaded.first { it }
            resumedFlow.first { it }
            if (files.shown(this@DictateViewModel)) onFileRun(files.run.value)
            files.start(uri, owner = this@DictateViewModel)?.let { refused -> _state.update { it.copy(notice = refused.dictationNotice()) } }
        }
    }

    /** Stop the file's run; what it transcribed so far stays. */
    fun cancelFile() = files.cancel()

    /** The first file run started: the screen asks for the notification permission (#232). */
    val askNotifications: StateFlow<Boolean> = files.askNotifications

    /** The screen is about to ask; true if it should (only one screen does). */
    fun notificationsAsked(): Boolean = files.notificationsAsked()

    /**
     * The mic tapped without the mic permission: true if that's answered here
     * (a file is being transcribed, so dictation couldn't start anyway: say
     * so), false for the caller to ask for the permission.
     */
    fun answerTapWithoutMic(): Boolean {
        if (!files.isRunning) return false
        _state.update { it.copy(notice = DictationNotice.FILE_RUNNING) }
        return true
    }

    /** Start listening. The caller has checked the mic permission. No-op while a session runs. */
    fun start() {
        if (listenJob?.isActive == true) return
        if (files.isRunning) {
            _state.update { it.copy(notice = DictationNotice.FILE_RUNNING) }
            return
        }
        val requestedAt = SystemClock.elapsedRealtime()
        val modelLoaded = engines.isModelLoaded()
        _state.update { dictation.started(it, modelLoaded) }
        val stop = SessionStop().also { sessionStop = it }
        listenJob = viewModelScope.launch {
            // Android stops our screen seconds late when the phone's goes off right after a turn (#326), so watch it
            // here. The mic closes off the main thread, which may still be rebuilding the screen; then the state follows.
            val screen = launch(Dispatchers.Default) {
                context.awaitScreenOff()
                stop.stop()
                withContext(Dispatchers.Main) { finish() }
            }
            try {
                // Pause, fixed: only the mic tap stops the Dictate screen (#43).
                engines.listen(ListenRequest(ListenSurface.DICTATE, stop = stop, requestedAt = requestedAt))
                    // Settings read, file probe and releasing the model all stay off the main thread.
                    .flowOn(Dispatchers.Default)
                    .collect { event ->
                        val startedAt = SystemClock.elapsedRealtime()
                        _state.update { dictation.reduce(it, event) }
                        if (event is SttEvent.Final) ListenTiming.delivered("dictate", startedAt)
                    }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The engine reports its own failures as Error events; this is anything else.
                Log.e(TAG, "Listening failed", e)
                _state.update {
                    dictation.reduce(it, SttEvent.Error(SttErrorKind.RECOGNITION, e.message ?: "Listening failed"))
                }
            } finally {
                screen.cancel()
                _state.update { dictation.ended(it) }
            }
        }
    }

    /** Finish gracefully: the engine transcribes what it heard, then the session ends. */
    fun stop() {
        if (listenJob?.isActive != true) return
        _state.update { dictation.stopping(it) }
        sessionStop?.stop()
    }

    /** [stop], unless there is nothing left to stop: the user left, or the phone's screen went off. */
    private fun finish() {
        if (_state.value.phase.isActive && _state.value.phase != DictationPhase.FINISHING) stop()
    }

    /** The screen is started (visible, or about to be): keep the engine loaded, and load it now if it is installed. */
    fun onVisible() {
        if (engineHold == null) engineHold = engines.hold(preload = true)
    }

    /**
     * The screen is resumed and the current tab: it is on show for file runs
     * (#222). A file run whose screen isn't on show (a share left in another
     * app's task, or one kept from before the app was closed) comes here.
     */
    fun onResumed() {
        resumedFlow.value = true
        if (files.shown(this)) onFileRun(files.run.value)
        if (hasCopy && !pickerOpen && !saving) boxSeen()
    }

    /** The screen is no longer in front (not a rotation): a finished run's text not yet seen stays unseen. */
    fun onPaused() {
        resumedFlow.value = false
        seenJob?.cancel()
        seenJob = null
        boxSeenJob?.cancel()
        boxSeenJob = null
        files.hidden(this)
    }

    /**
     * The screen went to the background (not a rotation): never keep the mic
     * open behind the user's back, and let the model go (after the session).
     */
    fun onBackground() {
        finish()
        closeEngineHold()
        // Normally done at the pause already; this covers a screen that never got that far (a share's run, owned
        // and on show from its start).
        files.hidden(this)
    }

    private fun closeEngineHold() {
        engineHold?.close()
        engineHold = null
    }

    fun clear() {
        seenNow()
        forgetKeptBox()
        _state.update { dictation.cleared(it) }
    }

    /**
     * Save as file was tapped: before the picker opens, the box's text and
     * done card go to the private kept copy (#254), so Android closing the app
     * behind the picker doesn't lose them. The text is seen ([seenNow]): the
     * user is saving it, so #222's copy of a file's text goes. A copy that
     * can't be written leaves the text in memory only, as before #254. False
     * if this screen's picker is already open (a second tap): don't open another.
     */
    suspend fun savePickerOpening(): Boolean {
        if (pickerOpen) return false
        pickerOpen = true
        hasCopy = true
        seenNow()
        // A restored box's copy is the open picker's now: only its result deletes it.
        boxSeenJob?.cancel()
        boxSeenJob = null
        val box = _state.value
        // Asked before this suspends: a Clear from here on deletes after the write.
        if (!keptBox.keep(box.transcript, box.done)) hasCopy = false
        return true
    }

    /** Tests: the read-back of an earlier process's box is done (found or not). */
    internal val boxReadBack: Boolean get() = boxRestore.isCompleted

    /**
     * What the Save picker's result saves: the box as it is, once a box an
     * earlier process kept is back in it (a result that arrives in a new process).
     */
    suspend fun boxForSave(): DictationState {
        boxRestore.join()
        return _state.value
    }

    /**
     * The Save picker returned a document: [save] writes the box into it (off
     * the main thread), then the kept copy goes, whatever happened. In this
     * ViewModel's scope, so a rotation or the screen going mid-save drops
     * neither. Gives the result and the box's done card, for the snackbar.
     */
    internal fun savePicked(save: suspend (String) -> SaveResult): Deferred<Pair<SaveResult, FileDone?>> = viewModelScope.async {
        saving = true
        boxSeenJob?.cancel()
        boxSeenJob = null
        try {
            val box = boxForSave()
            save(box.transcript) to box.done
        } finally {
            saving = false
            savePickerClosed()
        }
    }

    /**
     * The Save picker returned, saved, failed or cancelled, or never opened:
     * the kept copy goes (#254), whether or not this screen took it over (a
     * box that had text already leaves it unread, but the result still ends
     * it). In a new process, only once the read-back is done: a Cancel
     * delivered as the screen comes back must not delete it unread.
     */
    fun savePickerClosed() {
        pickerOpen = false
        if (boxRestore.isCompleted) {
            forgetKeptBox(always = true)
        } else {
            closeWaiting = true
            viewModelScope.launch {
                boxRestore.join()
                closeWaiting = false
                forgetKeptBox(always = true)
            }
        }
    }

    /** A restored box has been on show for [SEEN_AFTER_MS] with no picker result: its copy goes. */
    private fun boxSeen() {
        if (boxSeenJob?.isActive == true) return
        boxSeenJob = viewModelScope.launch {
            delay(SEEN_AFTER_MS)
            if (resumed && !pickerOpen && !saving) forgetKeptBox()
        }
    }

    /** This screen's copy goes, or [always] the copy (off the main thread, after a write asked before). */
    private fun forgetKeptBox(always: Boolean = false) {
        boxSeenJob?.cancel()
        boxSeenJob = null
        if (!hasCopy && !always) return
        hasCopy = false
        keptBox.delete()
    }

    fun undoClear(transcript: String, done: FileDone?) {
        _state.update { dictation.restored(it, transcript, done) }
    }

    /** The done card's ✕. */
    fun dismissDone() {
        seenNow()
        _state.update { dictation.doneDismissed(it) }
    }

    fun noticeShown() {
        _state.update { dictation.noticeShown(it) }
    }

    override fun onCleared() {
        if (closeWaiting) {
            // A result's delete was waiting for the read-back, which goes with this ViewModel: delete now.
            keptBox.delete()
        } else if (hasCopy || !boxRestore.isCompleted) {
            // The screen went with its picker open ("Don't keep activities"), within the moment of showing a
            // read-back box (Back), or before its read-back came back, and the process lives on: the next screen
            // reads the copy back.
            keptBox.handOver()
        }
        // Aborts at once, without a final result: nobody is left to show it.
        listenJob?.cancel()
        closeEngineHold()
        // A file's run goes on: a Dictate screen on show, or the next one, gets it.
        files.disown(this)
    }

    internal companion object {
        private const val TAG = "DictateViewModel"

        /** How long a finished file's text is on show before it counts as seen (#222). */
        const val SEEN_AFTER_MS = 1_000L

        private fun FileNotice.dictationNotice(): DictationNotice = when (this) {
            FileNotice.UNREADABLE -> DictationNotice.FILE_UNREADABLE
            FileNotice.NO_AUDIO -> DictationNotice.FILE_NO_AUDIO
            FileNotice.NO_MODEL -> DictationNotice.FILE_NO_MODEL
            FileNotice.MODEL_ERROR -> DictationNotice.MODEL_ERROR
            FileNotice.RECOGNITION_ERROR -> DictationNotice.RECOGNITION_ERROR
            FileNotice.DICTATION_RUNNING -> DictationNotice.FILE_WHILE_DICTATING
            FileNotice.FILE_RUNNING -> DictationNotice.FILE_RUNNING
            FileNotice.NO_SPEECH -> DictationNotice.NO_SPEECH
            FileNotice.CUT_SHORT -> DictationNotice.FILE_CUT_SHORT
            FileNotice.TIME_LIMIT -> DictationNotice.FILE_TIME_LIMIT
        }
    }
}
