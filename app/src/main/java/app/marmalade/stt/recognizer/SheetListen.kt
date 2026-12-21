package app.marmalade.stt.recognizer

import app.marmalade.stt.speech.Quiet
import app.marmalade.stt.speech.SttEvent
import app.marmalade.stt.textproc.TextPipeline
import app.marmalade.stt.ui.screen.Dictation
import kotlinx.coroutines.flow.Flow

/**
 * One listen of the speak-now sheet ([RecognizeSpeechActivity]): runs its
 * [OneShotSession] and keeps the sheet's state current, as [ServiceSession]
 * does for the RecognitionService. Apart from the activity so the wiring is
 * unit-tested (#242).
 *
 * @param update applies a change to the sheet's state (on the thread that
 *   runs the session, the main thread).
 * @param level the mic level, 0..1.
 */
internal class SheetListen(
    private val update: ((SheetState) -> SheetState) -> Unit,
    private val level: (Float) -> Unit,
) {
    /**
     * The engine's graceful [stop], as the session's own: once the session
     * stops the engine (its first end, a timeout, the length cap), the sheet
     * shows Finishing, not Listening with a lockable mic (#242).
     */
    private fun stopping(stop: () -> Unit): () -> Unit = {
        update(SpeechSheet::stopping)
        stop()
    }

    /**
     * The session for one listen of [request] (already [RecognitionRequest.forSheet]):
     * its end, minimum length and length cap ([RecognitionRequest.maxLengthMs]:
     * a sheet held open listens at most as long as a RecognitionService request
     * from the mic, #257), and the engine's [stop] through [stopping]. The
     * activity builds its session here, so the tests run the same one.
     */
    fun session(
        request: RecognitionRequest,
        listen: (isPhantom: (String, Quiet) -> Boolean) -> Flow<SttEvent>,
        stop: () -> Unit,
        pipeline: suspend () -> TextPipeline,
    ): OneShotSession = OneShotSession(
        listen = listen,
        stopEngine = stopping(stop),
        pipeline = pipeline,
        end = request.end(),
        minimumLengthMs = request.minimumLengthMs ?: 0,
        maxLengthMs = request.maxLengthMs(),
    )

    /**
     * Runs [session] to its end: the text so far, the events and the mic
     * level go to the sheet. [locked]: the mic was pressed and held before
     * the session existed, so it is locked from the start.
     */
    suspend fun run(session: OneShotSession, locked: Boolean): OneShotOutcome {
        if (locked) session.lock()
        val outcome = session.run(onText = { text -> update { SpeechSheet.joined(it, text) } }) { event ->
            if (event is SttEvent.Level) {
                level(Dictation.levelFraction(event.rmsDb))
            } else {
                update { SpeechSheet.reduce(it, event) }
            }
        }
        level(0f)
        return outcome
    }
}
