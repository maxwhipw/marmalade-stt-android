package app.marmalade.stt.speech

import android.os.SystemClock
import android.util.Log
import app.marmalade.stt.data.SpeechPrefs
import app.marmalade.stt.install.SttEngineDescriptor

/**
 * One session asked of [SpeechEngineManager.listen].
 *
 * @param surface who listens: picks the end of speech
 *   ([SpeechPrefs.sessionOptions]).
 * @param stop this session's own stop. Create it before anything that may
 *   want to stop the session (a Done tap while it starts), and stop through it.
 * @param language a caller's language for this session only (a BCP-47
 *   tag, [SpeechPrefs.forRequestLanguage]), or null for the settings'.
 *   An engine whose language hint it changes is rebuilt for the session,
 *   and again for the next one without it: engines take their hint when
 *   they load.
 * @param requestedAt when the user asked ([SystemClock.elapsedRealtime]):
 *   the start of the timing line logged when the session ends ([ListenTiming]).
 * @param audioInput the session's audio instead of the engine's mic
 *   ([SessionOptions.audioInput]).
 * @param engine another installed engine for this session only (#90: one
 *   that transcribes the caller's [language] when the active one
 *   doesn't). Rebuilt like a language change; the stored choice stays,
 *   and the active engine is loaded again after where one is kept
 *   ([EngineHolds.routedSessionEnded]).
 * @param pauseSeconds a caller's end of speech for this session only
 *   (`EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS`, #90): Pause
 *   with this silence, whatever the surface's end of speech.
 * @param shortCommand another app's short command (#120,
 *   `RecognitionRequest.shortCommand`): Pause unless the user chose an
 *   end of speech for other apps ([SpeechPrefs.endFor]).
 * @param preemptible another app's RecognitionService session: the user
 *   starting one of their own surfaces ends it ([SessionArbiter]: it gets
 *   [SttErrorKind.BUSY]) instead of being turned away busy. A session
 *   that isn't (every surface of the user's own) first ends a preemptible
 *   one holding the engine and waits for it to let go.
 * @param isPhantom the surface's phantom check for Tap stop and End word
 *   ([SessionOptions.isPhantom], #158).
 * @param exclusive the session runs alone (#137, a file): turned away busy
 *   while another of the user's own runs, and every other session is turned
 *   away busy until it ends ([SessionArbiter.enter]). Never [preemptible].
 * @param partials live partials ([SessionOptions.partials]): off for a file.
 */
data class ListenRequest(
    val surface: ListenSurface,
    val stop: SessionStop = SessionStop(),
    val language: String? = null,
    val requestedAt: Long = SystemClock.elapsedRealtime(),
    val audioInput: ((hopSamples: Int, platformNs: Boolean) -> MicCapture)? = null,
    val engine: SttEngineDescriptor? = null,
    val pauseSeconds: Float? = null,
    val shortCommand: Boolean = false,
    val preemptible: Boolean = false,
    val isPhantom: ((text: String, quiet: Quiet) -> Boolean)? = null,
    val exclusive: Boolean = false,
    val partials: Boolean = true,
)

/**
 * One session's graceful stop (#140): it closes that session's mic, and what
 * was heard is still transcribed. It reaches no other session: not the one
 * before it that is still unwinding, nor another app's running beside it.
 * A stop that comes before the engine has opened the mic (the session still
 * waits for the previous one, routes its language or loads its engine) is
 * kept and repeated as soon as it has. One per session; thread-safe.
 */
class SessionStop {
    private var requested = false

    /** Closes this session's mic, from the moment the engine opened it ([SessionOptions.stop]). */
    private var stopMic: (() -> Unit)? = null

    fun stop() {
        Log.d(StreamingSession.TIMING_TAG, "stop requested t=${SystemClock.elapsedRealtime()}")
        synchronized(this) {
            requested = true
            stopMic
        }?.invoke()
    }

    /**
     * The engine has claimed this session and opened its mic: [stopMic]
     * closes that mic (and no later session's, whenever it is called).
     */
    internal fun bind(stopMic: () -> Unit) {
        val stopNow = synchronized(this) {
            this.stopMic = stopMic
            requested
        }
        if (stopNow) stopMic()
    }

    /** The engine's session ended: nothing keeps its mic alive through this (a surface's field). */
    internal fun unbind() {
        synchronized(this) { stopMic = null }
    }
}
