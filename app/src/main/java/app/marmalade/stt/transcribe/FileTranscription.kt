package app.marmalade.stt.transcribe

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.SystemClock
import android.provider.OpenableColumns
import android.util.Log
import app.marmalade.stt.speech.AudioFile
import app.marmalade.stt.speech.FileAudio
import app.marmalade.stt.speech.FileAudioException
import app.marmalade.stt.speech.ListenRequest
import app.marmalade.stt.speech.ListenSurface
import app.marmalade.stt.speech.MicCapture
import app.marmalade.stt.speech.SpeechEngineManager
import app.marmalade.stt.speech.SttErrorKind
import app.marmalade.stt.speech.SttEvent
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

// -----------------------------------------------------------------------------
// Data flow (#137)
// -----------------------------------------------------------------------------
//   Dictate's upload icon (ACTION_OPEN_DOCUMENT) or a share (ACTION_SEND)
//     → DictateViewModel.transcribeFile(uri) → start(uri, owner = that ViewModel)
//       FileAudio.open: MediaExtractor + MediaCodec on the picked file's descriptor
//         (Cancel doesn't wait for a provider that blocks: [askProvider])
//       FileTranscriptionService: foreground (mediaProcessing / dataSync) + wake lock
//       SpeechEngineManager.listen(audioInput = the FileAudio, exclusive, no partials)
//         (read on a coroutine of its own, so Cancel doesn't wait for a read that hangs: [readApart])
//         Finals → run.finals → the owner ViewModel's Dictation.reduce → the Dictate text box
//         the file's end → the session's last Final → run.running = false
//   The text goes where the user looks: the owner is a Dictate screen on show
//   if there is one ([shown]/[hidden]/[disown] hand it over), and one that takes
//   a run over gets every Final from the first. A run that ends with no owner
//   on show posts the "done" notification; it is forgotten only once an owner
//   on show has had all of it in front of the user ([delivered]).
//   Kept text (#222): a run that ends with no owner on show is also written to
//   private storage ([KeptFileText]), so a process Android ends before the user
//   looks (a swipe from Recents) still has it: the first screen on show in the
//   next process gets it back ([restoreLocked]). Deleted at [delivered] (the text
//   has been in front of the user for a moment) or a new run's [start]. Nothing
//   is written while a run goes on or a screen watches it.
// -----------------------------------------------------------------------------

/** Why a file run didn't start, or what ended it early. */
enum class FileNotice {
    /** The file couldn't be opened or decoded. */
    UNREADABLE,

    /** The file has no audio. */
    NO_AUDIO,

    /** No speech model is installed. */
    NO_MODEL,

    /** The model failed to load. */
    MODEL_ERROR,

    /** Decoding the speech failed. */
    RECOGNITION_ERROR,

    /** Dictation (the keyboard, the speak-now sheet, Dictate) is running: one at a time. */
    DICTATION_RUNNING,

    /** Another file is being transcribed. */
    FILE_RUNNING,

    /** The file had no speech in it. */
    NO_SPEECH,

    /** Reading the file stopped well before its end (an I/O error looks like the end to Android's extractor). */
    CUT_SHORT,

    /** Android's daily limit on long background work ran out (6 hours a day on Android 15+). */
    TIME_LIMIT,
}

/**
 * One file's transcription, as the Dictate screen and the notification show it.
 *
 * @property name the file's display name, if its provider gave one.
 * @property running decoding goes on; false once it ended, however it ended.
 * @property decodedMs audio decoded so far; with [durationMs], the progress.
 * @property finals each utterance's raw Final, in order: the Dictate screen cleans and appends them as dictation's.
 * @property notice what ended it early, or [FileNotice.NO_SPEECH].
 * @property cancelled the user cancelled it.
 */
data class FileRun(
    val id: Long,
    val name: String?,
    val running: Boolean,
    val decodedMs: Long = 0L,
    val durationMs: Long? = null,
    val finals: List<SttEvent.Final> = emptyList(),
    val notice: FileNotice? = null,
    val cancelled: Boolean = false,
) {
    /** It ended before the file's end, or without decoding it: by an error, a cut-short read or Android's time limit. */
    val stoppedEarly: Boolean
        get() = notice != null && notice != FileNotice.NO_SPEECH

    /** 0..1 when the length is known, else null (an indeterminate bar). */
    val fraction: Float?
        get() = durationMs?.takeIf { it > 0 }?.let { (decodedMs.toFloat() / it).coerceIn(0f, 1f) }
}

/**
 * Transcribes an audio file the user picked or shared (#137) through the
 * active engine, one file at a time, for the life of the process rather than
 * of a screen: the run goes on with the screen off or the app in the
 * background ([FileTranscriptionService] keeps the process in the foreground
 * and the CPU awake), and only [cancel], the file's end, an error or Android's
 * time limit end it.
 *
 * The file is a [SpeechEngineManager.listen] session whose audio is the decoded
 * file ([FileAudio]): cut into utterances, decoded and its Finals made exactly
 * as a live session makes them, through the same engine, so the text is what
 * dictating the recording would have given. It runs alone ([ListenRequest.exclusive]):
 * not while the user dictates anywhere, and nothing else listens until it
 * ends. No partials ([ListenRequest.partials]).
 *
 * Its text is the [FileRun.finals], applied by the Dictate screen that owns
 * the run with its own cleanup ([app.marmalade.stt.ui.screen.Dictation]). The
 * text goes where the user looks. Every Dictate screen says when it comes on
 * show ([shown]), goes to the background ([hidden]) and goes away ([disown]),
 * and the run's owner is a screen on show whenever there is one: the screen
 * that started it, else the one shown last. So with two Dictate screens (one
 * another app started in its own task; the launcher or the notification
 * opens the app's own), the one in front gets the text, whichever order
 * Android starts and stops them in. A screen that takes a run over applies
 * its Finals from the first; [ownerChanges] tells the screens of a handover.
 * With no screen on show the owner stays as it was (a hidden screen fills its
 * box for when it comes back), or none once it went.
 *
 * A run that ends with no owner on show, other than by the user's Cancel,
 * posts the "done" notification ([notifyDone]), which says whether it
 * finished or stopped early ([FileRun.stoppedEarly]): the decision is made
 * here, at the end, so no screen's timing or the service's can lose it, and
 * a new run takes the last one's notification back. The run is
 * forgotten only when an owner on show has had all of it in front of the user ([delivered]); until
 * then the next screen to come on show gets it. The audio stays in memory, a
 * few hops at a time; the text too, as dictation's, with one exception (#222):
 * a run that ends with no owner on show is also written to the app's private
 * storage ([kept]) until a screen on show has had it in front of the user
 * for a moment ([delivered]; DictateViewModel decides when), so Android
 * ending the process first (a swipe from Recents) doesn't lose it. The first
 * screen to come on show in the next process gets it back as a finished run.
 * A new run's [start] deletes it.
 */
@Singleton
class FileTranscription @Inject constructor(
    @ApplicationContext private val context: Context,
    private val engines: SpeechEngineManager,
    private val notificationAsk: NotificationAsk,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _run = MutableStateFlow<FileRun?>(null)

    /** The run in progress, or the last one until its owner has all of it. */
    val run: StateFlow<FileRun?> = _run.asStateFlow()

    private val lock = Any()
    private var owner: Any? = null // guarded by lock
    private val onShow = mutableListOf<Any>() // guarded by lock: Dictate screens on show, by identity, oldest first
    private var job: Job? = null // guarded by lock
    private var nextId = 1L // guarded by lock

    private val _ownerChanges = MutableStateFlow(0)

    /** Counts handovers of the run from one screen to another: a screen that collects [run] collects this too. */
    val ownerChanges: StateFlow<Int> = _ownerChanges.asStateFlow()

    private val _askNotifications = MutableStateFlow(false)

    /**
     * True from a file run's start ([NotificationAsk.shouldAsk]) until a
     * Dictate screen has asked for the notification permission
     * ([notificationsAsked]). Only a file run sets it, never a download (#232).
     */
    val askNotifications: StateFlow<Boolean> = _askNotifications.asStateFlow()

    /**
     * A screen is about to show Android's notification-permission dialog.
     * True for the one that should (with two Dictate screens, only the first),
     * which spends the one chance ([NotificationAsk.asked]).
     */
    fun notificationsAsked(): Boolean =
        _askNotifications.compareAndSet(expect = true, update = false).also { if (it) scope.launch { notificationAsk.asked() } }

    /** Where a run runs. Tests: one they hold, to cancel a run before it begins. */
    internal var dispatcher: CoroutineDispatcher = Dispatchers.Default

    /** Opens the file. Tests: fakes. */
    internal var openAudio: (Uri, CancellationSignal) -> AudioFile = { uri, cancel -> FileAudio.open(context.contentResolver, uri, cancel) }

    /** Keeps the process in the foreground while a run goes on. Tests: nothing. */
    internal var keepAlive: () -> Unit = { FileTranscriptionService.start(context) }

    /** Says a run ended with nobody looking: finished, or [FileRun.stoppedEarly]. Tests: a record. */
    internal var notifyDone: (FileRun) -> Unit = { FileTranscriptionService.notifyDone(context, stopped = it.stoppedEarly) }

    /** Takes that back: the run's text is in front of the user. */
    internal var clearDone: () -> Unit = { FileTranscriptionService.clearDone(context) }

    /** An unseen finished run's text, across the process's end (#222). Tests: a file of their own. */
    internal var kept: KeptFileText = KeptFileText(File(context.noBackupFilesDir, KeptFileText.FILE_NAME))

    /** The kept text has been looked for in this process (guarded by lock). */
    private var restored = false

    /** The last run kept and notified as unseen, so it's done once (guarded by lock). */
    private var unseenId: Long? = null

    /** Whether a file is being transcribed. */
    val isRunning: Boolean get() = _run.value?.running == true

    /**
     * Transcribe [uri], for [owner] (the Dictate screen that asked). Null when
     * it started; the run then reports in [run]. Otherwise why not, at once:
     * [FileNotice.FILE_RUNNING] while another runs (or a finished one's text
     * hasn't reached a screen on show yet), [FileNotice.NO_MODEL] with no
     * engine installed. A file that can't be read, or a dictation in
     * the way, ends the run it started with that [FileRun.notice].
     */
    fun start(uri: Uri, owner: Any): FileNotice? {
        if (!engines.isReady()) return FileNotice.NO_MODEL
        val id = synchronized(lock) {
            if (job?.isActive == true) return FileNotice.FILE_RUNNING
            // A finished run no screen on show has (an unseen one, or one kept from an earlier process and
            // not read yet) must reach a screen before a new run replaces it and its kept copy (#222).
            // Dictate's transcribeFile waits until its screen is on show and calls shown() first, so this
            // never refuses it; it guards against losing the text for good if that ever changes.
            restoreLocked()
            val previous = _run.value
            if (previous != null && !previous.running && !ownerOnShowLocked()) {
                // FILE_RUNNING is the nearest notice (no new strings for a path the UI can't reach): the log says which.
                Log.w(
                    TAG,
                    "start() unseen-run guard (#222): refused as FILE_RUNNING, not a file in progress. The last run " +
                        "(${previous.finals.size} Finals, notice=${previous.notice}) has no screen on show; its text stays",
                )
                return FileNotice.FILE_RUNNING
            }
            // The screen asking owns the run; whether it is on show is only [shown]'s to say: a screen the
            // user left must leave the run unwatched, so its end is kept.
            setOwnerLocked(owner)
            // A new run replaces the last one's kept text: the screen on show has that.
            forgetKeptLocked()
            nextId++
        }
        _run.value = FileRun(id = id, name = null, running = true)
        // An earlier run's "done" notification is old news: its text reached a screen, the one starting this.
        clearDone()
        keepAlive()
        // ATOMIC: a run cancelled before it was dispatched (Cancel, the time limit) still runs its
        // end. Started the default way it would skip its whole body and stay running for good, and
        // Dictate turns dictation away while a file runs (#220).
        val started = scope.launch(dispatcher, start = CoroutineStart.ATOMIC) { transcribe(id, uri) }
        synchronized(lock) { job = started }
        // Asked once, at a run that started, beside it: the run doesn't wait for an answer.
        scope.launch { if (notificationAsk.shouldAsk()) _askNotifications.value = true }
        return null
    }

    private suspend fun transcribe(id: Long, uri: Uri) {
        val startedAt = SystemClock.elapsedRealtime()
        var audio: AudioFile? = null
        try {
            // Cancelled before it began: straight to the end, without opening the file.
            currentCoroutineContext().ensureActive()
            val name = askProvider { displayName(uri, it) }
            update(id) { it.copy(name = name) }
            audio = try {
                askProvider(late = { it.close() }) { openAudio(uri, it) }
            } catch (e: FileAudioException) {
                // Our message and the cause's class only: a cause's message can carry the file's path or URI.
                Log.w(TAG, "Can't transcribe this file: ${e.reason}, ${e.message} (${e.cause?.javaClass?.simpleName})")
                val notice = if (e.reason == FileAudioException.Reason.NO_AUDIO) FileNotice.NO_AUDIO else FileNotice.UNREADABLE
                update(id) { it.copy(notice = notice) }
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A provider or platform failure FileAudio didn't expect: still just a file we can't read.
                Log.w(TAG, "Couldn't open this file: ${e.javaClass.simpleName}")
                update(id) { it.copy(notice = FileNotice.UNREADABLE) }
                return
            }
            val file = audio
            update(id) { it.copy(durationMs = file.durationMs) }
            val progress = scope.launch {
                while (isActive) {
                    update(id) { it.copy(decodedMs = file.decodedMs) }
                    delay(PROGRESS_INTERVAL_MS)
                }
            }
            try {
                engines.listen(
                    ListenRequest(
                        ListenSurface.DICTATE,
                        audioInput = { _, _ -> readApart(file) },
                        exclusive = true,
                        partials = false,
                    ),
                ).collect { event ->
                    when (event) {
                        is SttEvent.Final -> update(id) { it.copy(finals = it.finals + event) }
                        SttEvent.NoSpeech -> update(id) { it.copy(notice = FileNotice.NO_SPEECH) }
                        is SttEvent.Error -> update(id) { it.copy(notice = event.kind.notice()) }
                        else -> Unit
                    }
                }
            } finally {
                progress.cancel()
            }
            update(id) { it.copy(decodedMs = file.decodedMs, notice = it.notice ?: FileNotice.CUT_SHORT.takeIf { file.cutShort }) }
        } finally {
            audio?.close()
            val run = _run.value
            Log.i(
                TAG,
                "File run ${if (run?.cancelled == true) "cancelled" else "ended"}: ${run?.decodedMs ?: 0} ms of audio " +
                    "in ${SystemClock.elapsedRealtime() - startedAt} ms, ${run?.finals?.size ?: 0} Finals, notice=${run?.notice}",
            )
            // Posted inside the lock: a screen coming on show waits for it, so its delivered() takes it back.
            synchronized(lock) {
                update(id) { it.copy(running = false) }
                val ended = _run.value?.takeIf { it.id == id }
                if (ended != null && !ownerOnShowLocked()) unseenLocked(ended)
            }
        }
    }

    /**
     * [ask], a call that blocks in the file's provider (one that downloads the
     * file first, say), off the run's own thread, so that cancelling the run
     * ends the wait at once (#285): a thread in a provider's call doesn't notice
     * the cancel, and Dictate turns dictation away until the run has ended. The
     * provider is told to stop through the signal; one that ignores it is left
     * behind, and what it still returns goes to [late].
     */
    private suspend fun <T> askProvider(late: (T) -> Unit = {}, ask: (CancellationSignal) -> T): T {
        val signal = CancellationSignal()
        val answer = scope.async(Dispatchers.IO) { ask(signal) }
        try {
            return answer.await()
        } catch (e: CancellationException) {
            scope.launch { runCatching { answer.await() }.onSuccess(late) }
            signal.cancel()
            throw e
        }
    }

    /**
     * [file] as the session's audio, read on a coroutine outside the run, so that cancelling the run ends it at once
     * (#309): the provider may hang in a read (a cloud one that went offline), and Android's extractor, waiting for it,
     * doesn't notice the cancel. The session would wait for that read, and Dictate turns dictation away until the run
     * has ended. The read is left behind; the closed [FileAudio] lets go of the file and the decoder when it returns.
     */
    private fun readApart(file: AudioFile): MicCapture = object : MicCapture by file {
        override val hops: Flow<FloatArray> = flow {
            val hops = Channel<FloatArray>() // no buffer: the file is still read only as fast as the session takes it
            val reader = scope.launch(Dispatchers.IO) {
                try {
                    file.hops.collect { hops.send(it) }
                    hops.close()
                } catch (e: Exception) {
                    hops.close(e) // for the session; after a cancel nobody is left to tell
                }
            }
            try {
                for (hop in hops) emit(hop)
            } finally {
                reader.cancel()
            }
        }
    }

    /** Ends the run in progress. What it transcribed so far stays; the engine is free as soon as its decode stops. */
    fun cancel() {
        val running = synchronized(lock) { job }
        if (running?.isActive != true) return
        _run.value?.let { current -> update(current.id) { it.copy(cancelled = true) } }
        running.cancel()
    }

    /** Android's foreground time ran out ([FileTranscriptionService.onTimeout]): end the run, saying why. */
    internal fun timedOut() {
        _run.value?.takeIf { it.running }?.let { current -> update(current.id) { it.copy(notice = FileNotice.TIME_LIMIT) } }
        cancel()
    }

    /**
     * [screen] (a Dictate screen) came on show. It takes the run over unless
     * the run's owner is on show too. True if it owns the run now; it then
     * applies the run's Finals it hasn't yet.
     */
    fun shown(screen: Any): Boolean = synchronized(lock) {
        restoreLocked()
        if (onShow.none { it === screen }) onShow += screen
        if (_run.value != null && !ownerOnShowLocked()) setOwnerLocked(screen)
        _run.value != null && owner === screen
    }

    /** [screen] went to the background: a screen on show, if any, takes the run over. */
    fun hidden(screen: Any) {
        synchronized(lock) {
            onShow.removeAll { it === screen }
            if (owner === screen) onShow.lastOrNull()?.let { setOwnerLocked(it) }
            leftUnseenLocked()
        }
    }

    /** [screen] is going away (closed): the run goes on, for a screen on show or the next to come on show. */
    fun disown(screen: Any) {
        synchronized(lock) {
            onShow.removeAll { it === screen }
            if (owner === screen) setOwnerLocked(onShow.lastOrNull())
            leftUnseenLocked()
        }
    }

    /** Whether [screen] owns run [id]. */
    fun owns(id: Long, screen: Any): Boolean = synchronized(lock) { _run.value?.id == id && owner === screen }

    /**
     * [screen] has applied all of finished run [id]. If it is on show, the
     * text is in front of the user: the run is forgotten. If not, the run is
     * kept for the next screen to come on show.
     */
    fun delivered(id: Long, screen: Any) {
        synchronized(lock) {
            val current = _run.value ?: return
            if (current.id != id || current.running || owner !== screen || onShow.none { it === screen }) return
            owner = null
            _run.value = null
            // Seen: the stored copy goes.
            forgetKeptLocked()
        }
        clearDone()
    }

    /**
     * Caller holds [lock]. Once per process, at the first screen on show: an
     * unseen run kept by an earlier process becomes the finished run, with no
     * owner, for that screen to take over.
     */
    private fun restoreLocked() {
        if (restored) return
        restored = true
        if (_run.value != null) return
        val run = kept.read() ?: return
        Log.i(TAG, "An unseen file run's text was kept: ${run.finals.size} Finals, notice=${run.notice}")
        owner = null
        _run.value = run.copy(id = nextId++)
    }

    /**
     * Caller holds [lock]. Finished run [ended] has nobody looking: keep its
     * text (or why it stopped) for when someone does, past the process's end,
     * and post the done notification. Once per run.
     */
    private fun unseenLocked(ended: FileRun) {
        if (ended.id == unseenId) return
        unseenId = ended.id
        if (ended.finals.isNotEmpty() || ended.stoppedEarly) keepLocked(ended)
        // The user's own Cancel needs no word; Android's time limit does.
        if (!ended.cancelled || ended.notice == FileNotice.TIME_LIMIT) {
            // Logged too: without the notification permission, Android 13+ shows nothing.
            Log.i(TAG, "No Dictate screen on show with the run's end: the done notification (stopped early: ${ended.stoppedEarly})")
            notifyDone(ended)
        }
    }

    /**
     * Caller holds [lock]. The last screen on show went while a finished run
     * was on its way to it (the run ended on show, and Home came before the
     * screen applied it): the run is as unseen as one that ended unwatched.
     */
    private fun leftUnseenLocked() {
        val run = _run.value ?: return
        // running turns false under the lock, in the same step as the end's own decision: either that saw nobody, or this does.
        if (!run.running && !ownerOnShowLocked()) unseenLocked(run)
    }

    /** Caller holds [lock]. A failed write leaves the text in memory only, as before #222. */
    private fun keepLocked(run: FileRun) {
        try {
            kept.write(run)
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't keep the run's text: ${e.javaClass.simpleName}")
            kept.delete()
        }
    }

    /** Caller holds [lock]. */
    private fun forgetKeptLocked() = kept.delete()

    /** Caller holds [lock]. */
    private fun ownerOnShowLocked(): Boolean = owner?.let { o -> onShow.any { it === o } } ?: false

    /** Caller holds [lock]. */
    private fun setOwnerLocked(screen: Any?) {
        if (owner === screen) return
        owner = screen
        _ownerChanges.update { it + 1 }
    }

    private fun update(id: Long, change: (FileRun) -> FileRun) {
        _run.update { if (it?.id == id) change(it) else it }
    }

    /** The name the file's provider gives it, for the progress line; null if none. */
    private fun displayName(uri: Uri, cancel: CancellationSignal): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null, cancel)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()?.takeIf { it.isNotBlank() }

    private fun SttErrorKind.notice(): FileNotice = when (this) {
        // The file's capture failing mid-way: its decoder.
        SttErrorKind.MIC -> FileNotice.UNREADABLE
        SttErrorKind.MODEL -> FileNotice.NO_MODEL
        SttErrorKind.MODEL_LOAD -> FileNotice.MODEL_ERROR
        SttErrorKind.RECOGNITION -> FileNotice.RECOGNITION_ERROR
        SttErrorKind.BUSY -> FileNotice.DICTATION_RUNNING
    }

    private companion object {
        const val TAG = "FileTranscription"

        /** How often the progress is read: often enough for a bar, rare enough to cost nothing. */
        const val PROGRESS_INTERVAL_MS = 500L
    }
}
