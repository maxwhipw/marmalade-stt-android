package app.marmalade.stt.ui.screen

import androidx.compose.runtime.Immutable
import app.marmalade.stt.speech.SttErrorKind
import app.marmalade.stt.speech.SttEvent
import app.marmalade.stt.textproc.HeldStop
import app.marmalade.stt.textproc.TextPipeline
import app.marmalade.stt.textproc.TextProcConfig

// The Dictate screen's state machine, kept free of Android and coroutines so
// it can be unit-tested: DictateViewModel feeds it the SttEvents of one
// listening session plus the user's start/stop/clear actions.

/** Where the Dictate screen's listening session stands. */
enum class DictationPhase {
    /** No session. */
    IDLE,

    /** Session started, the model not in memory; until the mic opens (Listening, #78). */
    LOADING,

    /** The mic is live (the model may still be loading; the audio is kept); nobody is talking. */
    LISTENING,

    /** The VAD heard speech; partials are coming. */
    HEARING,

    /** Stop was asked for; the engine is transcribing what it heard. */
    FINISHING,
    ;

    /** True while a session runs (the mic button reads "Stop"). */
    val isActive: Boolean get() = this != IDLE
}

/** A one-off message for the snackbar. The FILE_ ones are an audio file's (#137). */
enum class DictationNotice {
    NO_SPEECH, MIC_ERROR, MODEL_ERROR, RECOGNITION_ERROR, BUSY, TOO_SLOW,

    /** The file can't be opened or decoded. */
    FILE_UNREADABLE,

    /** The file has no audio. */
    FILE_NO_AUDIO,

    /** No speech model to transcribe the file with. */
    FILE_NO_MODEL,

    /** A file can't be transcribed while dictation runs. */
    FILE_WHILE_DICTATING,

    /** A file is being transcribed: no dictation, and no second file, until it ends. */
    FILE_RUNNING,

    /** Android's daily limit on long background work ended the file's run. */
    FILE_TIME_LIMIT,

    /** Reading the file stopped before its end; the text up to there is kept. */
    FILE_CUT_SHORT,
}

/**
 * An audio file being transcribed into the transcript (#137).
 *
 * @property name the file's name, if its app gave one.
 * @property fraction how far it has got, 0..1, or null while that isn't known.
 */
@Immutable
data class FileProgress(val name: String?, val fraction: Float?)

/**
 * A finished audio file whose text is in the transcript (#222): the done card
 * that takes the progress card's place, with Save as file.
 *
 * @property name the file's name, if its app gave one; also the saved file's default name.
 * @property stopped it ended before the file's end (an error, a cut-short read, the time limit, a Cancel).
 */
@Immutable
data class FileDone(val name: String?, val stopped: Boolean)

/**
 * Everything the Dictate screen shows.
 *
 * @property transcript finalized text, after `:textproc`. Lives only in memory.
 * @property partial the engine's current guess at the utterance in progress,
 *   after [TextPipeline.cleanPartial]. Shown after [transcript] but not part
 *   of it until a Final arrives.
 * @property level mic input level for the meter, 0 (silence) to 1 (full scale).
 * @property catchingUp the engine is behind the mic (#30); the status line says so.
 * @property notice a message to show once, cleared by [Dictation.noticeShown].
 * @property file an audio file being transcribed (#137), whose Finals land
 *   in [transcript] ([Dictation.fileFinal]); null otherwise.
 * @property done the file whose text is in [transcript], once its run ended
 *   (#222): until the user dismisses it, clears the text or starts a file or dictation.
 */
@Immutable
data class DictationState(
    val phase: DictationPhase = DictationPhase.IDLE,
    val transcript: String = "",
    /** The full stop the cleanup took off the transcript's end (#249), for the next Final to put back. */
    val held: HeldStop? = null,
    /**
     * How many characters at [transcript]'s end were dictated, in this listening session or the ones before
     * it, or are the running audio file's: "scratch that" removes nothing before them (#164).
     */
    val dictated: Int = 0,
    val partial: String = "",
    val level: Float = 0f,
    val catchingUp: Boolean = false,
    val notice: DictationNotice? = null,
    val file: FileProgress? = null,
    val done: FileDone? = null,
) {
    /**
     * [transcript] as shown beside a [partial]: with the held stop back (#249), where the
     * Final will put it, so the stop doesn't pop in when the Final lands.
     */
    val shownTranscript: String
        get() = held?.takeIf { partial.isNotEmpty() && it.mark != null && it.endsText(transcript) }
            ?.restore(transcript) ?: transcript
}

/**
 * Pure transitions of [DictationState]. Holds the one [TextPipeline] every
 * Final goes through (ARCHITECTURE.md "Stage-1 pipeline" step 9); partials
 * get its cheap [TextPipeline.cleanPartial].
 */
class Dictation(private val pipeline: TextPipeline = TextPipeline(TextProcConfig())) {

    /** A session is starting. [modelLoaded]: the model is already in memory, so skip "Loading model…". */
    fun started(state: DictationState, modelLoaded: Boolean): DictationState = state.copy(
        phase = if (modelLoaded) DictationPhase.LISTENING else DictationPhase.LOADING,
        partial = "",
        level = 0f,
        catchingUp = false,
        notice = null,
        done = null,
    )

    /** The user pressed stop; the engine flushes what it heard, then the session ends. */
    fun stopping(state: DictationState): DictationState =
        if (state.phase.isActive) state.copy(phase = DictationPhase.FINISHING) else state

    /** The session's flow ended, however it ended. A partial never becomes text on its own. */
    fun ended(state: DictationState): DictationState =
        state.copy(phase = DictationPhase.IDLE, partial = "", level = 0f, catchingUp = false)

    /** The Clear button: drop the transcript, the partial and the done card. A running session keeps running. */
    fun cleared(state: DictationState): DictationState = state.copy(transcript = "", dictated = 0, partial = "", done = null)

    /**
     * Undo after Clear: the cleared transcript comes back, unless new text
     * arrived meanwhile; its done card too, unless dictation or a file started
     * since (their text would then be saved with it). "Scratch that" leaves it alone.
     */
    fun restored(state: DictationState, transcript: String, done: FileDone? = null): DictationState = when {
        state.transcript.isNotEmpty() -> state
        state.phase.isActive || state.file != null -> state.copy(transcript = transcript, dictated = 0)
        else -> state.copy(transcript = transcript, dictated = 0, done = done)
    }

    /**
     * A file run started, or ([newRun] false) goes on: its progress card replaces any done card. A new run's
     * "scratch that" leaves the text already there alone (#164), and dictation leaves the file's ([fileEnded]).
     */
    fun fileStarted(state: DictationState, newRun: Boolean): DictationState =
        state.copy(done = null, dictated = if (newRun) 0 else state.dictated)

    /**
     * A file run whose Finals are all in the transcript ended (#222): the done
     * card, with Save as file, if it left text there. Its text is out of a later "scratch that"'s reach (#164).
     */
    fun fileEnded(state: DictationState, done: FileDone, hadText: Boolean): DictationState =
        state.copy(dictated = 0, done = if (hadText && state.transcript.isNotEmpty()) done else state.done)

    /** The done card's ✕. */
    fun doneDismissed(state: DictationState): DictationState = state.copy(done = null)

    fun noticeShown(state: DictationState): DictationState = state.copy(notice = null)

    /**
     * One utterance of an audio file (#137): cleaned and appended as a
     * dictated Final would be ([commitFinal]), except that it keeps its final
     * full stop whatever "Remove trailing period" says (#249): a saved
     * transcript isn't a chat message. The listening phase doesn't move: the
     * file isn't the mic.
     */
    fun fileFinal(state: DictationState, final: SttEvent.Final): DictationState =
        commitFinal(pipeline, state, final, keepFinalStop = true)

    /** Apply one event of the running session. */
    fun reduce(state: DictationState, event: SttEvent): DictationState = when (event) {
        // The mic is open (#78; the model may still be loading), or the session runs: whichever comes first.
        SttEvent.Listening, SttEvent.Ready ->
            if (state.phase == DictationPhase.LOADING) state.copy(phase = DictationPhase.LISTENING) else state

        is SttEvent.Level -> state.copy(level = levelFraction(event.rmsDb))

        SttEvent.SpeechStarted ->
            if (state.phase == DictationPhase.FINISHING) state else state.copy(phase = DictationPhase.HEARING)

        // Loops and noise captions come out now; the rest of the cleanup waits for the Final.
        is SttEvent.Partial -> state.copy(partial = pipeline.cleanPartial(event.text))

        // Its Final follows once decoded, and moves the phase on.
        SttEvent.SpeechEnded -> state

        // A Final only finalises text; only the mic tap stops the Dictate
        // screen (#43: it always runs Pause, a Final at each pause).
        is SttEvent.Final -> {
            commitFinal(pipeline, state, event).copy(
                partial = "",
                // The utterance is over; wait for the next one.
                phase = if (state.phase == DictationPhase.HEARING) DictationPhase.LISTENING else state.phase,
            )
        }

        is SttEvent.CatchingUp -> state.copy(catchingUp = event.behind)

        // The session goes on; the snackbar suggests a lighter engine.
        SttEvent.TooSlow -> state.copy(notice = DictationNotice.TOO_SLOW)

        // The mic stopped at the cap (#154): the rest is transcribed, and the snackbar says why.
        SttEvent.TooFarBehind -> stopping(state).copy(notice = DictationNotice.TOO_SLOW)

        // A too-slow notice not yet shown says more than "no speech".
        SttEvent.NoSpeech -> state.copy(partial = "", notice = state.notice.takeIf { it == DictationNotice.TOO_SLOW } ?: DictationNotice.NO_SPEECH)

        is SttEvent.Error -> state.copy(
            phase = DictationPhase.IDLE,
            partial = "",
            level = 0f,
            catchingUp = false,
            notice = when (event.kind) {
                SttErrorKind.MIC -> DictationNotice.MIC_ERROR
                SttErrorKind.MODEL, SttErrorKind.MODEL_LOAD -> DictationNotice.MODEL_ERROR
                SttErrorKind.RECOGNITION -> DictationNotice.RECOGNITION_ERROR
                SttErrorKind.BUSY -> DictationNotice.BUSY
            },
        )
    }

    companion object {
        /** The meter's floor: quieter than this reads as silence. */
        const val METER_FLOOR_DB = -60f

        /** dBFS to the meter's 0..1 scale, linear over [METER_FLOOR_DB]..0 dBFS. */
        fun levelFraction(rmsDb: Float): Float {
            if (rmsDb.isNaN()) return 0f
            return ((rmsDb - METER_FLOOR_DB) / -METER_FLOOR_DB).coerceIn(0f, 1f)
        }

        /**
         * [state] after [final]: [pipeline]'s cleanup of the Final, applied to
         * the transcript, with the full stop it now holds back (#249) and what
         * of it was dictated (#164). Every Final on the Dictate screen goes
         * through this, and so does each utterance of the A/B benchmark (#45), so
         * the benchmark shows the text dictation would have written.
         */
        fun commitFinal(
            pipeline: TextPipeline,
            state: DictationState,
            final: SttEvent.Final,
            keepFinalStop: Boolean = false,
        ): DictationState {
            val edit = pipeline.process(
                final.text, before = state.transcript, nearSilent = final.nearSilent, silent = final.silent, held = state.held,
                keepFinalStop = keepFinalStop, dictated = state.dictated,
            )
            return state.copy(
                transcript = edit.applyTo(state.transcript),
                held = edit.held,
                dictated = edit.dictatedAfter(state.dictated),
            )
        }

        /** What goes between the transcript and the partial on screen: a space unless one isn't needed. */
        fun partialSeparator(transcript: String): String =
            if (transcript.isEmpty() || transcript.last().isWhitespace()) "" else " "
    }
}
